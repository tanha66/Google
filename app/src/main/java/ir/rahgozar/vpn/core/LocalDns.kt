package ir.rahgozar.vpn.core

import android.annotation.TargetApi
import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.LocalDNSTransport
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The device resolver, exposed to the core as `type: "local"`.
 *
 * This is the DNS path used to resolve the proxy server's own domain (and every
 * query when the user turns remote DNS off). It must never go through the
 * tunnel: resolving the proxy address through the proxy is a chicken and egg
 * problem. Queries are therefore pinned to the underlying, non-VPN network -
 * through [DnsResolver] on Android 10+ and [Network.getAllByName] below that.
 *
 * A hijacked answer is treated as a failure. Iranian ISPs answer blocked
 * domains with 10.10.34.0/24 addresses, which would silently point the proxy at
 * a machine that does not exist, so such answers are dropped and the query is
 * repeated against public resolvers over plain UDP.
 */
object LocalDns : LocalDNSTransport {

    private const val TAG = "LocalDns"
    private const val TIMEOUT_MS = 10_000L
    private const val BOOTSTRAP_TIMEOUT_MS = 2_500
    private const val RCODE_NXDOMAIN = 3

    /** Used only when the device resolver fails or answers with a hijacked address. */
    private val BOOTSTRAP_SERVERS = listOf(
        "8.8.8.8",
        "9.9.9.9",
        "1.1.1.1",
        "178.22.122.100",
        "185.51.200.2",
    )

    private val executor = Executors.newFixedThreadPool(4) { runnable ->
        Thread(runnable, "rahgozar-dns").apply { isDaemon = true }
    }

    @Volatile
    private var physicalNetwork: Network? = null

    @Volatile
    private var manager: ConnectivityManager? = null

    @Volatile
    private var watching = false

    fun start(context: Context) {
        if (watching) return
        watching = true
        val manager = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        this.manager = manager
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                physicalNetwork = network
            }

            override fun onLost(network: Network) {
                if (physicalNetwork == network) physicalNetwork = null
            }
        }
        runCatching { manager.registerNetworkCallback(request, callback) }
            .onFailure { Log.w(TAG, "unable to watch the physical network", it) }
    }

    /**
     * The physical network. The tunnel itself is never returned: sending a
     * query into it would loop back into this resolver.
     */
    private fun network(): Network? {
        physicalNetwork?.let { return it }
        val connectivity = manager ?: return null
        val active = connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(active) ?: return active
        return if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) null else active
    }

    override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        val ipv6 = network == "ip6"
        var addresses: List<InetAddress> = emptyList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            addresses = runCatching { query(domain, ipv6) }
                .onFailure { Log.w(TAG, "system resolver failed for $domain", it) }
                .getOrDefault(emptyList())
        }
        if (!usable(addresses)) {
            addresses = resolveOnPhysicalNetwork(domain)
        }
        if (!usable(addresses)) {
            addresses = bootstrapLookup(domain, ipv6)
        }
        val filtered = addresses.filter { matchesFamily(it, network) && !poisoned(it) }
        if (filtered.isEmpty()) {
            ctx.errorCode(RCODE_NXDOMAIN)
        } else {
            ctx.success(filtered.mapNotNull { it.hostAddress }.joinToString("\n"))
        }
    }

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        var answer: ByteArray? = null
        var failure: Throwable? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                answer = rawQuery(message)
            } catch (t: Throwable) {
                failure = t
            }
        }
        if (answer != null && !DnsCodec.isPoisoned(answer)) {
            ctx.rawSuccess(answer)
            return
        }
        val question = DnsCodec.question(message)
        val retried = bootstrapExchange(message, question)
        if (retried != null) {
            ctx.rawSuccess(retried)
            return
        }
        if (answer != null && question == null) {
            // Nothing to retry with; the answer is the only information there is.
            ctx.rawSuccess(answer)
            return
        }
        throw IllegalStateException(
            failure?.message ?: "the resolver returned a hijacked answer for ${question?.first}",
        )
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun query(domain: String, ipv6: Boolean): List<InetAddress> {
        val target = network() ?: throw IllegalStateException("no network available")
        val signal = CancellationSignal()
        val latch = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val rcode = AtomicInteger(-1)
        val answers = AtomicReference<List<InetAddress>>(emptyList())
        DnsResolver.getInstance().query(
            target,
            domain,
            if (ipv6) DnsResolver.TYPE_AAAA else DnsResolver.TYPE_A,
            executor,
            signal,
            object : DnsResolver.Callback<List<InetAddress>> {
                override fun onAnswer(answer: List<InetAddress>, code: Int) {
                    rcode.set(code)
                    answers.set(answer)
                    latch.countDown()
                }

                override fun onError(error: DnsResolver.DnsException) {
                    failure.set(error)
                    latch.countDown()
                }
            },
        )
        await(latch, failure)
        if (rcode.get() != 0) return emptyList()
        return answers.get()
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun rawQuery(message: ByteArray): ByteArray {
        val target = network() ?: throw IllegalStateException("no network available")
        val signal = CancellationSignal()
        val latch = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val answer = AtomicReference<ByteArray?>(null)
        DnsResolver.getInstance().rawQuery(
            target,
            message,
            0,
            executor,
            signal,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(value: ByteArray, rcode: Int) {
                    if (rcode == 0) answer.set(value) else failure.set(SocketTimeoutException("rcode $rcode"))
                    latch.countDown()
                }

                override fun onError(error: DnsResolver.DnsException) {
                    failure.set(error)
                    latch.countDown()
                }
            },
        )
        await(latch, failure)
        return answer.get() ?: throw SocketTimeoutException("no answer")
    }

    private fun bootstrapExchange(
        message: ByteArray,
        question: Pair<String, Int>?,
    ): ByteArray? {
        if (question == null) return null
        val id = DnsCodec.id(message)
        for (server in BOOTSTRAP_SERVERS) {
            val reply = udpQuery(server, message) ?: continue
            if (DnsCodec.id(reply) != id) continue
            if (DnsCodec.isPoisoned(reply)) continue
            if (DnsCodec.addresses(reply).isEmpty()) continue
            return reply
        }
        return null
    }

    private fun bootstrapLookup(domain: String, ipv6: Boolean): List<InetAddress> {
        val query = DnsCodec.buildQuery(domain, DnsCodec.typeFor(ipv6))
        val id = DnsCodec.id(query)
        for (server in BOOTSTRAP_SERVERS) {
            val reply = udpQuery(server, query) ?: continue
            if (DnsCodec.id(reply) != id) continue
            val addresses = DnsCodec.addresses(reply)
                .mapNotNull { DnsCodec.format(it) }
                .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
                .filter { !poisoned(it) }
            if (addresses.isNotEmpty()) return addresses
        }
        return emptyList()
    }

    /**
     * Plain UDP/53 against a public resolver, on the physical network only. Some
     * networks still reach 8.8.8.8 or the domestic resolvers even when the
     * device resolver is tampered with.
     */
    private fun udpQuery(server: String, message: ByteArray): ByteArray? {
        val target = physicalNetwork ?: return null
        return try {
            DatagramSocket().use { socket ->
                target.bindSocket(socket)
                socket.soTimeout = BOOTSTRAP_TIMEOUT_MS
                socket.send(DatagramPacket(message, message.size, InetAddress.getByName(server), 53))
                val buffer = ByteArray(4096)
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "bootstrap resolver $server failed", t)
            null
        }
    }

    private fun await(latch: CountDownLatch, failure: AtomicReference<Throwable>) {
        if (!latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            throw SocketTimeoutException("system DNS timed out")
        }
        failure.get()?.let { throw it }
    }

    private fun resolveOnPhysicalNetwork(domain: String): List<InetAddress> {
        val target = network() ?: return InetAddress.getAllByName(domain).toList()
        return try {
            target.getAllByName(domain).toList()
        } catch (t: Throwable) {
            InetAddress.getAllByName(domain).toList()
        }
    }

    private fun usable(addresses: List<InetAddress>): Boolean =
        addresses.isNotEmpty() && addresses.none { poisoned(it) }

    private fun poisoned(address: InetAddress): Boolean {
        val bytes = address.address
        if (bytes.size != 4) return false
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        val third = bytes[2].toInt() and 0xff
        return first == 0 || first == 127 || (first == 10 && second == 10 && third == 34)
    }

    private fun matchesFamily(address: InetAddress, family: String): Boolean = when (family) {
        "ip4" -> address is Inet4Address
        "ip6" -> address is Inet6Address
        else -> true
    }
}
