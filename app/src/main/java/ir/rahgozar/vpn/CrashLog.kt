package ir.rahgozar.vpn

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Keeps the trace of an uncaught exception on disk.
 *
 * A failure on the launch path leaves no UI behind, so without this the only
 * symptom is "it installs but never opens" and there is nothing to send.
 */
object CrashLog {

    private const val TAG = "Rahgozar"
    private const val FILE = "crash.log"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e(TAG, "uncaught exception", throwable)
            runCatching { file(app).writeText(describe(throwable)) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun file(context: Context): File = File(context.applicationContext.filesDir, FILE)

    fun read(context: Context): String? = runCatching {
        file(context).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    fun describe(throwable: Throwable): String = buildString {
        appendLine("Rahgozar crash")
        appendLine(throwable.toString())
        appendLine(throwable.stackTraceToString())
    }
}
