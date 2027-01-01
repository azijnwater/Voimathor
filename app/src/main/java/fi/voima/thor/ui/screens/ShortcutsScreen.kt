package fi.voima.thor.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Hotel
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.MobileOff
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.R
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutGroup
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.ShortcutScreen
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import fi.voima.thor.dual.ControllerShortcuts
import fi.voima.thor.dual.ShortcutActions
import fi.voima.thor.dual.ShortcutsStatus
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.Banner
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.CaptureShortcuts.KEY_AYN
import fi.voima.thor.replay.CaptureShortcuts.KEY_BACK
import fi.voima.thor.replay.CaptureShortcuts.KEY_HOME
import fi.voima.thor.replay.ControllerShortcut
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.TriggerMode
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.core.settings.ButtonLook
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.PanelSettingsSnapshot
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.CardShape
import fi.voima.thor.ui.components.CheckChip
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.WithFocusNavigation
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.components.faceButtons
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.holdsFocus
import fi.voima.thor.ui.components.showAll
import fi.voima.thor.ui.power.AppRows
import fi.voima.thor.ui.power.InstalledApp
import fi.voima.thor.ui.power.Notice
import fi.voima.thor.ui.power.rememberInstalledApps
import fi.voima.thor.ui.setup.EmptySpot
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** What the Thor does with a press by itself, or null when that is up to the game. */
internal fun ownAction(buttons: Set<Int>, press: ButtonPress, homeNeedsTwo: Boolean): ShortcutPick? = when (buttons to press) {
    setOf(KEY_AYN) to ButtonPress.CLICK -> ShortcutAction.PANEL
    setOf(KEY_AYN) to ButtonPress.HOLD -> ShortcutAction.BOTTOM_SCREEN
    setOf(KEY_HOME) to ButtonPress.CLICK -> ShortcutAction.HOME.takeIf { !homeNeedsTwo }
    setOf(KEY_HOME) to ButtonPress.TWICE -> ShortcutAction.HOME.takeIf { homeNeedsTwo }
    setOf(KEY_BACK) to ButtonPress.CLICK -> ShortcutAction.BACK
    else -> null
}?.let { ShortcutPick(it) }

/** One way to press one button or combination: what the player picked, or null for the Thor's [own]. */
internal data class ShortcutSlot(val buttons: Set<Int>, val press: ButtonPress, val pick: ShortcutPick?, val own: ShortcutPick?, val holdMs: Int? = null)

/** The page's reads and writes. The AYN button's actions are the panel's own settings, the rest are controller shortcuts. */
internal class ShortcutBook(
    private val panel: PanelSettingsSnapshot,
    val shortcuts: List<ControllerShortcut>,
    val homeNeedsTwo: Boolean,
    private val writePanel: (ButtonPress, ShortcutPick?) -> Unit,
    private val writeShortcuts: (List<ControllerShortcut>) -> Unit,
) {
    fun slot(buttons: Set<Int>, press: ButtonPress): ShortcutSlot {
        val own = ownAction(buttons, press, homeNeedsTwo)
        if (buttons == setOf(KEY_AYN)) {
            // Every app hears this button before Voimathor does, so doing nothing with it leaves it to them.
            val left = ShortcutPick(ShortcutAction.LEAVE)
            val set = when (press) {
                ButtonPress.CLICK -> panel.hwPressAction ?: left
                ButtonPress.HOLD -> panel.hwHoldAction ?: left
                ButtonPress.TWICE -> panel.hwDoublePressAction
            }
            return ShortcutSlot(buttons, press, set.takeIf { it != own }, own)
        }
        val s = CaptureShortcuts.find(shortcuts, buttons, press)
        return ShortcutSlot(buttons, press, s?.action, own, if (press == ButtonPress.HOLD) s?.holdMs ?: ControllerShortcut.DEFAULT_HOLD_MS else null)
    }

    fun set(slot: ShortcutSlot, pick: ShortcutPick?, holdMs: Int? = slot.holdMs) {
        if (slot.buttons == setOf(KEY_AYN)) writePanel(slot.press, (pick ?: slot.own)?.takeIf { it.action.runs })
        else writeShortcuts(CaptureShortcuts.with(shortcuts, slot.buttons, slot.press, pick, holdMs ?: ControllerShortcut.DEFAULT_HOLD_MS).let(::withoutIdle))
    }

    /** A gamepad button with nothing but presses for other apps needs no row: that is what it does without one. */
    private fun withoutIdle(list: List<ControllerShortcut>) =
        list.filter { s -> s.buttons == setOf(KEY_HOME) || s.buttons.size > 1 || list.any { it.buttons == s.buttons && it.action.action != ShortcutAction.LEAVE } }

    /** Other apps get this press while nothing is picked for it. */
    fun unsetLeaves(slot: ShortcutSlot): Boolean = when {
        slot.own != null || slot.buttons.size > 1 -> false
        slot.buttons == setOf(KEY_AYN) -> true
        slot.buttons == setOf(KEY_HOME) -> slot.press != ButtonPress.CLICK && CaptureShortcuts.homeLeft(shortcuts, homeNeedsTwo)
        else -> slot.press == ButtonPress.CLICK || !given(slot.buttons)
    }

    /** Leaving it to other apps is something else than what it does by itself. */
    fun canLeave(slot: ShortcutSlot): Boolean = when {
        slot.buttons.size > 1 || unsetLeaves(slot) -> false
        slot.buttons == setOf(KEY_AYN) || slot.buttons == setOf(KEY_HOME) -> true
        else -> slot.press != ButtonPress.CLICK
    }

    private fun given(buttons: Set<Int>) = CaptureShortcuts.find(shortcuts, buttons, ButtonPress.CLICK).let { it != null && it.action.action != ShortcutAction.LEAVE }

    /** The same action on the same buttons, pressed another way. */
    fun move(slot: ShortcutSlot, press: ButtonPress) = writeShortcuts(
        CaptureShortcuts.with(shortcuts.filterNot { it.buttons == slot.buttons && it.press == press }, slot.buttons, slot.press, null, 0)
            .let { CaptureShortcuts.with(it, slot.buttons, press, slot.pick, slot.holdMs ?: ControllerShortcut.DEFAULT_HOLD_MS) },
    )

    /** The buttons with a row of their own: the Thor's, then every other one the player gave something to do. */
    val buttons: List<Int>
        get() = (listOf(KEY_AYN, KEY_HOME, KEY_BACK) + CaptureShortcuts.sorted(shortcuts.filter { it.buttons.size == 1 }.map { it.buttons.first() }.toSet())).distinct()

    val combinations get() = shortcuts.filter { it.buttons.size > 1 }
}

/** What the picker is open for. [fixed]: the way to press it was picked with the row. */
internal data class Picking(val buttons: Set<Int>, val press: ButtonPress, val fixed: Boolean)

/** Shortcuts: what each button does on a press, a hold and two presses, and the button combinations. */
@Composable
fun ShortcutsScreen() {
    val ctx = LocalContext.current
    val host = remember { ControllerShortcuts.get(ctx) }
    val settings = remember { ReplaySettings.get(ctx) }
    val prefs by settings.state.collectAsStateWithLifecycle()
    val status by host.status.collectAsStateWithLifecycle()
    val panel = remember { PanelSettings(ctx) }
    val snap = panel.snapshot()
    val homeNeedsTwo by panel.runtime.homeNeedsTwo.collectAsStateWithLifecycle(true)
    val book = ShortcutBook(
        snap, prefs.shortcuts, homeNeedsTwo,
        writePanel = { press, pick ->
            panel.write {
                when (press) {
                    ButtonPress.CLICK -> hwPressAction = pick
                    ButtonPress.HOLD -> hwHoldAction = pick
                    ButtonPress.TWICE -> hwDoublePressAction = pick
                }
            }
        },
        writeShortcuts = { list -> settings.update { it.copy(shortcuts = list) } },
    )
    ShortcutsContent(book, prefs, status, snap.replaceStock, host.pressed, host::record, host::retry, settings::update)
}

@Composable
internal fun ShortcutsContent(
    book: ShortcutBook,
    prefs: ReplayPrefs,
    status: ShortcutsStatus,
    hasAynButton: Boolean,
    pressed: StateFlow<List<Int>>,
    record: (Boolean) -> Unit,
    onRetry: () -> Unit,
    update: ((ReplayPrefs) -> ReplayPrefs) -> Unit,
) {
    val ctx = LocalContext.current
    var picking by remember { mutableStateOf<Picking?>(null) }
    var recording by remember { mutableStateOf(false) }
    val face = faceButtons()

    // Problems matter only once there is a shortcut to run.
    if (CaptureShortcuts.anyRuns(book.shortcuts)) when (status) {
        is ShortcutsStatus.Unavailable -> Notice(status.message, Status.ERROR) { onRetry() }
        ShortcutsStatus.Starting -> Notice(str(R.string.starting_the_button_reader), Status.WARN)
        else -> Unit
    }
    Section(str(R.string.buttons)) {
        book.buttons.forEach { code ->
            ButtonRow(face.name(code)) {
                if (code == KEY_AYN && !hasAynButton) {
                    Txt(str(R.string.the_ayn_button_opens_the_stock_panel), style = VoimaType.Muted)
                } else {
                    ButtonPress.entries.forEach { press ->
                        SlotCell(ctx, book.slot(setOf(code), press), book::unsetLeaves) { picking = Picking(setOf(code), press, fixed = true) }
                    }
                }
            }
        }
    }
    Section(str(R.string.button_combinations)) {
        book.combinations.forEach { s ->
            SettingRow(face.label(s.buttons), pressLabel(s.press, s.holdMs), icon = s.action.action.icon, onClick = { picking = Picking(s.buttons, s.press, fixed = false) }) {
                ActionPill(pickLabel(ctx, s.action))
            }
        }
        SettingRow(str(R.string.a_button_or_a_combination), icon = Icons.Rounded.Gamepad, onClick = { recording = true }) { ActionPill(str(R.string.add), accent = true) }
    }
    Section(str(R.string.controller)) {
        val runtime = remember { PanelRuntime.get(ctx) }
        val settings = remember { VoimaSettings.get(ctx) }
        ChoiceRow(str(R.string.buttons_look_like), options = ButtonLook.entries, selected = face.look, optionLabel = { it.label }, icon = Icons.Rounded.Palette) { look ->
            settings.update { it.copy(buttonLook = look) }
        }
        // The layout the Thor has now, also when that is the one of the app in front: a pick changes what the player feels.
        val now by runtime.controls.state.collectAsState()
        // Without Off, which the panel has: it would take the gamepad from the player who is choosing.
        ChoiceRow(
            str(R.string.buttons_work_like), options = listOf(ControllerStyle.ODIN, ControllerStyle.XBOX), selected = now.controllerStyle,
            optionLabel = Banner::buttonsName, icon = Icons.Rounded.SportsEsports,
        ) { runtime.callbacks.onSelectControllerStyle(it) }
        if (CaptureShortcuts.anyRuns(book.shortcuts)) ToggleRow(str(R.string.vibrate), prefs.shortcutVibration, icon = Icons.Rounded.Vibration) { on -> update { it.copy(shortcutVibration = on) } }
        // The Thor's own settings, written as the panel's tiles write them, so both always do the same.
        val thor by runtime.thorSettings.collectAsStateWithLifecycle(runtime.controls.state.value)
        val firmware = remember { VendorFirmware.of(ctx) }
        if (firmware.offers(PanelTile.PREVENT_ACCIDENTAL_HOME)) {
            ToggleRow(str(R.string.press_home_twice_to_go_home), book.homeNeedsTwo, icon = Icons.Rounded.Home) { runtime.pressTile(PanelTile.PREVENT_ACCIDENTAL_HOME) }
        }
        if (firmware.offers(PanelTile.TRIGGER_MODE)) ChoiceRow(
            str(R.string.triggers), options = TriggerMode.entries, selected = thor.triggerMode, optionLabel = { it.label }, icon = Icons.Rounded.Gamepad,
        ) { runtime.callbacks.onSelectTriggerMode(it) }
        ToggleRow(str(R.string.system_vibration_2), thor.vibrationEnabled, icon = Icons.Rounded.Vibration) { runtime.pressTile(PanelTile.VIBRATION) }
    }

    if (recording) RecordDialog(status, pressed, record, onRetry, onDismiss = { recording = false }) { buttons ->
        recording = false
        val known = book.shortcuts.firstOrNull { it.buttons == buttons }
        picking = Picking(buttons, known?.press ?: ButtonPress.HOLD, fixed = false)
    }
    picking?.let { p ->
        Dialog(onDismissRequest = { picking = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            PickerCard(book, p, onChange = { picking = it }, onClose = { picking = null })
        }
    }
}

private val TriggerMode.label: String get() = str(
    when (this) {
        TriggerMode.ANALOG -> R.string.analog
        TriggerMode.DIGITAL -> R.string.digital
        TriggerMode.BOTH -> R.string.both_triggers
    },
)

/** A button's name with its three ways to press it: beside each other, or under the name on the narrow bottom screen. */
@Composable
private fun ButtonRow(name: String, cells: @Composable RowScope.() -> Unit) {
    val spaced = Arrangement.spacedBy(8.dp)
    if (compactWidth()) Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Txt(name, style = VoimaType.RowTitle)
        FocusStrip { Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = spaced, content = cells) }
    } else FocusStrip {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = spaced) {
            Txt(name, Modifier.width(72.dp), style = VoimaType.RowTitle, maxLines = 1)
            cells()
        }
    }
}

/** One way to press a button and what it does: in accent when the player picked it, muted when it is the Thor's own. */
@Composable
private fun RowScope.SlotCell(ctx: Context, slot: ShortcutSlot, leaves: (ShortcutSlot) -> Boolean, onClick: () -> Unit) {
    val narrow = compactWidth()
    Column(
        Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp).focusClick(RowShape, onClick = onClick)
            .background(if (slot.pick != null) Voima.Accent.copy(alpha = 0.14f) else Voima.Sunken.copy(alpha = 0.6f), RowShape)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        val shown = slot.pick ?: slot.own
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(slot.press.label, Modifier.weight(1f), style = VoimaType.Muted, maxLines = 1)
            // "Press twice" needs the whole width on the bottom screen.
            if (shown != null && !narrow) RowIcon(shown.action.icon, tint = if (slot.pick != null) Voima.Accent else Voima.Muted, size = 20.dp)
        }
        Txt(
            when {
                // The whole label is too long for a cell.
                shown?.action == ShortcutAction.LEAVE || shown == null && leaves(slot) -> str(R.string.other_apps)
                shown == null -> str(R.string.not_set)
                else -> pickLabel(ctx, shown)
            },
            style = VoimaType.BodyStrong.copy(color = if (slot.pick != null) Voima.Accent else if (shown != null) Voima.Text else Voima.Muted),
            // The screen comes last, after a name that can be long.
            maxLines = if (narrow) 3 else if (shown?.screen != null) 2 else 1,
        )
    }
}

/** Both screens, with the cross in the one that is meant: its top edge is at [y], the other screen is at [other]. */
private fun closeIcon(name: String, y: Float, other: Float): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(4f, y); horizontalLineTo(20f); verticalLineTo(y + 11f); horizontalLineTo(4f); close()
            moveTo(9.5f, y + 3f); lineTo(14.5f, y + 8f)
            moveTo(14.5f, y + 3f); lineTo(9.5f, y + 8f)
        }
        path(fill = SolidColor(Color.Black)) {
            moveTo(6f, other); horizontalLineTo(18f); verticalLineTo(other + 4f); horizontalLineTo(6f); close()
        }
    }.build()

private val CloseTopIcon by lazy { closeIcon("CloseTop", y = 3f, other = 17.5f) }
private val CloseBottomIcon by lazy { closeIcon("CloseBottom", y = 10f, other = 2.5f) }

/** Both screens, with a house in the one that is meant, as in [closeIcon]. */
private fun homeIcon(name: String, y: Float, other: Float): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(4f, y); horizontalLineTo(20f); verticalLineTo(y + 11f); horizontalLineTo(4f); close()
        }
        path(fill = SolidColor(Color.Black)) {
            house(y + 2.5f)
            moveTo(6f, other); horizontalLineTo(18f); verticalLineTo(other + 4f); horizontalLineTo(6f); close()
        }
    }.build()

/** 6 high, with its top at [y]. */
private fun PathBuilder.house(y: Float) {
    moveTo(12f, y); lineTo(16f, y + 3.4f); horizontalLineTo(14.8f); verticalLineTo(y + 6f); horizontalLineTo(9.2f); verticalLineTo(y + 3.4f); horizontalLineTo(8f); close()
}

private val HomeTopIcon by lazy { homeIcon("HomeTop", y = 3f, other = 17.5f) }
private val HomeBottomIcon by lazy { homeIcon("HomeBottom", y = 10f, other = 2.5f) }
private val HomeBothIcon by lazy {
    ImageVector.Builder("HomeBoth", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineJoin = StrokeJoin.Round) {
            for (y in listOf(1.5f, 13f)) { moveTo(4f, y); horizontalLineTo(20f); verticalLineTo(y + 9.5f); horizontalLineTo(4f); close() }
        }
        path(fill = SolidColor(Color.Black)) { house(3.2f); house(14.7f) }
    }.build()
}

private val ShortcutAction.icon: ImageVector get() = when (this) {
    ShortcutAction.HOME -> Icons.Rounded.Home
    ShortcutAction.HOME_TOP -> HomeTopIcon
    ShortcutAction.HOME_BOTTOM -> HomeBottomIcon
    ShortcutAction.HOME_BOTH -> HomeBothIcon
    ShortcutAction.BACK -> Icons.AutoMirrored.Rounded.ArrowBack
    ShortcutAction.RECENT_APPS -> Icons.Rounded.FilterNone
    ShortcutAction.CLOSE_APP -> Icons.Rounded.Close
    ShortcutAction.CLOSE_TOP_APP -> CloseTopIcon
    ShortcutAction.CLOSE_BOTTOM_APP -> CloseBottomIcon
    ShortcutAction.CLEAR_ALL_TASKS -> Icons.Rounded.ClearAll
    ShortcutAction.OPEN_APP -> Icons.Rounded.Apps
    ShortcutAction.SETTINGS -> Icons.Rounded.Settings
    ShortcutAction.QUICK_SETTINGS -> Icons.Rounded.Tune
    ShortcutAction.NOTHING -> Icons.Rounded.Block
    ShortcutAction.LEAVE -> Icons.AutoMirrored.Rounded.Redo
    ShortcutAction.PANEL -> Icons.Rounded.Dashboard
    ShortcutAction.SWAP_SCREENS -> Icons.Rounded.SwapVert
    ShortcutAction.SWITCH_CONTROLS -> Icons.Rounded.Gamepad
    ShortcutAction.BOTTOM_SCREEN -> Icons.Rounded.VisibilityOff
    ShortcutAction.KEYBOARD -> Icons.Rounded.Keyboard
    ShortcutAction.BRIGHTER -> Icons.Rounded.BrightnessHigh
    ShortcutAction.DIMMER -> Icons.Rounded.BrightnessLow
    ShortcutAction.ULTRA_BLACK -> Icons.Rounded.Contrast
    ShortcutAction.SCREENS_OFF -> Icons.Rounded.MobileOff
    ShortcutAction.SLEEP -> Icons.Rounded.Bedtime
    ShortcutAction.MANAGE_SLEEP -> Icons.Rounded.Hotel
    ShortcutAction.SAVE_CLIP -> Icons.Rounded.Replay
    ShortcutAction.SCREENSHOT -> Icons.Rounded.PhotoCamera
    ShortcutAction.RECORD -> Icons.Rounded.Videocam
    ShortcutAction.VOLUME_UP -> Icons.AutoMirrored.Rounded.VolumeUp
    ShortcutAction.VOLUME_DOWN -> Icons.AutoMirrored.Rounded.VolumeDown
    ShortcutAction.MUTE -> Icons.AutoMirrored.Rounded.VolumeOff
    ShortcutAction.MIC_MUTE -> Icons.Rounded.MicOff
    ShortcutAction.PLAY_PAUSE -> Icons.Rounded.PlayArrow
    ShortcutAction.NEXT_TRACK -> Icons.Rounded.SkipNext
    ShortcutAction.PREVIOUS_TRACK -> Icons.Rounded.SkipPrevious
    ShortcutAction.QUICK_MENU -> Icons.Rounded.Menu
    ShortcutAction.OVERLAY -> Icons.Rounded.Layers
    ShortcutAction.POWER_MODE -> Icons.Rounded.Bolt
    ShortcutAction.FAN -> Icons.Rounded.Air
    ShortcutAction.REFRESH_RATE -> Icons.Rounded.MonitorHeart
    ShortcutAction.LIGHTS -> Icons.Rounded.Lightbulb
    ShortcutAction.CLEAN_MEMORY -> Icons.Rounded.CleaningServices
    ShortcutAction.WIFI -> Icons.Rounded.Wifi
    ShortcutAction.BLUETOOTH -> Icons.Rounded.Bluetooth
    ShortcutAction.DO_NOT_DISTURB -> Icons.Rounded.DoNotDisturbOn
    ShortcutAction.TAILSCALE -> Icons.Rounded.VpnKey
}

internal fun pickLabel(ctx: Context, pick: ShortcutPick): String {
    val label = pick.app?.let { str(R.string.open_x, ShortcutActions.appName(ctx, it)) } ?: pick.action.label
    if (pick.action == ShortcutAction.SWITCH_CONTROLS) return when (pick.screen) {
        ShortcutScreen.TOP -> str(R.string.controls_to_the_top_screen)
        ShortcutScreen.BOTTOM -> str(R.string.controls_to_the_bottom_screen)
        null -> label
    }
    return when (pick.screen) {
        ShortcutScreen.TOP -> str(R.string.x_top, label)
        ShortcutScreen.BOTTOM -> str(R.string.x_bottom, label)
        null -> label
    }
}

private fun pressLabel(press: ButtonPress, holdMs: Int): String =
    if (press == ButtonPress.HOLD) str(R.string.hold_x, CaptureShortcuts.holdLabel(holdMs)) else press.label

/**
 * What [picking] does. A pick is saved at once and closes the card. Only an action with a screen to choose keeps it open: that
 * choice shows under the action's group, and picking there closes the card. The way to press it, for a combination or a new button,
 * and how long to hold it are above the actions.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun PickerCard(book: ShortcutBook, picking: Picking, onChange: (Picking) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val slot = book.slot(picking.buttons, picking.press)
    val single = picking.buttons.size == 1
    val unsetLeaves = book.unsetLeaves(slot)
    var choosingApp by remember { mutableStateOf(false) }
    val tailscale = remember { VoimaSleep.tailscaleInstalled(ctx) }
    val first = remember { FocusRequester() }
    val screens = remember { FocusRequester() }
    val screensInView = remember { BringIntoViewRequester() }
    // How often a pick here asked for a screen.
    var asked by remember { mutableIntStateOf(0) }
    fun pick(pick: ShortcutPick?) {
        book.set(slot, pick)
        if (pick?.action == ShortcutAction.QUICK_MENU) VoimaPower.of(ctx).setQuickMenu(true)
        onClose()
    }
    fun pickThenScreen(pick: ShortcutPick) {
        book.set(slot, pick)
        choosingApp = false
        asked++
    }
    androidx.activity.compose.BackHandler(enabled = choosingApp) { choosingApp = false }
    WithFocusNavigation {
    FocusArea {
    Column(
        Modifier.holdsFocus { runCatching { first.requestFocus() } }
            .padding(16.dp).widthIn(max = 680.dp).fillMaxWidth()
            .background(Voima.Raised, CardShape)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FocusStrip {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ButtonChips(picking.buttons)
                if (picking.fixed) Txt(picking.press.label, style = VoimaType.Heading)
                Box(Modifier.weight(1f))
                SmallButton(str(if (choosingApp) R.string.back else R.string.done)) { if (choosingApp) choosingApp = false else onClose() }
            }
        }
        if (choosingApp) {
            AppChoice(rememberInstalledApps()) { app ->
                pickThenScreen(ShortcutPick(ShortcutAction.OPEN_APP, app, slot.pick?.takeIf { it.action == ShortcutAction.OPEN_APP }?.screen))
            }
            return@Column
        }
        if (!picking.fixed) {
            ChoiceChips(if (single) ButtonPress.entries else listOf(ButtonPress.CLICK, ButtonPress.HOLD), picking.press, { it.label }) { press ->
                // A combination keeps its action when it is pressed another way, unless that way has one already.
                if (!single && slot.pick != null && book.slot(slot.buttons, press).pick == null) book.move(slot, press)
                onChange(picking.copy(press = press))
            }
        }
        if (slot.holdMs != null && slot.pick != null) Stepper(
            str(R.string.hold_for),
            CaptureShortcuts.holdLabel(slot.holdMs),
            onDec = { book.set(slot, slot.pick, CaptureShortcuts.clampHold(slot.holdMs - ControllerShortcut.HOLD_STEP_MS)) },
            onInc = { book.set(slot, slot.pick, CaptureShortcuts.clampHold(slot.holdMs + ControllerShortcut.HOLD_STEP_MS)) },
        )
        if (picking.buttons.any { it in ALSO_IN_GAMES }) Txt(str(R.string.the_game_gets_this_button_too), style = VoimaType.Muted)
        FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.focusRequester(first)) {
                CheckChip(slot.own?.let { str(R.string.thors_own_x, it.action.label) } ?: if (unsetLeaves) ShortcutAction.LEAVE.label else str(R.string.not_set), slot.pick == null || unsetLeaves && slot.pick.action == ShortcutAction.LEAVE,
                    slot.own?.action?.icon ?: ShortcutAction.LEAVE.icon.takeIf { unsetLeaves }) { pick(null) }
            }
            if (book.canLeave(slot)) CheckChip(ShortcutAction.LEAVE.label, slot.pick?.action == ShortcutAction.LEAVE, ShortcutAction.LEAVE.icon) { pick(ShortcutPick(ShortcutAction.LEAVE)) }
            if (slot.own != null && slot.buttons != setOf(KEY_AYN)) CheckChip(ShortcutAction.NOTHING.label, slot.pick?.action == ShortcutAction.NOTHING, ShortcutAction.NOTHING.icon) { pick(ShortcutPick(ShortcutAction.NOTHING)) }
        }
        ShortcutGroup.entries.forEach { group ->
            Txt(group.label, style = VoimaType.Label)
            FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                group.actions.filter {
                    it != slot.own?.action && (it != ShortcutAction.TAILSCALE || tailscale || it == slot.pick?.action)
                }.forEach { action ->
                    val on = slot.pick?.action == action
                    // "To the other screen" would contradict the picked one below it.
                    val shown = slot.pick?.takeIf { on }?.let { if (action == ShortcutAction.SWITCH_CONTROLS) it else it.copy(screen = null) }
                    CheckChip(shown?.let { pickLabel(ctx, it) } ?: action.label, on, action.icon) {
                        when {
                            action == ShortcutAction.OPEN_APP -> choosingApp = true
                            action.screens.isEmpty() -> pick(ShortcutPick(action))
                            on -> onClose()
                            else -> pickThenScreen(ShortcutPick(action))
                        }
                    }
                }
            }
            slot.pick?.takeIf { it.action.group == group && it.action.screens.isNotEmpty() }?.let { now ->
                val none = str(
                    when (now.action) {
                        ShortcutAction.OPEN_APP -> R.string.top_screen
                        ShortcutAction.SWITCH_CONTROLS -> R.string.other_screen
                        else -> R.string.as_on_the_panel
                    },
                )
                // The room below it scrolls into view too, or it ends on the card's edge.
                Box(Modifier.bringIntoViewRequester(screensInView).padding(bottom = 10.dp).focusRequester(screens)) {
                    ChoiceChips(now.action.screens, now.screen, { it?.label ?: none }) { pick(now.copy(screen = it)) }
                }
            }
        }
    }
    }
    }
    LaunchedEffect(choosingApp, asked) {
        if (choosingApp) return@LaunchedEffect
        if (asked > 0) screensInView.showAll()
        runCatching { (if (asked > 0) screens else first).requestFocus() }
    }
}

/** AYN's mapping service doesn't ask about these, so the game always gets them. */
private val ALSO_IN_GAMES = setOf(312, 313)

/** Search and a row per app; [apps] is null while they load. */
@Composable
internal fun AppChoice(apps: List<InstalledApp>?, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    if (apps == null) {
        Txt(str(R.string.loading_apps), style = VoimaType.Muted)
        return
    }
    TextInputRow(str(R.string.search), query, str(R.string.app_name_hint)) { query = it }
    val shown = apps.filter { it.label.contains(query.trim(), ignoreCase = true) }
    AppRows(shown) { onPick(it.packageName) }
    if (shown.isEmpty()) EmptySpot(SealMood.PEEKING, str(R.string.no_app_called_x, query.trim()))
}

@Composable
private fun RecordDialog(
    status: ShortcutsStatus,
    pressed: StateFlow<List<Int>>,
    record: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onTaken: (Set<Int>) -> Unit,
) {
    val listening = status !is ShortcutsStatus.Unavailable
    var held by remember { mutableStateOf(emptySet<Int>()) }
    var note by remember { mutableStateOf<String?>(null) }
    // With the window: Home leaves the dialog in place, and recording holds every shortcut back.
    LifecycleStartEffect(Unit) {
        record(true)
        onStopOrDispose { record(false) }
    }
    // The most held at once is the combination, taken when all are let go.
    LaunchedEffect(status) {
        while (status == ShortcutsStatus.Ready) {
            var most = pressed.first { it.isNotEmpty() }
            note = null
            val released = withTimeoutOrNull(RELEASE_WAIT_MS) {
                pressed.first { codes ->
                    if (codes.size > most.size) most = codes
                    held = most.toSet()
                    codes.isEmpty()
                }
            }
            held = emptySet()
            when {
                released == null -> note = str(R.string.button_release_was_missed_try_again)
                most.size > CaptureShortcuts.MAX_BUTTONS -> note = plural(R.plurals.use_up_to_buttons, CaptureShortcuts.MAX_BUTTONS)
                else -> return@LaunchedEffect onTaken(most.toSet())
            }
        }
    }
    // Every button belongs to the recording, so B can't close it; a touch can.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !listening)) {
        RecordCard(status, held, note, onRetry, onDismiss)
    }
}

private const val RELEASE_WAIT_MS = 10_000L

/** On its own so the screen tour can draw it. */
@Composable
internal fun RecordCard(status: ShortcutsStatus, held: Set<Int>, note: String?, onRetry: () -> Unit, onCancel: () -> Unit) {
    val listening = status !is ShortcutsStatus.Unavailable
    val box = remember { FocusRequester() }
    val retry = remember { FocusRequester() }
    WithFocusNavigation {
    FocusArea {
    Column(
        Modifier.holdsFocus { runCatching { (if (listening) box else retry).requestFocus() } }
            .padding(16.dp).widthIn(max = 440.dp).fillMaxWidth()
            .background(Voima.Raised, CardShape)
            // A button held for the combination never moves the focus or presses a control.
            .onPreviewKeyEvent { listening }
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 120.dp).focusRequester(box).focusable(),
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (status is ShortcutsStatus.Unavailable) {
                Txt(status.message, style = VoimaType.Body.copy(color = Voima.Error))
            } else {
                Txt(str(R.string.press_a_button_or_several_together), style = VoimaType.Heading)
                if (held.isNotEmpty()) ButtonChips(held)
                else if (status != ShortcutsStatus.Ready) Txt(str(R.string.starting_the_button_reader), style = VoimaType.Muted)
                note?.let { Txt(it, style = VoimaType.Muted.copy(color = Voima.Error)) }
            }
        }
        FocusStrip {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                SecondaryButton(str(R.string.cancel), onClick = onCancel)
                if (!listening) SecondaryButton(str(R.string.retry), Modifier.focusRequester(retry)) { onRetry() }
            }
        }
    }
    }
    }
    LaunchedEffect(listening) { runCatching { (if (listening) box else retry).requestFocus() } }
}

/** The buttons as chips, in a fixed order. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ButtonChips(buttons: Set<Int>) {
    val face = faceButtons()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CaptureShortcuts.sorted(buttons).forEach { code ->
            Box(Modifier.background(Voima.AccentFill, ChipShape).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Txt(face.name(code), style = VoimaType.BodyStrong.copy(color = Voima.OnAccent), maxLines = 1)
            }
        }
    }
}
