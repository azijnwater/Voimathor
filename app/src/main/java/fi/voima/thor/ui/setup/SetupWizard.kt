package fi.voima.thor.ui.setup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fi.voima.thor.R
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.dual.Assistant
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every step in order; [SetupWizard] shows the ones that apply. [summarised] steps are listed on Done. */
internal enum class Step(val title: String, val summarised: Boolean = true) {
    WELCOME("Welcome", summarised = false),
    ACCESS("Access", summarised = false),
    POWER("Power mode"),
    FAN("Fan"),
    LIGHTS("Lights"),
    PANEL("Bottom screen panel"),
    TILES("Panel tiles"),
    REPLAY("Instant replay"),
    SLEEP("Sleep"),
    UPDATES("Updates"),
    DONE("Done", summarised = false),
}

private const val ACCESS_BLURB = "One button grants everything."
private const val ROOT_DOWN_BLURB =
    "Root access is not answering, so Grant all cannot run. Allow what you can here, then restart the Thor and check again."

/**
 * Grants the wizard insists on. Usage access is only a fallback for game detection and Bluetooth only feeds the
 * panel's status icon and tile, so both are optional.
 */
private val REQUIRED = Grant.entries.filter { it != Grant.USAGE && it != Grant.BLUETOOTH }

/** What finishing setup starts: power, the bottom-screen panel and the first-run panel choices. */
private fun startEverything(ctx: android.content.Context, core: VoimaCore) {
    fi.voima.thor.power.facade.VoimaPower.start(ctx)
    fi.voima.thor.lights.VoimaLights.start(ctx)
    // Persisted first: Assistant.start's bootstrap reads it and must never freeze stock against the choice.
    PanelRuntime.get(ctx).replaceStockPreferred = PanelFirstRun.replaceStock
    Assistant.start(ctx)
    core.io { PanelFirstRun.apply(ctx.applicationContext) }
}

/**
 * First-run setup, and "Run setup again". Full screen, one step at a time: each step offers one thing and applies it
 * as it is changed. A takes the step as shown, Skip (Y) puts back what the step changed, B goes back a step. Steps
 * that do not apply are left out: Power and Fan while another power app is installed, Lights off a Thor, Sleep while
 * another sleep app is.
 */
@Composable
fun SetupWizard(core: VoimaCore, finished: () -> Unit) = SetupWizard(core, Privileges::status, { startEverything(it, core) }, finished)

@Composable
internal fun SetupWizard(
    core: VoimaCore,
    readAccess: (android.content.Context) -> Map<Grant, Boolean>,
    start: (android.content.Context) -> Unit,
    finished: () -> Unit,
) {
    val ctx = LocalContext.current
    var stepName by rememberSaveable { mutableStateOf(Step.WELCOME.name) }
    var skippedNames by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val step = Step.valueOf(stepName)
    val skipped = skippedNames.map(Step::valueOf).toSet()
    var status by remember { mutableStateOf(readAccess(ctx)) }
    LifecycleResumeEffect(Unit) {
        status = readAccess(ctx)
        onPauseOrDispose {}
    }
    val accessReady = REQUIRED.all { status[it] == true }
    val steps = remember(step, status) {
        val power = !fi.voima.thor.power.facade.VoimaPower.standaloneInstalled(ctx)
        val sleep = !fi.voima.thor.sleep.VoimaSleep.standaloneInstalled(ctx)
        val lights = fi.voima.thor.lights.VoimaLights.of(ctx).state.value.supported
        Step.entries.filter {
            when (it) {
                Step.POWER, Step.FAN -> power
                Step.LIGHTS -> lights
                Step.SLEEP -> sleep
                else -> true
            }
        }
    }
    val index = steps.indexOf(step).coerceAtLeast(0)
    val power = Step.POWER in steps && accessReady
    val undo = remember(step) { StepUndo() }

    fun go(delta: Int) {
        steps.getOrNull(index + delta)?.let { stepName = it.name }
    }
    fun back() = go(-1)

    var actions = StepActions()
    fun skip() {
        if (!actions.skippable) return
        undo.undo()
        skippedNames = skippedNames + step.name
        go(1)
    }
    fun next() {
        if (!actions.enabled) return
        actions.onPrimary()
        if (step == Step.DONE) {
            core.settings.update { it.copy(onboardingDone = true) }
            DirectBootOnboarding.setDone(ctx, true)
            start(ctx)
            finished()
        } else {
            skippedNames = skippedNames - step.name
            go(1)
        }
    }

    val primary = remember { FocusRequester() }
    val content = remember { FocusRequester() }

    // B / Back goes one step back; on the first step it leaves the app as usual.
    BackHandler(enabled = index > 0) { back() }

    Column(
        Modifier.fillMaxSize().background(Voima.Surface).onPreviewKeyEvent { e ->
            when (e.key) {
                Key.ButtonB -> if (index > 0) { if (e.type == KeyEventType.KeyDown) back(); true } else false
                Key.ButtonY -> { if (e.type == KeyEventType.KeyDown) skip(); true }
                else -> false
            }
        },
    ) {
        // Header: mark, name, segmented progress, step counter.
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_mark), contentDescription = null, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
            Txt("Voimathor setup", style = VoimaType.Heading)
            Row(Modifier.weight(1f).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                steps.forEachIndexed { i, _ ->
                    val fill = when {
                        i < index -> Voima.Accent
                        i == index -> Voima.Accent.copy(alpha = 0.45f)
                        else -> Voima.Sunken
                    }
                    Box(Modifier.weight(1f).height(5.dp).background(fill, CircleShape))
                }
            }
            Txt("${index + 1} of ${steps.size}", style = VoimaType.Label)
        }

        Box(Modifier.weight(1f).fillMaxWidth().focusRequester(content).focusGroup()) {
            actions = when (step) {
                Step.WELCOME -> { WelcomeStep(steps); StepActions("Get started", skippable = false) }
                Step.ACCESS -> {
                    StepBody("Give Voimathor access", effect = {
                        Txt(
                            if (status[Grant.PSERVER] == true) ACCESS_BLURB else ROOT_DOWN_BLURB,
                            style = VoimaType.Body.copy(color = Voima.Muted),
                        )
                    }) { fi.voima.thor.ui.components.Card { AccessRows(status) { status = it } } }
                    StepActions(enabled = accessReady, skippable = false)
                }
                Step.POWER -> if (power) PowerStep(undo) else StepActions()
                Step.FAN -> if (power) FanStep(undo) else StepActions()
                Step.LIGHTS -> LightsStep(undo)
                Step.PANEL -> PanelStep(undo)
                Step.TILES -> TilesStep(undo)
                Step.REPLAY -> ReplayStep(undo)
                Step.SLEEP -> SleepStep(undo)
                Step.UPDATES -> UpdatesStep(undo)
                Step.DONE -> { DoneStep(power, steps, skipped); StepActions("Start using Voimathor", skippable = false) }
            }
        }

        // Footer: Back / Skip / the step's action, labelled with the controller buttons.
        Row(
            Modifier.fillMaxWidth().background(Voima.Sunken).padding(horizontal = 28.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (index > 0) FooterButton("B", "Back", primary = false) { back() }
            Spacer(Modifier.weight(1f))
            if (step == Step.ACCESS && !accessReady) {
                Txt("Grant the required access to continue", style = VoimaType.Muted)
            }
            if (actions.skippable) FooterButton("Y", "Skip", primary = false) { skip() }
            FooterButton("A", actions.primary, primary = true, enabled = actions.enabled, modifier = Modifier.focusRequester(primary)) { next() }
        }
    }

    // Each step starts on its A button, so A alone walks through; while A is unavailable, on the step's first control.
    LaunchedEffect(step, actions.enabled) {
        runCatching { if (actions.enabled) primary.requestFocus() else content.requestFocus() }
    }
}

@Composable
private fun FooterButton(glyph: String, text: String, primary: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    // Disabled sits flat on the footer (same colour) so it reads as unavailable, not as a secondary button.
    val fill = when {
        !enabled -> Voima.Sunken
        primary -> Voima.Accent
        else -> Voima.Raised
    }
    val fg = if (primary && enabled) Voima.OnAccent else if (enabled) Voima.Text else Voima.Muted
    Row(
        modifier.height(44.dp).focusClick(ChipShape, enabled = enabled, outset = if (primary) fi.voima.thor.ui.components.FilledFocusOutset else androidx.compose.ui.unit.DpSize.Zero, onClick = onClick).background(fill, ChipShape)
            .padding(start = 8.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(26.dp).border(2.dp, fg, CircleShape), contentAlignment = Alignment.Center) {
            Txt(glyph, style = VoimaType.BodyStrong.copy(color = fg, fontSize = 13.sp))
        }
        Spacer(Modifier.width(9.dp))
        Txt(text, style = VoimaType.BodyStrong.copy(color = fg, fontSize = 17.sp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeStep(steps: List<Step>) {
    StepBody("Welcome to Voimathor") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            steps.filter { it.summarised || it == Step.ACCESS }.forEach { s ->
                Box(Modifier.background(Voima.Raised, ChipShape).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Txt(s.title, style = VoimaType.BodyStrong.copy(fontSize = 16.sp))
                }
            }
        }
    }
}

/**
 * The access list, shared by the wizard and the Setup page. Every row keeps its place and stays a focus target as
 * its grant changes, so D-pad focus never jumps: a missing grant shows an Allow button (opens its system page), root
 * shows Check again while it is not answering, and an allowed grant shows a green dot. Grant all heads the list
 * while root answers.
 */
@Composable
fun AccessRows(status: Map<Grant, Boolean>, onStatus: (Map<Grant, Boolean>) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val missing = Grant.entries.count { status[it] != true }
    if (status[Grant.PSERVER] == true) {
        SettingRow(if (missing == 0) "Everything is allowed" else "$missing still to allow", onClick = {
            if (missing > 0 && !busy) {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { Privileges.grantAll(ctx) }
                    onStatus(Privileges.status(ctx))
                    busy = false
                }
            }
        }) { if (missing > 0) ActionPill(if (busy) "Granting..." else "Grant all", accent = !busy) }
    }
    Grant.entries.forEach { g ->
        val ok = status[g] == true
        val manual = if (ok) null else Privileges.manualIntent(ctx, g)
        val title = g.title + if (g in REQUIRED) "" else " (optional)"
        SettingRow(title, g.why, onClick = {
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
    fun apply(context: android.content.Context) {
        PanelRuntime.get(context).applyReplaceStock(replaceStock)
    }
}
