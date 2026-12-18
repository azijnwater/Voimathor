package fi.voima.thor.core

import android.os.Process
import java.util.concurrent.TimeUnit

/**
 * Voimathor's own recent warning and error log lines. `logcat` run by an app without READ_LOGS shows only that app's
 * lines; `--uid` asks for them again, and every line whose uid column is not the app's own is dropped as well. The
 * helpers run as root under other uids and have no log of their own to read, so their lines are not included.
 */
object OwnLog {
    const val MAX_LINES = 100
    private const val MAX_LINE = 300
    private const val TIMEOUT_MS = 3_000L

    /** `MM-dd HH:mm:ss.SSS  uid  pid  tid  L  Tag: message` from `-v threadtime -v uid`. */
    private val line = Regex("""^(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})\s+(\S+)\s+(\d+)\s+(\d+)\s+([VDIWEF])\s(.*)$""")

    /** Reads, filters and scrubs; off the main thread. */
    fun read(uid: Int = Process.myUid()): List<String> {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-v", "uid", "--uid=$uid", "*:W")
            .redirectErrorStream(true)
            .start()
        try {
            val lines = ArrayDeque<String>(MAX_LINES)
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().useLines { all ->
                        all.forEach { raw ->
                            val kept = keep(raw, uid) ?: return@forEach
                            synchronized(lines) {
                                if (lines.size == MAX_LINES) lines.removeFirst()
                                lines.addLast(kept)
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            if (!process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) process.destroy()
            reader.join(TIMEOUT_MS)
            return synchronized(lines) { lines.toList() }
        } finally {
            process.destroy()
        }
    }

    /** [raw] as `MM-dd HH:mm:ss.SSS pid tid L Tag: message`, scrubbed; null unless it is a log line of [uid]. */
    fun keep(raw: String, uid: Int): String? {
        val m = line.matchEntire(raw) ?: return null
        val (time, who, pid, tid, level, rest) = m.destructured
        if (who != uid.toString() && who != uidName(uid)) return null
        return ReportScrub.scrub("$time $pid $tid $level $rest".take(MAX_LINE))
    }

    /** logcat's name for an app uid, `u0_a127` for 10127. */
    private fun uidName(uid: Int): String = "u${uid / 100_000}_a${uid % 100_000 - 10_000}"
}
