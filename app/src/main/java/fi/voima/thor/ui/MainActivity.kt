package fi.voima.thor.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.R
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.service.VoimaService
import fi.voima.thor.update.Updater
import fi.voima.thor.ui.assistant.BottomScreenPage
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.screens.AboutScreen
import fi.voima.thor.ui.screens.HomeScreen
import fi.voima.thor.ui.screens.PowerScreen
import fi.voima.thor.ui.screens.SetupScreen
import fi.voima.thor.ui.lights.LightsPage
import fi.voima.thor.ui.sleep.SleepPage
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.ui.theme.VoimaType

enum class Dest(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    POWER("Power", Icons.Rounded.Bolt),
    SLEEP("Sleep", Icons.Rounded.Bedtime),
    LIGHTS("Lights", Icons.Rounded.Lightbulb),
    BOTTOM_SCREEN("Bottom screen", Icons.Rounded.ViewAgenda),
    SETUP("Setup", Icons.Rounded.Build),
    ABOUT("About", Icons.Rounded.Info),
}

class MainActivity : ComponentActivity() {
    /** Bumped when the panel's Edit button asks for the Bottom screen page (the panel's settings). */
    private val openAssistantSettings = mutableStateOf(0)

    /** Bumped when the Quick Settings tile's long press asks for the Power page. */
    private val openPower = mutableStateOf(0)

    /** Bumped when the panel's Lights dialog asks for the Lights page ([EXTRA_OPEN_LIGHTS]). */
    private val openLights = mutableStateOf(0)

    private fun handle(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_ASSISTANT_SETTINGS, false) == true) openAssistantSettings.value++
        if (intent?.action == android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES) openPower.value++
        if (intent?.getBooleanExtra(EXTRA_OPEN_LIGHTS, false) == true) openLights.value++
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        // Finishes a power switch that waited for a grant, or opens the next grant page it still needs.
        VoimaPower.onResume(this)?.let { runCatching { startActivity(it) } }
        Updater.get(this).windowOpen = true
    }

    override fun onPause() {
        super.onPause()
        Updater.get(this).windowOpen = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        val core = VoimaCore.get(this)
        VoimaService.start(this)
        setContent {
            VoimaTheme {
                val settings by core.settings.state.collectAsState()
                var rerun by rememberSaveable { mutableStateOf(false) }
                // Setup is mandatory: until it is finished the wizard is the whole app.
                if (!settings.onboardingDone || rerun) SetupWizard(core) { rerun = false }
                else AppShell(core, openAssistantSettings.value, openPower = openPower.value, openLights = openLights.value) { rerun = true }
            }
        }
    }

    companion object {
        /** A boolean extra: open on the Lights page (lights.md section 10, the panel's "More in Voimathor"). */
        const val EXTRA_OPEN_LIGHTS = "fi.voima.thor.extra.OPEN_LIGHTS"
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun AppShell(
    core: VoimaCore,
    openAssistantSettings: Int = 0,
    start: Dest = Dest.HOME,
    openPower: Int = 0,
    openLights: Int = 0,
    rerunSetup: () -> Unit,
) {
    var dest by rememberSaveable { mutableStateOf(start) }
    // The panel's Edit button: open the toggle editor (once per press, not on every return to the page).
    var editToggles by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(openAssistantSettings) {
        if (openAssistantSettings > 0) { dest = Dest.BOTTOM_SCREEN; editToggles = true }
    }
    androidx.compose.runtime.LaunchedEffect(openPower) { if (openPower > 0) dest = Dest.POWER }
    androidx.compose.runtime.LaunchedEffect(openLights) { if (openLights > 0) dest = Dest.LIGHTS }
    val railFocus = remember { Dest.entries.associateWith { FocusRequester() } }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Start with focus on the selected rail item so the first D-pad press is meaningful.
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { railFocus.getValue(dest).requestFocus() } }
    Column(
        Modifier.fillMaxSize().background(Voima.Surface).onPreviewKeyEvent { e ->
            // L1 / R1 switch screens from anywhere.
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val i = dest.ordinal
            when (e.key) {
                Key.ButtonL1 -> { dest = Dest.entries[(i - 1).mod(Dest.entries.size)]; true }
                Key.ButtonR1 -> { dest = Dest.entries[(i + 1).mod(Dest.entries.size)]; true }
                else -> false
            }
        },
    ) {
        // Header, as Cocoon's settings: a pill with the mark, then the app name.
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.background(Voima.Sunken, fi.voima.thor.ui.components.ChipShape).padding(horizontal = 8.dp, vertical = 4.dp)) {
                Image(painterResource(R.drawable.ic_mark), contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Txt("Voimathor", style = VoimaType.Title.copy(fontSize = 20.sp, lineHeight = 26.sp))
            Spacer(Modifier.weight(1f))
            // Closes the window only; the services (panel, power, sleep) keep running.
            val activity = ctx as? android.app.Activity
            Box(
                Modifier.size(40.dp)
                    .focusClick(fi.voima.thor.ui.components.ChipShape) { activity?.finishAndRemoveTask() }
                    .background(Voima.Sunken, androidx.compose.foundation.shape.CircleShape)
                    .semantics { contentDescription = "Close Voimathor" },
                contentAlignment = Alignment.Center,
            ) { RowIcon(Icons.Rounded.Close, size = 22.dp) }
        }
        // On the bottom screen (about 468 dp wide) the full rail would leave the pages too narrow: icons only there.
        val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp < CompactWidth
        Row(Modifier.fillMaxSize()) {
            // Category rail: entering the group focuses the selected item.
            Column(
                Modifier.width(if (compact) 68.dp else 196.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = if (compact) 8.dp else 12.dp, end = if (compact) 8.dp else 12.dp, top = 12.dp, bottom = 12.dp)
                    .focusProperties { enter = { railFocus.getValue(dest) } }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Dest.entries.forEach { d ->
                    val selected = d == dest
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp)
                            .focusRequester(railFocus.getValue(d))
                            .focusClick { dest = d }
                            .background(if (selected) Voima.Raised else androidx.compose.ui.graphics.Color.Transparent, fi.voima.thor.ui.components.RowShape)
                            .then(if (compact) Modifier.semantics { contentDescription = d.label } else Modifier)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (compact) Arrangement.Center else Arrangement.Start,
                    ) {
                        RowIcon(d.icon, tint = if (selected) Voima.Accent else Voima.Text, size = 22.dp)
                        if (!compact) {
                            Spacer(Modifier.width(12.dp))
                            Txt(d.label, style = VoimaType.RowTitle.copy(color = if (selected) Voima.Accent else Voima.Text), maxLines = 1)
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().focusGroup()) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(androidx.compose.runtime.key(dest) { rememberScrollState() }).padding(start = 12.dp, end = 16.dp, bottom = 16.dp)
                        .widthIn(max = 900.dp),
                ) {
                    when (dest) {
                        Dest.HOME -> HomeScreen(core) { dest = it }
                        Dest.POWER -> PowerScreen(core)
                        Dest.SLEEP -> SleepPage(core)
                        Dest.LIGHTS -> LightsPage()
                        Dest.BOTTOM_SCREEN -> BottomScreenPage(editToggles) { editToggles = false }
                        Dest.SETUP -> SetupScreen(rerunSetup)
                        Dest.ABOUT -> AboutScreen()
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

/** Below this width (the bottom screen) the rail shows icons only. */
private val CompactWidth = 600.dp
