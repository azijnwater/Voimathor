package fi.voima.thor.duo

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One numbered, saved report on the device. Never overwritten by later reports or play logs. */
data class ArchivedReport(
    val number: Int,
    val version: String,
    val date: String,
    val file: File,
) {
    val paddedNumber: String get() = String.format(Locale.US, "%03d", number)
    val label: String get() = "#$paddedNumber · v$version · $date"
}

/**
 * Persistent numbered report archive stored in `filesDir/reports/` so earlier reports survive app restarts,
 * cache clears, new play logs, and APK updates.
 */
class ReportArchive(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "reports").apply { mkdirs() }
    private val prefs get() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Next sequential report number (monotonically increasing). */
    fun peekNextNumber(): Int {
        val stored = prefs.getInt(KEY_NEXT, 1).coerceAtLeast(1)
        val highestExisting = list().maxOfOrNull { it.number } ?: 0
        return maxOf(stored, highestExisting + 1)
    }

    /**
     * Allocates the next report number, prepends the numbered header line, writes the full report (including its
     * play log) to `filesDir/reports/`, and returns the archived entry. Never overwrites an earlier report.
     */
    @Synchronized
    fun archive(versionName: String, body: String, now: Date = Date()): ArchivedReport {
        val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        var num = peekNextNumber()
        var file = fileFor(num, versionName, dateStr)
        while (file.exists()) {
            num++
            file = fileFor(num, versionName, dateStr)
        }
        val padded = String.format(Locale.US, "%03d", num)
        val header = headerLine(num, versionName, dateStr)
        file.writeText("$header\n\n$body")
        prefs.edit().putInt(KEY_NEXT, num + 1).commit()
        return ArchivedReport(number = num, version = versionName, date = dateStr, file = file)
    }

    /** All saved numbered reports, newest first. */
    fun list(): List<ArchivedReport> {
        val files = dir.listFiles() ?: return emptyList()
        return files.mapNotNull { f ->
            val m = FILE_PATTERN.matchEntire(f.name) ?: return@mapNotNull null
            val num = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            ArchivedReport(number = num, version = m.groupValues[2], date = m.groupValues[3], file = f)
        }.sortedByDescending { it.number }
    }

    private fun fileFor(number: Int, version: String, date: String): File =
        File(dir, fileName(number, version, date))

    companion object {
        private const val PREFS_NAME = "duo_reports"
        private const val KEY_NEXT = "next_number"
        private val FILE_PATTERN = Regex("^voimathor-duo-report-(\\d+)-v([0-9.]+)-(\\d{4}-\\d{2}-\\d{2})\\.txt$")

        fun fileName(number: Int, version: String, date: String): String =
            "voimathor-duo-report-${String.format(Locale.US, "%03d", number)}-v$version-$date.txt"

        fun headerLine(number: Int, version: String, date: String): String =
            "Voimathor Duo test $version, device report #${String.format(Locale.US, "%03d", number)} ($date)"
    }
}
