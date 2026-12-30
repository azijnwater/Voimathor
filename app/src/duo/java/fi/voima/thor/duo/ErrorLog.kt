package fi.voima.thor.duo

import android.content.Context
import fi.voima.thor.core.ReportScrub
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Captures uncaught crashes and internal errors of the Duo test app into `filesDir/errors.txt` so the next report
 * includes them automatically. All lines are scrubbed and size-capped.
 */
object ErrorLog {
    private const val MAX_BYTES = 8_192
    @Volatile private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            record("uncaught:${thread.name}", throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun record(where: String, error: Throwable) {
        val ctx = appContext ?: return
        runCatching {
            val file = file(ctx)
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val stack = error.stackTrace.take(8).joinToString("\n") { "  at $it" }
            val entry = "$ts [$where] ${error.javaClass.simpleName}: ${ReportScrub.scrub(error.message.orEmpty())}\n$stack\n\n"
            val combined = (if (file.isFile) file.readText() else "") + entry
            file.writeText(if (combined.length > MAX_BYTES) combined.takeLast(MAX_BYTES) else combined)
        }
    }

    fun read(context: Context): String {
        val f = file(context)
        return if (f.isFile) f.readText().trim() else ""
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    private fun file(context: Context): File = File(context.filesDir, "errors.txt")
}
