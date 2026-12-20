package ir.rahgozar.vpn.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import io.nekohasekai.libbox.InterfaceUpdateListener
import java.net.NetworkInterface as JavaNetworkInterface

/**
 * Feeds the "default interface" information that sing-box needs for
 * `route.auto_detect_interface`. Without it sing-box cannot bind its outbound
 * sockets to the physical interface and the tunnel would loop into itself.
 *
 * The callback asks for networks that are *not* a VPN: once the tunnel is up it
 * becomes the default network, and reporting `tun0` here would make the core
 * bind its own sockets to the tunnel it is trying to fill.
 */
object DefaultInterfaceMonitor {

    private var manager: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start(context: Context, listener: InterfaceUpdateListener?) {
        if (listener == null) return
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        stop()
        manager = connectivity
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                report(connectivity, network, listener)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                report(connectivity, network, listener)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                report(connectivity, network, listener)
            }
        }
        callback = networkCallback
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            connectivity.registerNetworkCallback(request, networkCallback)
        } catch (t: Throwable) {
            callback = null
            manager = null
        }
    }

    fun stop() {
        val connectivity = manager
        val networkCallback = callback
        if (connectivity != null && networkCallback != null) {
            runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        }
        manager = null
        callback = null
    }

    private fun report(
        connectivity: ConnectivityManager,
        network: Network,
        listener: InterfaceUpdateListener,
    ) {
        try {
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return
            val properties = connectivity.getLinkProperties(network) ?: return
            val name = properties.interfaceName ?: return
            val index = runCatching { JavaNetworkInterface.getByName(name)?.index ?: 0 }
                .getOrDefault(0)
            val expensive = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            listener.updateDefaultInterface(name, index, expensive, false)
        } catch (t: Throwable) {
            // The core is shutting down; nothing to do.
        }
    }
}
