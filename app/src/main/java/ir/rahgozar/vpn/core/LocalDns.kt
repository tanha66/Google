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
 */
object LocalDns : LocalDNSTransport {

    private const val TAG = "LocalDns"
    private const val TIMEOUT_MS = 10_000L
    private const val RCODE_NXDOMAIN = 3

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
     * The physical network. Until the callback above fires (it is delivered
     * asynchronously) the app's active network is used, which is the physical
     * one as long as the tunnel is not up yet.
     */
    private fun network(): Network? = physicalNetwork ?: manager?.activeNetwork

    override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                query(ctx, network, domain)
                return
            } catch (t: Throwable) {
                Log.w(TAG, "system resolver failed for $domain", t)
            }
        }
        try {
            val addresses = resolveOnPhysicalNetwork(domain).filter { matchesFamily(it, network) }
            if (addresses.isEmpty()) {
                ctx.errorCode(RCODE_NXDOMAIN)
            } else {
                ctx.success(addresses.mapNotNull { it.hostAddress }.joinToString("\n"))
            }
        } catch (t: Throwable) {
            throw IllegalStateException(t.message ?: "lookup failed", t)
        }
    }

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw UnsupportedOperationException("raw DNS requires Android 10")
        }
        val target = network() ?: throw IllegalStateException("no network available")
        val signal = CancellationSignal()
        val latch = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        ctx.onCancel { runCatching { signal.cancel() } }
        DnsResolver.getInstance().rawQuery(
            target,
            message,
            0,
            executor,
            signal,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) {
                    try {
                        if (rcode == 0) ctx.rawSuccess(answer) else ctx.errorCode(rcode)
                    } catch (t: Throwable) {
                        failure.set(t)
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onError(error: DnsResolver.DnsException) {
                    failure.set(error)
                    latch.countDown()
                }
            },
        )
        await(latch, failure)
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun query(ctx: ExchangeContext, family: String, domain: String) {
        val target = network() ?: throw IllegalStateException("no network available")
        val signal = CancellationSignal()
        val latch = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val rcode = AtomicInteger(-1)
        val answers = AtomicReference<List<InetAddress>>(emptyList())
        ctx.onCancel { runCatching { signal.cancel() } }
        DnsResolver.getInstance().query(
            target,
            domain,
            if (family == "ip6") DnsResolver.TYPE_AAAA else DnsResolver.TYPE_A,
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
        val code = rcode.get()
        if (code != 0) {
            ctx.errorCode(code)
            return
        }
        val filtered = answers.get().filter { matchesFamily(it, family) }
        if (filtered.isEmpty()) {
            ctx.errorCode(RCODE_NXDOMAIN)
        } else {
            ctx.success(filtered.mapNotNull { it.hostAddress }.joinToString("\n"))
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

    private fun matchesFamily(address: InetAddress, family: String): Boolean = when (family) {
        "ip4" -> address is Inet4Address
        "ip6" -> address is Inet6Address
        else -> true
    }
}
