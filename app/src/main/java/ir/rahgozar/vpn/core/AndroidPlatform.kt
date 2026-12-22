package ir.rahgozar.vpn.core

import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import io.nekohasekai.libbox.Notification as LibboxNotification

/**
 * Android implementation of libbox's `PlatformInterface`.
 *
 * Only the parts that matter for a plain Android VPN client are implemented;
 * the desktop/root oriented hooks (shell, bridge, SSH, neighbours) throw so the
 * core never silently believes they are available.
 */
class AndroidPlatform(
    private val vpnService: VpnService,
    private val routeIpv6: () -> Boolean,
    private val allowBypass: () -> Boolean,
) : PlatformInterface {

    @Volatile
    var tun: ParcelFileDescriptor? = null
        private set

    fun closeTun() {
        val descriptor = tun ?: return
        tun = null
        runCatching { descriptor.close() }
    }

    // ---- tun -------------------------------------------------------------

    override fun openTun(options: TunOptions): Int {
        // VpnService.Builder is an inner class: it needs the service instance.
        val builder = vpnService.Builder()
            .setSession("Rahgozar")
            .setMtu(TunSpec.MTU)
            .addAddress(TunSpec.IPV4_ADDRESS, TunSpec.IPV4_PREFIX)
            .addRoute("0.0.0.0", 0)
            // Every DNS query from an app is sent to the tun address and handled by
            // sing-box's own resolver (see the hijack-dns route rule).
            .addDnsServer(TunSpec.DNS_HIJACK_ADDRESS)

        if (routeIpv6()) {
            builder.addAddress(TunSpec.IPV6_ADDRESS, TunSpec.IPV6_PREFIX)
            builder.addRoute("::", 0)
        }
        if (allowBypass()) {
            builder.allowBypass()
        }
        if (ir.rahgozar.vpn.data.Store.torMode.value) {
            // Orbot has to reach the Tor network itself, so it must not be
            // captured by this tun or its own traffic would loop back in.
            runCatching { builder.addDisallowedApplication(ORBOT_PACKAGE) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val descriptor = builder.establish()
            ?: throw IllegalStateException("VPN permission is missing or was revoked")
        tun = descriptor
        return descriptor.fd
    }

    // ---- sockets ---------------------------------------------------------

    private companion object {
        const val ORBOT_PACKAGE = "org.torproject.android"
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        vpnService.protect(fd)
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        DefaultInterfaceMonitor.start(vpnService, listener)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        DefaultInterfaceMonitor.stop()
    }

    // ---- unsupported hooks ----------------------------------------------

    override fun localDNSTransport(): LocalDNSTransport? = LocalDns

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String?,
        sourcePort: Int,
        destinationAddress: String?,
        destinationPort: Int,
    ): ConnectionOwner = throw UnsupportedOperationException("connection owner is not supported")

    override fun getInterfaces(): NetworkInterfaceIterator =
        throw UnsupportedOperationException("interface listing is not supported")

    override fun underNetworkExtension(): Boolean = false

    override fun underAppStore(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun readWIFIState(): WIFIState? = null

    override fun clearDNSCache() = Unit

    override fun sendNotification(notification: LibboxNotification?) = Unit

    override fun cancelNotification(identifier: String?, typeID: Int) = Unit

    override fun startNeighborMonitor(listener: NeighborUpdateListener?) = Unit

    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) = Unit

    override fun registerMyInterface(name: String?) = Unit

    override fun usePlatformShell(): Boolean = false

    override fun checkPlatformShell() {
        throw UnsupportedOperationException("shell is not supported")
    }

    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        environ: StringIterator?,
        term: String?,
        rows: Int,
        cols: Int,
    ): ShellSession = throw UnsupportedOperationException("shell is not supported")

    override fun lookupUser(username: String?): PlatformUser =
        throw UnsupportedOperationException("user lookup is not supported")

    override fun lookupSFTPServer(): String =
        throw UnsupportedOperationException("SFTP is not supported")

    override fun readSystemSSHHostKey(): String =
        throw UnsupportedOperationException("SSH host keys are not supported")

    override fun tailscaleHostname(): String = ""

    override fun usePlatformBridge(): Boolean = false

    override fun createBridge(options: BridgeOptions?): BridgeSession =
        throw UnsupportedOperationException("bridge mode is not supported")
}
