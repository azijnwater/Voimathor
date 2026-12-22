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
    private const val TIMEOUT_MS = 3_000L

    /** `MM-dd HH:mm:ss.SSS  uid  pid  tid  L  Tag: message` from `-v threadtime -v uid`. */
    private val line = Regex("""^(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})\s+(\S+)\s+(\d+)\s+(\d+)\s+([VDIWEF])\s(.*)$""")

    /** Reads, filters and scrubs; off the main thread. */
    fun read(uid: Int = Process.myUid()): List<String> {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-v", "uid", "--uid=$uid", "*:W")
            .redirectErrorStream(true)
            .start()
        try {
            val lines = Recent(uid)
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().useLines { all ->
                        all.forEach(lines::add)
                    }
                }
            }.apply { isDaemon = true; start() }
            if (!process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) process.destroy()
            reader.join(TIMEOUT_MS)
            return lines.scrubbed()
        } finally {
            process.destroy()
        }
    }

    /** One report. Filter before counting lines and scrub only the ones that make it into the report. */
    internal class Recent(uid: Int) {
        private val numeric = uid.toString()
        private val named = uidName(uid)
        private val lines = ArrayDeque<String>(MAX_LINES)

        fun add(raw: String) {
            val match = line.matchEntire(raw) ?: return
            val (time, who, pid, tid, level, rest) = match.destructured
            if (who != numeric && who != named) return
            synchronized(lines) {
                if (lines.size == MAX_LINES) lines.removeFirst()
                lines.addLast(ReportScrub.clipLine("$time $pid $tid $level $rest"))
            }
        }

        fun scrubbed(): List<String> = synchronized(lines) { lines.toList() }.map(ReportScrub::scrub)
    }

    /** logcat's name for an app uid, `u0_a127` for 10127. */
    private fun uidName(uid: Int): String = "u${uid / 100_000}_a${uid % 100_000 - 10_000}"
}
