package ir.rahgozar.vpn.core

import android.content.Context
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import ir.rahgozar.vpn.BuildConfig
import org.json.JSONObject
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
     *
     * `Libbox.checkConfig` builds the core without a [PlatformInterface], so the
     * `local` DNS transport this app relies on is unknown to it. The local
     * server is therefore swapped for a plain UDP one in the copy that gets
     * validated; every other field is checked as usual.
     */
    fun checkConfig(config: String) {
        Libbox.checkConfig(withoutLocalDns(config))
    }

    private fun withoutLocalDns(config: String): String = try {
        val root = JSONObject(config)
        val servers = root.optJSONObject("dns")?.optJSONArray("servers")
        if (servers != null) {
            for (index in 0 until servers.length()) {
                val server = servers.optJSONObject(index) ?: continue
                if (server.optString("type") == "local") {
                    server.put("type", "udp")
                    server.put("server", "1.1.1.1")
                }
            }
        }
        root.toString()
    } catch (t: Throwable) {
        config
    }
}
