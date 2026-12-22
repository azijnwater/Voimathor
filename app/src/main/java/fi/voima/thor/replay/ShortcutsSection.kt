package fi.voima.thor.replay

import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.dual.ControllerShortcuts
import fi.voima.thor.dual.ShortcutsStatus
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.CardShape
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.DangerButton
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.power.Notice
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Capture's controller shortcuts: the list, with add, edit and delete in [ShortcutEditorDialog]. */
@Composable
internal fun ShortcutsSection(prefs: ReplayPrefs, update: ((ReplayPrefs) -> ReplayPrefs) -> Unit) {
    val ctx = LocalContext.current
    val host = remember { ControllerShortcuts.get(ctx) }
    val status by host.status.collectAsStateWithLifecycle()
    val power by remember { VoimaPower.of(ctx) }.state.collectAsStateWithLifecycle()
    val quickMenu = power.settings.shortcut.takeIf { power.settings.quickMenu }.orEmpty()
    var editing by remember { mutableStateOf<ControllerShortcut?>(null) }
    val list = prefs.shortcuts

    Section(str(R.string.controller_shortcuts)) {
        // Problems matter only once there is a shortcut to run.
        if (list.isNotEmpty()) when (val s = status) {
            is ShortcutsStatus.Unavailable -> Notice(s.message, Status.ERROR) { host.retry() }
            ShortcutsStatus.Starting -> Notice(str(R.string.starting_the_button_reader), Status.WARN)
            else -> Unit
        }
        list.forEach { s ->
            SettingRow(s.action.label, str(R.string.x_hold_x, CaptureShortcuts.label(s.buttons), CaptureShortcuts.holdLabel(s.holdMs)), onClick = { editing = s }) {
                ActionPill(str(R.string.edit))
            }
        }
        SettingRow(
            str(R.string.add_a_shortcut),
            if (list.isEmpty()) str(R.string.hold_buttons_together_in_a_game_to_save_a) else null,
            onClick = { editing = newShortcut(list) },
        ) { ActionPill(str(R.string.add), accent = true) }
        if (list.isNotEmpty()) {
            ToggleRow(str(R.string.vibrate), prefs.shortcutVibration, detail = str(R.string.a_short_soft_buzz_as_soon_as_a_shortcut)) { on ->
                update { it.copy(shortcutVibration = on) }
            }
        }
    }

    editing?.let { initial ->
        ShortcutEditorDialog(
            initial = initial,
            isNew = list.none { it.id == initial.id },
            list = list,
            quickMenu = quickMenu,
            status = status,
            pressed = host.pressed,
            record = host::record,
            onRetry = host::retry,
            onSave = { saved ->
                update { p -> p.copy(shortcuts = if (p.shortcuts.any { it.id == saved.id }) p.shortcuts.map { if (it.id == saved.id) saved else it } else p.shortcuts + saved) }
                editing = null
            },
            onDelete = { id ->
                update { p -> p.copy(shortcuts = p.shortcuts.filterNot { it.id == id }) }
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

/** A new shortcut takes the first action not used yet, so adding a second one is a screenshot after a clip. */
internal fun newShortcut(list: List<ControllerShortcut>): ControllerShortcut {
    val action = ShortcutAction.entries.firstOrNull { a -> list.none { it.action == a } } ?: ShortcutAction.entries.first()
    return ControllerShortcut(CaptureShortcuts.nextId(list), action, emptySet())
}

/** What the editor holds while open. */
@Stable
internal class ShortcutDraft(initial: ControllerShortcut, recording: Boolean) {
    val id = initial.id
    var action by mutableStateOf(initial.action)
    var buttons by mutableStateOf(initial.buttons)
    var holdMs by mutableIntStateOf(initial.holdMs)
    var recording by mutableStateOf(recording)
        private set
    var note by mutableStateOf<String?>(null)

    /** The buttons before this recording, back when it ends with nothing usable. */
    private var before: Set<Int> = emptySet()

    fun value() = ControllerShortcut(id, action, buttons, holdMs)

    fun startRecording() {
        before = buttons
        buttons = emptySet()
        note = null
        recording = true
    }

    /** Ends the recording; [taken] is the combination, or null to keep what was there before. */
    fun stopRecording(taken: Set<Int>?, why: String? = null) {
        buttons = taken ?: before
        note = why
        recording = false
    }
}

@Composable
private fun ShortcutEditorDialog(
    initial: ControllerShortcut,
    isNew: Boolean,
    list: List<ControllerShortcut>,
    quickMenu: List<Int>,
    status: ShortcutsStatus,
    pressed: StateFlow<List<Int>>,
    record: (Boolean) -> Unit,
    onRetry: () -> Unit = {},
    onSave: (ControllerShortcut) -> Unit,
    onDelete: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    // A new shortcut opens straight into recording: its buttons come first.
    val draft = remember(initial.id) { ShortcutDraft(initial, recording = false).apply { if (initial.buttons.isEmpty()) startRecording() } }
    val capturingKeys = draft.recording && status !is ShortcutsStatus.Unavailable
    // While recording every button belongs to the recording, so B can't close the dialog; touch Cancel works.
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !capturingKeys, dismissOnClickOutside = !capturingKeys),
    ) {
        if (draft.recording) RecordingEffect(draft, status, pressed, record)
        ShortcutEditorCard(draft, isNew, list, quickMenu, status, pressed, onSave, onDelete, onDismiss, onRetry)
    }
}

/**
 * Follows the held buttons while [ShortcutDraft.recording]: the most held at once is the combination, taken when all
 * are let go. Nothing pressed within [RECORD_WAIT_MS] after the reader becomes [ShortcutsStatus.Ready] ends the
 * recording with a note.
 */
@Composable
private fun RecordingEffect(
    draft: ShortcutDraft,
    status: ShortcutsStatus,
    pressed: StateFlow<List<Int>>,
    record: (Boolean) -> Unit,
) {
    // With the window: Home leaves the dialog in place, and recording holds every shortcut back.
    LifecycleStartEffect(Unit) {
        record(true)
        onStopOrDispose { record(false) }
    }
    LaunchedEffect(status) {
        if (status != ShortcutsStatus.Ready) return@LaunchedEffect
        var most = emptyList<Int>()
        val started = withTimeoutOrNull(RECORD_WAIT_MS) { pressed.first { it.isNotEmpty() } }
        if (started == null) return@LaunchedEffect draft.stopRecording(null, str(R.string.nothing_was_pressed_try_again_when_youre))
        val released = withTimeoutOrNull(RECORD_WAIT_MS) {
            pressed.first { codes ->
                if (codes.size > most.size) most = codes
                draft.buttons = most.toSet()
                codes.isEmpty()
            }
        }
        if (released == null) {
            draft.stopRecording(null, str(R.string.button_release_was_missed_try_again))
            return@LaunchedEffect
        }
        if (most.size > CaptureShortcuts.MAX_BUTTONS) {
            draft.stopRecording(null, str(R.string.use_up_to_x_buttons, CaptureShortcuts.MAX_BUTTONS))
        } else {
            draft.stopRecording(most.toSet())
        }
    }
}

private const val RECORD_WAIT_MS = 10_000L

/** The editor's card, on its own so the screen tour can draw it. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ShortcutEditorCard(
    draft: ShortcutDraft,
    isNew: Boolean,
    list: List<ControllerShortcut>,
    quickMenu: List<Int>,
    status: ShortcutsStatus,
    pressed: StateFlow<List<Int>>,
    onSave: (ControllerShortcut) -> Unit,
    onDelete: (Int) -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit = {},
) {
    val first = remember { FocusRequester() }
    val recordAgain = remember { FocusRequester() }
    val recordBox = remember { FocusRequester() }
    val retryButton = remember { FocusRequester() }
    val capturingKeys = draft.recording && status !is ShortcutsStatus.Unavailable
    Column(
        Modifier.padding(16.dp).widthIn(max = 520.dp).fillMaxWidth()
            .background(Voima.Raised, CardShape)
            // Recording takes every key, so a button held for the combination never moves focus or presses a button.
            .onPreviewKeyEvent { capturingKeys }
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt(if (isNew) str(R.string.new_shortcut) else str(R.string.edit_shortcut), style = VoimaType.Heading)
        if (draft.recording) {
            val held by pressed.collectAsStateWithLifecycle()
            Column(
                Modifier.fillMaxWidth().heightIn(min = 150.dp).focusRequester(recordBox).focusable()
                    .background(Voima.Sunken.copy(alpha = 0.5f), CardShape).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (status is ShortcutsStatus.Unavailable) {
                    Txt(str(R.string.button_reader_unavailable), style = VoimaType.RowTitle)
                    Txt(status.message, style = VoimaType.Body.copy(color = Voima.Error))
                } else {
                    Txt(str(R.string.hold_the_buttons_you_want), style = VoimaType.RowTitle)
                    val shown = draft.buttons.ifEmpty { held.toSet() }
                    if (shown.isEmpty()) {
                        Txt(if (status == ShortcutsStatus.Ready) str(R.string.waiting_for_buttons) else str(R.string.starting_the_button_reader), style = VoimaType.Muted)
                    } else {
                        ButtonChips(shown)
                    }
                    Txt(str(R.string.let_go_of_all_of_them_to_finish_the_home), style = VoimaType.Muted)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                if (status is ShortcutsStatus.Unavailable) {
                    SecondaryButton(str(R.string.retry), Modifier.focusRequester(retryButton)) { onRetry() }
                }
                // Touch only while capturing; controller-reachable when reader is unavailable.
                SecondaryButton(str(R.string.cancel)) {
                    draft.stopRecording(null)
                    if (draft.buttons.isEmpty()) onDismiss()
                }
            }
            LaunchedEffect(status) {
                runCatching {
                    if (status is ShortcutsStatus.Unavailable) retryButton.requestFocus() else recordBox.requestFocus()
                }
            }
            return@Column
        }
        SettingRow(str(R.string.buttons), if (draft.buttons.isEmpty()) str(R.string.none_yet) else null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (draft.buttons.isNotEmpty()) ButtonChips(draft.buttons)
                SecondaryButton(if (draft.buttons.isEmpty()) str(R.string.record_2) else str(R.string.record_again), Modifier.focusRequester(recordAgain)) { draft.startRecording() }
            }
        }
        SettingRow(str(R.string.action)) {
            ChoiceChips(ShortcutAction.entries, draft.action, { it.label }) { draft.action = it }
        }
        Stepper(
            str(R.string.hold_for),
            CaptureShortcuts.holdLabel(draft.holdMs),
            detail = str(R.string.it_fires_after_this_long_while_you_still),
            onDec = { draft.holdMs = CaptureShortcuts.clampHold(draft.holdMs - ControllerShortcut.HOLD_STEP_MS) },
            onInc = { draft.holdMs = CaptureShortcuts.clampHold(draft.holdMs + ControllerShortcut.HOLD_STEP_MS) },
        )
        val problem = CaptureShortcuts.problem(list, draft.value()).takeIf { draft.buttons.isNotEmpty() }
        val clash = CaptureShortcuts.quickMenuClash(draft.buttons, quickMenu)
        (draft.note ?: problem)?.let { Txt(it, style = VoimaType.Muted.copy(color = Voima.Error)) }
        clash?.let { Txt(it, style = VoimaType.Muted.copy(color = Voima.Warn)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            if (!isNew) DangerButton(str(R.string.delete)) { onDelete(draft.id) }
            SecondaryButton(str(R.string.cancel), onClick = onDismiss)
            PrimaryButton(str(R.string.save), Modifier.focusRequester(first), enabled = draft.buttons.isNotEmpty() && problem == null) { onSave(draft.value()) }
        }
        // Save once there is something to save; Record when there isn't.
        LaunchedEffect(Unit) { runCatching { (if (draft.buttons.isEmpty() || CaptureShortcuts.problem(list, draft.value()) != null) recordAgain else first).requestFocus() } }
    }
}

/** The combination as button chips, in a fixed order. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ButtonChips(buttons: Set<Int>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CaptureShortcuts.sorted(buttons).forEach { code ->
            Box(Modifier.background(Voima.AccentFill, ChipShape).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Txt(CaptureShortcuts.LABELS[code] ?: "$code", style = VoimaType.BodyStrong.copy(color = Voima.OnAccent), maxLines = 1)
            }
        }
    }
}
