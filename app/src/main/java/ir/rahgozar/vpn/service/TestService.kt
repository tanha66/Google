package ir.rahgozar.vpn.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.net.SpeedTester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps a sweep alive with the screen off.
 *
 * A plain coroutine is frozen as soon as the device sleeps, so a test started
 * and then locked away reports every server as unreachable. A foreground
 * service and a partial wake lock keep the CPU and the radio awake instead.
 */
class TestService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifications.createChannel(this)
        val notification = NotificationCompat.Builder(this, Notifications.CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.test_service_running))
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val power = getSystemService(PowerManager::class.java)
        wakeLock = power
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Rahgozar:test")
            ?.apply { setReferenceCounted(false); acquire(MAX_MS) }

        scope.launch {
            // The service outlives a single batch: stop only once testing ends.
            SpeedTester.testing.combine(SpeedTester.done) { testing, done -> testing to done }
                .collect { (testing, done) ->
                    if (!testing) {
                        stopSelf()
                        return@collect
                    }
                    update(done, SpeedTester.total.value)
                }
        }
        return START_NOT_STICKY
    }

    private fun update(done: Int, total: Int) {
        val text = getString(R.string.test_service_progress, done, total)
        val notification = NotificationCompat.Builder(this, Notifications.CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification) }
    }

    override fun onDestroy() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1002

        /** Long enough for a full sweep, short enough to not leak a lock. */
        private const val MAX_MS = 90L * 60L * 1000L

        fun start(context: Context) {
            val intent = Intent(context, TestService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, TestService::class.java)) }
        }
    }
}
