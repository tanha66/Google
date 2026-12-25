package ir.rahgozar.vpn.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import io.nekohasekai.libbox.InterfaceUpdateListener
import java.net.NetworkInterface as JavaNetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Feeds the "default interface" that sing-box needs for
 * `route.auto_detect_interface`. Without it every dial fails with "no available
 * network interface": the core accepts the SOCKS request, finds nowhere to send
 * it, and the app sees a server that connects but carries nothing.
 *
 * Android delivers the callback asynchronously and it can be missed entirely
 * (a reload, a network handover, or the tunnel becoming the active network), so
 * the current interface is also pushed on a timer and the last known one is
 * repeated when nothing better is visible.
 *
 * Only networks that are not a VPN are reported: once the tunnel is up it is the
 * default network, and reporting `tun0` would make the core bind its own sockets
 * to the tunnel it is trying to fill.
 */
object DefaultInterfaceMonitor {

    private var manager: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var listener: InterfaceUpdateListener? = null
    private var scheduler: ScheduledExecutorService? = null
    private var last: Report? = null
    private var lastAt: Long = 0L

    private class Report(val name: String, val index: Int, val expensive: Boolean)

    @Synchronized
    fun start(context: Context, updateListener: InterfaceUpdateListener?) {
        if (updateListener == null) return
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        stop()
        manager = connectivity
        listener = updateListener
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = publish()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = publish()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = publish()
        }
        callback = networkCallback
        runCatching {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            connectivity.registerNetworkCallback(request, networkCallback)
        }
        // The core starts dialling immediately; do not wait for the callback.
        publish()
        val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "interface-monitor").apply { isDaemon = true }
        }
        scheduler = executor
        runCatching { executor.scheduleWithFixedDelay(::publish, 2, 5, TimeUnit.SECONDS) }
    }

    /**
     * Reads the physical interface without a listener, so the very first config
     * of a session can carry a name instead of waiting for the core to ask.
     */
    @Synchronized
    fun prime(context: Context) {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val active = runCatching { connectivity.activeNetwork }.getOrNull()
        val all = runCatching { connectivity.allNetworks.toList() }.getOrDefault(emptyList())
        for (network in (listOfNotNull(active) + all).distinct()) {
            val report = describe(connectivity, network) ?: continue
            last = report
            lastAt = System.currentTimeMillis()
            return
        }
    }

    /** The physical interface last seen, when the reading is still fresh. */
    @Synchronized
    fun currentName(): String? {
        val report = last ?: return null
        val fresh = System.currentTimeMillis() - lastAt < 30_000
        return if (fresh) report.name else null
    }

    @Synchronized
    fun stop() {
        runCatching { scheduler?.shutdownNow() }
        scheduler = null
        val connectivity = manager
        val networkCallback = callback
        if (connectivity != null && networkCallback != null) {
            runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        }
        manager = null
        callback = null
        listener = null
    }

    /** Pushes the best non-VPN network, or re-sends the last one. */
    @Synchronized
    private fun publish() {
        val connectivity = manager ?: return
        val target = listener ?: return
        val active = runCatching { connectivity.activeNetwork }.getOrNull()
        val all = runCatching { connectivity.allNetworks.toList() }.getOrDefault(emptyList())
        for (network in (listOfNotNull(active) + all).distinct()) {
            val report = describe(connectivity, network) ?: continue
            last = report
            lastAt = System.currentTimeMillis()
            send(target, report)
            return
        }
        // Everything visible is a VPN: keep the core on the last real interface
        // instead of leaving it with none.
        last?.let { send(target, it) }
    }

    private fun send(target: InterfaceUpdateListener, report: Report) {
        runCatching { target.updateDefaultInterface(report.name, report.index, report.expensive, false) }
    }

    private fun describe(connectivity: ConnectivityManager, network: Network): Report? = try {
        val capabilities = connectivity.getNetworkCapabilities(network)
        val properties = connectivity.getLinkProperties(network)
        if (capabilities == null || properties == null ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        ) {
            null
        } else {
            val name = properties.interfaceName
            if (name.isNullOrEmpty()) {
                null
            } else {
                val index = runCatching { JavaNetworkInterface.getByName(name)?.index ?: 0 }
                    .getOrDefault(0)
                val expensive = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                Report(name, index, expensive)
            }
        }
    } catch (t: Throwable) {
        null
    }
}
