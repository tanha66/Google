package ir.rahgozar.vpn.service

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.util.Log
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
import ir.rahgozar.vpn.data.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The VpnService that owns the tun device and drives the sing-box command server.
 */
class RahgozarVpnService : VpnService(), CommandServerHandler {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var platform: AndroidPlatform
    private var commandServer: CommandServer? = null

    @Volatile
    private var busy = false

    override fun onCreate() {
        super.onCreate()
        platform = AndroidPlatform(
            vpnService = this,
            routeIpv6 = { Store.ipv6.value },
            allowBypass = { Store.allowBypass.value },
        )
        Notifications.createChannel(this)
        Core.setup(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTunnel()
            else -> startTunnel()
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        DefaultInterfaceMonitor.stop()
        val server = commandServer
        commandServer = null
        if (server != null) {
            runCatching { server.close() }
        }
        platform.closeTun()
        super.onDestroy()
    }

    // ------------------------------------------------------------ lifecycle

    private fun startTunnel() {
        if (busy || commandServer != null) return
        busy = true
        TunnelState.setStatus(TunnelState.Status.CONNECTING)
        startForegroundWith(getString(R.string.notification_connecting))

        val profile = Store.selectedProfile()
        if (profile == null) {
            fail(getString(R.string.error_no_profile))
            return
        }
        if (!Core.isAvailable && !Core.setup(this)) {
            fail(Core.setupError ?: getString(R.string.error_core_missing))
            return
        }

        val options = ConfigBuilder.Options(
            ipv6 = Store.ipv6.value,
            dnsThroughProxy = Store.dnsThroughProxy.value,
            lanDirect = Store.lanDirect.value,
            dnsServer = Store.dnsServer.value,
        )
        val config = try {
            ConfigBuilder.build(profile.link, options)
        } catch (t: Throwable) {
            fail(getString(R.string.error_config, t.message ?: t.toString()))
            return
        }

        TunnelState.log("starting ${profile.protocol} ${profile.server}:${profile.port}")

        scope.launch {
            try {
                Core.checkConfig(config)
                val server = Libbox.newCommandServer(this@RahgozarVpnService, platform)
                    ?: throw IllegalStateException("core refused to create a command server")
                server.start()
                commandServer = server
                server.startOrReloadService(config, OverrideOptions())
                TunnelState.setStatus(TunnelState.Status.CONNECTED)
                TunnelState.log("tunnel is up")
                Notifications.update(
                    this@RahgozarVpnService,
                    getString(R.string.notification_connected, profile.name),
                )
            } catch (t: Throwable) {
                Log.e(TAG, "unable to start the tunnel", t)
                fail(getString(R.string.error_start, t.message ?: t.toString()))
            } finally {
                busy = false
            }
        }
    }

    private fun stopTunnel() {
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
        stopSelf()
    }

    private fun fail(message: String) {
        TunnelState.log(message)
        TunnelState.setStatus(TunnelState.Status.ERROR, message)
        DefaultInterfaceMonitor.stop()
        platform.closeTun()
        val server = commandServer
        commandServer = null
        if (server != null) runCatching { server.close() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        busy = false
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

    // ------------------------------------------------- CommandServerHandler

    override fun serviceStop() {
        TunnelState.log("core asked to stop")
        platform.closeTun()
        TunnelState.setStatus(TunnelState.Status.STOPPED)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun serviceReload() {
        TunnelState.log("core asked to reload")
        val profile = Store.selectedProfile() ?: return
        val server = commandServer ?: return
        scope.launch {
            runCatching {
                val options = ConfigBuilder.Options(
                    ipv6 = Store.ipv6.value,
                    dnsThroughProxy = Store.dnsThroughProxy.value,
                    lanDirect = Store.lanDirect.value,
                    dnsServer = Store.dnsServer.value,
                )
                server.startOrReloadService(ConfigBuilder.build(profile.link, options), OverrideOptions())
            }.onFailure { TunnelState.log("reload failed: ${it.message}") }
        }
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

        const val ACTION_START = "ir.rahgozar.vpn.action.START"
        const val ACTION_STOP = "ir.rahgozar.vpn.action.STOP"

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
    }
}
