package fi.voima.thor.ui.setup

import fi.voima.thor.panel.overlay.Toasts
import fi.voima.thor.R
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.ui.res.painterResource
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.lights.InEffect
import fi.voima.thor.lights.LightsState
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Preset
import fi.voima.thor.lights.StickPair
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.media.MediaAccess
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.ModeCaps
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.assistant.PanelPreview
import fi.voima.thor.ui.assistant.PickShape
import fi.voima.thor.ui.assistant.pickBorder
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.PanelStylePicker
import fi.voima.thor.ui.assistant.QuickToggleModel
import fi.voima.thor.ui.assistant.ThemeStrip
import fi.voima.thor.ui.assistant.openMediaAccess
import fi.voima.thor.ui.assistant.screenshotTargetLabel
import fi.voima.thor.ui.components.Card
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.khzAsMhz
import fi.voima.thor.ui.lights.BrightnessSlider
import fi.voima.thor.ui.lights.PresetChip
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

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

/** Airy, centered single-focus layout with generous margins and breathing room. */
@Composable
private fun AiryStep(
    maxWidthDp: Int = 660,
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

// ---- Step 1: Welcome -------------------------------------------------------------------------------------------

@Composable
internal fun WelcomeStep(settings: VoimaSettings, undo: StepUndo, dualScreenLive: Boolean) {
    val app by settings.state.collectAsState()
    AiryStep(maxWidthDp = 580) {
        // With both screens live, Voima waves from Display 4 instead.
        if (!dualScreenLive) SealCompanion(mood = SealMood.WAVING, size = 60.dp)
        Txt(
            "Welcome to Voimathor",
            style = VoimaType.Title.copy(fontSize = 32.sp, lineHeight = 38.sp, textAlign = TextAlign.Center),
        )
        Txt(
            "Set up both screens now. You can change your choices later.",
            style = VoimaType.Body.copy(
                fontSize = 16.sp,
                lineHeight = 23.sp,
                color = Voima.Muted,
                textAlign = TextAlign.Center,
            ),
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            ChoiceRow("App theme", options = AppTheme.entries, selected = app.appTheme, optionLabel = { it.label }) { theme ->
                undo.before {
                    val before = settings.value.appTheme
                    val restore: () -> Unit = { settings.update { it.copy(appTheme = before) } }
                    restore
                }
                settings.update { it.copy(appTheme = theme) }
            }
        }
        Txt(
            "Use the D-pad to move and A to choose, or tap the screen.",
            style = VoimaType.Muted.copy(textAlign = TextAlign.Center),
        )
    }
}

/** Setup on anything but a Thor: this message is the whole app, and nothing has started. */
@Composable
internal fun NotThorStep() {
    Column(Modifier.fillMaxSize().background(Voima.Surface).displayCutoutPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_mark), contentDescription = null, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Txt("Voimathor", style = VoimaType.Heading)
        }
        AiryStep(maxWidthDp = 580) {
            Txt(
                NOT_THOR_TITLE,
                style = VoimaType.Title.copy(fontSize = 28.sp, lineHeight = 34.sp, textAlign = TextAlign.Center),
            )
            Txt(
                NOT_THOR_BODY,
                style = VoimaType.Body.copy(fontSize = 16.sp, lineHeight = 23.sp, color = Voima.Muted, textAlign = TextAlign.Center),
            )
        }
    }
}

internal const val NOT_THOR_TITLE = "Voimathor only works on the AYN Thor"
internal const val NOT_THOR_BODY = "This device isn't supported, so nothing has been changed."

// ---- Step 2: Access (Display 4 stays clear/unobstructed) -------------------------------------------------------

@Composable
internal fun AccessStep(
    status: Map<Grant, Boolean>,
    firstFocus: FocusRequester? = null,
    onStatus: (Map<Grant, Boolean>) -> Unit,
) {
    val rootReady = status[Grant.PSERVER] == true
    val remaining = REQUIRED.count { status[it] != true }
    val allRequiredReady = remaining == 0
    val intro: @Composable () -> Unit = {
        Txt("Permissions", style = VoimaType.Title.copy(fontSize = 24.sp, lineHeight = 30.sp))
        SealSpeech(
            if (allRequiredReady) SealMood.CHEERING else SealMood.PATIENT,
            when {
                allRequiredReady -> "All good! Ready when you are."
                !rootReady -> "I'm waiting for root. If it's stuck, restart your Thor."
                remaining == 1 -> "Almost there! Grant all includes usage access and nearby devices."
                remaining < REQUIRED.size - 1 -> "Thanks! Grant all includes usage access and nearby devices."
                else -> "Need a hand? Grant all includes usage access and nearby devices."
            },
            size = 52.dp,
        )
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        if (compactWidth()) {
            intro()
            Card { AccessRows(status, REQUIRED, !allRequiredReady, firstFocus, onStatus) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    intro()
                    Card { AccessRows(status, REQUIRED.take(2), !allRequiredReady, firstFocus, onStatus) }
                }
                Card(Modifier.weight(1f)) {
                    AccessRows(status, REQUIRED.drop(2), summary = false, onStatus = onStatus)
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

// ---- Step 3: Meet Your Panel (Real 1:1 panel live on Display 4!) -----------------------------------------------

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

    // Skip puts back both rows: StepUndo keeps the first capture of a step only.
    fun captureUndo() {
        undo.before {
            val wasIsland = prefs.getBoolean(MediaAccess.ENABLED, false)
            val restore: () -> Unit = {
                onReplaceStock(replaceStock)
                prefs.putBoolean(MediaAccess.ENABLED, wasIsland)
            }
            restore
        }
    }

    fun setReplaceStock(v: Boolean) {
        captureUndo()
        onReplaceStock(v)
    }

    // The media island is off until asked for and needs notification access, so setup offers it once, here.
    fun setIsland(v: Boolean) {
        captureUndo()
        prefs.putBoolean(MediaAccess.ENABLED, v)
        island = v
        if (v && !MediaAccess.granted(ctx)) openMediaAccess(ctx)
    }

    AiryStep(maxWidthDp = 760) {
        PanelStepHeading(
            "Your bottom panel",
            if (island) SealMood.PROUD else SealMood.PEEKING,
            when {
                island -> "What are we listening to?"
                !replaceStock -> "Keeping the stock panel? Got it!"
                dualScreenLive -> "Psst! Try the panel down below."
                else -> "Want music controls up top?"
            },
        )
        val rows: @Composable (Modifier) -> Unit = { m ->
            Card(modifier = m) {
                ToggleRow(
                    "Use Voimathor for the AYN button",
                    replaceStock,
                    if (replaceStock) "Change tap and hold actions later in Bottom screen."
                    else "The AYN button opens the stock panel.",
                ) { setReplaceStock(it) }
                ToggleRow(
                    "Music controls on the panel",
                    island,
                    "Shows what's playing at the top of the panel. Asks for notification access.",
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

/** The panel's top with the media island open on a sample track: what Music controls turns on. */
@Composable
private fun IslandPreview() {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PanelPreview(width = 260.dp, island = true, height = 174.dp)
        Txt("While music plays", style = VoimaType.Muted)
    }
}

// ---- Step 4: Pick a look (panel style and theme; Display 4 shows the live panel) ----------------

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
                "Pick a look",
                if (pick == null) SealMood.PEEKING else SealMood.PROUD,
                pick?.let { "$it! How do I look?" } ?: "Which one suits me?",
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
                "Change fonts, colours, wallpaper and idle dimming in Bottom screen > Appearance.",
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
    val snap by panel.snapshot.collectAsState()
    val tiles = remember(snap) { QuickToggleModel(snap).activeKeys }
    val layout by runtime.layout.collectAsState()

    fun openEditor() {
        undo.before {
            val savedTiles = runtime.getTileOrderState()
            val savedLayout = runtime.layout.value
            {
                runtime.restoreTiles(savedTiles)
                runtime.setLayout(savedLayout)
            }
        }
        onOpenTileEditor()
    }

    AiryStep(maxWidthDp = 640) {
        PanelStepHeading(
            "Your panel tiles",
            if (undo.changed) SealMood.PROUD else SealMood.PEEKING,
            if (undo.changed) "Back from the editor! Love the layout." else "Which tiles do you reach for first?",
        )
        val tips = buildList {
            if (layout.fpsCard) add("Tap the FPS card to switch between 60 and 120 Hz.")
            if (PanelTile.entries.any { it.key in tiles && it.supportsLongPress }) add("Hold a tile to open its settings, if it has any.")
            if (PanelTile.DISPLAYS_OFF.key in tiles) add("Tap “Turn off displays” to leave your game running. Touch a screen to wake both.")
        }
        tips.forEach { Txt(it, style = VoimaType.Body.copy(textAlign = TextAlign.Center)) }
        Card(modifier = Modifier.fillMaxWidth()) {
            NavRow(
                "Add or remove tiles",
                if (dualScreenLive) "Edit the bottom panel live on both screens"
                else "Choose which quick toggles show up",
                value = "${tiles.size} on",
            ) { openEditor() }
        }
        Txt(
            "Rearrange tiles later in Bottom screen > Edit tiles.",
            style = VoimaType.Muted.copy(textAlign = TextAlign.Center),
        )
    }

    return StepActions()
}

// ---- Fan & cooling (four profile cards; Display 4 shows the real panel, whose Fan tile follows) --------

private data class CoolingOption(
    val mode: FanMode,
    val title: String,
    val blurb: String,
)

private val COOLING_OPTIONS = listOf(
    CoolingOption(FanMode.AUTO, "Auto", "Follows what you play: cool without the noise."),
    CoolingOption(FanMode.BALANCED, "Balanced", "Steady airflow for everyday games."),
    CoolingOption(FanMode.QUIET, "Quiet", "Low noise for indies, retro games and menus."),
    CoolingOption(FanMode.PERFORMANCE, "Performance", "The most cooling, for heavy games."),
)

@Composable
internal fun CoolingStep(undo: StepUndo): StepActions {
    val ctx = LocalContext.current
    val core = remember { VoimaPower.of(ctx) }
    val st by core.state.collectAsStateWithLifecycle()

    fun change(apply: () -> Unit) {
        undo.before {
            val was = core.state.value.settings
            { core.setFanMode(was.fanMode) }
        }
        apply()
    }

    // Default fresh installs to Auto fan so smart cooling is ready out of the box; Skip restores null.
    LaunchedEffect(Unit) {
        if (core.state.value.settings.fanMode == null) {
            change { core.setFanMode(FanMode.AUTO) }
        }
    }

    val activeFan = st.settings.fanMode ?: FanMode.AUTO
    AiryStep(maxWidthDp = 700) {
        PanelStepHeading(
            "Fan & cooling",
            SealMood.BREEZY,
            when (activeFan) {
                FanMode.QUIET -> "Shh... I can hear my whiskers."
                FanMode.PERFORMANCE -> "Whoosh! There go my whiskers!"
                FanMode.BALANCED -> "A steady breeze. Just right!"
                FanMode.AUTO -> "I'll take a breeze when it gets warm."
                else -> "How does the breeze feel?"
            },
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            COOLING_OPTIONS.chunked(if (compactWidth()) 1 else 2).forEach { pair ->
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
        Txt(
            "Custom curves and live readings are in Power > Fan.",
            style = VoimaType.Muted.copy(textAlign = TextAlign.Center),
        )
    }
    return StepActions()
}

/** A fan profile as a picker card, the same as Pick a look's: an accent border marks the pick. */
@Composable
private fun CoolingCard(option: CoolingOption, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .semantics { this.selected = selected }
            .focusClick(PickShape, role = Role.RadioButton, onClick = onClick)
            .background(Voima.Raised, PickShape)
            .pickBorder(selected)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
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
        Txt("Recommended", style = VoimaType.Label.copy(color = Voima.Accent))
    }
}

/** The big core's and the GPU's limit [mode] sets, as the wizard shows them; "-" while the tables are unknown. */
internal fun modeLimits(mode: PowerMode, custom: Limits, tables: Tables?): Pair<String, String> {
    tables ?: return "-" to "-"
    val caps = ModeCaps.of(mode, tables.policies, tables.gpu, custom)
    val big = tables.policies.firstOrNull { ThorLayout.BIG_CPU in it.cpus } ?: tables.policies.maxByOrNull { it.id }
    val bigText = big?.let { caps.cpuKhz[it.id] }?.let(::khzAsMhz) ?: "-"
    val gpuText = tables.gpu?.let { g -> caps.gpuLevel?.let { khzAsMhz(g.khz(it)) } } ?: "-"
    return bigText to gpuText
}

// ---- Stick Lights (conditional: Thor only; Display 4 shows glowing sticks + glowing seal) --------------

private const val THORS_OWN = "Thor's own"

/** Section 8's built-ins, after the owner's presets; Breathe and Temperature are left to the page. */
private val STEP_BUILT_INS = listOf("thor_blue", "ice", "ember", "white", "rainbow", "battery").map { "builtin:$it" }
private const val STEP_CHIPS = 8

/** The presets the step offers after "Thor's own": the owner's first, then the built-ins, 8 chips in all. */
internal fun stepPresets(all: List<Preset>): List<Preset> = all.filter { !it.builtIn || it.id in STEP_BUILT_INS }.take(STEP_CHIPS - 1)

/** The chip the step shows selected, as Finish lists it. */
internal fun lightsChoice(s: LightsState): String = if (!s.manage) THORS_OWN else s.selected?.name ?: "Custom"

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
    val lead = if (s.manage && presets.none { it.id == selected?.id }) selected?.name ?: "Custom" else null

    val activePair = if (s.manage) {
        StickPair(s.look.left, s.look.right)
    } else {
        own ?: StickPair(s.look.left, s.look.right)
    }
    val leftArgb = Color(activePair.left.r, activePair.left.g, activePair.left.b).toArgb()
    val rightArgb = Color(activePair.right.r, activePair.right.g, activePair.right.b).toArgb()

    LaunchedEffect(dualScreenLive, leftArgb, rightArgb, s.brightness, s.manage, selected?.name) {
        if (dualScreenLive) {
            runtime.setSetupCompanion(
                SetupCompanionState(
                    active = true,
                    kind = SetupCompanionKind.LIGHTS,
                    stepIndex = stepIndex,
                    stepCount = stepCount,
                    stickLeftArgb = leftArgb,
                    stickRightArgb = rightArgb,
                    stickBrightness = (s.brightness / 100f).coerceIn(0.15f, 1f),
                    stickLabel = lightsChoice(s),
                ),
            )
        }
    }

    AiryStep(maxWidthDp = 700) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(
                "Stick lights",
                style = VoimaType.Title.copy(fontSize = 27.sp, lineHeight = 32.sp, textAlign = TextAlign.Center),
            )
            Txt("Your sticks change as you pick.", style = VoimaType.Muted.copy(textAlign = TextAlign.Center))
            s.inEffect.line?.takeIf { s.inEffect != InEffect.ThorsOwn }?.let { Txt(it, style = VoimaType.Muted) }
            s.problem?.let { Txt(it, style = VoimaType.Muted.copy(color = Voima.Error), maxLines = 1) }
        }

        FlowRow(
            modifier = Modifier.padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (lead != null) PresetChip(lead, s.look, selected = true) {}
            PresetChip(THORS_OWN, own?.let(Look::staticOf) ?: Look(), selected = !s.manage) {
                change { lights.setManage(false) }
            }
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
            if (found?.sticksOn == false) ToggleRow("Sticks", s.sticksOn) { v -> change { lights.setSticks(v) } }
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

    var enabled by remember { mutableStateOf(suggestReplay || prefs.enabled) }
    LaunchedEffect(dualScreenLive, enabled, prefs.length) {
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
    }

    AiryStep(maxWidthDp = 620) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!dualScreenLive) SealCompanion(mood = SealMood.PLAYFUL, size = 60.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt(
                    "Replay & screenshots",
                    style = VoimaType.Title.copy(fontSize = 27.sp, lineHeight = 32.sp, textAlign = TextAlign.Center),
                )
                Txt(
                    "Choose what to save while you play.",
                    style = VoimaType.Body.copy(fontSize = 16.sp, color = Voima.Muted, textAlign = TextAlign.Center),
                )
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            ToggleRow(
                "Instant replay",
                enabled,
                "Save the last ${prefs.length.label} to your gallery. Replay may use temporary storage.",
            ) { enabled = it }
            ChoiceRow(
                "Screenshot captures",
                if (shotTarget == ScreenshotTarget.ASK) "The controller shortcut captures the top screen."
                else "Which screen to save with the Screenshot tile",
                ScreenshotTarget.entries,
                shotTarget,
                ::screenshotTargetLabel,
            ) { pickShotTarget(it) }
        }
        Txt(
            "Choose Always or Games only, clip length, audio and shortcuts later in Capture.",
            style = VoimaType.Muted.copy(textAlign = TextAlign.Center),
        )
    }
    return StepActions(if (enabled && !prefs.enabled) "Turn on instant replay" else "Continue") {
        settings.update { it.copy(enabled = enabled) }
    }
}

// ---- Sleep & lid ---------------------------------------------------------------------------------------------

@Composable
internal fun SleepStep(
    firstRun: Boolean,
    dualScreenLive: Boolean,
    stepIndex: Int,
    stepCount: Int,
    primary: FocusRequester,
): StepActions {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val original = remember { VoimaSleep.settings(ctx).value }
    // Stage the offer until Continue. Skip and Back must never write the suggested defaults.
    var sleep by remember {
        val fresh = firstRun && !VoimaSleep.hasSavedSettings(ctx)
        mutableStateOf(
            if (fresh) original.copy(enabled = true, wifiOff = true, bluetoothOff = true, batterySaverOn = true, deepDoze = true)
            else original,
        )
    }

    LaunchedEffect(dualScreenLive, sleep.enabled) {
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
    }

    val basics: @Composable () -> Unit = {
        Card(modifier = Modifier.fillMaxWidth()) {
            ToggleRow("Manage sleep", sleep.enabled) { sleep = sleep.copy(enabled = it) }
            ToggleRow("Turn off Wi-Fi", sleep.wifiOff, enabled = sleep.enabled) { sleep = sleep.copy(wifiOff = it) }
            ToggleRow("Turn off Bluetooth", sleep.bluetoothOff, enabled = sleep.enabled) { sleep = sleep.copy(bluetoothOff = it) }
            ToggleRow("Turn off location", sleep.locationOff, enabled = sleep.enabled) { sleep = sleep.copy(locationOff = it) }
        }
    }
    val power: @Composable ColumnScope.() -> Unit = {
        Card(modifier = Modifier.fillMaxWidth()) {
            ToggleRow("Enable Battery Saver", sleep.batterySaverOn, enabled = sleep.enabled) { sleep = sleep.copy(batterySaverOn = it) }
            ToggleRow(
                "Deep Doze", sleep.deepDoze, "Messages and downloads may be delayed.", enabled = sleep.enabled,
            ) { sleep = sleep.copy(deepDoze = it) }
            // The left column extends lower. Down from the last switch should reach the footer.
            Box(Modifier.focusProperties { down = primary }) {
                ToggleRow(
                    "Pause the game", sleep.pauseGame, "Some games may have trouble resuming.", enabled = sleep.enabled,
                ) { sleep = sleep.copy(pauseGame = it) }
            }
        }
        Txt(
            "Lid guard and schedules are in Sleep. Tailscale and Key Mapper appear there if installed.",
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
            Txt("Sleep & lid", style = VoimaType.Title.copy(fontSize = 26.sp, lineHeight = 30.sp))
            if (compactWidth()) {
                basics()
                power()
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.weight(1f)) { basics() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), content = power)
                }
            }
        }
    }
    return StepActions(if (sleep.enabled && !original.enabled) "Turn on sleep" else "Continue") {
        VoimaSleep.applySetup(ctx, sleep)?.let { Toasts.show(ctx, it) }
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
    val conflicts = remember { Conflict.installed(ctx) }
    val shortcuts = remember(replaceStock) {
        buildList {
            if (!replaceStock) add(ShortcutHint("Tap AYN", "Open the stock panel"))
            if (replaceStock && runtime.hwShortPressEnabled) add(ShortcutHint("Tap AYN", "Open or close the bottom panel"))
            if (replaceStock && runtime.hwLongPressEnabled) add(ShortcutHint("Hold AYN", "Turn the bottom screen off"))
            if (runtime.layout.value.fpsCard) add(ShortcutHint("Tap FPS card", "Switch 60 / 120 Hz"))
            add(ShortcutHint("Bottom screen", "Edit tiles and themes"))
        }
    }

    LaunchedEffect(dualScreenLive) {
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
    }

    AiryStep(maxWidthDp = 700) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!dualScreenLive) SealCompanion(mood = SealMood.CHEERING, size = 68.dp)
            Txt(
                "You're all set!",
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
                                .padding(horizontal = 16.dp, vertical = 13.dp),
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

/** "Also installed: another power app and another sleep app. Uninstall them: both would drive the same hardware." */
internal fun conflictLine(conflicts: List<Conflict>): String {
    val names = conflicts.map { it.label }
    val list = if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()
    return "Also installed: $list. Uninstall ${if (names.size == 1) "it" else "them"}: both would drive the same hardware."
}
