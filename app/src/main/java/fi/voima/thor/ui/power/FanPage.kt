package fi.voima.thor.ui.power

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Thermostat
import fi.voima.thor.core.LocalLanguage
import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.engine.AutoTier
import fi.voima.thor.power.engine.FanProfiles
import fi.voima.thor.power.engine.FanSpeed
import fi.voima.thor.power.facade.PanelDelegate
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.celsius
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.components.CheckChip
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.Metric
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.theme.LocalVoimaColors
import fi.voima.thor.ui.theme.Mono
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The Fan tab: the five profiles, live multi-sensor readings (SoC, Battery, Board, Fan), the curve the profile runs
 * (for Auto, the tier it picked), and an interactive touch + D-pad curve editor for Custom.
 */
@Composable
internal fun FanPage(core: PowerCore, st: PowerState) {
    val ctx = LocalContext.current
    val sample by remember { VoimaPower.sampleWithRpm(ctx) }.collectAsStateWithLifecycle()
    val s = st.settings
    var testSecondsLeft by remember { mutableIntStateOf(0) }
    var testPercent by remember { mutableStateOf<Int?>(null) }

    // Ensure any active fan audition stops if the user leaves the Fan tab, presses Home, or turns off the screen.
    LifecycleStartEffect(Unit) {
        onStopOrDispose {
            testPercent = null
            core.previewFan(null)
        }
    }
    LaunchedEffect(testPercent) {
        val pct = testPercent
        if (pct == null) {
            core.previewFan(null)
            testSecondsLeft = 0
            return@LaunchedEffect
        }
        core.previewFan(pct)
        for (sec in TEST_DURATION_S downTo 1) {
            testSecondsLeft = sec
            delay(1_000)
        }
        testPercent = null
        testSecondsLeft = 0
        core.previewFan(null)
    }

    val socC = hotter(sample.cpuC, sample.gpuC)
    val chipC = sample.aynCpuC ?: socC
    val advanced = advanced()
    Section(str(R.string.profile)) {
        // Thor's own is a chip too when enabled or in effect, so one chip is always picked.
        ChoiceChips(shownFanModes(s.fanMode, advanced, s.showThorsOwnFan), s.fanMode ?: FanMode.STOCK, Banner::fanName) {
            testPercent = null
            core.setFanMode(it)
        }
        fanModeLine(s.fanMode)?.let { Txt(it, style = VoimaType.Muted) }
    }
    FanNowSection(sample, chipC)

    val mode = s.fanMode
    when {
        mode == FanMode.CUSTOM -> CustomFan(
            core = core,
            s = s,
            sample = sample,
            testPercent = testPercent,
            testSecondsLeft = testSecondsLeft,
            onToggleTest = { pct -> testPercent = if (testPercent != null) null else pct },
        )
        !advanced -> Unit
        mode == FanMode.AUTO -> {
            val tier = st.autoFan
            val title = tier?.let { str(R.string.auto_running_x, autoTierName(it)) } ?: str(R.string.auto)
            PresetCurve(core, title, tier?.let(FanProfiles::curveFor), mode, sample, socC)
        }
        mode != null && FanProfiles.curveFor(mode) != null ->
            PresetCurve(core, str(R.string.x_curve, Banner.fanName(mode)), FanProfiles.curveFor(mode), mode, sample, socC)
    }
    PanelFanMenu(core, s)
}

/** Which fan modes the bottom panel's Fan menu offers. One that keeps the fan going always stays. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PanelFanMenu(core: PowerCore? = null, s: PowerSettings? = null) {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val rev by runtime.prefs.revision.collectAsStateWithLifecycle()
    val shown = remember(rev) { runtime.fanMenu }
    val panelModes = FanMode.PANEL_MENU.filter { it != FanMode.STOCK }
    Section(str(R.string.in_the_panels_fan_menu)) {
        FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            panelModes.forEach { mode ->
                val on = mode.value in shown
                CheckChip(PanelDelegate.fanName(mode), on) {
                    val next = if (on) shown - mode.value else shown + mode.value
                    if (next.any { it != FanMode.OFF.value && it != FanMode.STOCK.value }) runtime.fanMenu = next
                }
            }
        }
        if (core != null && s != null) {
            ToggleRow(str(R.string.show_thors_own), s.showThorsOwnFan, icon = Icons.Rounded.Air) {
                core.setShowThorsOwnFan(it)
            }
        }
    }
}

/** The fan profiles offered: Custom (curves) only with Advanced settings on or while it runs; Thor's own when shown or in effect. */
internal fun shownFanModes(current: FanMode?, advanced: Boolean, showThorsOwn: Boolean = true): List<FanMode> =
    FanMode.PROFILES.filter { advanced || it != FanMode.CUSTOM || it == current } +
        listOfNotNull(FanMode.STOCK.takeIf { showThorsOwn || current == null || current == FanMode.STOCK }) +
        listOfNotNull(FanMode.OFF.takeIf { current == FanMode.OFF })

/** Four readings in even boxes, as on the Performance tab. */
@Composable
private fun FanNowSection(sample: PowerSample, socC: Int?) {
    val fanLabel = sample.fanPercent?.let { pct ->
        when {
            pct == 0 -> str(R.string.off)
            sample.fanRpm != null -> "$pct% · ${sample.fanRpm}"
            else -> percent(pct)
        }
    } ?: "-"
    Section(str(R.string.now)) {
        val readings = listOf(
            str(R.string.chip_temp) to (socC?.let { celsius(it) } ?: "-"),
            str(R.string.battery_2) to (sample.batteryC?.let { celsius(it, 1) } ?: "-"),
            str(R.string.inside) to (sample.skinC?.let { celsius(it, 1) } ?: "-"),
            str(R.string.fan) to fanLabel,
        )
        // Four in a row on the top screen; two by two on the narrow bottom screen, as on Home.
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            readings.zip(ReadingIcons).chunked(if (compactWidth()) 2 else 4).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (reading, icon) -> Metric(reading.first, reading.second, icon, Modifier.weight(1f)) }
                }
            }
        }
    }
}

private val ReadingIcons = listOf(Icons.Rounded.Memory, Icons.Rounded.BatteryStd, Icons.Rounded.Thermostat, Icons.Rounded.Air)

/** A preset's read-only curve with the live target; [curve] is null while Auto hasn't picked a tier yet. */
@Composable
private fun PresetCurve(
    core: PowerCore,
    title: String,
    curve: List<FanPoint>?,
    mode: FanMode,
    sample: PowerSample,
    socC: Int?,
) {
    val battGuard = FanProfiles.batteryGuardFor(mode)
    val skinGuard = FanProfiles.skinGuardFor(mode)
    Section(title) {
        if (curve == null) {
            Txt(str(R.string.auto_picks_quiet_balanced_or_performance), style = VoimaType.Muted)
        } else {
            val socDuty = socC?.let { FanSpeed.curve(curve, it.toDouble(), 0) }
            val boostedByBatt = socDuty != null && FanSpeed.guardCurve(battGuard, sample.batteryC) > socDuty
            InteractiveCurveGraph(
                points = curve,
                shift = 0,
                selectedIndex = -1,
                liveSocC = socC,
                liveFanPercent = sample.fanPercent,
                boostedByBattery = boostedByBatt,
                interactive = false,
                onSelect = {},
                onMove = { _, _, _ -> },
                onInsert = { _, _ -> },
            )
            if (socC != null && socDuty != null) {
                val target = FanSpeed.fuse(
                    socDuty = socDuty,
                    batteryC = sample.batteryC,
                    skinC = sample.skinC,
                    rawSocC = socC,
                    thermalStatus = sample.thermalStatus,
                    batteryGuard = battGuard,
                    skinGuard = skinGuard,
                ).percent
                val targetText = if (target == 0) str(R.string.off_2) else percent(target)
                val now = if (boostedByBatt) R.string.now_x_target_x_running_x_cooling_the_battery else R.string.now_x_target_x_running_x
                Txt(str(now, socC?.let { celsius(it) } ?: "-", targetText, sample.fanPercent?.let { percent(it) } ?: "-"), style = VoimaType.Muted)
            }
        }
        FocusStrip {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (curve != null) {
                    SecondaryButton(str(R.string.customize_from_this)) {
                        core.setFanCurve(if (curve == FanProfiles.BALANCED_CURVE) PowerSettings.DEFAULT_CURVE else curve)
                        core.setFanShift(0)
                        core.setFanStyle(FanStyle.CURVE)
                        core.setFanMode(FanMode.CUSTOM)
                    }
                }
            }
        }
    }
}

internal fun autoTierName(tier: AutoTier): String = when (tier) {
    AutoTier.QUIET -> str(R.string.quiet)
    AutoTier.BALANCED -> str(R.string.balanced)
    AutoTier.PERFORMANCE -> str(R.string.performance)
}

/** One-line description for the selected fan profile. */
internal fun fanModeLine(mode: FanMode?): String? = when (mode) {
    FanMode.AUTO -> str(R.string.default_quiet_in_menus_and_light_games)
    FanMode.PERFORMANCE -> str(R.string.the_most_cooling_for_heavy_games)
    FanMode.BALANCED -> str(R.string.steady_airflow_for_everyday_games)
    FanMode.QUIET -> str(R.string.low_noise_for_indies_retro_games_and_menus)
    FanMode.CUSTOM -> null // Its controls are right below.
    FanMode.STOCK -> str(R.string.the_thor_runs_the_fan_itself)
    FanMode.OFF -> str(R.string.fan_stays_off_unless_the_thor_gets_hot_then)
    null -> str(R.string.the_thor_runs_the_fan_itself)
}

@Composable
private fun CustomFan(
    core: PowerCore,
    s: PowerSettings,
    sample: PowerSample,
    testPercent: Int?,
    testSecondsLeft: Int,
    onToggleTest: (Int) -> Unit,
) {
    val hold = s.fanStyle == FanStyle.HOLD
    Section(str(R.string.control_style)) {
        ChoiceChips(
            options = FanStyle.entries,
            selected = s.fanStyle,
            label = { if (it == FanStyle.CURVE) str(R.string.curve) else str(R.string.hold_temp) },
        ) { core.setFanStyle(it) }
        if (hold) {
            val target = rememberDebounced(s.holdTempC) { core.setHoldTemp(it) }
            Stepper(
                str(R.string.target_temperature),
                celsius(target.value),
                onDec = { target.value = (target.value - 1).coerceIn(HOLD_TEMPS) },
                onInc = { target.value = (target.value + 1).coerceIn(HOLD_TEMPS) },
                icon = Icons.Rounded.Thermostat,
            )
            ToggleRow(str(R.string.protect_the_battery), s.fanBatteryGuard, BATTERY_GUARD_DETAIL, icon = Icons.Rounded.BatteryStd) {
                core.setFanBatteryGuard(it)
            }
        }
    }
    if (hold) return

    val socC = hotter(sample.cpuC, sample.gpuC)
    InteractiveCurveEditor(
        core = core,
        curve = s.fanCurve,
        shift = s.fanShift,
        batteryGuardOn = s.fanBatteryGuard,
        liveSocC = socC,
        sample = sample,
        testPercent = testPercent,
        testSecondsLeft = testSecondsLeft,
        onToggleTest = onToggleTest,
    )
}

private val BATTERY_GUARD_DETAIL: String get() = str(R.string.speeds_up_the_fan_when_the_battery_passes)
private val HOLD_TEMPS = 60..88
private const val SPEED_STEP = 5
private const val MAX_SHIFT = 30
private const val TEST_DURATION_S = 5

@Composable
private fun InteractiveCurveEditor(
    core: PowerCore,
    curve: List<FanPoint>,
    shift: Int,
    batteryGuardOn: Boolean,
    liveSocC: Int?,
    sample: PowerSample,
    testPercent: Int?,
    testSecondsLeft: Int,
    onToggleTest: (Int) -> Unit,
) {
    var points by rememberDebounced(curve, delayMs = 450) { core.setFanCurve(it) }
    var selected by remember { mutableIntStateOf(1.coerceAtMost(curve.lastIndex.coerceAtLeast(0))) }
    LaunchedEffect(curve) {
        selected = selected.coerceIn(0, curve.lastIndex.coerceAtLeast(0))
    }

    val selIndex = selected.coerceIn(0, points.lastIndex.coerceAtLeast(0))
    val selPoint = points[selIndex]
    val battGuard = FanProfiles.batteryGuardFor(FanMode.CUSTOM, batteryGuardOn)
    val boostedByBatt = liveSocC != null &&
        FanSpeed.guardCurve(battGuard, sample.batteryC) > FanSpeed.curve(points, liveSocC.toDouble(), shift)

    Section(str(R.string.fan_curve)) {
        InteractiveCurveGraph(
            points = points,
            shift = shift,
            selectedIndex = selIndex,
            liveSocC = liveSocC,
            liveFanPercent = sample.fanPercent,
            boostedByBattery = boostedByBatt,
            interactive = true,
            onSelect = { idx -> selected = idx.coerceIn(0, points.lastIndex) },
            onMove = { idx, tempC, pct ->
                points = FanCurveEdit.move(points, idx, tempC, pct)
            },
            onInsert = { tempC, pct ->
                val (updated, insertedIdx) = FanCurveEdit.insertAt(points, tempC, pct)
                points = updated
                if (insertedIdx >= 0) selected = insertedIdx
            },
        )
        Txt(
            text = str(R.string.drag_any_dot_or_tap_the_graph_to_add_a),
            style = VoimaType.Muted,
        )

        // Point selector pills (P1 P2 P3 ... +) — D-pad friendly
        FocusStrip {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                points.forEachIndexed { i, p ->
                    PointPill(
                        label = "P${i + 1} · ${p.tempC}°",
                        selected = i == selIndex,
                        onClick = { selected = i },
                    )
                }
                if (points.size < PowerSettings.CURVE_MAX_POINTS) {
                    SmallButton(str(R.string.add_2)) {
                        val before = points
                        val after = FanCurveEdit.add(before)
                        if (after.size > before.size) {
                            val added = after.indexOfFirst { it !in before }
                            points = after
                            if (added >= 0) selected = added
                        }
                    }
                }
            }
        }

        // Compact single-bar selected-point inspector
        Column(
            modifier = Modifier.fillMaxWidth().background(Voima.Sunken, RowShape).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FocusStrip {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val effectivePct = FanSpeed.curve(points, selPoint.tempC.toDouble(), shift)
                    val at = celsius(selPoint.tempC)
                    val speed = percent(selPoint.percent)
                    Txt(
                        if (shift != 0 && effectivePct > 0) str(R.string.point_x_x_x_shifted_x, selIndex + 1, at, speed, effectivePct)
                        else str(R.string.point_x_x_x, selIndex + 1, at, speed),
                        style = VoimaType.BodyStrong,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmallButton(
                            text = if (testPercent != null) str(R.string.stop_x_s, testSecondsLeft) else str(R.string.test_x, percent(effectivePct)),
                            // The engine's test runs at 20 % or more, so it has nothing to play for a point at Off.
                            enabled = testPercent != null || effectivePct > 0,
                            onClick = { onToggleTest(effectivePct) },
                        )
                        if (points.size > PowerSettings.CURVE_MIN_POINTS) {
                            SmallButton(str(R.string.remove)) {
                                points = FanCurveEdit.remove(points, selIndex)
                                selected = (selIndex - 1).coerceAtLeast(0)
                            }
                        }
                    }
                }
            }
            FocusStrip {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactStepControl(
                        label = str(R.string.temp_2),
                        value = celsius(selPoint.tempC),
                        modifier = Modifier.weight(1f),
                        onDec = { points = FanCurveEdit.move(points, selIndex, selPoint.tempC - 1, selPoint.percent) },
                        onInc = { points = FanCurveEdit.move(points, selIndex, selPoint.tempC + 1, selPoint.percent) },
                    )
                    CompactStepControl(
                        label = str(R.string.fan),
                        value = if (selPoint.percent == 0) str(R.string.off) else percent(selPoint.percent),
                        modifier = Modifier.weight(1f),
                        onDec = { points = FanCurveEdit.move(points, selIndex, selPoint.tempC, PowerSettings.pointStepDown(selPoint.percent)) },
                        onInc = { points = FanCurveEdit.move(points, selIndex, selPoint.tempC, PowerSettings.pointStepUp(selPoint.percent)) },
                    )
                }
            }
        }

        // One-tap starter preset pills
        FocusStrip {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt(str(R.string.templates), style = VoimaType.Label)
                // Cut the way the store does it. When that curve is stored already, nothing comes back to correct the page.
                SmallButton(str(R.string.performance)) {
                    points = PowerSettings.cleanCurve(FanProfiles.PERFORMANCE_CURVE)
                    selected = 1
                }
                SmallButton(str(R.string.balanced)) {
                    points = PowerSettings.DEFAULT_CURVE
                    selected = 1
                }
                SmallButton(str(R.string.quiet)) {
                    points = PowerSettings.cleanCurve(FanProfiles.QUIET_CURVE)
                    selected = 1
                }
            }
        }
    }

    val shiftState = rememberDebounced(shift) { core.setFanShift(it) }
    Section(str(R.string.curve_options)) {
        ToggleRow(str(R.string.protect_the_battery), batteryGuardOn, BATTERY_GUARD_DETAIL, icon = Icons.Rounded.BatteryStd) {
            core.setFanBatteryGuard(it)
        }
        Stepper(
            str(R.string.shift_curve),
            when {
                shiftState.value == 0 -> str(R.string.none_2)
                shiftState.value > 0 -> "+${percent(shiftState.value)}"
                else -> percent(shiftState.value)
            },
            onDec = { shiftState.value = (shiftState.value - SPEED_STEP).coerceIn(-MAX_SHIFT, MAX_SHIFT) },
            onInc = { shiftState.value = (shiftState.value + SPEED_STEP).coerceIn(-MAX_SHIFT, MAX_SHIFT) },
            icon = Icons.Rounded.SwapHoriz,
        )
    }
}

@Composable
private fun PointPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) Voima.AccentFill else Voima.Sunken
    val fg = if (selected) Voima.OnAccent else Voima.Text
    Box(
        modifier = Modifier
            .clip(ChipShape)
            .background(bg, ChipShape)
            .focusClick(shape = ChipShape, selected = selected, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Txt(label, style = VoimaType.Label.copy(color = fg))
    }
}

@Composable
private fun CompactStepControl(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onDec: () -> Unit,
    onInc: () -> Unit,
) {
    Row(
        modifier = modifier
            .background(Voima.Raised, RowShape)
            .border(1.dp, Voima.Border, RowShape)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Txt(label, style = VoimaType.Muted)
            Txt(value, style = VoimaType.BodyStrong.copy(fontFamily = Mono))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SmallButton("−", onClick = onDec)
            SmallButton("+", onClick = onInc)
        }
    }
}

/** What the curve editor allows: 2 to 8 points, 20..95 °C strictly increasing, 0 or 20..100 % in steps of 5. */
internal object FanCurveEdit {
    /** Point [i] moved to [tempC] and [percent]; its temperature stops 2 °C short of its neighbours (or 1 °C if tight). */
    fun move(points: List<FanPoint>, i: Int, tempC: Int, percent: Int): List<FanPoint> {
        if (i !in points.indices) return points
        val prev = points.getOrNull(i - 1)?.tempC
        val next = points.getOrNull(i + 1)?.tempC
        val lo = prev?.let { it + 1 } ?: PowerSettings.CURVE_TEMPS.first
        val hi = next?.let { it - 1 } ?: maxOf(lo, PowerSettings.CURVE_TEMPS.last)
        val p = FanPoint(tempC.coerceIn(lo, hi), PowerSettings.pointPercent(percent))
        return points.toMutableList().also { it[i] = p }
    }

    /**
     * The speed to store for a place at [drawn] % on the graph of a curve with [shift]. Off isn't shifted, and only the
     * bottom of the graph is Off: above it, a place that a curve shifted up can't reach is the lowest speed.
     */
    fun unshifted(drawn: Int, shift: Int): Int =
        if (PowerSettings.pointPercent(drawn) == 0) 0 else (drawn - shift).coerceAtLeast(FanSpeed.MIN)

    fun remove(points: List<FanPoint>, i: Int): List<FanPoint> =
        if (points.size <= PowerSettings.CURVE_MIN_POINTS || i !in points.indices) points
        else points.filterIndexed { k, _ -> k != i }

    /** A point in the middle of the widest gap, on the curve; unchanged when full or no gap is wide enough. */
    fun add(points: List<FanPoint>): List<FanPoint> {
        if (points.size >= PowerSettings.CURVE_MAX_POINTS) return points
        val (a, b) = points.zipWithNext().maxByOrNull { (x, y) -> y.tempC - x.tempC } ?: return points
        if (b.tempC - a.tempC < 2) return points
        val t = (a.tempC + b.tempC) / 2
        val pct = PowerSettings.pointPercent(FanSpeed.curve(points, t.toDouble(), 0))
        return (points + FanPoint(t, pct)).sortedBy { it.tempC }
    }

    /** Inserts a point at ([tempC], [percent]) when space allows and no existing point is within 1 °C. Returns (curve, index). */
    fun insertAt(points: List<FanPoint>, tempC: Int, percent: Int): Pair<List<FanPoint>, Int> {
        if (points.size >= PowerSettings.CURVE_MAX_POINTS) return points to -1
        val clampedT = tempC.coerceIn(PowerSettings.CURVE_TEMPS)
        if (points.any { kotlin.math.abs(it.tempC - clampedT) < 2 }) return points to -1
        val added = FanPoint(clampedT, PowerSettings.pointPercent(percent))
        val sorted = (points + added).sortedBy { it.tempC }
        return sorted to sorted.indexOf(added)
    }
}

private const val GRAPH_MIN_C = 25
private const val GRAPH_MAX_C = 95
private const val GRAPH_MIN_PCT = 0
private const val GRAPH_MAX_PCT = 100
/** How long the air under the curve takes to die down. */
private const val BLOW_MS = 3200f

/** The graph's temperatures: wider when a point lies outside, as the presets' last ones do, so each gets its own place. */
private fun graphTemps(points: List<FanPoint>): IntRange =
    minOf(GRAPH_MIN_C, points.minOf { it.tempC })..maxOf(GRAPH_MAX_C, points.maxOf { it.tempC })

/**
 * Interactive touch + D-pad fan curve graph:
 * - Labeled °C and % axes
 * - Subtle quiet (≤50%), whine (≥65%), and throttle (≥85 °C) zone shading
 * - Shaded gradient under the curve
 * - Large draggable control nodes with a floating `"68 °C · 55%"` callout pill while dragging
 * - Live SoC / Fan operating crosshair (+ battery guard indicator)
 */
@Composable
internal fun InteractiveCurveGraph(
    points: List<FanPoint>,
    shift: Int,
    selectedIndex: Int,
    liveSocC: Int?,
    liveFanPercent: Int?,
    boostedByBattery: Boolean,
    interactive: Boolean,
    onSelect: (Int) -> Unit,
    onMove: (Int, Int, Int) -> Unit,
    onInsert: (Int, Int) -> Unit,
) {
    val textMeasurer = rememberTextMeasurer()
    val colors = LocalVoimaColors.current
    var draggingIndex by remember { mutableIntStateOf(-1) }
    val latestPoints by rememberUpdatedState(points)
    val latestShift by rememberUpdatedState(shift)
    // Stays the same during a drag: with other temperatures along the edge the point would run ahead of the finger.
    var dragTemps by remember { mutableStateOf<IntRange?>(null) }
    val temps = dragTemps ?: graphTemps(points)
    val latestTemps by rememberUpdatedState(temps)

    val axisStyle = VoimaType.Muted.copy(fontSize = 10.sp, fontFamily = Mono)
    val pillStyle = VoimaType.BodyStrong.copy(fontSize = 11.sp, color = Voima.OnAccent, fontFamily = Mono)
    val badgeStyle = VoimaType.Label.copy(fontSize = 10.sp, color = Voima.Warn)
    val yAxisLabels = remember(textMeasurer, axisStyle, LocalLanguage.current) {
        intArrayOf(20, 40, 60, 80, 100).map { pct -> pct to textMeasurer.measure(percent(pct), axisStyle) }
    }
    val xAxisLabels = remember(textMeasurer, axisStyle) {
        intArrayOf(30, 45, 60, 75, 90).map { t -> t to textMeasurer.measure("${t}°", axisStyle) }
    }
    val batteryBadge = remember(textMeasurer, badgeStyle, LocalLanguage.current) { textMeasurer.measure(str(R.string.battery_guard), badgeStyle) }
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f) }
    // The air the curve moves. It blows when the page opens and with every change, and dies down, so an open page draws nothing.
    var air by remember { mutableFloatStateOf(0f) }
    var gust by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(points, shift) {
        val from = air
        val start = withFrameMillis { it }
        var x = 0f
        while (x < 1f) withFrameMillis {
            x = ((it - start) / BLOW_MS).coerceAtMost(1f)
            air = from + (x - x * x / 2f) * BLOW_MS / 1000f
            gust += ((1f - x) - gust) * 0.2f
        }
        gust = 0f
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RowShape)
            .background(Voima.Sunken, RowShape)
            .border(1.dp, Voima.Border, RowShape)
            .pointerInput(interactive) {
                if (!interactive) return@pointerInput
                val padL = 36.dp.toPx()
                val padR = 14.dp.toPx()
                val padT = 26.dp.toPx()
                val padB = 26.dp.toPx()
                val hitRadius = 30.dp.toPx()

                fun plotRect(): Pair<Offset, Size> {
                    val w = (size.width - padL - padR).coerceAtLeast(1f)
                    val h = (size.height - padT - padB).coerceAtLeast(1f)
                    return Offset(padL, padT) to Size(w, h)
                }

                fun toOffset(t: Int, pct: Int): Offset {
                    val (o, s) = plotRect()
                    val x = o.x + ((t - latestTemps.first).toFloat() / (latestTemps.last - latestTemps.first)) * s.width
                    val y = o.y + (1f - pct / 100f) * s.height
                    return Offset(x, y)
                }

                fun fromOffset(pos: Offset): Pair<Int, Int> {
                    val (o, s) = plotRect()
                    val tFrac = ((pos.x - o.x) / s.width).coerceIn(0f, 1f)
                    val pFrac = (1f - (pos.y - o.y) / s.height).coerceIn(0f, 1f)
                    val t = (latestTemps.first + tFrac * (latestTemps.last - latestTemps.first)).roundToInt()
                    val pct = FanCurveEdit.unshifted((pFrac * 100f).roundToInt(), latestShift)
                    return t to pct
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pts = latestPoints
                    val hitIdx = pts.indices.minByOrNull { i ->
                        val p = pts[i]
                        val effPct = FanSpeed.curve(pts, p.tempC.toDouble(), latestShift)
                        val nodePos = toOffset(p.tempC, effPct)
                        hypot(down.position.x - nodePos.x, down.position.y - nodePos.y)
                    }?.takeIf { i ->
                        val p = pts[i]
                        val effPct = FanSpeed.curve(pts, p.tempC.toDouble(), latestShift)
                        val nodePos = toOffset(p.tempC, effPct)
                        hypot(down.position.x - nodePos.x, down.position.y - nodePos.y) <= hitRadius
                    }

                    if (hitIdx != null) {
                        onSelect(hitIdx)
                        draggingIndex = hitIdx
                        dragTemps = latestTemps
                        down.consume()
                        while (true) {
                            val ev = awaitPointerEvent()
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val (t, pct) = fromOffset(change.position)
                            onMove(hitIdx, t, pct)
                            change.consume()
                        }
                        draggingIndex = -1
                        dragTemps = null
                    } else {
                        // Check if this is a clean tap (no significant drag) inside the plot area → insert point
                        val startPos = down.position
                        var moved = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (hypot(change.position.x - startPos.x, change.position.y - startPos.y) > 12.dp.toPx()) {
                                moved = true
                            }
                            if (!change.pressed) break
                        }
                        if (!moved) {
                            val (t, pct) = fromOffset(startPos)
                            onInsert(t, pct)
                        }
                    }
                }
            },
    ) {
        val padL = 36.dp.toPx()
        val padR = 14.dp.toPx()
        val padT = 26.dp.toPx()
        val padB = 26.dp.toPx()
        val w = (size.width - padL - padR).coerceAtLeast(1f)
        val h = (size.height - padT - padB).coerceAtLeast(1f)
        val span = (temps.last - temps.first).toFloat()

        fun at(t: Float, pct: Float) = Offset(
            x = padL + ((t - temps.first) / span).coerceIn(0f, 1f) * w,
            y = padT + (1f - (pct - GRAPH_MIN_PCT) / (GRAPH_MAX_PCT - GRAPH_MIN_PCT)).coerceIn(0f, 1f) * h,
        )

        // Subtle zone shading: Quiet (≤50%), Audible/Whine (≥65%), Throttle (≥85 °C)
        val y50 = at(temps.first.toFloat(), 50f).y
        val y65 = at(temps.first.toFloat(), 65f).y
        val x85 = at(85f, 0f).x
        drawRect(colors.ok.copy(alpha = 0.08f), Offset(padL, y50), Size(w, padT + h - y50))
        drawRect(colors.warn.copy(alpha = 0.08f), Offset(padL, padT), Size(w, y65 - padT))
        drawRect(colors.error.copy(alpha = 0.10f), Offset(x85, padT), Size(padL + w - x85, h))

        // Grid + Y-axis labels (20%, 40%, 60%, 80%, 100%)
        for ((pct, m) in yAxisLabels) {
            val y = at(temps.first.toFloat(), pct.toFloat()).y
            drawLine(colors.border.copy(alpha = 0.7f), Offset(padL, y), Offset(padL + w, y), 1f)
            drawText(m, topLeft = Offset((padL - m.size.width - 6.dp.toPx()).coerceAtLeast(2f), y - m.size.height / 2f))
        }

        // Grid + X-axis labels (30°, 45°, 60°, 75°, 90°)
        for ((t, m) in xAxisLabels) {
            val x = at(t.toFloat(), 0f).x
            drawLine(colors.border.copy(alpha = 0.7f), Offset(x, padT), Offset(x, padT + h), 1f)
            drawText(m, topLeft = Offset(x - m.size.width / 2f, padT + h + 5.dp.toPx()))
        }

        // Filled area under curve + crisp 3 dp stroke
        linePath.reset()
        fillPath.reset()
        for (t in temps) {
            val o = at(t.toFloat(), FanSpeed.curve(points, t.toDouble(), shift).toFloat())
            if (t == temps.first) {
                linePath.moveTo(o.x, o.y)
                fillPath.moveTo(o.x, padT + h)
                fillPath.lineTo(o.x, o.y)
            } else {
                linePath.lineTo(o.x, o.y)
                fillPath.lineTo(o.x, o.y)
            }
        }
        fillPath.lineTo(padL + w, padT + h)
        fillPath.close()
        drawPath(
            fillPath,
            Brush.verticalGradient(
                colors = listOf(colors.accent.copy(alpha = 0.22f), colors.accent.copy(alpha = 0.02f)),
                startY = padT,
                endY = padT + h,
            ),
        )
        // Streams that follow the curve above them, faster and longer where the fan is faster.
        if (gust > 0.01f) {
            fun height(x: Float) = FanSpeed.curve(points, (GRAPH_MIN_C + x.coerceIn(0f, 1f) * span).toDouble(), shift) / 100f
            repeat(12) { i ->
                val seat = (i * 0.618034f + 0.05f) % 1f
                val deep = 0.16f + 0.70f * ((i + 0.5f) / 12f)
                val speed = height(seat)
                val way = (air * (0.16f + 0.62f * speed) + (i * 0.569840f) % 1f) % 1f
                val head = seat + (way - 0.5f) * (0.14f + 0.42f * speed)
                val long = 0.05f + 0.17f * speed
                val seen = gust.coerceAtMost(1f) * sin(way * PI).toFloat()
                fun spot(x: Float) = Offset(padL + x * w, padT + h - (height(x) * deep + 0.012f * sin(x * 34f + i * 2f)) * h)
                // Thin and faint at the tail.
                for (k in 0 until 9) {
                    val from = head - long * (1f - k / 9f)
                    val to = head - long * (1f - (k + 1) / 9f)
                    if (from >= 0f && to <= 1f) drawLine(colors.accent.copy(alpha = 0.90f * seen * (k + 1) / 9f), spot(from), spot(to), (0.8f + 2.2f * k / 8f).dp.toPx(), if (k == 8) StrokeCap.Round else StrokeCap.Butt)
                }
            }
        }
        drawPath(linePath, colors.accent, style = Stroke(width = 3.dp.toPx()))

        // Live operating crosshair (SoC °C, live fan %)
        liveSocC?.let { lt ->
            val fanY = (liveFanPercent ?: FanSpeed.curve(points, lt.toDouble(), shift)).toFloat()
            val dot = at(lt.toFloat(), fanY)
            val dotColor = when {
                lt >= 85 -> colors.error
                lt >= 72 -> colors.warn
                else -> colors.ok
            }
            drawLine(dotColor.copy(alpha = 0.65f), Offset(dot.x, padT + h), dot, 1.5.dp.toPx(), pathEffect = dashEffect)
            drawLine(dotColor.copy(alpha = 0.65f), Offset(padL, dot.y), dot, 1.5.dp.toPx(), pathEffect = dashEffect)
            drawCircle(dotColor.copy(alpha = 0.22f), 10.dp.toPx(), dot)
            drawCircle(dotColor, 5.dp.toPx(), dot)
        }

        // Control nodes
        points.forEachIndexed { i, p ->
            val effPct = FanSpeed.curve(points, p.tempC.toDouble(), shift)
            val o = at(p.tempC.toFloat(), effPct.toFloat())
            val isSelected = interactive && (i == selectedIndex || i == draggingIndex)
            if (isSelected) {
                drawCircle(colors.accent.copy(alpha = 0.22f), 15.dp.toPx(), o)
            }
            drawCircle(colors.raised, 7.5.dp.toPx(), o)
            drawCircle(if (isSelected) colors.accent else colors.accent.copy(alpha = 0.85f), 5.5.dp.toPx(), o)
        }

        // Floating callout pill while dragging
        if (draggingIndex in points.indices) {
            val p = points[draggingIndex]
            val effPct = FanSpeed.curve(points, p.tempC.toDouble(), shift)
            val o = at(p.tempC.toFloat(), effPct.toFloat())
            val label = textMeasurer.measure("${celsius(p.tempC)} · ${percent(effPct)}", pillStyle)
            val pillW = label.size.width + 16.dp.toPx()
            val pillH = label.size.height + 8.dp.toPx()
            val px = (o.x - pillW / 2f).coerceIn(padL, (size.width - padR - pillW).coerceAtLeast(padL))
            val py = (o.y - pillH - 16.dp.toPx()).coerceAtLeast(4.dp.toPx())
            drawRoundRect(
                color = colors.text.copy(alpha = 0.92f),
                topLeft = Offset(px, py),
                size = Size(pillW, pillH),
                cornerRadius = CornerRadius(pillH / 2f, pillH / 2f),
            )
            drawText(label, topLeft = Offset(px + 8.dp.toPx(), py + 4.dp.toPx()))
        }

        // Optional battery guard active badge in top-right
        if (boostedByBattery) {
            drawText(batteryBadge, topLeft = Offset(padL + w - batteryBadge.size.width - 4.dp.toPx(), 6.dp.toPx()))
        }
    }
}
