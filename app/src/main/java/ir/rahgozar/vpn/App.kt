package ir.rahgozar.vpn

import android.app.Application
import ir.rahgozar.vpn.core.Core
import ir.rahgozar.vpn.data.Store

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Core.setup(this)
    }
}
