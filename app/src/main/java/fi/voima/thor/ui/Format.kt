package fi.voima.thor.ui

import fi.voima.thor.R
import fi.voima.thor.core.str
import java.util.Locale
import kotlin.math.roundToInt

fun appLabel(context: android.content.Context, pkg: String?): String {
    if (pkg == null) return str(R.string.none)
    return runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}

// Numbers and units for the app and the panel. No space before % and °C, a space before every other unit, CPU and
// GPU clocks in MHz, durations in minutes from one minute up.

fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)

fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

fun percent(v: Int): String = "$v%"

fun percent(v: Double, decimals: Int = 1): String = "${decimal(v, decimals)}%"

fun celsius(v: Int): String = "$v°C"

fun celsius(v: Double, decimals: Int = 0): String = "${decimal(v, decimals)}°C"

/** A whole-degree reading in °C, or in °F when [fahrenheit]. */
fun temperature(celsius: Float, fahrenheit: Boolean): String {
    val value = if (fahrenheit) celsius * 9f / 5f + 32f else celsius
    val rounded = if (value.isFinite()) value.roundToInt() else 0
    return if (fahrenheit) "$rounded°F" else "$rounded°C"
}

fun mhz(mhz: Int): String = "$mhz MHz"

/** A clock read in kHz, shown in MHz. */
fun khzAsMhz(khz: Int): String = mhz(khz / 1000)

fun watts(w: Double): String = "${fmt1(w)} W"

fun gigabytes(gb: Double): String = "${fmt1(gb)} GB"

/** A network rate: "0 KB/s" when idle (under 0.5 KB/s), else "12.4 KB/s" or "1.2 MB/s". */
fun dataRate(bytesPerSec: Double): String {
    if (!bytesPerSec.isFinite()) return "0 KB/s"
    val kb = bytesPerSec / 1024.0
    return when {
        kb < 0.5 -> "0 KB/s"
        kb < 1000.0 -> "${fmt1(kb)} KB/s"
        else -> "${fmt1(kb / 1024.0)} MB/s"
    }
}

/** "30 s", "5 min", "1 min 30 s", "2 h 5 min". */
fun seconds(s: Long): String = when {
    s < 60 -> str(R.string.x_s, s)
    s < 3600 && s % 60 == 0L -> str(R.string.x_min, s / 60)
    s < 3600 -> str(R.string.x_min_x_s, s / 60, s % 60)
    else -> duration(s * 1000)
}

/** Whole minutes and up: "5 min", "2 h 5 min", "3 d 4 h". */
fun duration(ms: Long): String {
    val minutes = ms / 60_000
    val d = minutes / (24 * 60)
    val h = minutes / 60 % 24
    val m = minutes % 60
    return when {
        d > 0 -> str(R.string.x_d_x_h, d, h)
        h > 0 -> str(R.string.x_h_x_min, h, m)
        else -> str(R.string.x_min, m)
    }
}

private fun decimal(v: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", v)
