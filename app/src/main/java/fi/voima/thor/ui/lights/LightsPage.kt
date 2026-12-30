package fi.voima.thor.ui.lights

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import fi.voima.thor.R
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import fi.voima.thor.core.ReportScrub
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.overlay.Toasts
import fi.voima.thor.ui.components.dropsIn
import fi.voima.thor.ui.percent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.annotation.StringRes
import androidx.compose.foundation.background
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.Grant
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.SliderRow
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.power.openGrant
import fi.voima.thor.ui.setup.EmptySpot
import fi.voima.thor.ui.setup.SealMood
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
        Section("") { Txt(if (Thor.isLite()) LITE_LIGHTS else str(R.string.stick_lights_are_not_supported_on_this), Modifier.padding(vertical = 12.dp)) }
        return
    }
    if (child == PRESETS) PresetsPage(lights, s) { child = null } else TopLevel(lights, s) { child = PRESETS }
}

/** The Lite's light switches appear once its own light settings have been used, so say how to get there. */
internal val LITE_LIGHTS: String get() = str(R.string.voimathor_couldnt_find_this_thors_light)

/** The Presets sub-page's route name. */
private const val PRESETS = "presets"

@Composable
private fun TopLevel(lights: LightsCore, s: LightsState, openPresets: () -> Unit) {
    val ctx = LocalContext.current
    var showSpotDialog by rememberSaveable { mutableStateOf(false) }
    var sampleBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }

    LaunchedEffect(showSpotDialog) {
        if (!showSpotDialog) {
            sampleBitmap = null
            return@LaunchedEffect
        }
        sampleBitmap = withContext(Dispatchers.IO) { loadRecentAppPicture(ctx) }
    }

    Column {
        PreviewCard(lights, s) { showSpotDialog = true }
        LookSection(lights, s)
        PresetsSection(lights, s, openPresets)
    }

    if (showSpotDialog) {
        ScreenSpotDialog(
            left = s.look.leftSpot,
            right = s.look.rightSpot,
            sampleBitmap = sampleBitmap,
            onChange = { l, r -> lights.setScreenSpots(l, r) },
            onPreview = { pair -> lights.setScreenPreview(pair) },
            onClose = { showSpotDialog = false },
        )
    }
}

/** Loads the most recent top-screen app snapshot from recent apps without storing it again; null if none. */
private fun loadRecentAppPicture(ctx: Context): android.graphics.Bitmap? = runCatching {
    val root = fi.voima.thor.panel.service.PanelRuntime.get(ctx).recentsRoot
    if (!root.ready) return null
    val task = root.list()?.firstOrNull { (it.display == Thor.TOP_DISPLAY || it.display == -1) && it.app != ctx.packageName } ?: return null
    root.picture(task.id)?.bitmap
}.getOrNull()

@Composable
private fun PreviewCard(lights: LightsCore, s: LightsState, openSpots: () -> Unit) {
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
            ToggleRow(str(R.string.manage_lights), s.manage, if (s.manage) null else InEffect.ThorsOwn.line, icon = Icons.Rounded.Lightbulb) { v -> lights.setManage(v) }
        }
        add { ToggleRow(str(R.string.sticks), s.sticksOn, icon = Icons.Rounded.Gamepad) { lights.setSticks(it) } }
        add { BrightnessSlider(s.brightness) { lights.setBrightness(it) } }
        // Effect and colours sit beside the preview, so it stays in view while they change.
        add { ChoiceRow(str(R.string.effect), null, Effect.entries, s.look.effect, { it.label }, icon = Icons.Rounded.AutoAwesome) { e -> lights.setEffect(e) } }
        if (s.look.effect.usesColours) add {
            ChoiceRow(str(R.string.colours), null, listOf(true, false), s.look.same, { if (it) str(R.string.same_for_both) else str(R.string.each_stick) }, icon = Icons.Rounded.Palette) { same ->
                lights.setColours(same)
            }
        }
        if (s.look.effect == Effect.SCREEN) add {
            ChoiceRow(str(R.string.screen_area), null, listOf(false, true), s.look.screenCustom, { if (it) str(R.string.custom) else str(R.string.auto) }, icon = Icons.Rounded.CropFree) { custom ->
                lights.setScreenCustom(custom)
                if (custom) openSpots()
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

/** Stick brightness: 0 to 100 %, D-pad steps of 5; the sticks follow as it moves. */
@Composable
internal fun BrightnessSlider(percent: Int, onChange: (Int) -> Unit) =
    SliderRow(str(R.string.brightness), percent, 0..100, step = 5, valueText = { percent(it) }, onChange = onChange, icon = Icons.Rounded.Brightness6)

/**
 * The preset in use with All presets beside it, the presets as chips (wrapping, so none is cut off), and Save as new
 * while the look is a custom one.
 */
@Composable
private fun PresetsSection(lights: LightsCore, s: LightsState, openPresets: () -> Unit) {
    val ctx = LocalContext.current
    val selected = s.selected
    val full = s.settings.presets.size >= Presets.MAX_OWN
    Section(str(R.string.presets)) {
        // The name in the title, so a chip and this row never share a text.
        SettingRow(
            str(R.string.in_use_x, selected?.name ?: str(R.string.a_custom_look)),
            if (selected == null) str(R.string.not_saved_as_a_preset) else null,
            icon = Icons.Rounded.Bookmark,
        ) { SmallButton(str(R.string.all_presets), onClick = openPresets) }
        ChipFlow {
            if (selected == null) PresetChip(str(R.string.custom), s.look, selected = true) {}
            s.presets.forEach { p ->
                PresetChip(p.name, p.look, selected = p.id == selected?.id) { lights.pick(p.id) }
            }
        }
        if (selected == null) {
            SettingRow(str(R.string.save_as_new), if (full) plural(R.plurals.own_presets_full, Presets.MAX_OWN) else str(R.string.keeps_this_look_as_one_of_your_presets), onClick = {
                if (!full) lights.saveAsPreset()?.let { toast(ctx, str(R.string.saved_as_x, it.name)) }
            }, icon = Icons.Rounded.Add) { Box(if (full) Modifier.alpha(0.4f) else Modifier) { ActionPill(str(R.string.save)) } }
        }
    }
}

@Composable
private fun LookSection(lights: LightsCore, s: LightsState) {
    val look = s.look
    // One picker open at a time, so the page never grows two grids.
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    Section(str(R.string.look)) {
        if (look.effect.usesColours) {
            val rows = if (look.same) listOf(str(R.string.colour) to look.left) else listOf(str(R.string.left_2) to look.left, str(R.string.right) to look.right)
            rows.forEach { (label, colour) ->
                ColourRow(label, colour, quickPicks(s.settings.presets), open = picker == label, onOpen = { picker = if (picker == label) null else label }, onClose = { picker = null }) { c ->
                    if (label == str(R.string.right)) lights.setRight(c) else lights.setLeft(c)
                }
            }
        }
        if (look.effect.usesSpeed) {
            ChoiceRow(str(R.string.speed), null, Speed.entries, look.speed, { it.label }, icon = Icons.Rounded.Speed) { v -> lights.setSpeed(v) }
        }
        ChoiceRow(str(R.string.while_charging), null, ChargingRule.entries, look.whileCharging, { it.label }, icon = Icons.Rounded.BatteryChargingFull) { v -> lights.setWhileCharging(v) }
        // A Lite's power never runs, so nothing there notices a game.
        if (!Thor.isLite()) WhileGamingRow(lights, s)
        ToggleRow(str(R.string.flash_on_replay_save), s.settings.flashOnReplaySave, icon = Icons.Rounded.FlashOn) { v -> lights.setFlashOnReplaySave(v) }
    }
}

/** What power still needs before it notices a game, as While gaming says it. */
private enum class GamingNeeds(@StringRes val line: Int) {
    NO_OTHER_POWER_APP(R.string.not_available_while_another_power_app_is),
    MANAGE_POWER(R.string.needs_manage_power),
    USAGE_ACCESS(R.string.needs_usage_access);

    companion object {
        fun of(power: PowerState): GamingNeeds? = when {
            power.blocked == Blocked.STANDALONE -> NO_OTHER_POWER_APP
            !power.settings.manage -> MANAGE_POWER
            !power.grants.usageAccess -> USAGE_ACCESS
            else -> null
        }
    }
}

/** The choice, or while no game can be noticed what is missing: the row then leads there and the choice stays as it is. */
@Composable
private fun WhileGamingRow(lights: LightsCore, s: LightsState) {
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val power = remember { VoimaPower.state(ctx) }.collectAsStateWithLifecycle()
    // Power's state changes every second or so while it runs; the row only when this does.
    val needs by remember { derivedStateOf { GamingNeeds.of(power.value) } }
    val missing = needs
    val rule = s.settings.inGame
    if (missing == null) {
        ChoiceRow(str(R.string.while_gaming), null, InGameLights.entries, rule, { it.label }, icon = Icons.Rounded.SportsEsports) { v -> lights.setInGame(v) }
    } else {
        NavRow(str(R.string.while_gaming), str(missing.line), icon = Icons.Rounded.SportsEsports, value = rule.label) {
            if (missing == GamingNeeds.USAGE_ACCESS) ctx.openGrant(Grant.USAGE_ACCESS) else nav?.go(AppRoute(Dest.POWER))
        }
    }
}

/** A colour row: the colour's name or hex code and a dot as its value; A opens the picker under it. */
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
            SettingRow(label, onClick = onOpen, icon = Icons.Rounded.Colorize) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(colourName(colour), style = VoimaType.BodyStrong.copy(color = Voima.Muted), maxLines = 1)
                    Spacer(Modifier.width(10.dp))
                    SplitDot(fi.voima.thor.lights.Look(left = colour, right = colour), size = 30.dp)
                }
            }
        }
        if (open) {
            Box(Modifier.dropsIn()) {
                ColourPicker(colour, quick, onPick) {
                    runCatching { row.requestFocus() }
                    onClose()
                }
            }
        }
    }
}

private fun colourName(c: Rgb): String = BasicColours.firstOrNull { it.second == c }?.first ?: c.hex

/** Copies the lights report, under System > Diagnostics. */
@Composable
internal fun LightsDiagnosticsRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var copying by remember { mutableStateOf(false) }
    SettingRow(str(R.string.copy_lights_diagnostics), str(R.string.the_stick_lights_settings_and_what_the), onClick = {
        if (!copying) {
            copying = true
            scope.launch {
                val text = withContext(Dispatchers.IO) { ReportScrub.diagnostics { VoimaLights.diagnosticsText(ctx) } }
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor lights diagnostics", text))
                toast(ctx, str(R.string.diagnostics_copied))
                copying = false
            }
        }
    }, icon = Icons.Rounded.ContentCopy) { ActionPill(if (copying) str(R.string.copying) else str(R.string.copy)) }
}

/**
 * All presets: the owner's, with how many more fit, Rename and Delete for good; then the built-ins. A row's name
 * picks it.
 */
@Composable
private fun PresetsPage(lights: LightsCore, s: LightsState, back: () -> Unit) {
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    SubPageHeader(str(R.string.lights), str(R.string.all_presets), back)
    val own = s.settings.presets
    val inUse = s.selected?.id
    Section(str(R.string.yours_x_of_x, own.size, Presets.MAX_OWN)) {
        if (own.isEmpty()) EmptySpot(SealMood.GLOWING, str(R.string.none_yet_change_the_look_on_the_lights_page))
        own.forEach { p ->
            if (renaming == p.id) {
                TextInputRow(str(R.string.name), name, placeholder = p.name) { name = it }
                SettingRow(str(R.string.save_name), onClick = {
                    lights.rename(p.id, name)
                    renaming = null
                }) { ActionPill(str(R.string.save), accent = true) }
            } else {
                SettingRow(p.name, if (p.id == inUse) str(R.string.in_use) else null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SplitDot(p.look)
                        if (p.id != inUse) SmallButton(str(R.string.use)) { lights.pick(p.id) }
                        SmallButton(str(R.string.rename)) {
                            renaming = p.id
                            name = p.name
                        }
                        SmallButton(str(R.string.delete_for_good)) { lights.delete(p.id) }
                    }
                }
            }
        }
    }
    Section(str(R.string.built_in)) {
        Presets.BUILT_INS.forEach { p ->
            SettingRow(p.name, if (p.id == inUse) str(R.string.in_use) else null, onClick = { lights.pick(p.id) }) { SplitDot(p.look) }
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

private fun toast(context: Context, text: String) = Toasts.show(context, text)
