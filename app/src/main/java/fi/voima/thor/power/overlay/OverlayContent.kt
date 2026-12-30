package fi.voima.thor.power.overlay

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.auto.FrameGenText
import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.store.OverlayElement
import java.util.Locale
import kotlin.math.roundToInt

enum class Tone { NORMAL, WARN, HOT }

/** The FPS trend's extra parts: the 1 % low and the line's points (oldest first). */
data class TrendParts(val low: String, val line: List<Double>)

/** One overlay element as drawn: a short label and a mono value. */
data class OverlayCell(
    val element: OverlayElement,
    val label: String,
    val value: String,
    val tone: Tone = Tone.NORMAL,
    val trend: TrendParts? = null,
)

/** What the overlay draws from: the latest sample plus what the tracker kept over time. */
data class OverlayInput(
    val sample: PowerSample,
    val auto: AutoStatus?,
    val tables: Tables?,
    /** One fps per second since the game came to the front, oldest first, at most [OverlayMath.LOW_WINDOW]. */
    val fps: List<Double>,
    /** The draw averaged over the last 2 minutes, while discharging. */
    val averageDrawW: Double?,
    /** Since the game came to the front; null without a game. */
    val sinceMs: Long?,
)

/** Thresholds and formats of the overlay's readings. */
object OverlayMath {
    const val AVERAGE_WINDOW = 30
    const val LOW_WINDOW = 100
    const val LINE_POINTS = 30
    const val DRAW_WINDOW_MS = 120_000L
    const val MIN_DRAW_W = 0.5
    const val TEMP_WARN_C = 75
    const val TEMP_HOT_C = 85
    const val FPS_SLACK = 1.0

    fun average(fps: List<Double>): Double? = fps.takeLast(AVERAGE_WINDOW).takeIf { it.isNotEmpty() }?.average()

    /** The lowest one-second fps in the last 100 s. */
    fun onePercentLow(fps: List<Double>): Double? = fps.takeLast(LOW_WINDOW).minOrNull()

    fun line(fps: List<Double>): List<Double> = fps.takeLast(LINE_POINTS)

    /** Minutes left: charge counter (µAh) times voltage over the average draw. Null while charging or under 0.5 W. */
    fun minutesLeft(chargeUah: Long?, voltageMv: Int?, averageDrawW: Double?, charging: Boolean): Int? {
        if (charging || chargeUah == null || voltageMv == null || averageDrawW == null) return null
        if (!averageDrawW.isFinite() || averageDrawW < MIN_DRAW_W || chargeUah <= 0 || voltageMv <= 0) return null
        val wh = chargeUah / 1e6 * (voltageMv / 1e3)
        return (wh / averageDrawW * 60).toInt()
    }

    fun hoursMinutes(minutes: Int): String = String.format(Locale.ROOT, "%d:%02d", minutes / 60, minutes % 60)

    /** "m:ss", or "h:mm:ss" from an hour. */
    fun timer(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    fun tempTone(c: Int?): Tone = when {
        c == null -> Tone.NORMAL
        c >= TEMP_HOT_C -> Tone.HOT
        c >= TEMP_WARN_C -> Tone.WARN
        else -> Tone.NORMAL
    }

    /** Amber when more than a frame per second under the target. */
    fun fpsTone(fps: Double?, target: Int?): Tone =
        if (fps != null && target != null && fps < target - FPS_SLACK) Tone.WARN else Tone.NORMAL

    /** GPU busy % weighted by the clock against the top clock. */
    fun gpuLoad(busy: Int?, mhz: Int?, topMhz: Int?): Int? {
        if (busy == null) return null
        if (mhz == null || topMhz == null || topMhz <= 0) return busy
        return (busy * mhz.toDouble() / topMhz).roundToInt().coerceIn(0, 100)
    }

    /** All cores' busy %, each weighted by its cluster's clock against that cluster's top, averaged. */
    fun cpuLoad(coreBusy: Map<Int, Int>, policies: List<CpuPolicy>, curMhz: Map<Int, Int>): Int? {
        if (coreBusy.isEmpty()) return null
        var sum = 0.0
        var count = 0
        for ((cpu, busy) in coreBusy) {
            val p = policies.firstOrNull { cpu in it.cpus }
            val top = p?.freqsKhz?.maxOrNull()?.div(1000)
            val cur = p?.let { curMhz[it.id] }
            sum += if (top == null || cur == null || top <= 0) busy.toDouble() else busy * cur.toDouble() / top
            count++
        }
        return (sum / count).roundToInt().coerceIn(0, 100)
    }

    fun autoText(a: AutoStatus?): String = when {
        a == null -> "--"
        a.cooling -> str(R.string.cooling)
        a.notRendering -> str(R.string.not_rendering)
        else -> "${a.target.fps} · GPU ${a.gpuMhz ?: "--"} MHz"
    }

    fun watts(w: Double?, charging: Boolean): String =
        w?.takeIf { it.isFinite() }?.let { (if (charging) "+" else "") + String.format(Locale.ROOT, "%.1f W", it) } ?: "--"

    fun gigabytes(kb: Long): String = String.format(Locale.ROOT, "%.1f", kb / 1024.0 / 1024.0)
}

/** The cells for [elements], in drawing order. One with nothing to say (Time left while the battery isn't used) is left out. */
object OverlayContent {
    fun cells(elements: Set<OverlayElement>, input: OverlayInput): List<OverlayCell> =
        elements.sorted().mapNotNull { cell(it, input) }

    private fun cell(e: OverlayElement, i: OverlayInput): OverlayCell? {
        val s = i.sample
        return when (e) {
            OverlayElement.FPS -> OverlayCell(
                e, "FPS", s.fps.whole() + i.auto?.frameGen?.let { " · " + FrameGenText.detail(it) }.orEmpty(),
                OverlayMath.fpsTone(s.fps, i.auto?.target?.fps),
            )
            OverlayElement.FPS_TREND -> OverlayCell(
                e, str(R.string.avg), OverlayMath.average(i.fps).whole(),
                trend = TrendParts(OverlayMath.onePercentLow(i.fps).whole(), OverlayMath.line(i.fps)),
            )
            OverlayElement.GPU_LOAD -> {
                val top = i.tables?.gpu?.freqsHz?.maxOrNull()?.let { (it / 1_000_000).toInt() }
                OverlayCell(e, "GPU", OverlayMath.gpuLoad(s.gpuBusy, s.gpuMhz, top).percent())
            }
            OverlayElement.GPU_CLOCK -> OverlayCell(e, str(R.string.gpu_clock), s.gpuMhz?.let { "$it MHz" } ?: "--")
            OverlayElement.GPU_TEMP -> OverlayCell(e, str(R.string.gpu_temp), s.gpuC.degrees(), OverlayMath.tempTone(s.gpuC))
            OverlayElement.CPU_LOAD ->
                OverlayCell(e, "CPU", OverlayMath.cpuLoad(s.coreBusy, i.tables?.policies.orEmpty(), s.cpuMhz).percent())
            OverlayElement.CPU_CLOCK -> OverlayCell(e, str(R.string.cpu_clock), s.cpuMhz.values.maxOrNull()?.let { "$it MHz" } ?: "--")
            OverlayElement.CPU_TEMP -> OverlayCell(e, str(R.string.cpu_temp), s.shownCpuC.degrees(), OverlayMath.tempTone(s.shownCpuC))
            OverlayElement.RAM -> OverlayCell(
                e, "RAM", s.ram?.let { "${OverlayMath.gigabytes(it.usedKb)}/${OverlayMath.gigabytes(it.totalKb)} GB" } ?: "--",
            )
            OverlayElement.POWER -> OverlayCell(e, str(R.string.power), OverlayMath.watts(s.watts, s.charging))
            OverlayElement.TIME_LEFT ->
                OverlayMath.minutesLeft(s.chargeUah, s.voltageMv, i.averageDrawW, s.charging || s.directPower)
                    ?.let { OverlayCell(e, str(R.string.left), OverlayMath.hoursMinutes(it)) }
            OverlayElement.AUTO -> OverlayCell(e, str(R.string.auto), OverlayMath.autoText(i.auto))
            OverlayElement.TIMER -> OverlayCell(e, str(R.string.time), i.sinceMs?.let { OverlayMath.timer(it) } ?: "--")
        }
    }

    private fun Double?.whole() = this?.takeIf { it.isFinite() }?.roundToInt()?.toString() ?: "--"
    private fun Int?.percent() = this?.let { "$it%" } ?: "--"
    private fun Int?.degrees() = this?.let { "$it°C" } ?: "--"
}

/**
 * What the overlay keeps between samples: one fps per second since the game came to the front (the last 100), the
 * draw over the last 2 minutes while discharging, and when the game came to the front.
 */
class OverlayTracker {
    private val fps = ArrayDeque<Double>()
    private val draw = ArrayDeque<Pair<Long, Double>>()
    private var game: String? = null
    private var since: Long? = null

    fun onGame(pkg: String?, now: Long) {
        if (pkg == game) return
        game = pkg
        since = pkg?.let { now }
        fps.clear()
    }

    fun onSample(s: PowerSample, now: Long) {
        s.fps?.takeIf { it.isFinite() }?.let {
            fps.addLast(it)
            while (fps.size > OverlayMath.LOW_WINDOW) fps.removeFirst()
        }
        if (s.charging) draw.clear()
        // Time left is about the battery, so on a weak charger only what the battery gives counts.
        else (s.batteryPartW ?: s.watts)?.takeIf { it.isFinite() }?.let { draw.addLast(now to it) }
        while (draw.isNotEmpty() && now - draw.first().first > OverlayMath.DRAW_WINDOW_MS) draw.removeFirst()
    }

    fun input(s: PowerSample, auto: AutoStatus?, tables: Tables?, now: Long): OverlayInput {
        val avgDraw = if (draw.isEmpty()) {
            null
        } else {
            var sum = 0.0
            for (i in 0 until draw.size) sum += draw[i].second
            sum / draw.size
        }
        return OverlayInput(
            sample = s,
            auto = auto,
            tables = tables,
            fps = fps.toList(),
            averageDrawW = avgDraw,
            sinceMs = since?.let { now - it },
        )
    }
}
