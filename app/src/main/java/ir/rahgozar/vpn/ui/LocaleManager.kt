package ir.rahgozar.vpn.ui

import android.content.Context
import android.content.res.Configuration
import ir.rahgozar.vpn.data.Store
import java.util.Locale

/**
 * Applies the language picked in the settings screen without pulling in AppCompat.
 */
object LocaleManager {

    fun wrap(context: Context): Context {
        if (!Store.isReady()) return context
        val language = Store.language.value
        if (language == "system") return context
        val locale = Locale(language)
        Locale.setDefault(locale)
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(locale)
        configuration.setLayoutDirection(locale)
        return context.createConfigurationContext(configuration)
    }
}
