package ir.rahgozar.vpn.net

import android.util.Log
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import ir.rahgozar.vpn.config.ConfigBuilder
import ir.rahgozar.vpn.core.StubPlatform
import ir.rahgozar.vpn.core.TestCommandHandler
import ir.rahgozar.vpn.data.Profile
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.service.TestService
import ir.rahgozar.vpn.service.TunnelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Semaphore

/**
 * Measures how a single configuration behaves: first the time to first byte
 * through the proxy, then a short download to estimate the usable speed.
 *
 * Each measurement runs its own temporary sing-box instance with a SOCKS
 * inbound, so it measures the real proxy instead of guessing from a ping.
 * Instances are never run while the VPN tunnel is up (the core is shared).
 */
object SpeedTester {

    private const val TAG = "SpeedTester"
    private const val CONNECT_TIMEOUT_MS = 4000
    private const val SPEED_BYTES = 1_200_000
    private const val SPEED_BUDGET_MS = 3000L

    /**
     * One at a time. The core keeps a single cache file and a single DNS cache
     * per process, so a second service starting while the first is loading
     * fails with "initialize cache-file: timeout"; a slower sweep is the price
     * of a sweep that does not poison itself.
     */
    private const val TEST_WORKERS = 1

    /**
     * Ordered by how reachable they are from the networks this app is meant
     * for: Cloudflare is throttled or blocked in some of them, so it is only a
     * last resort for the latency probe.
     */
    /**
     * Plain HTTP endpoints that stay open on Iranian carriers. Google and
     * Cloudflare hosts answer a clean network but are filtered here, so a list
     * of only those made every server look dead on the networks this app is
     * built for. The first one that answers settles the verdict.
     */
    private val latencyTargets = listOf(
        "http://detectportal.firefox.com/success.txt",
        "http://www.msftconnecttest.com/connecttest.txt",
        "http://neverssl.com/",
        "http://example.com/",
        "http://www.wikipedia.org/",
        "http://cp.cloudflare.com/generate_204",
        "http://www.gstatic.com/generate_204",
    )

    private val speedTargets = listOf(
        "http://cachefly.cachefly.net/1mb.test",
        "http://ipv4.download.thinkbroadband.com/1MB.zip",
        "http://proof.ovh.net/files/1Mb.dat",
        "https://speed.cloudflare.com/__down?bytes=1500000",
    )

    private val gate = Semaphore(TEST_WORKERS)

    /** Set once by [ir.rahgozar.vpn.App]; lets a sweep survive the screen off. */
    @Volatile
    var appContext: android.content.Context? = null

    val testing = MutableStateFlow(false)
    val done = MutableStateFlow(0)
    val total = MutableStateFlow(0)

    /** Why servers failed in the last sweep, so the reason is not guessed. */
    val reasons = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Per server reason, so the row can say why instead of just "failed". */
    val lastError = MutableStateFlow<Map<String, String>>(emptyMap())

    private val finished = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var cancelled = false

    private val platform by lazy { StubPlatform() }

    /** The run must outlive the screen that started it. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Runs in the background and reports every finished profile. Safe to call
     * while the user navigates; a second call while running is ignored.
     */
    fun start(
        targets: List<Profile>,
        onResult: (Profile, Outcome) -> Unit,
        onFinished: (Int) -> Unit = {},
    ) {
        if (targets.isEmpty()) return
        if (!testing.compareAndSet(expect = false, update = true)) return
        appContext?.let(TestService::start)
        scope.launch {
            try {
                runBatch(targets, onResult)
            } finally {
                testing.value = false
                appContext?.let(TestService::stop)
            }
            onFinished(targets.size)
        }
    }

    class Outcome(
        val latencyMs: Int,
        val speedKbps: Int,
        val ok: Boolean,
        val error: String?,
    )

    /** One handshake combination and what it did. */
    class Variant(val label: String, val ok: Boolean, val detail: String)

    /**
     * Tries every handshake combination against one server, so the app can say
     * which one carries data instead of leaving the user to guess.
     */
    suspend fun scanTransports(profile: Profile): List<Variant> = withContext(Dispatchers.IO) {
        val variants = ArrayList<Variant>()
        for ((fragment, mux) in listOf(true to false, true to true, false to false, false to true)) {
            val label = "fragment=${if (fragment) "on" else "off"} mux=${if (mux) "on" else "off"}"
            val outcome = runCatching { testOne(profile, fragment, mux) }.getOrNull()
            variants.add(
                Variant(
                    label = label,
                    ok = outcome?.ok == true,
                    detail = when {
                        outcome == null -> "failed"
                        outcome.ok -> "${outcome.latencyMs} ms"
                        else -> outcome.error ?: "no response"
                    },
                ),
            )
        }
        variants
    }

    /** Writes a measurement back into the profile list. */
    fun record(profile: Profile, outcome: Outcome) {
        Store.updateProfile(
            profile.copy(
                latencyMs = outcome.latencyMs,
                speedKbps = outcome.speedKbps,
                dead = !outcome.ok,
                testedAt = System.currentTimeMillis(),
            ),
        )
    }

    fun cancel() {
        cancelled = true
        appContext?.let(TestService::stop)
    }

    /**
     * Runs one plain request through a `direct` outbound, so a sweep that finds
     * nothing can be told apart from a test engine that cannot start at all.
     */
    suspend fun selfTest(): String = withContext(Dispatchers.IO) {
        if (TunnelState.socksPort.value > 0) {
            // One core per process: the running tunnel holds its cache file, so
            // a second service waits thirty seconds and then fails.
            return@withContext "اول اتصال را قطع کن، بعد تست موتور را بزن"
        }
        val port = freePort()
        val outbound = org.json.JSONObject()
            .put("type", "direct")
            .put("tag", LinkParser.TAG_PROXY)
        val config = ConfigBuilder.buildProxyOnly(
            outbound, port, Store.dnsServer.value, fragment = false, mux = false,
        )
        val server = Libbox.newCommandServer(TestCommandHandler, platform)
            ?: return@withContext "موتور تست بالا نیامد (core refused)"
        try {
            server.start()
            server.startOrReloadService(config, OverrideOptions())
            if (!awaitPort(port, 5000)) return@withContext "پورت محلی باز نشد"
            val errors = ArrayList<String>()
            for (url in latencyTargets) {
                val target = Probe.Target.parse(url) ?: continue
                val result = runCatching {
                    Probe.fetch(port, target, connectTimeoutMs = CONNECT_TIMEOUT_MS)
                }
                result.fold(
                    onSuccess = { value ->
                        if (value.status in 200..399) {
                            return@withContext "موتور سالم است (${value.latencyMs} میلی‌ثانیه، بدون پروکسی)"
                        }
                        errors.add("$url → ${value.status}")
                    },
                    onFailure = { errors.add("$url → ${it.message ?: it.javaClass.simpleName}") },
                )
            }
            "موتور بالا آمد ولی هیچ هدفی جواب نداد: " + errors.take(2).joinToString(" | ")
        } catch (t: Throwable) {
            "خطای موتور: ${t.message ?: t.javaClass.simpleName}"
        } finally {
            runCatching { server.closeService() }
            runCatching { server.close() }
        }
    }

    /**
     * The core is a process wide singleton, so the VPN cannot start while a
     * measurement still owns it. Cancels the run and waits for it to unwind;
     * the running probe aborts at the next step, within one socket timeout.
     */
    suspend fun awaitIdle(timeoutMs: Long): Boolean {
        cancel()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (testing.value && System.currentTimeMillis() < deadline) {
            delay(50)
        }
        return !testing.value
    }

    suspend fun testBatch(
        targets: List<Profile>,
        onResult: (Profile, Outcome) -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (targets.isEmpty()) return@withContext
        // Testing while the tunnel runs cannot work: the core is a single
        // process wide instance and the sweep would mark every server dead.
        if (TunnelState.socksPort.value > 0) {
            TunnelState.log("speed test skipped: disconnect first")
            return@withContext
        }
        if (!testing.compareAndSet(expect = false, update = true)) return@withContext
        try {
            runBatch(targets, onResult)
        } finally {
            testing.value = false
        }
    }

    private suspend fun runBatch(targets: List<Profile>, onResult: (Profile, Outcome) -> Unit) {
        cancelled = false
        synchronized(finished) {
            finished.set(0)
            done.value = 0
            reasons.value = emptyMap()
            lastError.value = emptyMap()
        }
        total.value = targets.size

        /** Progress only moves forward, whatever order the workers finish in. */
        fun step() {
            val value = finished.incrementAndGet()
            done.value = value
        }

        fun blame(profile: Profile, outcome: Outcome) {
            if (outcome.ok) {
                lastError.value = lastError.value - profile.id
                return
            }
            val key = outcome.error ?: "no response"
            synchronized(finished) {
                val current = reasons.value.toMutableMap()
                current[key] = (current[key] ?: 0) + 1
                reasons.value = current
                lastError.value = lastError.value + (profile.id to key)
            }
        }

        // Drop everything that cannot even open a socket first: on the public
        // lists that is most of them, and it costs milliseconds per server.
        val (alive, unreachable) = QuickScan.partition(targets) { cancelled }
        for (profile in unreachable) {
            if (cancelled) return
            val outcome = Outcome(-1, -1, false, "unreachable")
            onResult(profile, outcome)
            blame(profile, outcome)
            step()
        }
        coroutineScope {
            alive.map { profile ->
                async(Dispatchers.IO) {
                    if (cancelled) return@async
                    var outcome = try {
                        testOne(profile)
                    } catch (t: Throwable) {
                        Log.w(TAG, "test failed for ${profile.name}", t)
                        Outcome(-1, -1, false, t.message ?: t.javaClass.simpleName)
                    }
                    if (!outcome.ok && Store.mux.value && !cancelled) {
                        // Mux has to be supported by the server; a server that
                        // answers without it is a working server, not a dead one.
                        val plain = runCatching { testOne(profile, mux = false) }.getOrNull()
                        if (plain != null && plain.ok) {
                            Store.setMux(false)
                            outcome = plain
                        }
                    }
                    // A cancelled measurement says nothing about the server.
                    if (cancelled) return@async
                    onResult(profile, outcome)
                    blame(profile, outcome)
                    step()
                }
            }.awaitAll()
        }
    }

    private fun testOne(
        profile: Profile,
        fragment: Boolean = Store.tlsFragment.value,
        mux: Boolean = Store.mux.value,
    ): Outcome {
        // A deep test runs a whole core, so only a few may run at once; the
        // gate replaces a global lock so a sweep finishes in a third of the time.
        gate.acquire()
        try {
            if (cancelled) return Outcome(-1, -1, false, "cancelled")
            val outbound = LinkParser.parse(profile.link, "", 0)?.outbound
                ?: return Outcome(-1, -1, false, "unsupported link")

            val port = freePort()
            // The core writes its own reason here; without it a failing server
            // is indistinguishable from a config the core refuses to load.
            val logFile = java.io.File(
                appContext?.cacheDir ?: java.io.File(System.getProperty("java.io.tmpdir") ?: "/tmp"),
                "probe-$port.log",
            )
            runCatching { logFile.delete() }
            val config = ConfigBuilder.buildProxyOnly(
                outbound, port, Store.dnsServer.value, fragment, mux, logFile.absolutePath,
            )
            val server = Libbox.newCommandServer(TestCommandHandler, platform)
                ?: return Outcome(-1, -1, false, "core refused to start")

            try {
                server.start()
                server.startOrReloadService(config, OverrideOptions())
                if (!awaitPort(port, 6000)) {
                    return Outcome(-1, -1, false, coreReason(logFile, "proxy did not start"))
                }

                var latency = -1
                var reachable = false
                for (url in latencyTargets) {
                    if (cancelled) return Outcome(-1, -1, false, "cancelled")
                    val target = Probe.Target.parse(url) ?: continue
                    val result = runCatching {
                        Probe.fetch(port, target, connectTimeoutMs = CONNECT_TIMEOUT_MS)
                    }.getOrNull() ?: continue
                    if (result.status in 200..399) {
                        latency = result.latencyMs
                        reachable = true
                        break
                    }
                }
                if (!reachable) {
                    return Outcome(-1, -1, false, "no response")
                }

                var kbps = -1
                for (url in speedTargets) {
                    if (cancelled) return Outcome(-1, -1, false, "cancelled")
                    val target = Probe.Target.parse(url) ?: continue
                    val result = runCatching {
                        Probe.fetch(
                            port,
                            target,
                            connectTimeoutMs = CONNECT_TIMEOUT_MS,
                            maxBytes = SPEED_BYTES,
                            budgetMs = SPEED_BUDGET_MS,
                        )
                    }.getOrNull() ?: continue
                    if (result.status in 200..399 && result.bytes > 40_000 && result.elapsedMs > 50) {
                        // bits / millisecond == kbit / second
                        kbps = (result.bytes.toLong() * 8 / result.elapsedMs).toInt()
                        break
                    }
                }

                return Outcome(latency, kbps, true, null)
            } finally {
                runCatching { server.closeService() }
                runCatching { server.close() }
                runCatching { logFile.delete() }
            }
        } finally {
            gate.release()
        }
    }

    /** The last thing the core logged, which is why it refused the config. */
    private fun coreReason(file: java.io.File, fallback: String): String =
        runCatching {
            file.readLines()
                .lastOrNull { it.isNotBlank() }
                ?.substringAfterLast("ERROR ")
                ?.trim()
                ?.take(110)
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: fallback

    private fun freePort(): Int = try {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
    } catch (t: Throwable) {
        10808
    }

    private fun awaitPort(port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cancelled) return false
            try {
                val probe = Socket()
                try {
                    probe.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 250)
                    return true
                } finally {
                    runCatching { probe.close() }
                }
            } catch (t: Throwable) {
                Thread.sleep(60)
            }
        }
        return false
    }
}
