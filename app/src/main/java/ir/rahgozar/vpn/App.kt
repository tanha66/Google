package ir.rahgozar.vpn

import android.app.Application
import android.util.Log
import ir.rahgozar.vpn.core.Core
import ir.rahgozar.vpn.core.LocalDns
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.Diagnostics
import ir.rahgozar.vpn.net.SpeedTester

class App : Application() {

    /** Set when the very first start-up step failed, so the UI can say why. */
    var startupError: Throwable? = null
        private set

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        SpeedTester.appContext = this
        Diagnostics.appContext = this
        runCatching { Store.init(this) }.onFailure {
            startupError = it
            Log.e("Rahgozar", "startup failed", it)
        }
        runCatching { LocalDns.start(this) }
        runCatching { Core.setup(this) }
    }
}
