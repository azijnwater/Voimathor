package fi.voima.thor.ui.setup

import fi.voima.thor.core.Feature
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.ui.unit.Constraints
import fi.voima.thor.ui.Motion
import fi.voima.thor.ui.components.LocalPressSound
import fi.voima.thor.ui.components.PressSounds
import fi.voima.thor.ui.components.RowIcon
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.widthIn
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import fi.voima.thor.R
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.dual.Assistant
import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.model.TileOrderState
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.components.FaceButtons
import fi.voima.thor.ui.components.faceButtons
import fi.voima.thor.panel.service.ThorPanelService
import fi.voima.thor.panel.ui.SETUP_POINTS_AT_EDIT
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.ui.components.MoveKeys
import fi.voima.thor.ui.components.holdsFocus
import fi.voima.thor.ui.NO_SETTINGS_PAGE
import fi.voima.thor.ui.OTHER_ACCESS_GUARDED
import fi.voima.thor.ui.openAccessPage
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.PanelEditorPage
import fi.voima.thor.ui.assistant.canEditOnBothScreens
import fi.voima.thor.ui.assistant.displayMode
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.AreaEdges
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusAreaTarget
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.LocalFocusArea
import fi.voima.thor.ui.components.LocalFocusGrid
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.WithFocusNavigation
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.rememberFocusArea
import fi.voima.thor.ui.openOther
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The tiles Power and fan is picked with. */
internal val POWER_TILE_KEYS = setOf(PanelTile.PERFORMANCE_MODE.key, PanelTile.FAN_CONTROL.key)

/** The tile page on the panel's Settings page that holds both [POWER_TILE_KEYS], or null when there is none. */
internal fun powerTilesPage(panel: ThorPanelUiState): Int? {
    if (panel.layout.pageOf(PanelPart.TILES) != PanelGrid.SETTINGS_PAGE) return null
    return panel.tilePagesShown.indexOfFirst { page -> page.mapTo(mutableSetOf()) { it.tile.key }.containsAll(POWER_TILE_KEYS) }.takeIf { it >= 0 }
}

/** Every calm, single-focus step in order; [SetupWizard] includes only the ones that apply. */
internal enum class Step(@StringRes private val titleRes: Int) {
    LANGUAGE(R.string.language),
    WELCOME(R.string.welcome),
    ACCESS(R.string.access),
    MEET_PANEL(R.string.your_bottom_panel),
    PICK_LOOK(R.string.pick_a_look),
    CUSTOMIZE_TILES(R.string.your_panel_tiles),
    BOTH_SCREENS(R.string.use_both_screens),
    COOLING(R.string.power_and_fan),
    LIGHTS(R.string.stick_lights_2),
    REPLAY(R.string.replay_screenshots),
    SLEEP(R.string.sleep_lid),
    FINISH(R.string.youre_all_set);

    val title: String get() = str(titleRes)
}

/**
 * The tiles of a new panel, on two pages of the standard 4 x 2 grid. They leave out what the rest of that panel already
 * does (60 and 120 Hz on the FPS card, Swap on the Mode page, Tasks on the bar), the keyboard, which setup offers, and
 * technical ones.
 */
internal val STARTER_TILE_KEYS = listOf(
    PanelTile.PERFORMANCE_MODE,
    PanelTile.FAN_CONTROL,
    PanelTile.INSTANT_REPLAY,
    PanelTile.SCREENSHOT,
    PanelTile.AMBIENT_LIGHT,
    PanelTile.CLEAR_MEMORY,
    PanelTile.MIC_MUTE,
    PanelTile.DISPLAYS_OFF,
    PanelTile.WIFI,
    PanelTile.BLUETOOTH,
    PanelTile.DO_NOT_DISTURB,
    PanelTile.KEEP_SCREEN_ON,
).map { it.key }

/**
 * Gives a first run [STARTER_TILE_KEYS] and a calm panel: no download speed and no stick lights slider. A rerun, an update
 * and a saved tile order keep the panel as it is.
 */
internal fun seedStarterPanelIfFresh(ctx: Context, core: VoimaCore, runtime: PanelRuntime): Boolean {
    if (core.settings.value.onboardingDone) return false
    if (runtime.prefs.contains(TileOrder.KEY_ORDER) || runtime.prefs.contains(TileOrder.KEY_DISABLED)) {
        return false
    }
    val offered = Thor.profile.tiles?.map { it.key }
    val starter = offered ?: STARTER_TILE_KEYS
    val starterSet = starter.toSet()
    val rest = PanelTile.defaultOrder.filterNot { it in starterSet }
    Assistant.keepReplayTile(ctx)
    runtime.restoreTiles(
        TileOrderState(
            order = starter + rest,
            disabled = rest.toSet(),
            known = PanelTile.allKeys,
        ),
    )
    runtime.showNetworkSpeed = false
    runtime.showLedBrightnessSlider = false
    return true
}

/**
 * Grants the wizard insists on. Usage access is only a fallback for game detection and Bluetooth only feeds the
 * panel's status icon and tile, so both are optional.
 */
internal val REQUIRED = Grant.entries.filter { it != Grant.USAGE && it != Grant.BLUETOOTH }

/** What finishing setup starts: power, lights, the bottom-screen panel and the first-run panel choices. */
private fun startEverything(ctx: Context, core: VoimaCore, replaceStock: Boolean) {
    fi.voima.thor.power.facade.VoimaPower.start(ctx)
    fi.voima.thor.lights.VoimaLights.start(ctx)
    // Persisted first: Assistant.start's bootstrap reads it and must never freeze stock against the choice.
    PanelRuntime.get(ctx).replaceStockPreferred = replaceStock
    Assistant.start(ctx)
    core.io { PanelRuntime.get(ctx.applicationContext).applyReplaceStock(replaceStock) }
}

/** On a first run the stock panel keeps the AYN button until setup is finished, whatever is picked. */
private fun applyReplaceStock(ctx: Context, replaceStock: Boolean) {
    val runtime = PanelRuntime.get(ctx)
    if (DirectBootOnboarding.isDone(ctx)) runtime.prefs.writeAsync { runtime.applyReplaceStock(replaceStock) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Display 4 shows the live panel or Voima on every step, so no other app is there meanwhile. The panel stays open afterwards. */
@Composable
fun SetupWizard(core: VoimaCore, exit: (() -> Unit)? = null, finished: () -> Unit) {
    // Off a Thor setup goes no further than saying so: no panel, no access checks, no root.
    if (!Thor.supported()) NotThorStep()
    else {
        val ctx = LocalContext.current
        SetupWizard(
            core, { withContext(Dispatchers.IO) { Privileges.status(it) } }, { startEverything(ctx, core, it) }, exit, null,
            intro = exit == null, applyReplaceStock = { applyReplaceStock(ctx, it) }, finished = finished,
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SetupWizard(
    core: VoimaCore,
    readAccess: suspend (Context) -> Map<Grant, Boolean>,
    start: (replaceStock: Boolean) -> Unit,
    exit: (() -> Unit)? = null,
    dualScreenOverride: Boolean? = null,
    intro: Boolean = false,
    /** Gives the AYN button to the panel that was picked; the choice itself is saved already. */
    applyReplaceStock: (Boolean) -> Unit = {},
    initialStep: Step = Step.LANGUAGE,
    finished: () -> Unit,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val displayMode = runtime.displayMode()
    val lifecycleOwner = LocalLifecycleOwner.current
    val sound = rememberSetupSound(view.context.findActivity())
    val presses = remember(sound) {
        PressSounds({ sound.play(SetupSound.Effect.SELECT) }) { on -> sound.play(if (on) SetupSound.Effect.ON else SetupSound.Effect.OFF) }
    }

    // On a fresh first-run install, start the bottom panel with a starter set of everyday tiles. Not a
    // LaunchedEffect: that runs after the effects below, which start the panel, and starting it saves a tile order.
    DisposableEffect(core, runtime) {
        seedStarterPanelIfFresh(ctx, core, runtime)
        onDispose {}
    }

    // Hide native Android status & navigation bars cleanly during setup; restore on exit/dispose.
    fun hideSystemBars() {
        val window = view.context.findActivity()?.window ?: return
        runCatching {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(view) {
        hideSystemBars()
        onDispose {
            val window = view.context.findActivity()?.window ?: return@onDispose
            runCatching {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.show(WindowInsetsCompat.Type.systemBars())
                WindowCompat.setDecorFitsSystemWindows(window, true)
            }
        }
    }

    var suggestReplay by rememberSaveable { mutableStateOf(exit == null) }
    var replaceStock by rememberSaveable { mutableStateOf(runtime.replaceStockPreferred) }
    var stepName by rememberSaveable { mutableStateOf(initialStep.name) }
    var lastIndex by rememberSaveable { mutableIntStateOf(initialStep.ordinal) }
    // Once: not again when Android rebuilds the window for a language.
    var introPlayed by rememberSaveable { mutableStateOf(!intro) }
    val opening = remember { SetupIntro(playing = !introPlayed) }
    // A page of the step's own that covers setup: Edit panel, or the apps Swap Screens leaves alone.
    var pageOpen by rememberSaveable { mutableStateOf(false) }
    val step = runCatching { Step.valueOf(stepName) }.getOrDefault(Step.LANGUAGE)
    if (step != Step.CUSTOMIZE_TILES && step != Step.BOTH_SCREENS && pageOpen) pageOpen = false
    var status by remember { mutableStateOf(Privileges.last) }
    val accessScope = rememberCoroutineScope()
    LifecycleResumeEffect(Unit) {
        val reading = accessScope.launch { status = readAccess(ctx) }
        hideSystemBars()
        onPauseOrDispose { reading.cancel() }
    }
    val accessReady = REQUIRED.all { status[it] == true }
    val steps = remember(step, status) {
        val power = fi.voima.thor.power.facade.VoimaPower.offered(ctx)
        val sleep = !fi.voima.thor.sleep.VoimaSleep.standaloneInstalled(ctx)
        val lights = fi.voima.thor.lights.VoimaLights.of(ctx).state.value.supported
        Step.entries.filter {
            when (it) {
                Step.COOLING -> power
                Step.LIGHTS -> lights
                Step.SLEEP -> sleep && Thor.has(Feature.SLEEP) && !Thor.isDuo()
                Step.MEET_PANEL -> Thor.has(Feature.STOCK_TAKEOVER)
                Step.BOTH_SCREENS -> Thor.has(Feature.KEYBOARD)
                Step.REPLAY -> Thor.has(Feature.REPLAY)
                else -> true
            }
        }
    }
    val index = steps.indexOf(step).coerceAtLeast(0)
    val power = Step.COOLING in steps && accessReady
    val undo = rememberSaveable(step, saver = StepUndo.Saver) { StepUndo() }
    // Later steps show it too, so the wizard holds it and puts it back, not the step's undo.
    val replaceStockBefore = rememberSaveable(step) { replaceStock }
    fun pickReplaceStock(replace: Boolean) {
        replaceStock = replace
        runtime.replaceStockPreferred = replace
        applyReplaceStock(replace)
    }
    fun putBack() {
        undo.undo()
        if (replaceStock != replaceStockBefore) pickReplaceStock(replaceStockBefore)
    }

    val dualScreenLive = dualScreenOverride ?: remember(ctx, displayMode) {
        canEditOnBothScreens(ctx, displayMode)
    }

    fun teardownDisplay4() {
        runtime.setEditing(false)
        runtime.setSetupCompanion(SetupCompanionState(active = false))
    }

    fun ensurePanelServiceStarted() {
        if (!ThorPanelService.isRunning && runtime.onRequestShowForApp == null && dualScreenOverride == null) {
            runCatching { Assistant.start(ctx) }
        }
    }

    fun companionKindFor(s: Step): SetupCompanionKind = when (s) {
        Step.LANGUAGE -> SetupCompanionKind.LANGUAGE
        Step.WELCOME -> SetupCompanionKind.WELCOME
        Step.ACCESS -> SetupCompanionKind.ACCESS
        // Power and fan shows the real panel too: its Performance and Fan tiles follow the picks.
        Step.MEET_PANEL, Step.PICK_LOOK, Step.CUSTOMIZE_TILES, Step.BOTH_SCREENS, Step.COOLING -> SetupCompanionKind.LIVE_PANEL
        Step.LIGHTS -> SetupCompanionKind.LIGHTS
        Step.REPLAY -> SetupCompanionKind.REPLAY
        Step.SLEEP -> SetupCompanionKind.SLEEP
        Step.FINISH -> SetupCompanionKind.FINISH
    }

    val powerPage by remember(runtime) { runtime.uiState.map(::powerTilesPage).distinctUntilChanged() }
        .collectAsState(remember(runtime) { powerTilesPage(runtime.uiState.value) })
    val powerManaged = remember(step) { fi.voima.thor.power.facade.VoimaPower.of(ctx).state.value.settings.manage }
    // Null while the panel can't show both tiles together, or its modes wouldn't be Voimathor's: the step has them itself then.
    val powerOnPanel = powerPage.takeIf { dualScreenLive && powerManaged }

    fun pointAtFor(s: Step): Set<String> = when {
        s == Step.COOLING && powerOnPanel != null -> POWER_TILE_KEYS
        s == Step.CUSTOMIZE_TILES && runtime.showEditButton -> setOf(SETUP_POINTS_AT_EDIT)
        else -> emptySet()
    }

    fun syncDisplay4For(s: Step) {
        if (!dualScreenLive) {
            teardownDisplay4()
            return
        }
        val kind = companionKindFor(s)
        // Preserve live step fields if already on the same kind; otherwise switch smoothly.
        val current = runtime.setupCompanion.value
        val nextState = if (current.active && current.kind == kind) {
            current.copy(stepIndex = index, stepCount = steps.size, pointAt = pointAtFor(s))
        } else {
            SetupCompanionState(
                active = true,
                kind = kind,
                stepIndex = index,
                stepCount = steps.size,
                pointAt = pointAtFor(s),
            )
        }
        runtime.setSetupCompanion(nextState)
        ensurePanelServiceStarted()
    }

    // The panel setup shows is the one setup leads to: Voimathor's power and fan modes, unless another power app runs.
    DisposableEffect(ctx) {
        val power = fi.voima.thor.power.facade.VoimaPower.offered(ctx)
        if (power) fi.voima.thor.power.facade.VoimaPower.setupPreview(ctx, true)
        onDispose { if (power) fi.voima.thor.power.facade.VoimaPower.setupPreview(ctx, false) }
    }

    // Clears Display 4 when the wizard goes away, but not while Android rebuilds the window for a new language or text
    // size: the panel would close and open again.
    fun leftDisplay4() {
        if (view.context.findActivity()?.isChangingConfigurations != true) teardownDisplay4()
    }
    DisposableEffect(runtime) {
        onDispose {
            runtime.setupInFront = false
            leftDisplay4()
        }
    }
    DisposableEffect(lifecycleOwner, runtime, step, dualScreenLive) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // Android's own page for a permission covers setup on the top screen, and Voima waits below.
                Lifecycle.Event.ON_STOP -> {
                    runtime.setupInFront = false
                    if (step != Step.ACCESS) leftDisplay4()
                }
                Lifecycle.Event.ON_DESTROY -> leftDisplay4()
                Lifecycle.Event.ON_START -> {
                    runtime.setupInFront = true
                    syncDisplay4For(step)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(runtime, step, dualScreenLive, powerOnPanel != null) {
        syncDisplay4For(step)
        onDispose {}
    }

    // Setup is being left: from here the bottom screen isn't its own any more.
    val over = remember { booleanArrayOf(false) }
    // Whatever closed the panel meanwhile, setup needs its bottom screen, once the keyboard or dark screens are gone from it.
    LaunchedEffect(lifecycleOwner, runtime, step, dualScreenLive) {
        if (!dualScreenLive) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(runtime.setupPreviewActive, runtime.keyboardOpen, runtime.displaysOff) { active, keyboard, off ->
                active || keyboard || off
            }.collectLatest { taken ->
                if (taken) return@collectLatest
                // Out of the way of what closed it.
                delay(300)
                if (!over[0]) syncDisplay4For(step)
            }
        }
    }

    fun go(delta: Int) {
        val nextIdx = index + delta
        steps.getOrNull(nextIdx)?.let {
            if (step == Step.REPLAY && delta > 0) suggestReplay = false
            lastIndex = index
            stepName = it.name
            sound.play(if (delta > 0) SetupSound.Effect.SELECT else SetupSound.Effect.BACK)
        }
    }
    fun back() = go(-1)

    // Hold the active step's footer actions cleanly without exiting AnimatedContent frames clobbering them.
    var activeActions by remember(step) { mutableStateOf(StepActions()) }

    fun skip() {
        if (!activeActions.skippable) return
        putBack()
        go(1)
    }
    fun next() {
        if (!activeActions.enabled) return
        activeActions.onPrimary()
        if (step == Step.FINISH) {
            sound.play(SetupSound.Effect.SELECT)
            over[0] = true
            teardownDisplay4()
            core.settings.update { it.copy(onboardingDone = true) }
            DirectBootOnboarding.setDone(ctx, true)
            start(replaceStock)
            finished()
        } else {
            go(1)
        }
    }

    val primary = remember { FocusRequester() }
    val headerArea = rememberFocusArea()
    val stepArea = rememberFocusArea()
    val footerArea = rememberFocusArea()
    val accessFocus = remember { FocusRequester() }
    val languageFocus = remember { FocusRequester() }
    // Setup itself, for when no control has the focus: a touch takes it off them. Without it Android gives A and Y, as
    // a click, to the first control it finds, which is Exit setup.
    val whole = remember { FocusRequester() }
    var wholeFocused by remember { mutableStateOf(false) }
    var hasFocus by remember { mutableStateOf(false) }

    // Each step starts on its first choice, and Start goes on from anywhere. Where there is nothing to choose it starts on Continue.
    fun land() {
        runCatching {
            when {
                step == Step.LANGUAGE -> languageFocus.requestFocus()
                step == Step.ACCESS && !activeActions.enabled -> accessFocus.requestFocus()
                step == Step.ACCESS || step == Step.WELCOME || step == Step.FINISH || step == Step.COOLING && powerOnPanel != null -> primary.requestFocus()
                else -> stepArea.focus()
            }
        }
        if (!hasFocus) runCatching { primary.requestFocus() }
    }

    // A rerun can be left at any step: the open step's changes are put back, earlier steps keep theirs.
    fun leave() {
        over[0] = true
        teardownDisplay4()
        putBack()
        exit?.invoke()
    }

    // These pages replace Setup's header and footer, so nothing peeks underneath.
    if (pageOpen) {
        val panel = remember(ctx) { PanelSettings(ctx) }
        val snap = panel.snapshot()
        val page = rememberFocusArea()
        WithFocusNavigation(Modifier.fillMaxSize()) {
            FocusArea(
                handle = page,
                modifier = Modifier
                    .soundsOnMove(sound)
                    .holdsFocus { page.focus() }
                    .fillMaxSize()
                    .background(Voima.Surface)
                    .displayCutoutPadding()
                    .navigationBarsPadding(),
            ) {
                CompositionLocalProvider(LocalPressSound provides presses) { if (step == Step.BOTH_SCREENS) {
                    StayingAppsPage(panel, snap, undo) { pageOpen = false }
                } else {
                    Box(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) {
                        PanelEditorPage(
                            panel = panel,
                            s = snap,
                            bothScreens = dualScreenOverride,
                            onClose = { pageOpen = false },
                        )
                    }
                } }
            }
        }
        return
    }

    // Android leaves touch mode for the D-pad but not for A, and in touch mode no control takes the focus.
    val input = LocalInputModeManager.current
    // The key setup itself answered when it went down. The step it opened has the focus by the time the player lets go, and
    // would take that for a press.
    var taken by remember { mutableStateOf<Key?>(null) }
    fun useButtons() { runCatching { input.requestInputMode(InputMode.Keyboard) } }

    // B / Back goes one step back; on the first step a rerun exits, a first run leaves the app as usual.
    BackHandler(enabled = index > 0 || exit != null) { if (index > 0) back() else leave() }

    val dark = Voima.Dark
    val change = rememberSceneChange(step.scene, index)
    // Voima sits on the bottom screen unless the panel is there. On the first step it comes down when the opening is over.
    val flights = remember { arrayOfNulls<SealFlight>(1) }
    val below = dualScreenLive && companionKindFor(step) != SetupCompanionKind.LIVE_PANEL
    val flight = remember(change) {
        SealFlight(change, flights[0], lands = below).also { flights[0] = it }
    }
    DisposableEffect(flight) {
        SealStage.flight = flight
        onDispose { if (SealStage.flight === flight) SealStage.flight = null }
    }
    LaunchedEffect(flight) {
        if (change.from == null) {
            if (!opening.playing) return@LaunchedEffect flight.finish()
            snapshotFlow { opening.landed }.first { it }
        }
        launch {
            if (change.from != null) sound.play(change.to.arrival.ride)
            if (!below) {
                // The panel is down there, so Voima calls on the way past.
                delay(700)
                sound.play(SetupSound.Effect.HELLO)
                return@launch
            }
            snapshotFlow { flight.landed }.first { it }
            sound.play(SetupSound.Effect.LAND)
            sound.play(SetupSound.Effect.CALL)
        }
        flight.run()
    }
    LaunchedEffect(change) { sound.enter(change.to) }
    LaunchedEffect(opening) {
        if (opening.playing) launch {
            sound.play(SetupSound.Effect.ROLL)
            snapshotFlow { opening.waving }.first { it }
            if (!opening.jumping) sound.play(SetupSound.Effect.HELLO)
            snapshotFlow { opening.jumping }.first { it }
            if (!opening.landed) sound.play(SetupSound.Effect.LIGHT)
        }
        opening.run()
        introPlayed = true
    }
    fun endIntro(): Boolean {
        if (!opening.playing) return false
        introPlayed = true
        accessScope.launch { opening.end() }
        return true
    }
    WithFocusNavigation(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize()) {
        SetupScenery(change, dark, Modifier.fillMaxSize(), SealStage.sky)
        SetupWake(flight, Modifier.fillMaxSize())
        val night by remember(change) { derivedStateOf { change.night } }
        VoimaTheme(dark || night) {
            Column(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = opening.step
                        translationY = (1f - opening.step) * 36.dp.toPx()
                    }
                    .displayCutoutPadding()
                    .soundsOnMove(sound)
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 && endIntro()) {
                            taken = e.key
                            return@onPreviewKeyEvent true
                        }
                        val pressed = e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0
                        if (e.key == taken && !pressed) {
                            if (e.type == KeyEventType.KeyUp) taken = null
                            return@onPreviewKeyEvent true
                        }
                        // Held on, a direction moves on from where it put the focus.
                        if (pressed) taken = e.key.takeIf { wholeFocused && it != Key.ButtonB && it !in MoveKeys }
                        when (e.key) {
                            Key.ButtonA, Key.DirectionCenter, Key.Enter ->
                                if (wholeFocused) { if (pressed) { useButtons(); if (activeActions.enabled) next() else land() }; true } else false
                            Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight ->
                                if (wholeFocused) { if (pressed) { useButtons(); land() }; true } else false
                            Key.ButtonB -> when {
                                index > 0 -> { if (pressed) back(); true }
                                exit != null -> { if (pressed) leave(); true }
                                else -> false
                            }
                            Key.ButtonY -> { if (pressed) skip(); true }
                            Key.ButtonStart -> { if (pressed) { useButtons(); next() }; true }
                            else -> false
                        }
                    }
                    .focusRequester(whole)
                    .onFocusChanged { wholeFocused = it.isFocused; hasFocus = it.hasFocus }
                    .focusTarget(),
            ) {
                // Calm header: seal mark, animated pill progress bar, step counter.
                FocusArea(
                    handle = headerArea,
                    edges = AreaEdges(down = FocusAreaTarget.FirstReady(listOf(stepArea, footerArea))),
                ) {
                    FocusStrip {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .padding(horizontal = 28.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Image(painterResource(R.drawable.ic_mark), contentDescription = null, modifier = Modifier.size(26.dp))
                            Spacer(Modifier.width(10.dp))
                            Txt("Voimathor", style = VoimaType.Heading)
                            Spacer(Modifier.weight(1f))
                            // Smoothly animated progress pills.
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                steps.forEachIndexed { i, _ ->
                                    val pillWidth = animateDpAsState(
                                        targetValue = if (i == index) 26.dp else 8.dp,
                                        animationSpec = Motion.travel(),
                                        label = "pill_w_$i",
                                    )
                                    val pillColor = animateColorAsState(
                                        targetValue = when {
                                            i < index -> Voima.Accent.copy(alpha = 0.72f)
                                            i == index -> Voima.Accent
                                            else -> Voima.Border
                                        },
                                        animationSpec = Motion.enter(),
                                        label = "pill_c_$i",
                                    )
                                    Box(
                                        Modifier
                                            .layout { m, _ ->
                                                val p = m.measure(Constraints.fixed(pillWidth.value.roundToPx().coerceAtLeast(0), 7.dp.roundToPx()))
                                                layout(p.width, p.height) { p.place(0, 0) }
                                            }
                                            .drawBehind { drawRoundRect(pillColor.value, cornerRadius = CornerRadius(size.height / 2)) },
                                    )
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Txt(str(R.string.x_of_x, index + 1, steps.size), style = VoimaType.Label)
                            Spacer(Modifier.width(14.dp))
                            SoundButton(sound) { on -> core.settings.update { it.copy(sounds = on) } }
                            if (exit != null) {
                                Spacer(Modifier.width(8.dp))
                                fi.voima.thor.ui.components.SmallButton(str(R.string.exit_setup)) { leave() }
                            }
                        }
                    }
                }

                // Smooth directional slide + fade between steps.
                // Down from the last row goes on to Continue, never to Skip (which would undo what was just picked).
                val stepDown = if (activeActions.enabled) FocusAreaTarget.Node(primary) else FocusAreaTarget.Area(footerArea)
                FocusArea(
                    handle = stepArea,
                    edges = AreaEdges(up = FocusAreaTarget.Area(headerArea), down = stepDown),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    AnimatedContent(
                        targetState = step,
                        transitionSpec = {
                            arrivalTransform(targetState.scene.arrival, steps.indexOf(targetState) >= steps.indexOf(initialState))
                        },
                        label = "setup_step",
                    ) { target ->
                        val isCurrent = target == step
                        // The step that slides away keeps its controls for a moment, and must not register or take focus.
                        val exitingLocals = if (isCurrent) emptyArray() else arrayOf(LocalFocusArea provides null, LocalFocusGrid provides null)
                        Box(if (isCurrent) Modifier else Modifier.focusProperties { canFocus = false }) { CompositionLocalProvider(*exitingLocals) { VoimaTheme(dark || target.scene.night) { CompositionLocalProvider(LocalPressSound provides presses, LocalSealWear provides target.scene.wear) {
                            val computed = when (target) {
                                Step.LANGUAGE -> LanguageStep(undo, dualScreenLive, languageFocus)
                                Step.WELCOME -> {
                                    WelcomeStep(core.settings, undo, dualScreenLive)
                                    StepActions(str(R.string.lets_go), enabled = true, skippable = false)
                                }
                                Step.ACCESS -> {
                                    AccessStep(status, dualScreenLive, firstFocus = accessFocus) { status = it }
                                    StepActions(str(R.string.t_continue), enabled = accessReady, skippable = false)
                                }
                                Step.MEET_PANEL -> MeetPanelStep(undo, dualScreenLive, replaceStock, ::pickReplaceStock)
                                Step.PICK_LOOK -> PickLookStep(undo, dualScreenLive)
                                Step.CUSTOMIZE_TILES -> CustomizeTilesStep(undo, dualScreenLive) { pageOpen = true }
                                Step.BOTH_SCREENS -> BothScreensStep(undo, replaceStock) { pageOpen = true }
                                Step.COOLING -> if (power) CoolingStep(undo, firstRun = exit == null, panelPage = powerOnPanel, isCurrent = isCurrent) else StepActions()
                                Step.LIGHTS -> LightsStep(undo, dualScreenLive && isCurrent, index, steps.size)
                                Step.REPLAY -> ReplayStep(undo, suggestReplay, dualScreenLive && isCurrent, index, steps.size)
                                Step.SLEEP -> SleepStep(exit == null, dualScreenLive && isCurrent, index, steps.size)
                                Step.FINISH -> {
                                    FinishStep(replaceStock, dualScreenLive && isCurrent, index, steps.size)
                                    StepActions(str(R.string.start_using_voimathor), enabled = true, skippable = false)
                                }
                            }
                            // In here, so a change inside the step also reaches the footer.
                            if (isCurrent) activeActions = computed
                        } } } }
                    }
                }

                val compact = compactWidth()
                FocusArea(
                    handle = footerArea,
                    edges = AreaEdges(up = FocusAreaTarget.FirstReady(listOf(stepArea, headerArea))),
                    defaultTarget = { primary.takeIf { activeActions.enabled } },
                ) {
                    FocusStrip {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = if (compact) 12.dp else 28.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val face = faceButtons()
                            if (index > 0) FooterButton(face.name(FaceButtons.B), str(R.string.back), primary = false) { back() }
                            Spacer(Modifier.weight(1f))
                            if (step == Step.ACCESS && !accessReady) {
                                Txt(
                                    if (compact) str(R.string.permissions_required) else str(R.string.allow_the_required_permissions_to_continue),
                                    style = VoimaType.Muted,
                                )
                            }
                            if (activeActions.skippable) FooterButton(face.name(FaceButtons.Y), str(R.string.skip), primary = false) { skip() }
                            FooterButton(
                                glyph = "START",
                                text = activeActions.primary,
                                primary = true,
                                enabled = activeActions.enabled,
                                modifier = Modifier.focusRequester(primary),
                            ) { next() }
                        }
                    }
                }
            }
        }
        SetupTraveller(flight, Modifier.fillMaxSize())
        val playing by remember { derivedStateOf { opening.playing } }
        if (playing) {
            SetupIntroScene(
                opening,
                Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume(); endIntro() } },
            )
        }
    }
    }

    LaunchedEffect(step, activeActions.enabled, pageOpen) { if (!pageOpen) land() }
    LaunchedEffect(hasFocus, pageOpen) {
        if (pageOpen || hasFocus) return@LaunchedEffect
        // Continue turning off takes the focus with it, so the step's own control gets it first. After a touch it can't.
        land()
        if (!hasFocus) runCatching { whole.requestFocus() }
    }
}

@Composable
private fun SoundButton(sound: SetupSound, keep: (Boolean) -> Unit) {
    val label = str(R.string.setup_sound)
    Box(
        Modifier
            .size(width = 48.dp, height = 34.dp)
            .semantics {
                contentDescription = label
                toggleableState = ToggleableState(sound.on)
            }
            .focusClick(ChipShape, role = Role.Switch, pressSound = false) {
                sound.toggle()
                keep(sound.on)
                sound.play(SetupSound.Effect.ON)
            }
            .background(Voima.Sunken, ChipShape),
        contentAlignment = Alignment.Center,
    ) {
        RowIcon(if (sound.on) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, size = 20.dp)
    }
}

@Composable
private fun FooterButton(
    glyph: String,
    text: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val fill = when {
        !enabled -> Voima.Sunken
        primary -> Voima.AccentFill
        else -> Voima.Raised
    }
    val fg = if (primary && enabled) Voima.OnAccent else if (enabled) Voima.Text else Voima.Muted
    Row(
        modifier
            .height(44.dp)
            .focusClick(
                ChipShape,
                enabled = enabled,
                outset = if (primary) fi.voima.thor.ui.components.FilledFocusOutset else androidx.compose.ui.unit.DpSize.Zero,
                onClick = onClick,
            )
            .background(fill, ChipShape)
            .padding(start = 8.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.height(26.dp).widthIn(min = 26.dp).border(2.dp, fg, CircleShape).padding(horizontal = if (glyph.length > 1) 9.dp else 0.dp),
            contentAlignment = Alignment.Center,
        ) {
            Txt(glyph, style = VoimaType.BodyStrong.copy(color = fg, fontSize = if (glyph.length > 1) 11.sp else 13.sp))
        }
        Spacer(Modifier.width(9.dp))
        Txt(text, style = VoimaType.BodyStrong.copy(color = fg, fontSize = 16.sp))
    }
}

/**
 * The access list, shared by the wizard and System > Permissions. Every row keeps its place and stays a focus
 * target as its grant changes, so D-pad focus never jumps: a missing grant shows an Allow button (opens its system page), root
 * shows Check again while it is not answering, and an allowed grant shows a green dot. Grant all heads the list
 * while root answers ([summary]). [grants] picks the rows and their order.
 */
@Composable
fun AccessRows(
    status: Map<Grant, Boolean>,
    grants: List<Grant> = Grant.entries,
    summary: Boolean = true,
    firstFocus: FocusRequester? = null,
    onStatus: (Map<Grant, Boolean>) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val missing = Grant.entries.count { status[it] != true }
    val showSummary = summary && status[Grant.PSERVER] == true
    if (showSummary) {
        SettingRow(
            if (missing == 0) str(R.string.everything_is_allowed) else plural(R.plurals.permissions_still_to_allow, missing),
            modifier = if (firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier,
            onClick = {
                if (missing > 0 && !busy) {
                    busy = true
                    scope.launch {
                        onStatus(withContext(Dispatchers.IO) { Privileges.grantAll(ctx); Privileges.last })
                        busy = false
                    }
                }
            },
        ) { if (missing > 0) ActionPill(if (busy) str(R.string.granting) else str(R.string.grant_all), accent = !busy) }
    }
    grants.forEachIndexed { idx, g ->
        val ok = status[g] == true
        val manual = if (ok) null else Privileges.manualIntent(ctx, g)
        val title = accessTitle(g)
        val rowMod = if (!showSummary && idx == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier
        SettingRow(title, g.why, modifier = rowMod, onClick = {
            when {
                ok -> Unit
                g == Grant.PSERVER -> if (!checking) {
                    checking = true
                    scope.launch {
                        onStatus(withContext(Dispatchers.IO) { Privileges.status(ctx) })
                        checking = false
                    }
                }
                g == Grant.OVERLAY || g == Grant.USAGE -> ctx.openAccessPage(OTHER_ACCESS_GUARDED) { ctx.startActivity(manual) }
                manual != null -> ctx.openOther(NO_SETTINGS_PAGE) { ctx.startActivity(manual) }
            }
        }) {
            when {
                ok -> AccessState(str(R.string.allowed), Status.OK)
                g == Grant.PSERVER -> Row(verticalAlignment = Alignment.CenterVertically) {
                    AccessState(str(R.string.not_answering), Status.ERROR)
                    Spacer(Modifier.width(12.dp))
                    ActionPill(if (checking) str(R.string.checking) else str(R.string.check_again))
                }
                manual != null -> ActionPill(str(R.string.allow), accent = true)
                else -> AccessState(str(R.string.needs_root), if (g in REQUIRED) Status.ERROR else Status.WARN)
            }
        }
    }
}

internal fun accessTitle(g: Grant): String = if (g in REQUIRED) g.title else str(R.string.x_optional, g.title)

@Composable
private fun AccessState(text: String, status: Status) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(status)
        Spacer(Modifier.width(8.dp))
        Txt(text, style = VoimaType.Label)
    }
}
