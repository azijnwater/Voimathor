package fi.voima.thor.ui.lights

import fi.voima.thor.ui.percent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.lights.ChargingRule
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.InEffect
import fi.voima.thor.lights.InGameLights
import fi.voima.thor.lights.LightsCore
import fi.voima.thor.lights.LightsState
import fi.voima.thor.lights.Presets
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Speed
import fi.voima.thor.lights.StickPair
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.SliderRow
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Lights": a live preview with the switches, brightness, effect and colours beside it, then the rest of the look,
 * the presets and diagnostics, plus the All presets sub-page. Everything goes through [VoimaLights].
 */
@Composable
fun LightsPage() {
    val ctx = LocalContext.current
    val lights = remember { VoimaLights.of(ctx) }
    val s by lights.state.collectAsState()
    var child by fi.voima.thor.ui.rememberChild()
    // The hardware is read on the lights loop; ask for a fresh reading each time the page opens.
    LaunchedEffect(Unit) { lights.refresh() }

    if (!s.supported) {
        Section("") { Txt("Stick lights are not supported on this device.", Modifier.padding(vertical = 12.dp)) }
        return
    }
    if (child == PRESETS) PresetsPage(lights, s) { child = null } else TopLevel(lights, s) { child = PRESETS }
}

/** The Presets sub-page's route name. */
private const val PRESETS = "presets"

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun TopLevel(lights: LightsCore, s: LightsState, openPresets: () -> Unit) {
    val manage = remember { FocusRequester() }
    // D-pad Right from the rail lands on Manage lights, whatever row is level with the rail item. Only Right: a
    // requestFocus into the page (the picker giving focus back) enters with its own direction and keeps its target.
    Column(Modifier.focusProperties { enter = { if (it == FocusDirection.Right) manage else FocusRequester.Default } }.focusGroup()) {
        PreviewCard(lights, s, manage)
        LookSection(lights, s)
        PresetsSection(lights, s, openPresets)
        Section("More") { LightsDiagnosticsRow() }
    }
}

@Composable
private fun PreviewCard(lights: LightsCore, s: LightsState, manage: FocusRequester) {
    val battery = rememberBattery()
    // Manage lights says "the Thor's own colours" itself, right under the switch.
    val line = s.inEffect.line.takeUnless { s.inEffect == InEffect.ThorsOwn }
    val rings: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            StickRings(s.inEffect, StickPair.parse(s.hardware.colour), s.brightness, previewInputs(battery.first, battery.second), s.lookStartMs)
            if (line != null) Txt(line, Modifier.padding(top = 8.dp), style = VoimaType.Muted, maxLines = 2)
            s.problem?.let { Txt(it, Modifier.padding(top = 4.dp), style = VoimaType.Muted.copy(color = Voima.Error), maxLines = 2) }
        }
    }
    val rows = buildList<@Composable () -> Unit> {
        add {
            Box(Modifier.focusRequester(manage)) {
                ToggleRow("Manage lights", s.manage, if (s.manage) null else InEffect.ThorsOwn.line) { v -> lights.setManage(v) }
            }
        }
        add { ToggleRow("Sticks", s.sticksOn) { lights.setSticks(it) } }
        add { BrightnessSlider(s.brightness) { lights.setBrightness(it) } }
        // Effect and colours sit beside the preview, so it stays in view while they change.
        add { ChoiceRow("Effect", null, Effect.entries, s.look.effect, { it.label }) { e -> lights.setEffect(e) } }
        if (s.look.effect.usesColours) add {
            ChoiceRow("Colours", null, listOf(true, false), s.look.same, { if (it) "Same for both" else "Each stick" }) { same ->
                lights.setColours(same)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // On the bottom screen the rings sit above the rows instead of beside them.
        if (maxWidth >= 520.dp) {
            Section("") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(176.dp).padding(vertical = 12.dp), contentAlignment = Alignment.Center) { rings() }
                    Spacer(Modifier.width(20.dp))
                    Column(Modifier.weight(1f)) {
                        rows.forEachIndexed { i, row ->
                            if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Voima.Surface))
                            Box(Modifier.padding(vertical = 5.dp)) { row() }
                        }
                    }
                }
            }
        } else {
            Section("") {
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) { rings() }
                rows.forEach { it() }
            }
        }
    }
}

/** Section 3's brightness: 1 to 100 %, D-pad steps of 5; the sticks follow as it moves. */
@Composable
internal fun BrightnessSlider(percent: Int, onChange: (Int) -> Unit) =
    SliderRow("Brightness", percent, 1..100, step = 5, valueText = { percent(it) }, onChange = onChange)

/**
 * The preset in use with All presets beside it, the presets as chips (wrapping, so none is cut off), and Save as new
 * while the look is a custom one.
 */
@Composable
private fun PresetsSection(lights: LightsCore, s: LightsState, openPresets: () -> Unit) {
    val ctx = LocalContext.current
    val selected = s.selected
    val full = s.settings.presets.size >= Presets.MAX_OWN
    Section("Presets") {
        // The name in the title, so a chip and this row never share a text.
        SettingRow(
            "In use: ${selected?.name ?: "a custom look"}",
            if (selected == null) "Not saved as a preset" else null,
        ) { SmallButton("All presets", onClick = openPresets) }
        ChipFlow {
            if (selected == null) PresetChip("Custom", s.look, selected = true) {}
            s.presets.forEach { p ->
                PresetChip(p.name, p.look, selected = p.id == selected?.id) { lights.pick(p.id) }
            }
        }
        if (selected == null) {
            SettingRow("Save as new", if (full) "You have ${Presets.MAX_OWN} of your own. Delete one under All presets first." else "Keeps this look as one of your presets", onClick = {
                if (!full) lights.saveAsPreset()?.let { toast(ctx, "Saved as ${it.name}") }
            }) { Box(if (full) Modifier.alpha(0.4f) else Modifier) { ActionPill("Save") } }
        }
    }
}

@Composable
private fun LookSection(lights: LightsCore, s: LightsState) {
    val look = s.look
    // One picker open at a time, so the page never grows two grids.
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    Section("Look") {
        if (look.effect.usesColours) {
            val rows = if (look.same) listOf("Colour" to look.left) else listOf("Left" to look.left, "Right" to look.right)
            rows.forEach { (label, colour) ->
                ColourRow(label, colour, quickPicks(s.settings.presets), open = picker == label, onOpen = { picker = if (picker == label) null else label }, onClose = { picker = null }) { c ->
                    if (label == "Right") lights.setRight(c) else lights.setLeft(c)
                }
            }
        }
        if (look.effect.usesSpeed) {
            ChoiceRow("Speed", null, Speed.entries, look.speed, { it.label }) { v -> lights.setSpeed(v) }
        }
        ChoiceRow("While charging", null, ChargingRule.entries, look.whileCharging, { it.label }) { v -> lights.setWhileCharging(v) }
        ChoiceRow("While gaming", null, InGameLights.entries, s.settings.inGame, { it.label }) { v -> lights.setInGame(v) }
        ToggleRow("Flash on replay save", s.settings.flashOnReplaySave) { v -> lights.setFlashOnReplaySave(v) }
    }
}

/** A colour row: the colour's name or hex code and a dot as its value; A opens section 4's picker under it. */
@Composable
private fun ColourRow(
    label: String,
    colour: Rgb,
    quick: List<Pair<String, Rgb>>,
    open: Boolean,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    onPick: (Rgb) -> Unit,
) {
    val row = remember { FocusRequester() }
    Column {
        Box(Modifier.focusRequester(row)) {
            SettingRow(label, onClick = onOpen) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(colourName(colour), style = VoimaType.BodyStrong.copy(color = Voima.Muted), maxLines = 1)
                    Spacer(Modifier.width(10.dp))
                    SplitDot(fi.voima.thor.lights.Look(left = colour, right = colour), size = 30.dp)
                }
            }
        }
        if (open) {
            ColourPicker(colour, quick, onPick) {
                runCatching { row.requestFocus() }
                onClose()
            }
        }
    }
}

private fun colourName(c: Rgb): String = BasicColours.firstOrNull { it.second == c }?.first ?: c.hex

/** Copies the lights report; on Lights and under System > Diagnostics. */
@Composable
internal fun LightsDiagnosticsRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var copying by remember { mutableStateOf(false) }
    SettingRow("Copy lights diagnostics", "The stick lights' settings and what the hardware reports", onClick = {
        if (!copying) {
            copying = true
            scope.launch {
                val text = withContext(Dispatchers.IO) { runCatching { VoimaLights.diagnosticsText(ctx) }.getOrElse { "Diagnostics failed: $it" } }
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor lights diagnostics", text))
                toast(ctx, "Diagnostics copied.")
                copying = false
            }
        }
    }) { ActionPill(if (copying) "Copying…" else "Copy") }
}

/**
 * All presets: the owner's, with how many more fit, Rename and Delete for good; then the built-ins. A row's name
 * picks it.
 */
@Composable
private fun PresetsPage(lights: LightsCore, s: LightsState, back: () -> Unit) {
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    SubPageHeader("Lights", "All presets", back)
    val own = s.settings.presets
    val inUse = s.selected?.id
    Section("Yours · ${own.size} of ${Presets.MAX_OWN}") {
        if (own.isEmpty()) Txt("None yet. Change the look on the Lights page, then Save as new.", Modifier.padding(vertical = 12.dp), style = VoimaType.Muted)
        own.forEach { p ->
            if (renaming == p.id) {
                TextInputRow("Name", name, placeholder = p.name) { name = it }
                SettingRow("Save name", onClick = {
                    lights.rename(p.id, name)
                    renaming = null
                }) { ActionPill("Save", accent = true) }
            } else {
                SettingRow(p.name, if (p.id == inUse) "In use" else null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SplitDot(p.look)
                        if (p.id != inUse) SmallButton("Use") { lights.pick(p.id) }
                        SmallButton("Rename") {
                            renaming = p.id
                            name = p.name
                        }
                        SmallButton("Delete for good") { lights.delete(p.id) }
                    }
                }
            }
        }
    }
    Section("Built in") {
        Presets.BUILT_INS.forEach { p ->
            SettingRow(p.name, if (p.id == inUse) "In use" else null, onClick = { lights.pick(p.id) }) { SplitDot(p.look) }
        }
    }
}

/** Battery level and plugged, from the sticky broadcast, for the preview's Battery effect and charging beat. */
@Composable
internal fun rememberBattery(): Pair<Int, Boolean> {
    val ctx = LocalContext.current
    var battery by remember { mutableStateOf(100 to false) }
    DisposableEffect(ctx) {
        fun read(i: Intent) {
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
            if (level >= 0) battery = level * 100 / scale to (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = read(i)
        }
        ctx.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::read)
        onDispose { runCatching { ctx.unregisterReceiver(receiver) } }
    }
    return battery
}

private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
