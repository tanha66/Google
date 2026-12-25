package ir.rahgozar.vpn.service

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.util.Log
import java.io.File
import androidx.core.app.ServiceCompat
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.SystemProxyStatus
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.config.ConfigBuilder
import ir.rahgozar.vpn.core.AndroidPlatform
import ir.rahgozar.vpn.core.Core
import ir.rahgozar.vpn.core.DefaultInterfaceMonitor
import ir.rahgozar.vpn.data.Profile
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.SocksProbe
import ir.rahgozar.vpn.net.SpeedTester
import ir.rahgozar.vpn.net.Warp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

/**
 * The VpnService that owns the tun device and drives the sing-box command server.
 *
 * Besides the plain connect/disconnect it keeps the user online: when nothing is
 * selected it picks the best measured server, and while connected it probes the
 * tunnel and switches to another configuration when the current one dies.
 */
class RahgozarVpnService : VpnService(), CommandServerHandler {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var platform: AndroidPlatform
    private var commandServer: CommandServer? = null
    private var healthJob: Job? = null
    private var verifyJob: Job? = null

    @Volatile
    private var busy = false

    @Volatile
    private var currentProfileId: String? = null

    @Volatile
    private var consecutiveFailures = 0
    private var variantIndex = 0

    /** Transport knobs for the current attempt only; settings are untouched. */
    private var attemptFragment = Store.tlsFragment.value
    private var attemptMux = Store.mux.value

    @Volatile
    private var switches = 0

    /** True when the core is allowed to race several candidates for us. */
    @Volatile
    private var racing = false

    /** Whether the user had pinned a server when this attempt started. */
    @Volatile
    private var hadSelection = false

    /** Stands in for a server when the tunnel ends in Tor. */
    private val TOR_PROFILE = Profile(
        id = "tor",
        name = "Tor (Orbot)",
        link = "",
        protocol = "Tor",
        server = "127.0.0.1",
        port = ConfigBuilder.TOR_SOCKS_PORT,
        source = "builtin",
    )

    override fun onCreate() {
        running = this
        super.onCreate()
        platform = AndroidPlatform(
            vpnService = this,
            routeIpv6 = { Store.ipv6.value },
            allowBypass = { Store.allowBypass.value },
        )
        Notifications.createChannel(this)
        DefaultInterfaceMonitor.prime(this)
        Core.setup(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTunnel()
            ACTION_RELOAD -> reloadSelected()
            else -> startTunnel(userInitiated = true)
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        healthJob?.cancel()
        verifyJob?.cancel()
        DefaultInterfaceMonitor.stop()
        val server = commandServer
        commandServer = null
        if (server != null) {
            runCatching { server.close() }
        }
        platform.closeTun()
        running = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ lifecycle

    private fun startTunnel(userInitiated: Boolean = false) {
        if (busy || commandServer != null) return
        busy = true
        // The interface name has to be known before the config is built.
        DefaultInterfaceMonitor.prime(this)
        resetCoreLog()
        variantIndex = 0
        attemptFragment = Store.tlsFragment.value
        attemptMux = Store.mux.value
        TunnelState.setStatus(TunnelState.Status.CONNECTING)
        startForegroundWith(getString(R.string.notification_connecting))

        if (!Core.isAvailable && !Core.setup(this)) {
            fail(Core.setupError ?: getString(R.string.error_core_missing))
            return
        }

        if (Store.torMode.value) {
            startTor()
            return
        }

        hadSelection = Store.selectedProfile()?.let { !it.dead } == true
        val profile = pickProfile()
        if (profile == null) {
            fail(getString(R.string.error_no_profile))
            return
        }

        val socksPort = freePort()
        TunnelState.setSocksPort(socksPort)
        racing = Store.autoSelect.value
        val candidates = candidatesFor(profile)
        TunnelState.log("candidates: ${candidates.size} (racing=$racing)")
        for (candidate in candidates) {
            TunnelState.log("  • ${candidate.protocol} ${candidate.server}:${candidate.port}")
        }
        val config = try {
            buildConfig(profile, candidates, socksPort)
        } catch (t: Throwable) {
            fail(getString(R.string.error_config, t.message ?: t.toString()))
            return
        }

        currentProfileId = profile.id
        if (userInitiated) {
            switches = 0
        }
        consecutiveFailures = 0
        TunnelState.log("starting ${profile.protocol} ${profile.server}:${profile.port}")

        scope.launch {
            var failure: Throwable? = null
            try {
                if (!SpeedTester.awaitIdle(TEST_WAIT_MS)) {
                    fail(getString(R.string.servers_test_needs_disconnect))
                    return@launch
                }
                Core.checkConfig(config)
                val server = Libbox.newCommandServer(this@RahgozarVpnService, platform)
                    ?: throw IllegalStateException("core refused to create a command server")
                try {
                    server.start()
                    server.startOrReloadService(config, OverrideOptions())
                    commandServer = server
                } catch (t: Throwable) {
                    // Never leak a half started core: it owns the tun device.
                    runCatching { server.close() }
                    throw t
                }
                onConnected(profile)
            } catch (t: Throwable) {
                Log.e(TAG, "unable to start the tunnel", t)
                failure = t
            } finally {
                busy = false
            }
            // The hand-off happens after the flag is released: a nested start
            // sets it again and must not be overwritten on the way out.
            val error = failure ?: return@launch
            if (Store.autoSelect.value) {
                Store.markDead(profile, true)
                switchToNext(profile, error.message ?: "error", restart = true)
            } else {
                fail(getString(R.string.error_start, error.message ?: error.toString()))
            }
        }
    }

    /**
     * Tor mode: no proxy server is involved, the whole tunnel ends in Orbot's
     * SOCKS port. Bridges and the Tor connection itself belong to Orbot.
     */
    private fun startTor() {
        val socksPort = freePort()
        TunnelState.setSocksPort(socksPort)
        racing = false
        currentProfileId = null
        val config = try {
            ConfigBuilder.buildTor(configOptions(socksPort))
        } catch (t: Throwable) {
            fail(getString(R.string.error_config, t.message ?: t.toString()))
            return
        }
        TunnelState.log("starting Tor through Orbot")
        scope.launch {
            var failure: Throwable? = null
            try {
                Core.checkConfig(config)
                val server = Libbox.newCommandServer(this@RahgozarVpnService, platform)
                    ?: throw IllegalStateException("core refused to create a command server")
                try {
                    server.start()
                    server.startOrReloadService(config, OverrideOptions())
                    commandServer = server
                } catch (t: Throwable) {
                    runCatching { server.close() }
                    throw t
                }
                onConnected(TOR_PROFILE)
            } catch (t: Throwable) {
                Log.e(TAG, "unable to start Tor", t)
                failure = t
            } finally {
                busy = false
            }
            val error = failure ?: return@launch
            fail(getString(R.string.error_start, error.message ?: error.toString()))
        }
    }

    /**
     * The configuration the tunnel should use: the selected one when it is not
     * known bad, otherwise the best measured / first untested one.
     */
    private fun pickProfile(): Profile? {
        val selected = Store.selectedProfile()
        if (!Store.autoSelect.value) return selected
        val best = Store.bestProfile()
        // An untested server is a lottery: when a measured one exists, use it.
        val measured = best != null && best.id != selected?.id && best.testedAt > 0 && !best.dead
        if (selected != null && !selected.dead && !(selected.testedAt == 0L && measured)) {
            return selected
        }
        if (best != null && best.id != selected?.id) {
            Store.setSelected(best)
            TunnelState.log("auto-selected ${best.name}")
        }
        return best ?: selected
    }

    private fun onConnected(profile: Profile) {
        Store.markDead(profile, false)
        TunnelState.setStatus(TunnelState.Status.CONNECTED)
        TunnelState.log("tunnel is up via ${profile.name}")
        Notifications.update(
            this,
            getString(R.string.notification_connected, profile.name),
        )
        consecutiveFailures = 0
        startHealthMonitor()
        verifyTraffic(profile)
    }

    /**
     * A tunnel can be up while the server behind it is dead. Check right after
     * connecting instead of waiting for the first health tick, so a bad server
     * is dropped within a couple of seconds.
     */
    private fun verifyTraffic(profile: Profile) {
        verifyJob?.cancel()
        verifyJob = scope.launch {
            delay(FIRST_PROBE_DELAY_MS)
            if (commandServer == null || currentProfileId != profile.id) return@launch
            if (probeTunnel(fast = true)) {
                TunnelState.log("traffic check passed")
                return@launch
            }
            if (Store.torMode.value) {
                TunnelState.log("Tor carries no traffic: check Orbot and its bridges")
                return@launch
            }
            // Separate the server from the device side before condemning it:
            // the loopback SOCKS path never touches the tun.
            when (proxyState()) {
                SocksProbe.State.OK -> {
                    // Payload does come back over the loopback path, so the
                    // server is fine and the tun is what dropped it. Retrying
                    // the transport is still worth one try, but the server
                    // keeps its place in the list either way.
                    if (nextTransportVariant()) {
                        TunnelState.log("retrying ${profile.name} with another transport")
                        reloadSelected()
                        return@launch
                    }
                    TunnelState.log("proxy carries data but the tun does not: device side, not ${profile.name}")
                    return@launch
                }

                SocksProbe.State.UNAVAILABLE -> {
                    TunnelState.log("core is not ready yet, not judging ${profile.name}")
                    return@launch
                }

                SocksProbe.State.FAILED -> Unit
            }
            // The core took the request and no payload came back: the server is
            // a shell, not a working exit.
            TunnelState.log("proxy accepts but sends nothing: ${profile.name} is dead")
            Store.markDead(profile, true)
            TunnelState.log("no traffic through ${profile.name}")
            if (!Store.autoSelect.value) {
                TunnelState.log("automatic switching is off, keeping this server")
                return@launch
            }
            switchToNext(profile, getString(R.string.reason_no_traffic))
        }
    }

    /**
     * A server that connects but carries no data is usually the wrong transport
     * combination: mux against a server that does not speak it, or a handshake
     * the network eats. Try the next combination before blaming the server.
     */
    private fun nextTransportVariant(): Boolean {
        if (variantIndex >= TRANSPORT_VARIANTS.lastIndex) return false
        variantIndex += 1
        var (fragment, mux) = TRANSPORT_VARIANTS[variantIndex]
        // A Vision server always refuses mux, so trying it would burn a round
        // trip and leave the setting on for every later attempt.
        val vision = Store.selectedProfile()?.link?.contains("xtls-rprx-vision") == true
        if (mux && vision && variantIndex < TRANSPORT_VARIANTS.lastIndex) {
            variantIndex += 1
            val next = TRANSPORT_VARIANTS[variantIndex]
            fragment = next.first
            mux = next.second
        }
        attemptFragment = fragment
        attemptMux = mux
        TunnelState.log("transport variant: fragment=$fragment mux=$mux")
        return true
    }

    /** Whether the running core carries a connection through the proxy. */
    private fun proxyState(): SocksProbe.State = SocksProbe.check(TunnelState.socksPort.value)

    private fun stopTunnel() {
        healthJob?.cancel()
        healthJob = null
        verifyJob?.cancel()
        TunnelState.setStatus(TunnelState.Status.STOPPING)
        val server = commandServer
        commandServer = null
        if (server != null) {
            runCatching { server.closeService() }
            runCatching { server.close() }
        }
        DefaultInterfaceMonitor.stop()
        platform.closeTun()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        TunnelState.setStatus(TunnelState.Status.STOPPED)
        TunnelState.log("tunnel stopped")
        TunnelState.setSocksPort(0)
        currentProfileId = null
        stopSelf()
    }

    private fun fail(message: String) {
        healthJob?.cancel()
        healthJob = null
        verifyJob?.cancel()
        TunnelState.log(message)
        TunnelState.setStatus(TunnelState.Status.ERROR, message)
        DefaultInterfaceMonitor.stop()
        platform.closeTun()
        val server = commandServer
        commandServer = null
        if (server != null) runCatching { server.close() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        TunnelState.setSocksPort(0)
        busy = false
        currentProfileId = null
        stopSelf()
    }

    private fun startForegroundWith(text: String) {
        val notification = Notifications.build(this, text)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, Notifications.NOTIFICATION_ID, notification, type)
        }
    }

    /**
     * What the core may choose from: the whole tapped country when the user
     * pinned a flag, a spread over countries otherwise.
     */
    private fun candidatesFor(seed: Profile): List<Profile> {
        // A WireGuard endpoint cannot join an outbound group, so a group of
        // endpoints would be empty and the config would be rejected.
        if (seed.link.startsWith(Warp.SCHEME)) return listOf(seed)
        if (!Store.autoSelect.value) return listOf(seed)
        if (racing && !hadSelection) return Store.autoCandidates(AUTO_CANDIDATES)
        return Store.countryCandidates(seed, COUNTRY_CANDIDATES)
    }

    /**
     * Races the candidates when there is more than one, and falls back to the
     * chosen server when the group cannot be built for any reason.
     */
    private fun buildConfig(seed: Profile, candidates: List<Profile>, socksPort: Int): String {
        if (racing && candidates.size > 1) {
            val grouped = runCatching {
                ConfigBuilder.buildAuto(candidates.map { it.link }, configOptions(socksPort))
            }.getOrNull()
            if (grouped != null) return grouped
            TunnelState.log("candidate group unusable, using ${seed.name}")
        }
        return ConfigBuilder.build(seed.link, configOptions(socksPort))
    }

    private fun configOptions(socksPort: Int) = ConfigBuilder.Options(
        ipv6 = Store.ipv6.value,
        dnsThroughProxy = Store.dnsThroughProxy.value,
        lanDirect = Store.lanDirect.value,
        iranDirect = Store.iranDirect.value,
        dnsServer = Store.dnsServer.value,
        socksPort = socksPort,
        fragment = attemptFragment,
        mux = attemptMux,
        logPath = coreLogFile(this).absolutePath,
    )

    private fun resetCoreLog() {
        runCatching { coreLogFile(this).writeText("") }
    }

    /** A loopback port the core can listen on for the connection check. */
    private fun freePort(): Int = runCatching {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }.getOrDefault(0)

    // --------------------------------------------------------- failover

    /**
     * Switches the running tunnel to the next best configuration. When the
     * tunnel is not up yet (or the core cannot be reused) it is restarted.
     */
    private fun switchToNext(failed: Profile?, reason: String, restart: Boolean = false) {
        if (!Store.autoSelect.value) {
            fail(getString(R.string.error_start, reason))
            return
        }
        Store.markDead(failed, true)
        switches += 1
        if (Store.torMode.value) {
            fail(getString(R.string.error_no_working_profile))
            return
        }
        if (switches > MAX_AUTO_SWITCHES) {
            fail(getString(R.string.error_no_working_profile))
            return
        }
        val next = Store.nextBestProfile(currentProfileId ?: failed?.id)
        if (next == null) {
            fail(getString(R.string.error_no_working_profile))
            return
        }

        currentProfileId = next.id
        consecutiveFailures = 0
        Store.setSelected(next)
        TunnelState.log("switching to ${next.name} ($reason)")
        Store.showMessage(getString(R.string.server_switched, next.name))

        val server = commandServer
        if (restart || server == null) {
            healthJob?.cancel()
            healthJob = null
            val old = server
            commandServer = null
            if (old != null) {
                runCatching { old.closeService() }
                runCatching { old.close() }
            }
            platform.closeTun()
            startTunnel(userInitiated = false)
            return
        }

        scope.launch {
            try {
                val port = freePort()
                TunnelState.setSocksPort(port)
                val candidates = candidatesFor(next)
                val config = if (racing && candidates.size > 1) {
                    ConfigBuilder.buildAuto(candidates.map { it.link }, configOptions(port))
                } else {
                    ConfigBuilder.build(next.link, configOptions(port))
                }
                server.startOrReloadService(config, OverrideOptions())
                onConnected(next)
            } catch (t: Throwable) {
                TunnelState.log("switch failed: ${t.message}")
                switchToNext(next, t.message ?: "switch failed")
            }
        }
    }

    private fun reloadSelected() {
        val profile = Store.selectedProfile()
        if (profile == null) {
            if (commandServer == null) startTunnel()
            return
        }
        if (commandServer == null) {
            startTunnel()
            return
        }
        currentProfileId = profile.id
        consecutiveFailures = 0
        // A tapped flag is a deliberate choice: race inside that country only.
        hadSelection = true
        scope.launch {
            try {
                val port = freePort()
                TunnelState.setSocksPort(port)
                val config = buildConfig(profile, candidatesFor(profile), port)
                commandServer?.startOrReloadService(config, OverrideOptions())
                onConnected(profile)
            } catch (t: Throwable) {
                TunnelState.log("reload failed: ${t.message}")
                switchToNext(profile, t.message ?: "reload failed")
            }
        }
    }

    // ------------------------------------------------------ health monitor

    private fun startHealthMonitor() {
        healthJob?.cancel()
        healthJob = scope.launch {
            while (isActive) {
                delay(HEALTH_INTERVAL_MS)
                val server = commandServer ?: break
                val profile = Store.profiles.value.firstOrNull { it.id == currentProfileId }
                if (probeTunnel()) {
                    consecutiveFailures = 0
                    switches = 0
                    if (profile != null && profile.dead) Store.markDead(profile, false)
                } else if (proxyState() != SocksProbe.State.FAILED) {
                    // Either the server is fine and only the tun path is not, or
                    // the core is not ready. Swapping servers would hide both.
                    consecutiveFailures = 0
                    TunnelState.log("health: no traffic, but the proxy is not at fault")
                } else {
                    consecutiveFailures += 1
                    TunnelState.log("health check failed ($consecutiveFailures/$HEALTH_FAILURES)")
                    if (consecutiveFailures >= HEALTH_FAILURES) {
                        consecutiveFailures = 0
                        if (commandServer === server) {
                            switchToNext(profile, "health check failed")
                        }
                    }
                }
            }
        }
    }

    /**
     * A real end to end check: this request is *not* protected, so it travels
     * through the tun device and the proxy, exactly like app traffic. Several
     * targets are tried because some of them are filtered on some networks.
     */
    private fun probeTunnel(fast: Boolean = false): Boolean {
        val targets = if (fast) HEALTH_URLS.take(1) else HEALTH_URLS
        val timeout = if (fast) FAST_PROBE_TIMEOUT_MS else HEALTH_TIMEOUT_MS
        for (url in targets) {
            try {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = timeout
                connection.readTimeout = timeout
                connection.instanceFollowRedirects = false
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", "Rahgozar/1.0")
                connection.setRequestProperty("Cache-Control", "no-cache")
                connection.setRequestProperty("Connection", "close")
                val code = connection.responseCode
                connection.disconnect()
                if (code in 200..399) return true
            } catch (t: Throwable) {
                // try the next target
            }
        }
        return false
    }

    // ------------------------------------------------- CommandServerHandler

    override fun serviceStop() {
        TunnelState.log("core asked to stop")
        val profile = Store.profiles.value.firstOrNull { it.id == currentProfileId }
        if (Store.autoSelect.value && commandServer != null) {
            scope.launch { switchToNext(profile, "core stopped the service") }
            return
        }
        platform.closeTun()
        TunnelState.setStatus(TunnelState.Status.STOPPED)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun serviceReload() {
        TunnelState.log("core asked to reload")
        scope.launch { reloadSelected() }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus {
        val status = SystemProxyStatus()
        status.available = false
        status.enabled = false
        return status
    }

    override fun setSystemProxyEnabled(enabled: Boolean) = Unit

    override fun triggerNativeCrash() {
        throw IllegalStateException("native crash requested by the user interface")
    }

    override fun writeDebugMessage(message: String?) {
        TunnelState.log(message ?: "")
    }

    override fun connectSSHAgent(): Int =
        throw UnsupportedOperationException("ssh agent is not supported")

    companion object {
        private const val TAG = "RahgozarVpn"

        /** The core appends here; the report reads the tail of it. */
        fun coreLogFile(context: Context): File = File(context.filesDir, "core.log")

        @Volatile
        private var running: RahgozarVpnService? = null

        /**
         * Keeps a probe socket out of the tun. Without this the check dials the
         * proxy server through the proxy itself and always gets a refusal.
         */
        fun protectSocket(socket: Socket): Boolean =
            runCatching { running?.protect(socket) }.getOrNull() == true

        private const val HEALTH_INTERVAL_MS = 10_000L
        private const val HEALTH_TIMEOUT_MS = 5_000
        private const val FAST_PROBE_TIMEOUT_MS = 3_500
        private const val FIRST_PROBE_DELAY_MS = 3_500L
        private const val HEALTH_FAILURES = 3
        private val TRANSPORT_VARIANTS = listOf(
            true to false,
            true to true,
            false to false,
            false to true,
        )

        private const val MAX_AUTO_SWITCHES = 24
        private const val TEST_WAIT_MS = 12_000L

        /** How many servers race inside the core when nothing is pinned. */
        private const val AUTO_CANDIDATES = 12
        private const val COUNTRY_CANDIDATES = 4

        /**
         * Ordered by reachability on filtered networks: Cloudflare is often
         * throttled, so it must not be the only health target.
         */
        private val HEALTH_URLS = listOf(
            "https://www.gstatic.com/generate_204",
            "https://cp.cloudflare.com/generate_204",
            "http://cp.cloudflare.com/generate_204",
        )

        const val ACTION_START = "ir.rahgozar.vpn.action.START"
        const val ACTION_STOP = "ir.rahgozar.vpn.action.STOP"
        const val ACTION_RELOAD = "ir.rahgozar.vpn.action.RELOAD"

        fun start(context: Context) {
            val intent = Intent(context, RahgozarVpnService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, RahgozarVpnService::class.java).setAction(ACTION_STOP)
            val started = runCatching { context.startService(intent) }.isSuccess
            if (!started) {
                runCatching { context.stopService(intent) }
            }
        }

        /** Applies the currently selected server to a running tunnel. */
        fun reload(context: Context) {
            val intent = Intent(context, RahgozarVpnService::class.java).setAction(ACTION_RELOAD)
            runCatching { context.startForegroundService(intent) }
        }
    }
}
