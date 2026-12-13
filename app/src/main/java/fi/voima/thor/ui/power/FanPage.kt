package fi.voima.thor.ui.power

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.engine.FanSpeed
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.Metric
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.delay

/** The fan modes the Fan tab and the wizard offer (Off is the bottom-screen panel's only). */
internal val FAN_MODES = listOf(FanMode.SILENT, FanMode.SMART, FanMode.SPORT, FanMode.CUSTOM)

/**
 * The Fan tab: the mode, and for Custom the held temperature or the curve with its shift. The curve is edited point
 * by point with steppers, so it works with the D-pad.
 */
@Composable
internal fun FanPage(core: PowerCore, st: PowerState, sample: PowerSample) {
    val s = st.settings
    Section("") {
        ChoiceChips(FAN_MODES, s.fanMode, Banner::fanName) { core.setFanMode(it) }
        fanModeLine(s.fanMode)?.let { Txt(it, style = VoimaType.Muted) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric("Temperature", hotter(sample.cpuC, sample.gpuC)?.let { "$it °C" } ?: "-", Modifier.weight(1f))
            Metric("Fan", sample.fanPercent?.let { "$it %" } ?: "-", Modifier.weight(1f))
        }
    }
    if (s.fanMode == FanMode.CUSTOM) CustomFan(core, s, sample)
}

/** One line for the selected vendor mode; Custom shows its own rows instead. */
internal fun fanModeLine(mode: FanMode?): String? = when (mode) {
    FanMode.SILENT -> "Low and quiet. The Thor runs warmer."
    FanMode.SMART -> "The Thor's own curve: quiet when idle, faster under load."
    FanMode.SPORT -> "Fast and loud. Keeps the chip coolest."
    null -> "Not managed: the Thor's own fan setting applies."
    else -> null
}

@Composable
private fun CustomFan(core: PowerCore, s: PowerSettings, sample: PowerSample) {
    val hold = s.fanStyle == FanStyle.HOLD
    Section("Custom") {
        ToggleRow("Hold a temperature", hold) { core.setFanStyle(if (it) FanStyle.HOLD else FanStyle.CURVE) }
        if (hold) {
            val target = rememberDebounced(s.holdTempC) { core.setHoldTemp(it) }
            Stepper(
                "Target",
                "${target.value} °C",
                null,
                onDec = { target.value = (target.value - 1).coerceIn(HOLD_TEMPS) },
                onInc = { target.value = (target.value + 1).coerceIn(HOLD_TEMPS) },
            )
        }
    }
    if (hold) return
    val live = hotter(sample.cpuC, sample.gpuC)
    CurveEditor(core, s.fanCurve, s.fanShift, live, sample.fanPercent)
    val shift = rememberDebounced(s.fanShift) { core.setFanShift(it) }
    Section("Curve options") {
        Stepper(
            "Shift curve",
            when {
                shift.value == 0 -> "none"
                shift.value > 0 -> "+${shift.value} %"
                else -> "${shift.value} %"
            },
            "+ cooler, − quieter",
            onDec = { shift.value = (shift.value - SPEED_STEP).coerceIn(-MAX_SHIFT, MAX_SHIFT) },
            onInc = { shift.value = (shift.value + SPEED_STEP).coerceIn(-MAX_SHIFT, MAX_SHIFT) },
        )
    }
}

private val HOLD_TEMPS = 60..88
private const val SPEED_STEP = 5
private const val MAX_SHIFT = 30

@Composable
private fun CurveEditor(core: PowerCore, curve: List<FanPoint>, shift: Int, liveTemp: Int?, fanPercent: Int?) {
    // One local copy of the curve; edits persist once they have rested, and a change from elsewhere replaces it.
    var points by remember { mutableStateOf(curve) }
    LaunchedEffect(curve) { points = curve }
    val latest by rememberUpdatedState(curve)
    LaunchedEffect(points) {
        if (points != latest) {
            delay(700)
            core.setFanCurve(points)
        }
    }
    Section("Curve") {
        CurveGraph(points, shift, liveTemp)
        if (liveTemp != null) {
            Txt("Now $liveTemp °C: curve ${FanSpeed.curve(points, liveTemp.toDouble(), shift)} %, fan ${fanPercent?.let { "$it %" } ?: "-"}", style = VoimaType.Muted)
        }
        points.forEachIndexed { i, p ->
            key(i, points.size) {
                PointEditor(
                    index = i,
                    point = p,
                    shifted = if (shift != 0) (p.percent + shift).coerceIn(PowerSettings.CURVE_SPEEDS) else null,
                    canRemove = points.size > PowerSettings.CURVE_MIN_POINTS,
                    onMove = { t, pct -> points = FanCurveEdit.move(points, i, t, pct) },
                    onRemove = { points = FanCurveEdit.remove(points, i) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (points.size < PowerSettings.CURVE_MAX_POINTS) SecondaryButton("Add a point") { points = FanCurveEdit.add(points) }
            SecondaryButton("Reset to default") { points = PowerSettings.DEFAULT_CURVE }
        }
    }
}

/** Section 3's curve rules for the editor: 2 to 8 points, 20..95 °C strictly increasing, 20..100 % in steps of 5. */
internal object FanCurveEdit {
    /** Point [i] moved to [tempC] and [percent]; its temperature stops one degree short of its neighbours. */
    fun move(points: List<FanPoint>, i: Int, tempC: Int, percent: Int): List<FanPoint> {
        val lo = (points.getOrNull(i - 1)?.tempC?.plus(1) ?: PowerSettings.CURVE_TEMPS.first)
        val hi = (points.getOrNull(i + 1)?.tempC?.minus(1) ?: PowerSettings.CURVE_TEMPS.last)
        val p = FanPoint(tempC.coerceIn(lo, hi), percent.coerceIn(PowerSettings.CURVE_SPEEDS))
        return points.toMutableList().also { it[i] = p }
    }

    fun remove(points: List<FanPoint>, i: Int): List<FanPoint> =
        if (points.size <= PowerSettings.CURVE_MIN_POINTS) points else points.filterIndexed { k, _ -> k != i }

    /** A point in the middle of the widest gap, on the curve; unchanged when full or no gap is wide enough. */
    fun add(points: List<FanPoint>): List<FanPoint> {
        if (points.size >= PowerSettings.CURVE_MAX_POINTS) return points
        val (a, b) = points.zipWithNext().maxByOrNull { (x, y) -> y.tempC - x.tempC } ?: return points
        if (b.tempC - a.tempC < 2) return points
        val t = (a.tempC + b.tempC) / 2
        val pct = (FanSpeed.curve(points, t.toDouble(), 0) + SPEED_STEP / 2) / SPEED_STEP * SPEED_STEP
        return (points + FanPoint(t, pct.coerceIn(PowerSettings.CURVE_SPEEDS))).sortedBy { it.tempC }
    }
}

@Composable
private fun PointEditor(
    index: Int,
    point: FanPoint,
    shifted: Int?,
    canRemove: Boolean,
    onMove: (Int, Int) -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(Voima.Sunken, RowShape).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            Txt("Point ${index + 1}", Modifier.weight(1f), style = VoimaType.Label)
            if (canRemove) SmallButton("Remove", onClick = onRemove)
        }
        Stepper("Temperature", "${point.tempC} °C", onDec = { onMove(point.tempC - 1, point.percent) }, onInc = { onMove(point.tempC + 1, point.percent) })
        Stepper(
            "Fan speed",
            "${point.percent} %",
            shifted?.let { "With the shift: $it %" },
            onDec = { onMove(point.tempC, point.percent - SPEED_STEP) },
            onInc = { onMove(point.tempC, point.percent + SPEED_STEP) },
        )
    }
}

private const val GRAPH_MIN_C = 20
private const val GRAPH_MAX_C = 100

/** The shifted curve with its points and the live temperature; read-only. */
@Composable
private fun CurveGraph(points: List<FanPoint>, shift: Int, liveTemp: Int?) {
    Canvas(Modifier.fillMaxWidth().height(160.dp).background(Voima.Sunken, RowShape).padding(12.dp)) {
        val w = size.width
        val h = size.height
        val span = (GRAPH_MAX_C - GRAPH_MIN_C).toFloat()
        fun at(t: Float, pct: Float) = Offset(((t - GRAPH_MIN_C) / span).coerceIn(0f, 1f) * w, (1f - pct / 100f).coerceIn(0f, 1f) * h)
        for (t in GRAPH_MIN_C..GRAPH_MAX_C step 20) {
            val x = at(t.toFloat(), 0f).x
            drawLine(Voima.Border, Offset(x, 0f), Offset(x, h), 1f)
        }
        for (p in 0..100 step 25) {
            val y = at(GRAPH_MIN_C.toFloat(), p.toFloat()).y
            drawLine(Voima.Border, Offset(0f, y), Offset(w, y), 1f)
        }
        val path = Path()
        for (t in GRAPH_MIN_C..GRAPH_MAX_C) {
            val o = at(t.toFloat(), FanSpeed.curve(points, t.toDouble(), shift).toFloat())
            if (t == GRAPH_MIN_C) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
        }
        drawPath(path, Voima.Accent, style = Stroke(width = 2.5.dp.toPx()))
        points.forEach { p ->
            drawCircle(Voima.Accent, 4.dp.toPx(), at(p.tempC.toFloat(), (p.percent + shift).coerceIn(PowerSettings.CURVE_SPEEDS).toFloat()))
        }
        liveTemp?.let { lt ->
            val o = at(lt.toFloat(), FanSpeed.curve(points, lt.toDouble(), shift).toFloat())
            drawLine(Voima.Ok, Offset(o.x, h), o, 2f)
            drawCircle(Voima.Ok, 5.dp.toPx(), o)
        }
    }
}
