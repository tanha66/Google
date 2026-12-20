package ir.rahgozar.vpn.core

import android.content.Context
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import ir.rahgozar.vpn.BuildConfig
import java.io.File

/**
 * Thin wrapper around the libbox (sing-box mobile) entry points.
 *
 * The AAR is produced from https://github.com/SagerNet/sing-box with
 * `go run ./cmd/internal/build_libbox -target android`.
 */
object Core {

    @Volatile
    private var initialized = false

    @Volatile
    var setupError: String? = null
        private set

    val isAvailable: Boolean
        get() = initialized

    /**
     * Must be called before any other libbox call. Safe to call repeatedly.
     */
    fun setup(context: Context): Boolean {
        if (initialized) return true
        synchronized(this) {
            if (initialized) return true
            return try {
                val baseDir = context.filesDir.apply { mkdirs() }
                val workingDir = (context.getExternalFilesDir(null) ?: File(baseDir, "work"))
                    .apply { mkdirs() }
                val tempDir = context.cacheDir.apply { mkdirs() }

                val options = SetupOptions()
                options.basePath = baseDir.absolutePath
                options.workingPath = workingDir.absolutePath
                options.tempPath = tempDir.absolutePath
                options.fixAndroidStack = true
                options.commandServerListenPort = 0
                options.commandServerSecret = ""
                options.logMaxLines = 500
                options.debug = false
                options.crashReportSource = "Rahgozar"
                options.appVersion = BuildConfig.VERSION_CODE.toString()
                options.appMarketingVersion = BuildConfig.VERSION_NAME
                options.oomKillerEnabled = false
                options.oomKillerDisabled = false
                options.oomMemoryLimit = 0L
                options.powerReportEnabled = false
                options.platformMetadata = "{\"os\":\"Android\",\"model\":\"${android.os.Build.MODEL}\"}"

                Libbox.setup(options)
                setupError = null
                initialized = true
                true
            } catch (t: Throwable) {
                setupError = t.message ?: t.toString()
                false
            }
        }
    }

    fun version(): String = try {
        Libbox.version()
    } catch (t: Throwable) {
        "unavailable"
    }

    /**
     * Throws if the generated configuration is not accepted by the core.
     */
    fun checkConfig(config: String) {
        Libbox.checkConfig(config)
    }
}
