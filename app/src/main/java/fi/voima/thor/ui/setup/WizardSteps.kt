package fi.voima.thor.ui.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.Conflict
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.lights.InEffect
import fi.voima.thor.lights.LightsState
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Preset
import fi.voima.thor.lights.StickPair
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.ModeCaps
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.Banner
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.replay.ClipLength
import fi.voima.thor.replay.ReplayAudio
import fi.voima.thor.replay.ReplayQuality
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.lights.PresetChip
import fi.voima.thor.ui.lights.StickRings
import fi.voima.thor.ui.lights.previewInputs
import fi.voima.thor.ui.lights.rememberBattery
import fi.voima.thor.ui.lights.BrightnessSlider
import fi.voima.thor.ui.power.FrameTargetRow
import fi.voima.thor.ui.power.drawTile
import fi.voima.thor.ui.power.fanModeLine
import fi.voima.thor.ui.power.fmt1
import fi.voima.thor.ui.power.hotter
import fi.voima.thor.ui.power.rememberTables
import fi.voima.thor.ui.screens.UpdatesSection
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import fi.voima.thor.update.Updater
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * What the footer does on a step: A runs [onPrimary] and moves on; Skip (when [skippable]) undoes the step's changes
 * and moves on.
 */
internal class StepActions(
    val primary: String = "Continue",
    val enabled: Boolean = true,
    val skippable: Boolean = true,
    val onPrimary: () -> Unit = {},
)

/**
 * Changes on a step apply as they are made. Before the first one, the step records how to put things back, so Skip
 * leaves the Thor as the step found it.
 */
internal class StepUndo {
    private var restore: (() -> Unit)? = null
    val changed get() = restore != null

    /** Call before every change; only the first capture counts. */
    fun before(capture: () -> () -> Unit) {
        if (restore == null) restore = capture()
    }

    fun undo() {
        restore?.invoke()
        restore = null
    }
}

/** A step's body: title and the step's live effect on the left, its controls on the right. */
@Composable
internal fun StepBody(
    title: String,
    effect: @Composable ColumnScope.() -> Unit = {},
    controls: @Composable ColumnScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 28.dp)) {
        Column(Modifier.weight(0.4f).fillMaxHeight().padding(top = 12.dp, end = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Txt(title, style = VoimaType.Title.copy(fontSize = 28.sp, lineHeight = 33.sp))
            effect()
        }
        Column(
            Modifier.weight(0.6f).fillMaxHeight().focusGroup().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = controls,
        )
    }
}

/** A card of rows, as [fi.voima.thor.ui.components.Section] without the caption and top gap. */
@Composable
private fun Rows(content: @Composable () -> Unit) = fi.voima.thor.ui.components.Card(content = content)

/** A one-of-several row: its line says what the option does, a radio mark shows the pick. */
@Composable
private fun OptionRow(title: String, line: String?, selected: Boolean, onClick: () -> Unit) {
    SettingRow(title, line, onClick = onClick) {
        Box(
            Modifier.size(22.dp).then(
                if (selected) Modifier.border(7.dp, Voima.Accent, CircleShape) else Modifier.border(2.5.dp, Voima.Border, CircleShape),
            ),
        )
    }
}

@Composable
private fun Metrics(vararg items: Pair<String, String>) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Metric's own tile is the page colour; here it sits on the page, so it takes the card colour.
        items.forEach { (label, value) ->
            Column(Modifier.weight(1f).background(Voima.Raised, RoundedCornerShape(18.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Txt(label, style = VoimaType.Muted)
                Txt(value, style = VoimaType.Metric, maxLines = 1)
            }
        }
    }
}

// ---- Power ----------------------------------------------------------------------------------------------------

private val POWER_OPTIONS: List<Pair<PowerMode, String>> = listOf(
    PowerMode.AUTO to "Lowest clocks that hold the target fps",
    PowerMode.MAX to "Full CPU and GPU speed",
    PowerMode.BALANCED to "A step below full speed, cooler",
    PowerMode.BATTERY_SAVER to "Low limits, longest battery",
)

@Composable
internal fun PowerStep(undo: StepUndo): StepActions {
    val ctx = LocalContext.current
    val core = remember { VoimaPower.of(ctx) }
    val st by core.state.collectAsStateWithLifecycle()
    val sample by remember { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()
    val tables = rememberTables(st)
    val s = st.settings

    fun change(apply: () -> Unit) {
        undo.before {
            val was = core.state.value.settings
            { core.setMode(was.mode); core.setFrameShare(was.frameShare) }
        }
        apply()
    }

    StepBody("Power mode", effect = {
        if (s.mode == PowerMode.AUTO) {
            Metrics("Target fps" to FrameTarget.resolve(s.frameShare, st.screenHz).fps.toString())
        } else {
            val (big, gpu) = modeLimits(s.mode, s.customLimits, tables)
            Metrics("Big cores" to big, "GPU limit" to gpu)
        }
        Metrics(
            "CPU now" to (sample.cpuMhz.values.maxOrNull()?.let { "${fmt1(it / 1000.0)} GHz" } ?: "-"),
            drawTile(sample),
        )
    }) {
        Rows {
            POWER_OPTIONS.forEach { (m, line) ->
                OptionRow(Banner.modeName(m), line, selected = s.mode == m) { change { core.setMode(m) } }
                if (m == PowerMode.AUTO && s.mode == PowerMode.AUTO) {
                    FrameTargetRow(st.offers, FrameTarget.resolve(s.frameShare, st.screenHz).running) { share ->
                        change { core.setFrameShare(share) }
                    }
                }
            }
        }
    }
    return StepActions()
}

/** The big core's and the GPU's limit [mode] sets, as the wizard shows them; "-" while the tables are unknown. */
internal fun modeLimits(mode: PowerMode, custom: Limits, tables: Tables?): Pair<String, String> {
    tables ?: return "-" to "-"
    val caps = ModeCaps.of(mode, tables.policies, tables.gpu, custom)
    val big = tables.policies.firstOrNull { ThorLayout.BIG_CPU in it.cpus } ?: tables.policies.maxByOrNull { it.id }
    val bigText = big?.let { caps.cpuKhz[it.id] }?.let { "${fmt1(it / 1_000_000.0)} GHz" } ?: "-"
    val gpuText = tables.gpu?.let { g -> caps.gpuLevel?.let { "${g.khz(it) / 1000} MHz" } } ?: "-"
    return bigText to gpuText
}

// ---- Fan ------------------------------------------------------------------------------------------------------

@Composable
internal fun FanStep(undo: StepUndo): StepActions {
    val ctx = LocalContext.current
    val core = remember { VoimaPower.of(ctx) }
    val st by core.state.collectAsStateWithLifecycle()
    val sample by remember { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()
    StepBody("Fan", effect = {
        Metrics("Temperature" to (hotter(sample.cpuC, sample.gpuC)?.let { "$it °C" } ?: "-"), "Fan" to (sample.fanPercent?.let { "$it %" } ?: "-"))
    }) {
        Rows {
            listOf(FanMode.SILENT, FanMode.SMART, FanMode.SPORT).forEach { m ->
                OptionRow(Banner.fanName(m), fanModeLine(m), st.settings.fanMode == m) {
                    undo.before {
                        val old = core.state.value.settings.fanMode
                        { core.setFanMode(old) }
                    }
                    core.setFanMode(m)
                }
            }
        }
    }
    return StepActions()
}

// ---- Lights ---------------------------------------------------------------------------------------------------

private const val THORS_OWN = "Thor's own"

/** Section 8's built-ins, after the owner's presets; Breathe and Temperature are left to the page. */
private val STEP_BUILT_INS = listOf("thor_blue", "ice", "ember", "white", "rainbow", "battery").map { "builtin:$it" }
private const val STEP_CHIPS = 8

/** The presets the step offers after "Thor's own": the owner's first, then the built-ins, 8 chips in all. */
internal fun stepPresets(all: List<Preset>): List<Preset> = all.filter { !it.builtIn || it.id in STEP_BUILT_INS }.take(STEP_CHIPS - 1)

/** The chip the step shows selected, as Done lists it. */
internal fun lightsChoice(s: LightsState): String = if (!s.manage) THORS_OWN else s.selected?.name ?: "Custom"

/** What the step found when it opened: whether the sticks were lit, and the colours the Thor shows on its own. */
private class LightsFound(val sticksOn: Boolean, val own: StickPair?)

/**
 * Section 8: a preset chip turns Manage lights on and plays its look, "Thor's own" turns it off and hands back. Lights
 * run for the step from its first change ([VoimaLights.startForSetup]); Skip puts back Manage lights, the look, the
 * switch key and the brightness, which hands back when Manage lights was off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LightsStep(undo: StepUndo): StepActions {
    val ctx = LocalContext.current
    val lights = remember { VoimaLights.of(ctx) }
    val s by lights.state.collectAsStateWithLifecycle()
    val battery = rememberBattery()
    var found by remember { mutableStateOf<LightsFound?>(null) }
    LaunchedEffect(Unit) {
        found = suspendCancellableCoroutine { c -> lights.refresh { st, own -> c.resume(LightsFound(st.sticksOn, StickPair.parse(own))) } }
    }

    fun change(apply: () -> Unit) {
        undo.before {
            val was = lights.state.value
            // On the lights loop, after every change posted before it.
            { lights.restore(was) }
        }
        VoimaLights.startForSetup(ctx)
        apply()
    }

    val own = found?.own ?: StickPair.parse(s.hardware.colour)
    val presets = stepPresets(s.presets)
    val selected = s.selected
    // A look the chips don't offer (Custom, Breathe, an owner preset past the eighth) leads, selected.
    val lead = if (s.manage && presets.none { it.id == selected?.id }) selected?.name ?: "Custom" else null

    StepBody("Lights", effect = {
        StickRings(s.inEffect, StickPair.parse(s.hardware.colour), s.brightness, previewInputs(battery.first, battery.second), s.lookStartMs)
        Txt("Your sticks change as you pick.", style = VoimaType.Body.copy(color = Voima.Muted))
        // "Thor's own" says the Manage lights line itself.
        s.inEffect.line?.takeIf { s.inEffect != InEffect.ThorsOwn }?.let { Txt(it, style = VoimaType.Muted) }
        s.problem?.let { Txt(it, style = VoimaType.Muted.copy(color = Voima.Error), maxLines = 2) }
    }) {
        // The padding keeps a selected chip's outer focus ring inside the column's clip.
        FlowRow(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (lead != null) PresetChip(lead, s.look, selected = true) {}
            PresetChip(THORS_OWN, own?.let(Look::staticOf) ?: Look(), selected = !s.manage) { change { lights.setManage(false) } }
            presets.forEach { p ->
                key(p.id) { PresetChip(p.name, p.look, selected = p.id == selected?.id && s.manage) { change { lights.pick(p.id) } } }
            }
        }
        Rows {
            // Only when the sticks were off at the start, so a pick is never invisible; it never comes or goes mid-step.
            if (found?.sticksOn == false) ToggleRow("Sticks", s.sticksOn) { v -> change { lights.setSticks(v) } }
            BrightnessSlider(s.brightness) { change { lights.setBrightness(it) } }
        }
    }
    return StepActions()
}

/** Done's Lights value; a composable so the lights are only built when the step was shown. */
@Composable
private fun lightsDone(): String {
    val ctx = LocalContext.current
    val s by remember { VoimaLights.of(ctx) }.state.collectAsStateWithLifecycle()
    return lightsChoice(s)
}

// ---- Bottom screen panel --------------------------------------------------------------------------------------

/** Panel sizes offered in setup: each the most a grid holds with the parts that leave room for it. */
internal enum class PanelSize(val label: String, val layout: (PanelLayout) -> PanelLayout) {
    STANDARD("4 x 2", { it.copy(columns = 4, rows = 2, toggleNames = true, fpsCard = true, readouts = Readouts.FULL) }),
    MORE("6 x 3", { it.copy(columns = 6, rows = 3, toggleNames = true, fpsCard = false, readouts = Readouts.LINE) }),
    MOST("7 x 4", { it.copy(columns = 7, rows = 4, toggleNames = false, fpsCard = false, readouts = Readouts.OFF) }),
    ;

    fun matches(l: PanelLayout) = layout(l) == l.copy(columns = l.shownColumns, rows = l.shownRows)
}

@Composable
internal fun PanelStep(undo: StepUndo): StepActions {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val layout by runtime.layout.collectAsState()
    val rev by runtime.prefs.revision.collectAsState()
    val shortPress = remember(rev) { runtime.hwShortPressEnabled }
    val longPress = remember(rev) { runtime.hwLongPressEnabled }
    var replaceStock by remember { mutableStateOf(PanelFirstRun.replaceStock) }

    fun change(apply: () -> Unit) {
        undo.before {
            val l = runtime.layout.value
            val s = runtime.hwShortPressEnabled
            val h = runtime.hwLongPressEnabled
            val r = PanelFirstRun.replaceStock
            {
                runtime.setLayout(l)
                runtime.hwShortPressEnabled = s
                runtime.hwLongPressEnabled = h
                PanelFirstRun.replaceStock = r
            }
        }
        apply()
    }

    StepBody("Bottom screen panel", effect = { PanelPreview() }) {
        Rows {
            ChoiceRow("Size", null, PanelSize.entries, PanelSize.entries.firstOrNull { it.matches(layout) }, { it.label }) { size ->
                change { runtime.updateLayout(size.layout) }
            }
            ToggleRow("Use instead of the stock panel", replaceStock) { v -> change { PanelFirstRun.replaceStock = v; replaceStock = v } }
            ToggleRow("AYN button opens the panel", shortPress) { v -> change { runtime.hwShortPressEnabled = v } }
            ToggleRow("Hold AYN to turn the bottom screen off", longPress) { v -> change { runtime.hwLongPressEnabled = v } }
        }
    }
    return StepActions()
}

/**
 * The panel's tiles, chosen and arranged in the same editor as Bottom screen > Toggles (one system, not a second one
 * for setup). Skip puts back the order and the tiles that were on before the editor first opened.
 */
@Composable
internal fun TilesStep(undo: StepUndo): StepActions {
    val ctx = LocalContext.current
    val panel = remember { fi.voima.thor.ui.assistant.PanelSettings(ctx) }
    val snap by panel.snapshot.collectAsState()
    val onPanel = remember(snap) { fi.voima.thor.ui.assistant.QuickToggleModel(snap).activeKeys.size }
    var editing by remember { mutableStateOf(false) }
    StepBody("Panel tiles", effect = { PanelPreview() }) {
        Rows {
            fi.voima.thor.ui.components.NavRow("Choose and arrange tiles", value = "$onPanel on the panel") {
                undo.before {
                    val saved = panel.runtime.getTileOrderState();
                    {
                        panel.runtime.prefs.putString(PanelPrefs.KEY_QUICK_TILE_ORDER, saved.orderCsv())
                        panel.runtime.prefs.putString(PanelPrefs.KEY_DISABLED_QUICK_TILES, saved.disabledCsv())
                        panel.runtime.prefs.putString(PanelPrefs.KEY_KNOWN_QUICK_TILES, saved.knownCsv())
                    }
                }
                editing = true
            }
        }
    }
    if (editing) fi.voima.thor.ui.assistant.QuickTogglesEditor(panel, snap) { editing = false }
    return StepActions()
}

private val PANEL_W = 538.dp
private val PANEL_H = 468.dp

/**
 * The real panel ([ThorPanelScreen]) on its Settings page, drawn at the bottom screen's size and scaled to
 * [width]. It reads the same stores the panel does, so it changes as the step's controls do. Touch and focus stay
 * out: it is a picture.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PanelPreview(width: Dp = 290.dp) {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val uiState by runtime.uiState.collectAsState()
    val previewState = remember(uiState) { uiState.copy(activeTab = 1, activeDialog = null) }
    val scale = width / PANEL_W
    Box(Modifier.clip(RoundedCornerShape(14.dp)).background(androidx.compose.ui.graphics.Color.Black)) {
        Box(
            Modifier
                .focusProperties { canFocus = false; enter = { FocusRequester.Cancel } }
                .layout { m, _ ->
                    val p = m.measure(Constraints.fixed(PANEL_W.roundToPx(), PANEL_H.roundToPx()))
                    layout((p.width * scale).roundToInt(), (p.height * scale).roundToInt()) {
                        p.placeWithLayer(0, 0) { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f) }
                    }
                },
        ) {
            ThorPanelScreen(state = previewState)
        }
        Box(
            Modifier.matchParentSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            },
        )
    }
}

// ---- Instant replay -------------------------------------------------------------------------------------------

@Composable
internal fun ReplayStep(undo: StepUndo): StepActions {
    val settings = ReplaySettings.get(LocalContext.current)
    val prefs by settings.state.collectAsState()
    fun change(edit: (fi.voima.thor.replay.ReplayPrefs) -> fi.voima.thor.replay.ReplayPrefs) {
        undo.before {
            val old = settings.value
            { settings.update { old } }
        }
        settings.update(edit)
    }
    val mb = prefs.bitsPerSecond * prefs.length.seconds / 8 / 1_000_000
    StepBody("Instant replay", effect = {
        Txt("Save the last moments of play with the panel's Instant Replay tile.", style = VoimaType.Body.copy(color = Voima.Muted))
        Metrics("Keeps" to prefs.length.label, "Space" to "$mb MB")
    }) {
        Rows {
            ChoiceRow("Length", options = ClipLength.entries, selected = prefs.length, optionLabel = { it.label }) { v -> change { it.copy(length = v) } }
            ChoiceRow("Quality", options = ReplayQuality.entries, selected = prefs.quality, optionLabel = { it.label }) { v -> change { it.copy(quality = v) } }
            ChoiceRow("Audio", options = ReplayAudio.entries, selected = prefs.audio, optionLabel = { it.label }) { v -> change { it.copy(audio = v) } }
        }
    }
    return if (prefs.enabled) StepActions() else StepActions("Turn on instant replay") {
        change { it.copy(enabled = true) }
    }
}

// ---- Sleep ----------------------------------------------------------------------------------------------------

@Composable
internal fun SleepStep(undo: StepUndo): StepActions {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { VoimaSleep.settings(ctx) }
    val sleep by settings.collectAsState()
    val power = remember { VoimaPower.of(ctx) }
    val powerState by power.state.collectAsStateWithLifecycle()
    val saveOn = powerState.settings.lowerClocksAsleep

    fun change(apply: () -> Unit) {
        undo.before {
            val was = settings.value
            val save = saveOn
            {
                VoimaSleep.setWifiOff(ctx, was.wifiOff)
                VoimaSleep.setBluetoothOff(ctx, was.bluetoothOff)
                if (settings.value.enabled != was.enabled) VoimaSleep.setEnabled(ctx, was.enabled)
                power.setLowerClocksAsleep(save)
            }
        }
        apply()
    }

    // Someone who never set sleep up gets the radios ticked; Skip puts them back.
    LaunchedEffect(Unit) {
        val s = settings.value
        if (!s.enabled && !s.wifiOff && !s.bluetoothOff) change {
            VoimaSleep.setWifiOff(ctx, true)
            VoimaSleep.setBluetoothOff(ctx, true)
        }
    }

    StepBody("Sleep", effect = {
        Txt("While the screen is off.", style = VoimaType.Body.copy(color = Voima.Muted))
    }) {
        // The same rows as the Sleep page, so setup and settings look and work alike.
        Txt("Turn off while asleep", style = VoimaType.Caption, modifier = Modifier.padding(start = 8.dp))
        Rows {
            ToggleRow("Wi-Fi", sleep.wifiOff) { v -> change { VoimaSleep.setWifiOff(ctx, v) } }
            ToggleRow("Bluetooth", sleep.bluetoothOff) { v -> change { VoimaSleep.setBluetoothOff(ctx, v) } }
        }
        Rows {
            ToggleRow("Lower clocks while asleep", saveOn) { v -> change { power.setLowerClocksAsleep(v) } }
        }
    }
    return if (sleep.enabled) StepActions() else StepActions("Turn on sleep") {
        change { VoimaSleep.setEnabled(ctx, true)?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show() } }
    }
}

// ---- Updates --------------------------------------------------------------------------------------------------

@Composable
internal fun UpdatesStep(undo: StepUndo): StepActions {
    val updater = Updater.get(LocalContext.current)
    val state by updater.state.collectAsState()
    val auto by updater.autoUpdate.collectAsState()
    StepBody("Updates") {
        UpdatesSection(updater.installed, state, auto, updater::act, { v ->
            undo.before {
                val old = updater.autoUpdate.value
                { updater.setAutoUpdate(old) }
            }
            updater.setAutoUpdate(v)
        })
    }
    return StepActions()
}

// ---- Done -----------------------------------------------------------------------------------------------------

@Composable
internal fun DoneStep(powerShown: Boolean, shown: List<Step>, skipped: Set<Step>) {
    val ctx = LocalContext.current
    val conflicts = remember { Conflict.installed(ctx) }
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val layout by runtime.layout.collectAsState()
    val replay by ReplaySettings.get(ctx).state.collectAsState()
    val auto by Updater.get(ctx).autoUpdate.collectAsState()
    val rev by runtime.prefs.revision.collectAsState()
    val tilesOn = remember(rev) { runtime.getTileOrderState().enabledKeys().size }
    val powerState by remember { VoimaPower.of(ctx) }.state.collectAsStateWithLifecycle()
    val power = Banner.modeName(powerState.settings.mode).takeIf { powerShown }
    val fan = powerState.settings.fanMode?.let(Banner::fanName)?.takeIf { powerShown }
    StepBody("You are set", effect = {
        Txt("Press the AYN button to open the panel.", style = VoimaType.Body.copy(color = Voima.Muted))
    }) {
        Rows {
            shown.filter { it.summarised }.forEach { step ->
                val value = if (step in skipped) "Skipped" else when (step) {
                    Step.POWER -> power
                    Step.FAN -> fan
                    Step.LIGHTS -> lightsDone()
                    Step.PANEL -> "${layout.shownColumns} x ${layout.shownRows}"
                    Step.TILES -> "$tilesOn on"
                    Step.REPLAY -> if (replay.enabled) replay.length.label else "Off"
                    Step.SLEEP -> if (VoimaSleep.settings(ctx).value.enabled) "On" else "Off"
                    Step.UPDATES -> if (auto) "Automatic" else "Manual"
                    else -> null
                }
                SettingRow(step.title) { Txt(value ?: "-", style = VoimaType.BodyStrong) }
            }
        }
        if (conflicts.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().background(Voima.Raised, RoundedCornerShape(18.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                fi.voima.thor.ui.components.StatusDot(fi.voima.thor.ui.components.Status.WARN)
                Spacer(Modifier.width(10.dp))
                Txt(conflictLine(conflicts), style = VoimaType.Muted)
            }
        }
    }
}

/** "Also installed: another power app and another sleep app. Uninstall them: both would drive the same hardware." */
internal fun conflictLine(conflicts: List<Conflict>): String {
    val names = conflicts.map { it.label }
    val list = if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()
    return "Also installed: $list. Uninstall ${if (names.size == 1) "it" else "them"}: both would drive the same hardware."
}
