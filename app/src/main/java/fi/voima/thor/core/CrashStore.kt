package fi.voima.thor.core

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A crash of Voimathor's own process. [trace] is already scrubbed and capped at [CrashStore.MAX_FRAMES] lines. */
data class Crash(val atMs: Long, val thread: String, val exception: String, val trace: String)

/**
 * The last [KEEP] crashes in one small file in the app's private files. It is written only when a crash happens.
 * Not a settings format: an older build that can't read it just shows no crashes.
 */
class CrashStore(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    @Synchronized fun record(thread: String, error: Throwable) {
        val crash = Crash(now(), scrubLine(thread), oneLine(error.javaClass.name), trace(error))
        val kept = (listOf(crash) + all()).take(KEEP)
        val tmp = File(file.path + ".tmp")
        runCatching {
            file.parentFile?.mkdirs()
            tmp.writeText(kept.joinToString(SEPARATOR) { "${it.atMs}\n${it.thread}\n${it.exception}\n${it.trace}" })
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onFailure { tmp.delete() }
    }

    /** Newest first; empty when there is no file or it can't be read. */
    @Synchronized fun all(): List<Crash> {
        val text = runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull() ?: return emptyList()
        return text.split(SEPARATOR).mapNotNull { block ->
            val lines = block.split('\n', limit = 4)
            val at = lines.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            // Older files kept the original thread name. Clean it before reporting or saving it again.
            Crash(at, scrubLine(lines.getOrElse(1) { "" }), lines.getOrElse(2) { "" }, lines.getOrElse(3) { "" })
        }.take(KEEP)
    }

    private fun trace(error: Throwable): String {
        val lines = mutableListOf<String>()
        var e: Throwable? = error
        var first = true
        val seen = HashSet<Throwable>()
        while (e != null && seen.add(e) && lines.size < MAX_FRAMES) {
            val head = "${e.javaClass.name}${e.message?.let { ": $it" } ?: ""}"
            lines += if (first) head else "Caused by: $head"
            e.stackTrace.take(MAX_FRAMES - lines.size).forEach { lines += "  at $it" }
            first = false
            e = e.cause
        }
        return lines.take(MAX_FRAMES).joinToString("\n", transform = ::scrubLine)
    }

    private fun scrubLine(s: String) = ReportScrub.scrub(oneLine(ReportScrub.clipLine(s)))

    private fun oneLine(s: String) = s.replace('\n', ' ').replace('\r', ' ').replace(SEPARATOR_CHAR, ' ')

    companion object {
        const val KEEP = 3
        const val MAX_FRAMES = 40
        private const val SEPARATOR_CHAR = '\u001E'
        private const val SEPARATOR = "\n$SEPARATOR_CHAR\n"
        const val FILE_NAME = "crashes.txt"

        fun of(context: Context) = CrashStore(File(context.filesDir, FILE_NAME))

        /** Saves each uncaught exception in the app process, then hands it on to the handler that was there before. */
        fun install(context: Context) {
            val store = of(context.applicationContext)
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching { store.record(thread.name, error) }
                previous?.uncaughtException(thread, error)
            }
        }
    }
}
