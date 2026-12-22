package fi.voima.thor.ui

import fi.voima.thor.core.Words
import fi.voima.thor.core.str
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
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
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
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.settings.AppConfigResetter
import fi.voima.thor.service.VoimaService
import fi.voima.thor.BuildConfig
import fi.voima.thor.update.Changelog
import fi.voima.thor.update.Updater
import fi.voima.thor.ui.screens.WhatsNewDialog
import fi.voima.thor.ui.assistant.BottomScreenPage
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.assistant.AssistantTab
import fi.voima.thor.ui.components.SubPageTitle
import fi.voima.thor.ui.power.PowerTab
import fi.voima.thor.ui.screens.CaptureScreen
import fi.voima.thor.ui.screens.HomeScreen
import fi.voima.thor.ui.screens.PowerScreen
import fi.voima.thor.ui.screens.SystemScreen
import fi.voima.thor.ui.screens.UpdatePrompt
import fi.voima.thor.ui.lights.LightsPage
import fi.voima.thor.ui.sleep.SleepPage
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.ui.theme.VoimaType

class MainActivity : ComponentActivity() {
    /** Bumped when the panel's Edit button asks for the Bottom screen page (the panel's settings). */
    private val openAssistantSettings = mutableStateOf(0)

    /** Bumped when the panel asks for Bottom screen > Appearance. */
    private val openAppearance = mutableStateOf(0)

    /** Bumped when the Quick Settings tile's long press or panel asks for the Power page. */
    private val openPower = mutableStateOf(0)

    /** Bumped when the panel asks for Power > Performance. */
    private val openPowerTune = mutableStateOf(0)

    /** Bumped when the panel asks for the Power > Fan tab. */
    private val openFan = mutableStateOf(0)

    /** Bumped when the panel asks for Power > Overlay. */
    private val openOverlay = mutableStateOf(0)

    /** Bumped when the panel's Lights dialog asks for the Lights page ([EXTRA_OPEN_LIGHTS]). */
    private val openLights = mutableStateOf(0)

    /** Bumped when the panel asks for the Sleep page. */
    private val openSleep = mutableStateOf(0)

    /** Bumped when a hold on the Swap Screens tile asks for the apps that stay. */
    private val openSwapScreens = mutableStateOf(0)

    /** Counts the times Voimathor is opened (created, or brought back by a new intent); the update prompt asks once per open. */
    private val opens = mutableStateOf(0)

    private fun handle(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_ASSISTANT_SETTINGS, false) == true) openAssistantSettings.value++
        if (intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_APPEARANCE, false) == true) openAppearance.value++
        if (intent?.action == android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES ||
            intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_POWER, false) == true
        ) {
            openPower.value++
        }
        if (intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, false) == true) openPowerTune.value++
        if (intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_FAN, false) == true) openFan.value++
        if (intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_OVERLAY, false) == true) openOverlay.value++
        if (intent?.getBooleanExtra(EXTRA_OPEN_LIGHTS, false) == true) openLights.value++
        if (intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, false) == true) openSleep.value++
        if (intent?.getBooleanExtra(PanelOverlayHost.EXTRA_OPEN_SWAP_SCREENS, false) == true) openSwapScreens.value++
    }

    /** The shell answers every count above zero when it is built, so before setup replaces it the answered ones go. */
    private fun forgetRequests() {
        listOf(openAssistantSettings, openAppearance, openPower, openPowerTune, openFan, openOverlay, openLights, openSleep, openSwapScreens)
            .forEach { it.value = 0 }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        opens.value++
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        if (!Thor.supported()) return
        // Finishes a power switch that waited for a grant, or opens the next grant page it still needs.
        VoimaPower.onResume(this)?.let { runCatching { startActivity(it) } }
        Updater.get(this).windowOpen = true
    }

    override fun onPause() {
        super.onPause()
        if (!Thor.supported()) return
        Updater.get(this).windowOpen = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The language may have been picked in Android's settings, which recreates this window.
        Words.refresh()
        // A recreated window still holds the intent it was opened with; the saved page is where the player is.
        if (savedInstanceState == null) handle(intent)
        val core = VoimaCore.get(this)
        val previous = Changelog.recordOpen(this, core.settings.state.value.onboardingDone)
        VoimaService.start(this)
        setContent {
            VoimaTheme {
                SystemBars()
                val settings by core.settings.state.collectAsState()
                var since by rememberSaveable { mutableStateOf(previous) }
                var rerun by rememberSaveable { mutableStateOf(false) }
                // Leaving a rerun, either way, lands back on System where it was started.
                var backToSystem by rememberSaveable { mutableStateOf(false) }
                var resetting by remember { mutableStateOf(false) }
                val resetScope = rememberCoroutineScope()
                val leaveRerun = { rerun = false; backToSystem = true }
                // Setup is mandatory: until it is finished the wizard is the whole app; a rerun can be left. Off a
                // Thor the wizard only says so, even when a restored backup marks setup finished.
                if (!settings.onboardingDone || !Thor.supported()) SetupWizard(core) {
                    rerun = false
                    backToSystem = false
                    VoimaService.start(this@MainActivity)
                }
                else if (rerun) SetupWizard(core, exit = leaveRerun, finished = leaveRerun)
                else {
                    val nav = rememberAppNav(if (backToSystem) Dest.SYSTEM else Dest.HOME)
                    AppShell(
                        core, openAssistantSettings.value,
                        nav = nav,
                        openAppearance = openAppearance.value,
                        openPower = openPower.value,
                        openPowerTune = openPowerTune.value,
                        openFan = openFan.value,
                        openOverlay = openOverlay.value,
                        openLights = openLights.value,
                        openSleep = openSleep.value,
                        openSwapScreens = openSwapScreens.value,
                        rerunSetup = { forgetRequests(); rerun = true },
                        onResetAll = {
                            if (!resetting) {
                                resetting = true
                                forgetRequests()
                                rerun = false
                                backToSystem = false
                                resetScope.launch(Dispatchers.IO) {
                                    try {
                                        AppConfigResetter.resetAll(this@MainActivity)
                                    } finally {
                                        withContext(Dispatchers.Main) { resetting = false }
                                    }
                                }
                            }
                        },
                    )
                    val changes = remember(since) {
                        since?.let { Changelog.highlights(Changelog.read(this@MainActivity), it, BuildConfig.VERSION_CODE) }.orEmpty()
                    }
                    if (changes.isEmpty()) UpdatePrompt(opens.value)
                    else WhatsNewDialog(changes, dismiss = { since = null }) { route ->
                        since = null
                        nav.go(route)
                    }
                }
            }
        }
    }

    companion object {
        /** A boolean extra: open on the Lights page (the panel's "More in Voimathor"). */
        const val EXTRA_OPEN_LIGHTS = "fi.voima.thor.extra.OPEN_LIGHTS"
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun AppShell(
    core: VoimaCore,
    openAssistantSettings: Int = 0,
    start: Dest = Dest.HOME,
    openAppearance: Int = 0,
    openPower: Int = 0,
    openPowerTune: Int = 0,
    openFan: Int = 0,
    openOverlay: Int = 0,
    openLights: Int = 0,
    openSleep: Int = 0,
    openSwapScreens: Int = 0,
    onResetAll: () -> Unit = {},
    nav: AppNav = rememberAppNav(start),
    rerunSetup: () -> Unit,
) {
    val dest = nav.route.dest
    // Each outside request routes once per press (a counter), including while the window is already open.
    androidx.compose.runtime.LaunchedEffect(openAssistantSettings) {
        if (openAssistantSettings > 0) nav.go(AppRoute(Dest.BOTTOM_SCREEN, AssistantTab.EDIT_PANEL.name))
    }
    androidx.compose.runtime.LaunchedEffect(openAppearance) {
        if (openAppearance > 0) nav.go(AppRoute(Dest.BOTTOM_SCREEN, AssistantTab.APPEARANCE.name))
    }
    androidx.compose.runtime.LaunchedEffect(openPower) { if (openPower > 0) nav.select(Dest.POWER) }
    androidx.compose.runtime.LaunchedEffect(openPowerTune) { if (openPowerTune > 0) nav.go(AppRoute(Dest.POWER, PowerTab.TUNE.name)) }
    androidx.compose.runtime.LaunchedEffect(openFan) { if (openFan > 0) nav.go(AppRoute(Dest.POWER, PowerTab.FAN.name)) }
    androidx.compose.runtime.LaunchedEffect(openOverlay) { if (openOverlay > 0) nav.go(AppRoute(Dest.POWER, PowerTab.OVERLAY.name)) }
    androidx.compose.runtime.LaunchedEffect(openLights) { if (openLights > 0) nav.select(Dest.LIGHTS) }
    androidx.compose.runtime.LaunchedEffect(openSleep) { if (openSleep > 0) nav.select(Dest.SLEEP) }
    androidx.compose.runtime.LaunchedEffect(openSwapScreens) {
        if (openSwapScreens > 0) nav.go(AppRoute(Dest.BOTTOM_SCREEN, AssistantTab.SWAP_SCREENS.name))
    }
    androidx.activity.compose.BackHandler(enabled = nav.canGoBack) { nav.back() }
    val editingTiles = dest == Dest.BOTTOM_SCREEN && nav.route.child == AssistantTab.EDIT_PANEL.name
    val railFocus = remember { Dest.entries.associateWith { FocusRequester() } }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Start with focus on the selected rail item so the first D-pad press is meaningful.
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { railFocus.getValue(dest).requestFocus() } }
    Column(
        Modifier.fillMaxSize().background(Voima.Surface).onPreviewKeyEvent { e ->
            // The tile editor uses the shoulders to turn pages.
            if (editingTiles || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val i = dest.ordinal
            when (e.key) {
                Key.ButtonL1 -> { nav.select(Dest.entries[(i - 1).mod(Dest.entries.size)]); true }
                Key.ButtonR1 -> { nav.select(Dest.entries[(i + 1).mod(Dest.entries.size)]); true }
                else -> false
            }
        },
    ) {
        // On the bottom screen (about 468 dp wide) the full rail would leave the pages too narrow: icons only there.
        val compact = compactWidth()
        // The app bar: the mark, the app's name (the rail names the page; on the icon-only rail the page name shows
        // here instead), and Close.
        // Edit panel takes the whole screen: it has a title and Done of its own, and needs the room.
        if (!editingTiles) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.background(Voima.Sunken, fi.voima.thor.ui.components.ChipShape).padding(horizontal = 8.dp, vertical = 4.dp)) {
                Image(painterResource(R.drawable.ic_mark), contentDescription = "Voimathor", modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Txt(if (compact) dest.label else "Voimathor", style = VoimaType.Title.copy(fontSize = 20.sp, lineHeight = 26.sp), maxLines = 1)
            Spacer(Modifier.weight(1f))
            // Closes the window only; the services (panel, power, sleep) keep running.
            val activity = ctx as? android.app.Activity
            Box(
                Modifier.size(40.dp)
                    .focusClick(fi.voima.thor.ui.components.ChipShape) { nav.gate.leave { activity?.finishAndRemoveTask() } }
                    .background(Voima.Sunken, androidx.compose.foundation.shape.CircleShape)
                    .semantics { contentDescription = CloseLabel },
                contentAlignment = Alignment.Center,
            ) { RowIcon(Icons.Rounded.Close, size = 22.dp) }
        }
        Row(Modifier.fillMaxSize()) {
            // Category rail: entering the group focuses the selected item.
            if (!editingTiles) Column(
                Modifier.width(if (compact) 68.dp else 196.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = if (compact) 8.dp else 12.dp, end = if (compact) 8.dp else 12.dp, top = 12.dp, bottom = 12.dp)
                    .focusProperties { enter = { railFocus.getValue(dest) } }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Dest.entries.forEach { d ->
                    val selected = d == dest
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp)
                            .focusRequester(railFocus.getValue(d))
                            .focusClick { nav.select(d) }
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
            Column(Modifier.weight(1f).fillMaxHeight().focusGroup()) {
                // A child page's title row stays put above its scrolling content.
                nav.header?.let { h ->
                    Box(Modifier.padding(start = 12.dp, end = 16.dp, bottom = 4.dp)) { SubPageTitle(h.parent, h.title, h.onBack) }
                }
                // One scroll position per route: a child opens at its top and its parent keeps its place.
                val scroll = nav.scrolls.getOrPut(nav.route.scrollKey) { ScrollState(0) }
                Column(
                    Modifier.fillMaxSize().then(if (editingTiles) Modifier else Modifier.verticalScroll(scroll))
                        .padding(start = if (editingTiles) 16.dp else 12.dp, end = 16.dp, bottom = 16.dp)
                        .widthIn(max = 900.dp),
                ) {
                    CompositionLocalProvider(LocalNav provides nav) {
                        when (dest) {
                            Dest.HOME -> HomeScreen(core) { nav.go(it) }
                            Dest.BOTTOM_SCREEN -> BottomScreenPage()
                            Dest.POWER -> PowerScreen(core)
                            Dest.CAPTURE -> CaptureScreen()
                            Dest.SLEEP -> SleepPage(core)
                            Dest.LIGHTS -> LightsPage()
                            Dest.SYSTEM -> SystemScreen(rerunSetup, onResetAll = onResetAll)
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

/** What Close does, said where a screen reader and a hint can tell it apart from Back. */
val CloseLabel: String get() = str(R.string.close_window_services_keep_running)

/** The status and navigation bars take the page colour, with icons that read on it. */
@Composable
private fun SystemBars() {
    val view = androidx.compose.ui.platform.LocalView.current
    val surface = Voima.Surface.toArgb()
    val dark = Voima.Dark
    SideEffect {
        val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
        window.statusBarColor = surface
        window.navigationBarColor = surface
        window.navigationBarDividerColor = surface
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(surface))
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}
