package fi.voima.thor.ui.setup

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import fi.voima.thor.R
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.dual.Assistant
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.model.TileOrderState
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.service.ThorPanelService
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.QuickTogglesEditorContent
import fi.voima.thor.ui.assistant.canUseDualScreenTileEditor
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every calm, single-focus step in order; [SetupWizard] includes only the ones that apply. */
internal enum class Step(val title: String) {
    WELCOME("Welcome"),
    ACCESS("Access"),
    MEET_PANEL("Your bottom panel"),
    PICK_LOOK("Pick a look"),
    PANEL_TRICKS("A few quick tricks"),
    CUSTOMIZE_TILES("Your panel tiles"),
    COOLING("Fan & cooling"),
    LIGHTS("Stick lights"),
    REPLAY("Replay & screenshots"),
    SLEEP("Sleep & lid"),
    FINISH("You're all set!"),
}

/** Curated 8-tile starter set (1 tidy 4×2 page) seeded only on fresh first-run installs. */
internal val STARTER_TILE_KEYS = listOf(
    PanelTile.PERFORMANCE_MODE.key,
    PanelTile.FAN_CONTROL.key,
    PanelTile.REFRESH_RATE.key,
    PanelTile.DISPLAYS_OFF.key,
    PanelTile.WIFI.key,
    PanelTile.BLUETOOTH.key,
    PanelTile.AMBIENT_LIGHT.key,
    PanelTile.INSTANT_REPLAY.key,
)

/**
 * Seeds [STARTER_TILE_KEYS] onto the bottom panel on a fresh first-run install (when onboarding is not done
 * and the user has no saved tile order or disabled-tile preferences yet). Reruns and upgrading users keep
 * their existing customized tile layout completely untouched.
 */
internal fun seedStarterTilesIfFresh(core: VoimaCore, runtime: PanelRuntime): Boolean {
    if (core.settings.value.onboardingDone) return false
    if (runtime.prefs.contains(TileOrder.KEY_ORDER) || runtime.prefs.contains(TileOrder.KEY_DISABLED)) {
        return false
    }
    val starterSet = STARTER_TILE_KEYS.toSet()
    val rest = PanelTile.defaultOrder.filterNot { it in starterSet }
    runtime.restoreTiles(
        TileOrderState(
            order = STARTER_TILE_KEYS + rest,
            disabled = rest.toSet(),
            known = PanelTile.allKeys,
        ),
    )
    return true
}

/**
 * Grants the wizard insists on. Usage access is only a fallback for game detection and Bluetooth only feeds the
 * panel's status icon and tile, so both are optional.
 */
internal val REQUIRED = Grant.entries.filter { it != Grant.USAGE && it != Grant.BLUETOOTH }

/** What finishing setup starts: power, lights, the bottom-screen panel and the first-run panel choices. */
private fun startEverything(ctx: Context, core: VoimaCore) {
    fi.voima.thor.power.facade.VoimaPower.start(ctx)
    fi.voima.thor.lights.VoimaLights.start(ctx)
    // Persisted first: Assistant.start's bootstrap reads it and must never freeze stock against the choice.
    PanelRuntime.get(ctx).replaceStockPreferred = PanelFirstRun.replaceStock
    Assistant.start(ctx)
    core.io { PanelFirstRun.apply(ctx.applicationContext) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * First-run setup and "Run setup again": a calm, unhurried, cute dual-screen guided experience.
 *
 * Display 0 shows airy, single-focus instructions & choices while Display 4 (when active in Dual mode)
 * shows either the real 1:1 bottom panel (Meet your panel, Pick a look, Handy panel tricks) or our cute
 * animated Display 4 Setup Companion with the little seal buddy. Display 4 stays unobstructed on Access
 * so system permission prompts never clash.
 *
 * Hides native Android system bars cleanly while active and restores them on exit/dispose.
 */
@Composable
fun SetupWizard(core: VoimaCore, exit: (() -> Unit)? = null, finished: () -> Unit) {
    // Off a Thor setup goes no further than saying so: no panel, no access checks, no root.
    if (!Thor.supported()) NotThorStep()
    else SetupWizard(core, Privileges::status, { startEverything(it, core) }, exit, null, finished)
}

@Composable
internal fun SetupWizard(
    core: VoimaCore,
    readAccess: (Context) -> Map<Grant, Boolean>,
    start: (Context) -> Unit,
    exit: (() -> Unit)? = null,
    dualScreenOverride: Boolean? = null,
    finished: () -> Unit,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val panelUiState by runtime.uiState.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    // On a fresh first-run install, start the bottom panel with a tidy 1-page starter set of everyday tiles.
    LaunchedEffect(core, runtime) {
        seedStarterTilesIfFresh(core, runtime)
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

    var stepName by rememberSaveable { mutableStateOf(Step.WELCOME.name) }
    var lastIndex by rememberSaveable { mutableIntStateOf(0) }
    var editingTiles by rememberSaveable { mutableStateOf(false) }
    val step = runCatching { Step.valueOf(stepName) }.getOrDefault(Step.WELCOME)
    if (step != Step.CUSTOMIZE_TILES && editingTiles) editingTiles = false
    var status by remember { mutableStateOf(readAccess(ctx)) }
    LifecycleResumeEffect(Unit) {
        status = readAccess(ctx)
        hideSystemBars()
        onPauseOrDispose {}
    }
    val accessReady = REQUIRED.all { status[it] == true }
    val steps = remember(step, status) {
        val power = !fi.voima.thor.power.facade.VoimaPower.standaloneInstalled(ctx)
        val sleep = !fi.voima.thor.sleep.VoimaSleep.standaloneInstalled(ctx)
        val lights = fi.voima.thor.lights.VoimaLights.of(ctx).state.value.supported
        Step.entries.filter {
            when (it) {
                Step.COOLING -> power
                Step.LIGHTS -> lights
                Step.SLEEP -> sleep
                else -> true
            }
        }
    }
    val index = steps.indexOf(step).coerceAtLeast(0)
    val power = Step.COOLING in steps && accessReady
    val undo = remember(step) { StepUndo() }

    val dualScreenLive = dualScreenOverride ?: remember(ctx, panelUiState.displayMode) {
        canUseDualScreenTileEditor(ctx, panelUiState.displayMode)
    }

    fun teardownDisplay4() {
        runtime.setTileEditMode(false)
        runtime.setSetupCompanion(SetupCompanionState(active = false))
    }

    fun ensurePanelServiceStarted() {
        if (!ThorPanelService.isRunning && runtime.onRequestShowForSetupPreview == null && dualScreenOverride == null) {
            runCatching { Assistant.start(ctx) }
        }
    }

    fun companionKindFor(s: Step): SetupCompanionKind? = when (s) {
        Step.WELCOME -> SetupCompanionKind.WELCOME
        Step.ACCESS -> null // Keep Display 4 completely unobstructed for system permission prompts!
        // Fan & cooling shows the real panel too: its Fan tile and card follow the pick.
        Step.MEET_PANEL, Step.PICK_LOOK, Step.PANEL_TRICKS, Step.CUSTOMIZE_TILES, Step.COOLING -> SetupCompanionKind.LIVE_PANEL
        Step.LIGHTS -> SetupCompanionKind.LIGHTS
        Step.REPLAY -> SetupCompanionKind.REPLAY
        Step.SLEEP -> SetupCompanionKind.SLEEP
        Step.FINISH -> SetupCompanionKind.FINISH
    }

    fun syncDisplay4For(s: Step) {
        if (!dualScreenLive) {
            teardownDisplay4()
            return
        }
        val kind = companionKindFor(s)
        if (kind == null) {
            teardownDisplay4()
        } else {
            // Preserve live step fields if already on the same kind; otherwise switch smoothly.
            val current = runtime.setupCompanion.value
            val nextState = if (current.active && current.kind == kind) {
                current.copy(stepIndex = index, stepCount = steps.size)
            } else {
                SetupCompanionState(
                    active = true,
                    kind = kind,
                    stepIndex = index,
                    stepCount = steps.size,
                )
            }
            runtime.setSetupCompanion(nextState)
            ensurePanelServiceStarted()
        }
    }

    // The panel setup shows is the one setup leads to: Voimathor's power and fan modes, unless another power app runs.
    DisposableEffect(ctx) {
        val power = !fi.voima.thor.power.facade.VoimaPower.standaloneInstalled(ctx)
        if (power) fi.voima.thor.power.facade.VoimaPower.setupPreview(ctx, true)
        onDispose { if (power) fi.voima.thor.power.facade.VoimaPower.setupPreview(ctx, false) }
    }

    // Always tear down Display 4 companion / live preview when wizard is disposed or backgrounded.
    DisposableEffect(runtime) {
        onDispose { teardownDisplay4() }
    }
    DisposableEffect(lifecycleOwner, runtime, step, dualScreenLive) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> teardownDisplay4()
                Lifecycle.Event.ON_START -> syncDisplay4For(step)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(runtime, step, dualScreenLive) {
        syncDisplay4For(step)
        onDispose {}
    }

    fun go(delta: Int) {
        val nextIdx = index + delta
        steps.getOrNull(nextIdx)?.let {
            lastIndex = index
            stepName = it.name
        }
    }
    fun back() = go(-1)

    // Hold the active step's footer actions cleanly without exiting AnimatedContent frames clobbering them.
    var activeActions by remember(step) { mutableStateOf(StepActions()) }

    fun skip() {
        if (!activeActions.skippable) return
        undo.undo()
        go(1)
    }
    fun next() {
        if (!activeActions.enabled) return
        activeActions.onPrimary()
        if (step == Step.FINISH) {
            teardownDisplay4()
            core.settings.update { it.copy(onboardingDone = true) }
            DirectBootOnboarding.setDone(ctx, true)
            start(ctx)
            finished()
        } else {
            go(1)
        }
    }

    val primary = remember { FocusRequester() }
    val content = remember { FocusRequester() }
    val accessFocus = remember { FocusRequester() }

    // A rerun can be left at any step: the open step's changes are put back, earlier steps keep theirs.
    fun leave() {
        teardownDisplay4()
        undo.undo()
        exit?.invoke()
    }

    // Full-screen tile editor replacement: completely hides Setup's header & footer so nothing peeks underneath.
    if (editingTiles && step == Step.CUSTOMIZE_TILES) {
        val panel = remember(ctx) { PanelSettings(ctx) }
        val snap by panel.snapshot.collectAsState()
        Box(
            Modifier
                .fillMaxSize()
                .background(Voima.Surface)
                .displayCutoutPadding()
                .navigationBarsPadding(),
        ) {
            QuickTogglesEditorContent(
                panel = panel,
                s = snap,
                dualScreenOverride = dualScreenOverride,
                onClose = { editingTiles = false },
            )
        }
        return
    }

    // B / Back goes one step back; on the first step a rerun exits, a first run leaves the app as usual.
    BackHandler(enabled = index > 0 || exit != null) { if (index > 0) back() else leave() }

    Column(
        Modifier
            .fillMaxSize()
            .background(Voima.Surface)
            .displayCutoutPadding()
            .onPreviewKeyEvent { e ->
                when (e.key) {
                    Key.ButtonB -> when {
                        index > 0 -> { if (e.type == KeyEventType.KeyDown) back(); true }
                        exit != null -> { if (e.type == KeyEventType.KeyDown) leave(); true }
                        else -> false
                    }
                    Key.ButtonY -> { if (e.type == KeyEventType.KeyDown) skip(); true }
                    else -> false
                }
            },
    ) {
        // Calm header: seal mark, animated pill progress bar, step counter.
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
                    val pillWidth by animateDpAsState(
                        targetValue = if (i == index) 26.dp else 8.dp,
                        animationSpec = tween(280, easing = FastOutSlowInEasing),
                        label = "pill_w_$i",
                    )
                    val pillColor by animateColorAsState(
                        targetValue = when {
                            i < index -> Voima.Accent.copy(alpha = 0.72f)
                            i == index -> Voima.Accent
                            else -> Voima.Border
                        },
                        animationSpec = tween(260),
                        label = "pill_c_$i",
                    )
                    Box(
                        Modifier
                            .width(pillWidth)
                            .height(7.dp)
                            .background(pillColor, CircleShape),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Txt("${index + 1} of ${steps.size}", style = VoimaType.Label)
            if (exit != null) {
                Spacer(Modifier.width(14.dp))
                fi.voima.thor.ui.components.SmallButton("Exit setup") { leave() }
            }
        }

        // Smooth directional slide + fade between steps.
        Box(Modifier.weight(1f).fillMaxWidth().focusRequester(content).focusGroup()) {
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val targetIdx = steps.indexOf(targetState).coerceAtLeast(0)
                    val initialIdx = steps.indexOf(initialState).coerceAtLeast(0)
                    val forward = targetIdx >= initialIdx
                    val enter = slideInHorizontally(
                        animationSpec = tween(300, easing = FastOutSlowInEasing),
                        initialOffsetX = { if (forward) it / 4 else -it / 4 },
                    ) + fadeIn(tween(240))
                    val exitAnim = slideOutHorizontally(
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                        targetOffsetX = { if (forward) -it / 5 else it / 5 },
                    ) + fadeOut(tween(180))
                    (enter togetherWith exitAnim).using(SizeTransform(clip = false))
                },
                label = "setup_step",
            ) { target ->
                val isCurrent = target == step
                val computed = when (target) {
                    Step.WELCOME -> {
                        WelcomeStep(core.settings, undo, dualScreenLive)
                        StepActions("Let's go", enabled = true, skippable = false)
                    }
                    Step.ACCESS -> {
                        AccessStep(status, firstFocus = accessFocus) { status = it }
                        StepActions("Continue", enabled = accessReady, skippable = false)
                    }
                    Step.MEET_PANEL -> MeetPanelStep(undo, dualScreenLive)
                    Step.PICK_LOOK -> PickLookStep(undo, dualScreenLive)
                    Step.PANEL_TRICKS -> {
                        PanelTricksStep(dualScreenLive)
                        StepActions("Got it", enabled = true, skippable = false)
                    }
                    Step.CUSTOMIZE_TILES -> CustomizeTilesStep(undo, dualScreenLive) { editingTiles = true }
                    Step.COOLING -> if (power) CoolingStep(undo, dualScreenLive) else StepActions()
                    Step.LIGHTS -> LightsStep(undo, dualScreenLive && isCurrent, index, steps.size)
                    Step.REPLAY -> ReplayStep(undo, dualScreenLive && isCurrent, index, steps.size)
                    Step.SLEEP -> SleepStep(exit == null, dualScreenLive && isCurrent, index, steps.size, primary)
                    Step.FINISH -> {
                        FinishStep(dualScreenLive && isCurrent, index, steps.size)
                        StepActions("Start using Voimathor", enabled = true, skippable = false)
                    }
                }
                if (isCurrent) {
                    activeActions = computed
                }
            }
        }

        // Calm footer: Back / Skip / step action with clear controller glyphs.
        Row(
            Modifier
                .fillMaxWidth()
                .background(Voima.Sunken)
                .padding(horizontal = 28.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (index > 0) FooterButton("B", "Back", primary = false) { back() }
            Spacer(Modifier.weight(1f))
            if (step == Step.ACCESS && !accessReady) {
                Txt("Allow the required permissions to continue", style = VoimaType.Muted)
            }
            if (activeActions.skippable) FooterButton("Y", "Skip", primary = false) { skip() }
            FooterButton(
                glyph = "A",
                text = activeActions.primary,
                primary = true,
                enabled = activeActions.enabled,
                modifier = Modifier.focusRequester(primary),
            ) { next() }
        }
    }

    // Each step starts on its A button so A alone walks through; when A is unavailable, focus the first control.
    LaunchedEffect(step, activeActions.enabled, editingTiles) {
        if (editingTiles) return@LaunchedEffect
        runCatching {
            when {
                activeActions.enabled -> primary.requestFocus()
                step == Step.ACCESS -> accessFocus.requestFocus()
                else -> content.requestFocus()
            }
        }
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
        Box(Modifier.size(26.dp).border(2.dp, fg, CircleShape), contentAlignment = Alignment.Center) {
            Txt(glyph, style = VoimaType.BodyStrong.copy(color = fg, fontSize = 13.sp))
        }
        Spacer(Modifier.width(9.dp))
        Txt(text, style = VoimaType.BodyStrong.copy(color = fg, fontSize = 16.sp))
    }
}

/**
 * The access list, shared by the wizard and the Setup page. Every row keeps its place and stays a focus target as
 * its grant changes, so D-pad focus never jumps: a missing grant shows an Allow button (opens its system page), root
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
    val missing = Grant.entries.count { status[it] != true }
    val showSummary = summary && status[Grant.PSERVER] == true
    if (showSummary) {
        SettingRow(
            if (missing == 0) "Everything is allowed" else "$missing still to allow",
            modifier = if (firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier,
            onClick = {
                if (missing > 0 && !busy) {
                    busy = true
                    scope.launch {
                        withContext(Dispatchers.IO) { Privileges.grantAll(ctx) }
                        onStatus(Privileges.status(ctx))
                        busy = false
                    }
                }
            },
        ) { if (missing > 0) ActionPill(if (busy) "Granting…" else "Grant all", accent = !busy) }
    }
    grants.forEachIndexed { idx, g ->
        val ok = status[g] == true
        val manual = if (ok) null else Privileges.manualIntent(ctx, g)
        val title = g.title + if (g in REQUIRED) "" else " (optional)"
        val rowMod = if (!showSummary && idx == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier
        SettingRow(title, g.why, modifier = rowMod, onClick = {
            when {
                ok -> Unit
                g == Grant.PSERVER -> onStatus(Privileges.status(ctx))
                manual != null -> ctx.startActivity(manual)
            }
        }) {
            when {
                ok -> AccessState("Allowed", Status.OK)
                g == Grant.PSERVER -> Row(verticalAlignment = Alignment.CenterVertically) {
                    AccessState("Not answering", Status.ERROR)
                    Spacer(Modifier.width(12.dp))
                    ActionPill("Check again")
                }
                manual != null -> ActionPill("Allow", accent = true)
                else -> AccessState("Needs root", if (g in REQUIRED) Status.ERROR else Status.WARN)
            }
        }
    }
}

@Composable
private fun AccessState(text: String, status: Status) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(status)
        Spacer(Modifier.width(8.dp))
        Txt(text, style = VoimaType.Label)
    }
}

/** First-run choices for the bottom-screen panel that only take effect when setup is finished. */
internal object PanelFirstRun {
    var replaceStock = true

    /** Applies the choices; runs off the main thread (the stock-assistant switch goes through root). */
    fun apply(context: Context) {
        PanelRuntime.get(context).applyReplaceStock(replaceStock)
    }
}
