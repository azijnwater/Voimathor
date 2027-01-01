package fi.voima.thor.ui.setup

import fi.voima.thor.core.Feature
import fi.voima.thor.core.LocalLanguage
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.Words
import fi.voima.thor.core.listed
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.R
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.ui.res.painterResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.lights.Effects
import fi.voima.thor.lights.LightsState
import fi.voima.thor.lights.Preset
import fi.voima.thor.lights.StickPair
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.keyboard.KeyboardLayouts
import fi.voima.thor.panel.keyboard.KeyboardMode
import fi.voima.thor.panel.keyboard.keyboardLook
import fi.voima.thor.panel.keyboard.keyboardPicture
import fi.voima.thor.panel.media.MediaAccess
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelPreset
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.components.FaceButtons
import fi.voima.thor.ui.components.faceButtons
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.facade.PanelDelegate
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.games.Banner
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.assistant.LayoutCard
import fi.voima.thor.ui.assistant.PanelPreview
import fi.voima.thor.ui.assistant.PickShape
import fi.voima.thor.ui.assistant.pickBorder
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.PanelSettingsSnapshot
import fi.voima.thor.ui.assistant.PanelStylePicker
import fi.voima.thor.ui.assistant.QuickToggleModel
import fi.voima.thor.ui.assistant.SwapScreensContent
import fi.voima.thor.ui.assistant.ThemeStrip
import fi.voima.thor.ui.assistant.openMediaAccess
import fi.voima.thor.ui.assistant.screenshotTargetLabel
import fi.voima.thor.ui.assistant.stayingSummary
import fi.voima.thor.ui.assistant.swapOnPanel
import fi.voima.thor.ui.components.AreaEdges
import fi.voima.thor.ui.components.Card
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusAreaTarget
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.LocalAreaEdges
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.SubPageTitle
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.rememberFocusArea
import fi.voima.thor.ui.lights.BrightnessSlider
import fi.voima.thor.ui.lights.PresetChip
import fi.voima.thor.ui.lights.previewInputs
import fi.voima.thor.ui.lights.rememberBattery
import fi.voima.thor.ui.power.rememberInstalledApps
import fi.voima.thor.ui.screens.ModePicker
import fi.voima.thor.ui.screens.pickLabel
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * What the footer does on a step: A runs [onPrimary] and moves on; Skip (when [skippable]) undoes the step's changes
 * and moves on.
 *
 * Compared by value: the wizard reads what the step writes while it is composed, and a value that
 * always differs would compose both again without end.
 */
internal data class StepActions(
    val primary: String = str(R.string.t_continue),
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
        SealStage.picks++
        if (restore == null) restore = capture()
    }

    fun undo() {
        restore?.invoke()
        restore = null
    }

    companion object {
        private var kept: StepUndo? = null

        /**
         * Keeps the undo itself when a new text size or language rebuilds the window: it is code, not data, so it lasts as
         * long as the process. What it captures must outlive the window too.
         */
        val Saver = Saver<StepUndo, Int>(
            save = { kept = it; System.identityHashCode(it) },
            restore = { id -> kept?.takeIf { System.identityHashCode(it) == id } },
        )
    }
}

/** Airy, centered single-focus layout with generous margins and breathing room. */
@Composable
private fun AiryStep(
    maxWidthDp: Int = 660,
    gap: Int = 14,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 36.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = maxWidthDp.dp)
                .fillMaxWidth()
                .focusGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap.dp),
            content = content,
        )
    }
}

// ---- Language (names and Voima's hello do the work: the player may not read the language it opens in) -------------

/** [pickedFocus] is on the chosen card: where the first push of a direction puts the focus after a touch. */
@Composable
internal fun LanguageStep(undo: StepUndo, dualScreenLive: Boolean, pickedFocus: FocusRequester): StepActions {
    val ctx = LocalContext.current
    var picked by remember { mutableStateOf(AppLanguage.picked(ctx)) }
    val inEffect by Words.language.collectAsState()
    val shown = AppLanguage.shown(inEffect)

    fun pick(language: AppLanguage) {
        undo.before {
            val app = ctx.applicationContext
            val was = AppLanguage.picked(app);
            { AppLanguage.pick(app, was) }
        }
        picked = language
        AppLanguage.pick(ctx, language)
    }

    AiryStep(maxWidthDp = 700) {
        if (!dualScreenLive) SealSpeech(SealMood.WORLDLY, shown.hello, size = 84.dp)
        Txt(str(R.string.language), style = VoimaType.Title.copy(fontSize = 27.sp, lineHeight = 32.sp))
        val languages = AppLanguage.entries
        val perRow = if (compactWidth()) 2 else if (languages.size > 6) 4 else 3
        FocusStrip(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                languages.chunked(perRow).forEach { row ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { language ->
                            val focus = if (language == picked) Modifier.focusRequester(pickedFocus) else Modifier
                            LanguageCard(language, language == picked, focus.weight(1f).fillMaxHeight()) { pick(language) }
                        }
                        repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    return StepActions()
}

@Composable
private fun LanguageCard(language: AppLanguage, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .semantics { this.selected = selected }
            .focusClick(PickShape, role = Role.RadioButton, selected = selected, onClick = onClick)
            .background(Voima.Raised, PickShape)
            .pickBorder(selected)
            .heightIn(min = 88.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Txt(language.label, style = VoimaType.Heading.copy(fontSize = 21.sp, lineHeight = 27.sp, textAlign = TextAlign.Center))
        if (language == AppLanguage.SYSTEM) Txt(AppLanguage.ofSystem(LocalContext.current).label, style = VoimaType.Muted)
    }
}

// ---- Welcome -------------------------------------------------------------------------------------------

@Composable
internal fun WelcomeStep(settings: VoimaSettings, undo: StepUndo, dualScreenLive: Boolean) {
    val app by settings.state.collectAsState()
    AiryStep(maxWidthDp = 580) {
        // With both screens live, Voima waves from Display 4 instead.
        if (!dualScreenLive) SealCompanion(mood = SealMood.WAVING, size = 60.dp)
        Txt(
            str(R.string.welcome_to_voimathor),
            style = VoimaType.Title.copy(fontSize = 32.sp, lineHeight = 38.sp, textAlign = TextAlign.Center),
        )
        Txt(
            str(R.string.set_up_both_screens_now_you_can_change_your),
            style = VoimaType.Body.copy(
                fontSize = 16.sp,
                lineHeight = 23.sp,
                color = Voima.Muted,
                textAlign = TextAlign.Center,
            ),
        )
        if (Thor.isLite()) TestNote(LITE_NOTE) else if (Thor.isDuo()) TestNote(DUO_NOTE)
        Card(modifier = Modifier.fillMaxWidth()) {
            ChoiceRow(str(R.string.app_theme), options = AppTheme.entries, selected = app.appTheme, optionLabel = { it.label }) { theme ->
                undo.before {
                    val before = settings.value.appTheme
                    val restore: () -> Unit = { settings.update { it.copy(appTheme = before) } }
                    restore
                }
                settings.update { it.copy(appTheme = theme) }
            }
        }
        Txt(
            str(R.string.use_the_d_pad_to_move_and_a_to_choose_or, faceButtons().name(FaceButtons.A)),
            style = VoimaType.Muted.copy(textAlign = TextAlign.Center),
        )
    }
}

/** Said before setup changes anything on a device a test build is for. */
@Composable
private fun TestNote(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatusDot(Status.WARN)
        Txt(text, style = VoimaType.Body)
    }
}

internal val DUO_NOTE: String get() = str(R.string.this_is_an_early_test_for_the_duo)
internal val LITE_NOTE: String get() = str(R.string.thor_lite_support_is_experimental_it_has)

/** Setup on anything but the Thor this build is for: this message is the whole app, and nothing has started. */
@Composable
internal fun NotThorStep() {
    val (title, body) = when (Thor.builtFor) {
        ThorModel.LITE -> NOT_LITE_TITLE to NOT_LITE_BODY
        ThorModel.DUO -> str(R.string.this_is_the_test_version_for_the_duo) to str(R.string.this_device_isnt_a_duo_so_nothing_has)
        ThorModel.THOR -> NOT_THOR_TITLE to NOT_THOR_BODY
    }
    Column(Modifier.fillMaxSize().background(Voima.Surface).displayCutoutPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_mark), contentDescription = null, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Txt("Voimathor", style = VoimaType.Heading)
        }
        AiryStep(maxWidthDp = 580) {
            Txt(
                title,
                style = VoimaType.Title.copy(fontSize = 28.sp, lineHeight = 34.sp, textAlign = TextAlign.Center),
            )
            Txt(
                body,
                style = VoimaType.Body.copy(fontSize = 16.sp, lineHeight = 23.sp, color = Voima.Muted, textAlign = TextAlign.Center),
            )
        }
    }
}

internal val NOT_THOR_TITLE: String get() = str(R.string.voimathor_only_works_on_the_ayn_thor)
internal val NOT_THOR_BODY: String get() = str(R.string.this_device_isnt_supported_so_nothing_has)
internal val NOT_LITE_TITLE: String get() = str(R.string.this_is_the_test_version_for_the_thor_lite)
internal val NOT_LITE_BODY: String get() = str(R.string.this_device_isnt_a_thor_lite_so_nothing_has)

// ---- Access (Voima waits on Display 4) -------------------------------------------------------

@Composable
internal fun AccessStep(
    status: Map<Grant, Boolean>,
    dualScreenLive: Boolean,
    firstFocus: FocusRequester? = null,
    onStatus: (Map<Grant, Boolean>) -> Unit,
) {
    val rootReady = status[Grant.PSERVER] == true
    val remaining = REQUIRED.count { status[it] != true }
    val allRequiredReady = remaining == 0
    val intro: @Composable () -> Unit = {
        Txt(str(R.string.permissions), style = VoimaType.Title.copy(fontSize = 24.sp, lineHeight = 30.sp))
        val line = when {
            allRequiredReady -> str(R.string.all_good_ready_when_you_are)
            !rootReady -> str(R.string.im_waiting_for_root_if_its_stuck_restart)
            remaining == 1 -> str(R.string.almost_there_grant_all_includes_usage)
            remaining < REQUIRED.size - 1 -> str(R.string.thanks_grant_all_includes_usage_access_and)
            else -> str(R.string.need_a_hand_grant_all_includes_usage_access)
        }
        if (dualScreenLive) Txt(line, style = VoimaType.Body)
        else SealSpeech(if (allRequiredReady) SealMood.CHEERING else SealMood.PATIENT, line, size = 52.dp)
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        if (compactWidth()) {
            intro()
            Card { AccessRows(status, REQUIRED, !allRequiredReady, firstFocus, onStatus) }
        } else {
            val parentEdges = LocalAreaEdges.current
            val leftCol = rememberFocusArea()
            val rightCol = rememberFocusArea()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                FocusArea(
                    handle = leftCol,
                    edges = parentEdges.copy(right = FocusAreaTarget.Area(rightCol)),
                    modifier = Modifier.weight(1f),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        intro()
                        Card { AccessRows(status, REQUIRED.take(2), !allRequiredReady, firstFocus, onStatus) }
                    }
                }
                FocusArea(
                    handle = rightCol,
                    edges = parentEdges.copy(left = FocusAreaTarget.Area(leftCol)),
                    modifier = Modifier.weight(1f),
                ) {
                    Card {
                        AccessRows(status, REQUIRED.drop(2), summary = false, onStatus = onStatus)
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelStepHeading(title: String, mood: SealMood, line: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Txt(title, style = VoimaType.Title.copy(fontSize = 25.sp, lineHeight = 30.sp))
        if (!compactWidth()) SealSpeech(mood, line)
    }
}

// ---- Meet Your Panel (Real 1:1 panel live on Display 4!) -----------------------------------------------

@Composable
internal fun MeetPanelStep(
    undo: StepUndo,
    dualScreenLive: Boolean,
    replaceStock: Boolean,
    onReplaceStock: (Boolean) -> Unit,
): StepActions {
    val ctx = LocalContext.current
    val prefs = remember(ctx) { PanelRuntime.get(ctx).prefs }
    var island by remember { mutableStateOf(prefs.getBoolean(MediaAccess.ENABLED, false)) }
    val otherPanel = remember { Conflict.PANEL.installed(ctx) }
    // The panel is on the bottom screen already, so a press changes little there and Voima says it was the right button.
    val presses = PanelRuntime.get(ctx).aynPressesInSetup
    var aynPressed by remember { mutableStateOf(false) }
    LaunchedEffect(presses) {
        presses.drop(1).collectLatest {
            aynPressed = true
            delay(AYN_ANSWER_MS)
            aynPressed = false
        }
    }

    // The media island is off until asked for and needs notification access, so setup offers it once, here.
    fun setIsland(v: Boolean) {
        undo.before {
            val was = prefs.getBoolean(MediaAccess.ENABLED, false)
            val restore: () -> Unit = { prefs.putBoolean(MediaAccess.ENABLED, was) }
            restore
        }
        prefs.putBoolean(MediaAccess.ENABLED, v)
        island = v
        if (v && !MediaAccess.granted(ctx)) openMediaAccess(ctx)
    }

    AiryStep(maxWidthDp = 760) {
        PanelStepHeading(
            str(R.string.your_bottom_panel),
            if (aynPressed) SealMood.CHEERING else if (island) SealMood.PROUD else SealMood.PEEKING,
            when {
                aynPressed -> str(R.string.thats_the_one)
                island -> str(R.string.what_are_we_listening_to)
                !replaceStock -> str(R.string.keeping_the_stock_panel_got_it)
                dualScreenLive -> str(R.string.psst_try_the_panel_down_below)
                else -> str(R.string.want_music_controls_up_top)
            },
        )
        val rows: @Composable (Modifier) -> Unit = { m ->
            Card(modifier = m) {
                ToggleRow(
                    str(R.string.use_voimathor_for_the_ayn_button),
                    replaceStock,
                    when {
                        !replaceStock -> str(R.string.the_ayn_button_opens_the_stock_panel)
                        otherPanel -> str(R.string.another_bottom_screen_app_is_installed_let)
                        else -> str(R.string.pick_what_hold_and_press_twice_do_later)
                    },
                    onChange = onReplaceStock,
                )
                ToggleRow(
                    str(R.string.music_controls_on_the_panel),
                    island,
                    str(R.string.shows_whats_playing_at_the_top_of_the_panel),
                ) { setIsland(it) }
            }
        }
        if (compactWidth()) {
            rows(Modifier.fillMaxWidth())
            IslandPreview()
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                rows(Modifier.weight(1f))
                IslandPreview()
            }
        }
    }
    return StepActions()
}

/** How long Voima talks about a press of the AYN button. */
private const val AYN_ANSWER_MS = 2_500L

/** The panel's top with the media island open on a sample track: what Music controls turns on. */
@Composable
private fun IslandPreview() {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PanelPreview(width = 260.dp, island = true, height = 174.dp)
        Txt(str(R.string.while_music_plays), style = VoimaType.Muted)
    }
}

// ---- Pick a look (panel style and theme; Display 4 shows the live panel) ----------------

@Composable
internal fun PickLookStep(undo: StepUndo, dualScreenLive: Boolean): StepActions {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val rev by runtime.prefs.revision.collectAsState()
    val themeId = remember(rev) { runtime.themeId }
    val style = remember(rev) { runtime.panelStyle }
    val accent = remember(rev) { runtime.customAccentArgb }

    var pick by remember { mutableStateOf<String?>(null) }

    fun captureUndo() {
        undo.before {
            val wasTheme = runtime.themeId
            val wasStyle = runtime.panelStyle
            val restore: () -> Unit = {
                runtime.themeId = wasTheme
                runtime.panelStyle = wasStyle
            }
            restore
        }
    }

    val choices: @Composable () -> Unit = {
        PanelStylePicker(style) {
            captureUndo()
            runtime.panelStyle = it
            pick = it.title
        }
        ThemeStrip(themeId, accent, runtime.customThemeColors) {
            captureUndo()
            runtime.themeId = it
            pick = PanelThemes.name(it)
        }
    }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 800.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PanelStepHeading(
                str(R.string.pick_a_look),
                if (pick == null) SealMood.PEEKING else SealMood.PROUD,
                pick?.let { str(R.string.x_how_do_i_look, it) } ?: str(R.string.which_one_suits_me),
            )
            if (dualScreenLive || compactWidth()) {
                choices()
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    PanelPreview(width = 230.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) { choices() }
                }
            }
            Txt(
                str(R.string.change_fonts_colours_wallpaper_and_idle),
                style = VoimaType.Muted.copy(textAlign = TextAlign.Center),
            )
        }
    }
    return StepActions()
}

@Composable
internal fun CustomizeTilesStep(
    undo: StepUndo,
    dualScreenLive: Boolean,
    onOpenTileEditor: () -> Unit,
): StepActions {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val panel = remember(ctx) { PanelSettings(ctx) }
    val snap = panel.snapshot()
    val tiles = remember(snap) { QuickToggleModel(snap).activeKeys }
    val layout by runtime.layout.collectAsState()

    var pick by rememberSaveable { mutableStateOf<String?>(null) }

    fun captureUndo() = undo.before {
        val savedTiles = runtime.getTileOrderState()
        val savedLayout = runtime.layout.value
        {
            runtime.restoreTiles(savedTiles)
            runtime.setLayout(savedLayout)
        }
    }

    // The panel's own Edit button leads to the same editor.
    val edit by rememberUpdatedState { captureUndo(); pick = null; onOpenTileEditor() }
    if (dualScreenLive) DisposableEffect(runtime) {
        runtime.onEditInSetup = { edit() }
        onDispose { runtime.onEditInSetup = null }
    }

    AiryStep(maxWidthDp = 640, gap = 10) {
        PanelStepHeading(
            str(R.string.your_panel),
            if (undo.changed) SealMood.PROUD else SealMood.PEEKING,
            pick?.let { str(R.string.x_how_do_i_look, PanelPreset.valueOf(it).title) }
                ?: if (undo.changed) str(R.string.back_from_the_editor_love_the_layout)
                else if (dualScreenLive && runtime.showEditButton) str(R.string.tap_edit_below_and_drag_things_around) else str(R.string.what_do_you_reach_for_first),
        )
        FocusStrip {
            Row(Modifier.widthIn(max = 540.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                PanelPreset.entries.forEach { preset ->
                    LayoutCard(preset, Modifier.weight(1f), picked = preset.over(layout) == layout) {
                        captureUndo()
                        runtime.setLayout(preset.over(layout))
                        pick = preset.name
                    }
                }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            NavRow(
                str(R.string.edit_panel),
                str(R.string.drag_its_parts_and_tiles_where_you_want_them),
                value = plural(R.plurals.tiles_chosen, tiles.size),
                onClick = edit,
            )
        }
        if (PanelTile.entries.any { it.key in tiles && it.supportsLongPress }) {
            Txt(str(R.string.hold_a_tile_to_open_its_settings_if_it_has), style = VoimaType.Muted.copy(textAlign = TextAlign.Center))
        }
    }

    return StepActions()
}

// ---- Use both screens (the keyboard, and the launcher Swap leaves alone; Display 4 shows the real panel) ----------

/** Everything the step can change. Putting the text field setting back also gives the player's own keyboard back. */
private fun StepUndo.beforeBothScreens(runtime: PanelRuntime) = before {
    val tiles = runtime.getTileOrderState()
    val textFields = runtime.keyboardForTextFields
    val stay = runtime.swapStayApps
    {
        runtime.restoreTiles(tiles)
        runtime.keyboardForTextFields = textFields
        runtime.swapStayApps = stay
    }
}

@Composable
internal fun BothScreensStep(undo: StepUndo, replaceStock: Boolean, onPickApps: () -> Unit): StepActions {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val panel = remember(ctx) { PanelSettings(ctx) }
    val snap = panel.snapshot()
    val layout by runtime.layout.collectAsState()
    val keyboard = PanelTile.KEYBOARD.key in QuickToggleModel(snap).activeKeys
    val hadKeyboard = remember { keyboard }
    var added by remember { mutableStateOf(false) }
    LaunchedEffect(added) {
        if (!added) return@LaunchedEffect
        val pages = runtime.uiState.mapNotNull { it.tilePages }.first { pages -> pages.any { PanelTile.KEYBOARD.key in it } }
        runtime.requestQuickTogglePage(pages.indexOfFirst { PanelTile.KEYBOARD.key in it })
    }

    AiryStep(maxWidthDp = 760, gap = 10) {
        PanelStepHeading(
            str(R.string.use_both_screens),
            if (keyboard) SealMood.CHEERING else SealMood.PEEKING,
            if (keyboard) str(R.string.tap_tap_tap_typing_with_flippers) else str(R.string.two_screens_two_flippers),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Card(Modifier.weight(1f)) {
                ToggleRow(str(R.string.keyboard_tile), keyboard, str(R.string.type_on_the_bottom_screen_or_use_it_as_a)) { on ->
                    undo.beforeBothScreens(runtime)
                    // One that was here keeps its place.
                    if (on && !hadKeyboard) runtime.addTileLast(PanelTile.KEYBOARD.key) else runtime.setTileEnabled(PanelTile.KEYBOARD.key, on)
                    added = on
                }
                val canUseKeyboard = !Thor.has(Feature.STOCK_TAKEOVER) || replaceStock
                // With Type hidden under Bottom screen > Keyboard, this switch would do nothing.
                if (KeyboardMode.TYPE in snap.keyboardModes) {
                    ToggleRow(
                        str(R.string.use_it_for_every_text_field),
                        snap.keyboardForTextFields,
                        if (canUseKeyboard) str(R.string.in_place_of_androids_keyboard) else str(R.string.use_this_panel_for_the_ayn_button_first),
                        enabled = canUseKeyboard,
                    ) {
                        undo.beforeBothScreens(runtime)
                        runtime.keyboardForTextFields = it
                    }
                }
                if (swapOnPanel(snap, layout)) {
                    NavRow(
                        str(R.string.keep_your_game_launcher_in_place),
                        str(R.string.when_you_swap_screens),
                        value = if (snap.swapStayApps.isEmpty()) str(R.string.choose) else stayingSummary(snap.swapStayApps),
                        onClick = onPickApps,
                    )
                }
            }
            if (!compactWidth()) KeyboardPicture()
        }
    }
    return StepActions()
}

/**
 * The keyboard as it opens on the bottom screen, in its own colours. Drawing it takes longer than a frame, so that is
 * done away from the main thread, and its place is there from the start.
 */
@Composable
private fun KeyboardPicture() {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val width = with(LocalDensity.current) { 250.dp.roundToPx() }
    val picture by produceState<ImageBitmap?>(null, runtime, width) {
        val ui = runtime.uiState.value
        value = withContext(Dispatchers.Default) {
            keyboardPicture(ctx, keyboardLook(ctx, ui, runtime.keyboardColours), width, runtime.keyboardLayout, runtime.keyboardPlace).asImageBitmap()
        }
    }
    Box(Modifier.width(250.dp).aspectRatio(KeyboardLayouts.WIDTH / KeyboardLayouts.HEIGHT)) {
        picture?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))) }
    }
}

/** The apps Swap Screens leaves where they are, over the whole screen like Edit panel. */
@Composable
internal fun StayingAppsPage(panel: PanelSettings, s: PanelSettingsSnapshot, undo: StepUndo, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val header = rememberFocusArea()
    val body = rememberFocusArea()
    LaunchedEffect(Unit) { header.focus() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FocusArea(handle = header, edges = AreaEdges(down = FocusAreaTarget.Area(body))) {
            SubPageTitle(str(R.string.use_both_screens), str(R.string.swap_screens), onClose)
        }
        FocusArea(handle = body, edges = AreaEdges(up = FocusAreaTarget.Area(header))) {
            SwapScreensContent(rememberInstalledApps(), s.swapStayApps) { stay ->
                undo.beforeBothScreens(panel.runtime)
                panel.write { swapStayApps = stay }
            }
        }
    }
}

// ---- Power and fan (the power mode and four fan profiles; Display 4 shows the real panel, whose Fan tile follows) --------

private data class CoolingOption(
    val mode: FanMode,
    val title: String,
    val blurb: String,
)

private val COOLING_OPTIONS get() = listOf(
    CoolingOption(FanMode.AUTO, str(R.string.auto), str(R.string.follows_what_you_play_cool_without_the_noise)),
    CoolingOption(FanMode.QUIET, str(R.string.quiet), str(R.string.low_noise_for_indies_retro_games_and_menus)),
    CoolingOption(FanMode.BALANCED, str(R.string.balanced), str(R.string.steady_airflow_for_everyday_games)),
    CoolingOption(FanMode.PERFORMANCE, str(R.string.performance), str(R.string.the_most_cooling_for_heavy_games)),
)

@Composable
internal fun CoolingStep(undo: StepUndo, firstRun: Boolean, panelPage: Int? = null, isCurrent: Boolean = true): StepActions {
    val ctx = LocalContext.current
    val core = remember { VoimaPower.of(ctx) }
    val st by core.state.collectAsStateWithLifecycle()

    fun change(apply: () -> Unit) {
        undo.before {
            val was = core.state.value.settings
            {
                core.setMode(was.mode)
                // The panel's own speed is a mode and a number. Setting the number picks it, so the mode comes last.
                core.setFanSlider(was.fanSlider)
                if (was.fanMode != FanMode.CUSTOM || !was.fanSliderOn) core.setFanMode(was.fanMode)
            }
        }
        apply()
    }

    // A first setup starts on Auto; Skip restores null. Later on, null is the player's own pick: Thor's own.
    LaunchedEffect(Unit) {
        VoimaPower.startForSetup(ctx)
        if (firstRun && core.state.value.settings.fanMode == null) {
            change { core.setFanMode(FanMode.AUTO) }
        }
    }

    val activeFan = st.settings.fanMode ?: FanMode.AUTO.takeIf { firstRun }
    if (panelPage != null) {
        val runtime = remember(ctx) { PanelRuntime.get(ctx) }
        // The panel changes the settings itself, so what Skip puts back is noted before the player gets there.
        LaunchedEffect(Unit) { change {} }
        DisposableEffect(isCurrent, panelPage) {
            if (isCurrent) runtime.showForSetupStep(panelPage)
            onDispose { if (isCurrent) runtime.showForSetupStep(null) }
        }
        val found = remember { st.settings.mode to activeFan }
        PowerOnPanel(st.settings, activeFan, firstRun, touched = found != st.settings.mode to activeFan)
        return StepActions()
    }
    AiryStep(maxWidthDp = 700, gap = 6) {
        PanelStepHeading(
            str(R.string.power_and_fan),
            SealMood.BREEZY,
            breezeLine(activeFan),
        )
        // With Manage power off the Thor's own modes apply, and a pick here would do nothing.
        if (st.settings.manage) {
            Card(Modifier.fillMaxWidth()) {
                ModePicker(
                    st.settings, advanced = false,
                    titled = { strip -> SettingRow(str(R.string.power_mode), if (firstRun) str(R.string.auto_is_on_unless_you_pick_another) else null) { strip() } },
                ) { change { core.setMode(it) } }
            }
        }
        Txt(str(R.string.fan), Modifier.fillMaxWidth().padding(start = 16.dp), style = VoimaType.Label)
        FocusStrip(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                COOLING_OPTIONS.chunked(2).forEach { pair ->
                    // Cards in a row share their height, so the grid stays even whatever the text wraps to.
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { opt ->
                            CoolingCard(opt, selected = activeFan == opt.mode, Modifier.weight(1f).fillMaxHeight()) {
                                change { core.setFanMode(opt.mode) }
                            }
                        }
                    }
                }
            }
        }
    }
    return StepActions()
}

private fun breezeLine(fan: FanMode?): String = when (fan) {
    FanMode.QUIET -> str(R.string.shh_i_can_hear_my_whiskers)
    FanMode.PERFORMANCE -> str(R.string.whoosh_there_go_my_whiskers)
    FanMode.BALANCED -> str(R.string.a_steady_breeze_just_right)
    FanMode.AUTO -> str(R.string.ill_take_a_breeze_when_it_gets_warm)
    else -> str(R.string.how_does_the_breeze_feel)
}

/** Power and fan with both screens on: the player picks on the panel, where the two lit tiles are, and this shows the result. */
@Composable
private fun PowerOnPanel(s: PowerSettings, fan: FanMode?, firstRun: Boolean, touched: Boolean) {
    AiryStep(maxWidthDp = 520) {
        PanelStepHeading(str(R.string.power_and_fan), SealMood.BREEZY, if (touched) breezeLine(fan) else str(R.string.tap_the_two_lit_tiles_below))
        Card(Modifier.fillMaxWidth()) {
            SettingRow(str(R.string.power_mode), if (firstRun && !touched) str(R.string.auto_is_on_unless_you_pick_another) else null) {
                PickedOnPanel(Banner.modeName(s.mode))
            }
            SettingRow(str(R.string.fan), COOLING_OPTIONS.firstOrNull { it.mode == fan }?.blurb) {
                PickedOnPanel(fan?.let(PanelDelegate::fanName) ?: THORS_OWN)
            }
        }
    }
}

@Composable
private fun PickedOnPanel(name: String) {
    Box(Modifier.background(Voima.Accent.copy(alpha = 0.14f), ChipShape).padding(horizontal = 16.dp, vertical = 6.dp)) {
        AnimatedContent(name, label = "picked_on_panel") { Txt(it, style = VoimaType.BodyStrong.copy(color = Voima.Accent)) }
    }
}

/** A fan profile as a picker card, the same as Pick a look's: an accent border marks the pick. */
@Composable
private fun CoolingCard(option: CoolingOption, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .semantics { this.selected = selected }
            .focusClick(PickShape, role = Role.RadioButton, selected = selected, onClick = onClick)
            .background(Voima.Raised, PickShape)
            .pickBorder(selected)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(option.title, style = VoimaType.RowTitle)
            if (option.mode == FanMode.AUTO) RecommendedBadge()
        }
        Txt(option.blurb, style = VoimaType.Muted)
    }
}

@Composable
private fun RecommendedBadge() {
    Box(Modifier.background(Voima.Accent.copy(alpha = 0.14f), ChipShape).padding(horizontal = 10.dp, vertical = 2.dp)) {
        Txt(str(R.string.recommended), style = VoimaType.Label.copy(color = Voima.Accent))
    }
}

// ---- Stick Lights (conditional: Thor only; Display 4 shows glowing sticks + glowing seal) --------------

internal val THORS_OWN: String get() = str(R.string.thors_own)

/** The built-in presets the step offers after the owner's own; Breathe and Temperature are left to the page. */
private val STEP_BUILT_INS = listOf("thor_blue", "ice", "ember", "white", "rainbow", "battery").map { "builtin:$it" }
private const val STEP_CHIPS = 8

/** The presets the step offers after "Thor's own": the owner's first, then the built-ins, 8 chips in all. */
internal fun stepPresets(all: List<Preset>): List<Preset> = all.filter { !it.builtIn || it.id in STEP_BUILT_INS }.take(STEP_CHIPS - 1)

/** The chip the step shows selected, as Finish lists it. */
internal fun lightsChoice(s: LightsState): String = if (!s.manage) THORS_OWN else s.selected?.name ?: str(R.string.custom)

/** What the step found when it opened: whether the sticks were lit, and the colours the Thor shows on its own. */
private class LightsFound(val sticksOn: Boolean, val own: StickPair?)

/**
 * Stick lights setup: a preset chip turns Manage lights on and plays its look live on the physical sticks,
 * "Thor's own" turns it off and hands back. Display 4 shows glowing dual sticks + our little seal bathed
 * in the live colors. Skip puts back everything the step touched.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LightsStep(
    undo: StepUndo,
    dualScreenLive: Boolean = false,
    stepIndex: Int = 0,
    stepCount: Int = 10,
): StepActions {
    val ctx = LocalContext.current
    val lights = remember { VoimaLights.of(ctx) }
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val s by lights.state.collectAsStateWithLifecycle()
    var found by remember { mutableStateOf<LightsFound?>(null) }
    LaunchedEffect(Unit) {
        found = suspendCancellableCoroutine { c -> lights.refresh { st, own -> c.resume(LightsFound(st.sticksOn, StickPair.parse(own))) } }
    }

    fun change(apply: () -> Unit) {
        undo.before {
            val was = lights.state.value
            { lights.restore(was) }
        }
        VoimaLights.startForSetup(ctx)
        apply()
    }

    val own = found?.own ?: StickPair.parse(s.hardware.colour)
    val presets = stepPresets(s.presets)
    val selected = s.selected
    val lead = if (s.manage && presets.none { it.id == selected?.id }) selected?.name ?: str(R.string.custom) else null

    val batteryPercent = rememberBattery().first
    val shown = if (s.look.effect.usesColours) {
        s.look.colours
    } else {
        // One still picture. As if charging, because a low battery off the charger breathes and starts almost dark.
        Effects.frame(s.look, previewInputs(batteryPercent, charging = true), 0)
    }
    val activePair = if (s.manage) shown else own ?: shown
    val leftArgb = Color(activePair.left.r, activePair.left.g, activePair.left.b).toArgb()
    val rightArgb = Color(activePair.right.r, activePair.right.g, activePair.right.b).toArgb()

    LaunchedEffect(leftArgb, rightArgb, s.brightness) { SealStage.sky = skyFrom(Color(leftArgb), Color(rightArgb), s.brightness / 100f) }

    LifecycleStartEffect(dualScreenLive, leftArgb, rightArgb, s.brightness, s.manage, selected?.name) {
        if (dualScreenLive) {
            runtime.setSetupCompanion(
                SetupCompanionState(
                    active = true,
                    kind = SetupCompanionKind.LIGHTS,
                    stepIndex = stepIndex,
                    stepCount = stepCount,
                    stickLeftArgb = leftArgb,
                    stickRightArgb = rightArgb,
                    stickBrightness = s.brightness / 100f,
                    stickLabel = lightsChoice(s),
                ),
            )
        }
        onStopOrDispose {}
    }

    AiryStep(maxWidthDp = 700) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(
                str(R.string.stick_lights_2),
                style = VoimaType.Title.copy(fontSize = 27.sp, lineHeight = 32.sp, textAlign = TextAlign.Center),
            )
            Txt(str(R.string.your_sticks_change_as_you_pick), style = VoimaType.Muted.copy(textAlign = TextAlign.Center))
            s.problem?.let { Txt(it, style = VoimaType.Muted.copy(color = Voima.Error), maxLines = 1) }
        }

        FocusFlowRow(
            modifier = Modifier.padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            // The check makes a chip wider, and picking one must not push another onto the next row.
            maxItemsInEachRow = 4,
        ) {
            if (lead != null) PresetChip(lead, s.look, selected = true) {}
            presets.forEach { p ->
                key(p.id) {
                    PresetChip(p.name, p.look, selected = p.id == selected?.id && s.manage) {
                        change { lights.pick(p.id) }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            // Only when the sticks were off at the start, so a pick is never invisible; it never comes or goes mid-step.
            if (found?.sticksOn == false) ToggleRow(str(R.string.sticks), s.sticksOn) { v -> change { lights.setSticks(v) } }
            BrightnessSlider(s.brightness) { change { lights.setBrightness(it) } }
        }
    }
    return StepActions()
}

// ---- Replay & screenshots (instant replay on/off and the Screenshot tile target) ----------------------

@Composable
internal fun ReplayStep(
    undo: StepUndo,
    suggestReplay: Boolean,
    dualScreenLive: Boolean,
    stepIndex: Int,
    stepCount: Int,
): StepActions {
    val ctx = LocalContext.current
    val settings = ReplaySettings.get(ctx)
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val prefs by settings.state.collectAsState()
    val rev by runtime.prefs.revision.collectAsState()
    val shotTarget = remember(rev) { ScreenshotTarget.fromValue(runtime.screenshotTargetMode) }

    fun pickShotTarget(t: ScreenshotTarget) {
        undo.before {
            val was = runtime.screenshotTargetMode
            { runtime.screenshotTargetMode = was }
        }
        runtime.screenshotTargetMode = t.value
    }

    // Saved until Continue, so a new text size or language doesn't suggest again what the player just switched off.
    var enabled by rememberSaveable { mutableStateOf(suggestReplay || prefs.enabled) }
    LifecycleStartEffect(dualScreenLive, enabled, prefs.length) {
        if (dualScreenLive) {
            runtime.setSetupCompanion(
                SetupCompanionState(
                    active = true,
                    kind = SetupCompanionKind.REPLAY,
                    stepIndex = stepIndex,
                    stepCount = stepCount,
                    replayEnabled = enabled,
                    replayLengthLabel = prefs.length.label,
                ),
            )
        }
        onStopOrDispose {}
    }

    AiryStep(maxWidthDp = 620) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!dualScreenLive) SealCompanion(mood = SealMood.PLAYFUL, size = 60.dp)
            Txt(
                str(R.string.replay_screenshots),
                style = VoimaType.Title.copy(fontSize = 27.sp, lineHeight = 32.sp, textAlign = TextAlign.Center),
            )
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            ToggleRow(
                str(R.string.instant_replay_2),
                enabled,
                str(R.string.save_the_last_x_to_your_gallery_replay_may, prefs.length.label),
            ) { enabled = it }
            ChoiceRow(
                str(R.string.screenshot_captures),
                null,
                ScreenshotTarget.entries,
                shotTarget,
                ::screenshotTargetLabel,
            ) { pickShotTarget(it) }
        }
        Txt(
            str(R.string.choose_always_or_games_only_clip_length),
            style = VoimaType.Muted.copy(textAlign = TextAlign.Center),
        )
    }
    return StepActions(if (enabled && !prefs.enabled) str(R.string.turn_on_instant_replay) else str(R.string.t_continue)) {
        settings.update { it.copy(enabled = enabled) }
    }
}

// ---- While your Thor sleeps ---------------------------------------------------------------------------------------------

@Composable
internal fun SleepStep(
    firstRun: Boolean,
    dualScreenLive: Boolean,
    stepIndex: Int,
    stepCount: Int,
): StepActions {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val original = remember { VoimaSleep.settings(ctx).value }
    // Stage the offer until Continue. Skip and Back must never write the suggested defaults.
    var sleep by rememberSaveable {
        val fresh = firstRun && !VoimaSleep.hasSavedSettings(ctx)
        mutableStateOf(
            if (fresh) original.copy(enabled = true) else original,
        )
    }

    LifecycleStartEffect(dualScreenLive, sleep.enabled) {
        if (dualScreenLive) {
            runtime.setSetupCompanion(
                SetupCompanionState(
                    active = true,
                    kind = SetupCompanionKind.SLEEP,
                    stepIndex = stepIndex,
                    stepCount = stepCount,
                    sleepEnabled = sleep.enabled,
                ),
            )
        }
        onStopOrDispose {}
    }

    val basics: @Composable () -> Unit = {
        Card(modifier = Modifier.fillMaxWidth()) {
            ToggleRow(str(R.string.manage_sleep), sleep.enabled) { sleep = sleep.copy(enabled = it) }
            ToggleRow(str(R.string.turn_off_wi_fi), sleep.wifiOff, enabled = sleep.enabled) { sleep = sleep.copy(wifiOff = it) }
            ToggleRow(str(R.string.turn_off_bluetooth), sleep.bluetoothOff, enabled = sleep.enabled) { sleep = sleep.copy(bluetoothOff = it) }
            ToggleRow(str(R.string.turn_off_location), sleep.locationOff, enabled = sleep.enabled) { sleep = sleep.copy(locationOff = it) }
        }
    }
    val power: @Composable ColumnScope.() -> Unit = {
        Card(modifier = Modifier.fillMaxWidth()) {
            ToggleRow(str(R.string.enable_battery_saver), sleep.batterySaverOn, enabled = sleep.enabled) { sleep = sleep.copy(batterySaverOn = it) }
            ToggleRow(
                str(R.string.keep_apps_from_waking_it), sleep.deepDoze, str(R.string.messages_and_downloads_wait_until_you_wake_it), enabled = sleep.enabled,
            ) { sleep = sleep.copy(deepDoze = it) }
            ToggleRow(
                str(R.string.pause_the_game), sleep.pauseGame, str(R.string.some_games_may_have_trouble_resuming), enabled = sleep.enabled,
            ) { sleep = sleep.copy(pauseGame = it) }
        }
        Txt(
            str(R.string.lid_guard_schedules_apps_to_pause_and),
            style = VoimaType.Muted.copy(textAlign = TextAlign.Center),
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 780.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Txt(str(R.string.sleep_lid), style = VoimaType.Title.copy(fontSize = 26.sp, lineHeight = 30.sp))
            if (compactWidth()) {
                basics()
                power()
            } else {
                val parentEdges = LocalAreaEdges.current
                val leftCol = rememberFocusArea()
                val rightCol = rememberFocusArea()
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    FocusArea(
                        handle = leftCol,
                        edges = parentEdges.copy(right = FocusAreaTarget.Area(rightCol)),
                        modifier = Modifier.weight(1f),
                    ) { basics() }
                    FocusArea(
                        handle = rightCol,
                        edges = parentEdges.copy(left = FocusAreaTarget.Area(leftCol)),
                        modifier = Modifier.weight(1f),
                    ) { Column(verticalArrangement = Arrangement.spacedBy(6.dp), content = power) }
                }
            }
        }
    }
    return StepActions(if (sleep.enabled && !original.enabled) str(R.string.turn_on_sleep) else str(R.string.t_continue)) {
        VoimaSleep.applySetup(ctx, sleep)
    }
}

// ---- You're All Set! (Warm send-off, Display 4 shows cheering seal) -----------------------------------

private data class ShortcutHint(val badge: String, val label: String)

@Composable
internal fun FinishStep(
    replaceStock: Boolean,
    dualScreenLive: Boolean,
    stepIndex: Int,
    stepCount: Int,
) {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    // Another bottom-screen app may stay: the AYN button step says so at its switch. Better speakers isn't in setup.
    val conflicts = remember { Conflict.installed(ctx) - Conflict.PANEL - Conflict.SOUND }
    val shortcuts = remember(replaceStock, LocalLanguage.current) {
        buildList {
            if (!Thor.has(Feature.STOCK_TAKEOVER)) add(ShortcutHint(str(R.string.home_2), str(R.string.open_the_panel)))
            else if (!replaceStock) add(ShortcutHint(str(R.string.tap_ayn), str(R.string.open_the_stock_panel)))
            if (replaceStock) runtime.hwPressAction?.let { add(ShortcutHint(str(R.string.tap_ayn), pickLabel(ctx, it))) }
            if (replaceStock) runtime.hwDoublePressAction?.let { add(ShortcutHint(str(R.string.press_ayn_twice), pickLabel(ctx, it))) }
            if (replaceStock) runtime.hwHoldAction?.let { add(ShortcutHint(str(R.string.hold_ayn), pickLabel(ctx, it))) }
            if (PanelTile.KEYBOARD.key in runtime.getTileOrderState().enabledKeys()) {
                add(ShortcutHint(str(R.string.keyboard_tile), str(R.string.keyboard_and_touchpad)))
            } else if (replaceStock && runtime.keyboardTakesTextFields) {
                add(ShortcutHint(str(R.string.tap_a_text_field), str(R.string.type_on_the_bottom_screen)))
            }
            if (PanelPart.FPS in runtime.layout.value && Thor.has(Feature.REFRESH_RATE)) add(ShortcutHint(str(R.string.tap_fps_card), str(R.string.switch_60_120_hz)))
            add(ShortcutHint(str(R.string.bottom_screen), str(R.string.edit_the_panel_and_its_theme)))
        }
    }

    LifecycleStartEffect(dualScreenLive) {
        if (dualScreenLive) {
            runtime.setSetupCompanion(
                SetupCompanionState(
                    active = true,
                    kind = SetupCompanionKind.FINISH,
                    stepIndex = stepIndex,
                    stepCount = stepCount,
                ),
            )
        }
        onStopOrDispose {}
    }

    AiryStep(maxWidthDp = 700) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!dualScreenLive) SealCompanion(mood = SealMood.CHEERING, size = 68.dp)
            Txt(
                str(R.string.youre_all_set),
                style = VoimaType.Title.copy(fontSize = 28.sp, lineHeight = 34.sp, textAlign = TextAlign.Center),
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // One column on the narrow bottom screen so no hint gets cut off.
            shortcuts.chunked(if (compactWidth()) 1 else 2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    pair.forEach { item ->
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .background(Voima.Raised, RoundedCornerShape(18.dp))
                                .border(1.dp, Voima.Border.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                                .padding(horizontal = 16.dp, vertical = if (compactWidth()) 9.dp else 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .background(Voima.Accent.copy(alpha = 0.14f), ChipShape)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Txt(item.badge, style = VoimaType.Label.copy(color = Voima.Accent))
                            }
                            Txt(item.label, style = VoimaType.Body.copy(fontSize = 14.sp, lineHeight = 18.sp))
                        }
                    }
                    if (pair.size == 1 && !compactWidth()) Spacer(Modifier.weight(1f))
                }
            }
        }
        if (conflicts.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Voima.Raised, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(Status.WARN)
                Spacer(Modifier.width(10.dp))
                Txt(conflictLine(conflicts), style = VoimaType.Muted)
            }
        }
    }
}

/** "Also installed: another power app and another sleep app. Uninstall first, or both change the same settings." */
internal fun conflictLine(conflicts: List<Conflict>): String {
    val names = conflicts.map { it.label }
    val list = if (names.size < 2) listed(names) else str(R.string.x_and_x, listed(names.dropLast(1)), names.last())
    return str(R.string.also_installed_x_uninstall_x_both_would, list)
}
