package fi.voima.thor.panel.service

import fi.voima.thor.core.Feature
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.ShortcutScreen
import fi.voima.thor.core.Words
import fi.voima.thor.R
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.database.ContentObserver
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.ui.graphics.toArgb
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.core.TopScreen
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.controls.AndroidRefreshRateSettingsIo
import fi.voima.thor.panel.controls.AndroidTelemetryDataSource
import fi.voima.thor.panel.controls.AndroidThorPlatformGateway
import fi.voima.thor.panel.controls.ClearMemoryResult
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.FanControlBinder
import fi.voima.thor.panel.controls.OverviewProxyBinder
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.RefreshRateController
import fi.voima.thor.panel.controls.RefreshRateSettingsIo
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.TelemetryCollector
import fi.voima.thor.panel.controls.ThorControlState
import fi.voima.thor.panel.controls.ThorPlatformGateway
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.controls.TriggerMode
import fi.voima.thor.panel.edit.PanelEditState
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.ReplayPanelContract
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.host.ReplayTileState
import fi.voima.thor.panel.media.MediaAccess
import fi.voima.thor.panel.media.mediaOutputs
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.edit.PanelEditSnapshot
import fi.voima.thor.panel.edit.PanelEditStore
import fi.voima.thor.panel.edit.PanelEditor
import fi.voima.thor.panel.model.ButtonGate
import fi.voima.thor.panel.model.MinimizeTarget
import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelLayoutStore
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.model.TileOrderState
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.root.PanelDaemonClient
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.root.ScreenRecordState
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.PanelDialog
import fi.voima.thor.panel.ui.PanelIcons
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.PanelStatusBarState
import fi.voima.thor.panel.ui.QuickTogglePageRequest
import fi.voima.thor.panel.ui.QuickToggleTileUi
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.AndroidAppFacts
import fi.voima.thor.sound.OwnAudioCapture
import fi.voima.thor.sound.VoimaSpeakers
import fi.voima.thor.recents.AndroidsRecents
import fi.voima.thor.recents.ClosedGames
import fi.voima.thor.recents.WallpaperDim
import fi.voima.thor.recents.RecentApps
import fi.voima.thor.recents.RecentsFocusLock
import fi.voima.thor.recents.WorkerRecentsRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide singleton wiring all panel subsystems in-process:
 * - [PanelPrefs] (Direct-Boot-safe settings)
 * - [PanelLayoutStore] (`voima_panel_layout`)
 * - [PanelPrivilegedBridge] (C++ daemon + Java worker + shell fallback)
 * - [ThorSystemControls] & [RefreshRateController] & [TelemetryCollector]
 * - Host delegates ([PowerPanelContract], [ReplayPanelContract], [LightsPanelContract], [HostTilesContract])
 *
 * Exposes `StateFlow<ThorPanelUiState>` and [ThorPanelCallbacks] for [ThorPanelScreen], plus a
 * direct reactive read/write API for `:app`'s `ui/assistant/` settings pages.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PanelRuntime internal constructor(
    private val appContext: Context,
    private val platform: ThorPlatformGateway = AndroidThorPlatformGateway(appContext),
    refreshRateIo: ((PanelPrivilegedBridge) -> RefreshRateSettingsIo)? = null,
) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val firmware = VendorFirmware.of(appContext)
    val prefs: PanelPrefs = PanelPrefs(appContext)
    val layoutStore: PanelLayoutStore = PanelLayoutStore.create(appContext)

    val bridge: PanelPrivilegedBridge = PanelPrivilegedBridge(
        context = appContext,
        daemon = PanelDaemonClient(
            context = appContext,
            serviceComponent = "${appContext.packageName}/${ThorPanelService::class.java.name}",
            startAction = ThorPanelService.ACTION_START,
        ),
    )

    val controls: ThorSystemControls = ThorSystemControls(
        prefs = prefs,
        backend = bridge,
        platform = platform,
    )

    val fanControlBinder: FanControlBinder = FanControlBinder()
    val overviewProxyBinder: OverviewProxyBinder = OverviewProxyBinder(appContext, bridge)
    internal val recentsRoot = WorkerRecentsRoot(bridge.worker)
    private val appFacts by lazy { AndroidAppFacts(appContext) }
    /** In Your games or with Android's own mark for games, which most emulators leave out. */
    private val closedGames = ClosedGames(recentsRoot, scope) { it in VoimaPower.of(appContext).store.value.games || appFacts.isGame(it) }
    internal val recentApps = RecentApps(
        appContext, recentsRoot, onBottomApp = { onRequestDismissOverlay?.invoke(false) }, say = ::emitToast,
        bottomScreenOn = { controls.state.value.displayMode != DisplayMode.TOP_ONLY },
        buttonsStayBelow = { controls.state.value.focusLock == ThorSystemControls.FOCUS_LOCK_BOTTOM },
        homeApp = { display -> homeApp(display) },
        focusLock = object : RecentsFocusLock {
            override fun acquire() = controls.acquireRecentsFocusLock()
            override fun release(hold: fi.voima.thor.panel.controls.FocusLockHold) =
                controls.releaseRecentsFocusLock(hold)
        },
        swapStayApps = { swapStayApps },
        swapScreens = {
            val result = controls.swapScreens(swapStayApps)
            PowerPanelContract.delegate?.onScreensSwapped()
            result
        },
        installSession = { bridge.installWindowSessionProxy() },
        onClosed = closedGames::closed,
    )
    internal val wallpaperDim by lazy {
        WallpaperDim(
            scope = scope,
            readLive = { recentsRoot.getWallpaperDim() },
            writeQuiet = { recentsRoot.setWallpaperDim(it) },
            homeShowsWallpaper = {
                val pkg = homeAppTop?.takeIf { it.isNotEmpty() } ?: OverviewProxyBinder.resolveHomePackage(appContext)
                recentsRoot.homeShowsWallpaper(pkg)
            },
            readSaved = { prefs.savedWallpaperDim },
            writeSaved = { prefs.savedWallpaperDim = it },
            setProp = { k, v -> bridge.setSystemProperty(k, v) },
            isTouchOrAnimating = { recentApps.isOpen.value },
        )
    }

    internal val androidsRecents by lazy {
        AndroidsRecents(
            scope, recentsRoot, wanted = { replaceAndroidsRecents && controls.state.value.displayMode != DisplayMode.BOTTOM_ONLY },
            gestures = { Settings.Secure.getInt(appContext.contentResolver, "navigation_mode", 0) == GESTURES }, recentApps,
            openAndroids = { prefs.writeAsync { overviewProxyBinder.toggleRecents(Thor.TOP_DISPLAY) } },
            onWantedChanged = { wallpaperDim.setEnabled(it) },
        )
    }

    init {
        prefs.writeAsync { controls.restorePendingRecentsFocusLock() }
    }

    val refreshRate: RefreshRateController = RefreshRateController(
        io = refreshRateIo?.invoke(bridge) ?: AndroidRefreshRateSettingsIo(appContext, bridge),
    )

    val telemetry: TelemetryCollector = TelemetryCollector(
        dataSource = AndroidTelemetryDataSource(appContext, bridge, fanControlBinder),
        scope = scope,
    )

    /** Android's dark theme, for a panel theme that follows it. It can change by schedule with the panel open. */
    private val systemDark = MutableStateFlow(appContext.resources.configuration.isNight())

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toasts: SharedFlow<String> = _toasts.asSharedFlow()

    private val _activeTab = MutableStateFlow(initialTabFromPrefs())
    val activeTab: StateFlow<Int> = _activeTab.asStateFlow()

    private val _rememberedQuickTogglePage = MutableStateFlow(0)
    private val _pageRequest = MutableStateFlow<QuickTogglePageRequest?>(null)
    private var pageRequestSeq = 0L
    /** The Settings carousel page the open panel shows, whatever the remember-page policy. */
    @Volatile private var shownQuickTogglePage = 0
    private val _activeDialog = MutableStateFlow<PanelDialog?>(null)
    private val _recordingState = MutableStateFlow(ScreenRecordState())
    val recordingState: StateFlow<ScreenRecordState> = _recordingState.asStateFlow()
    private val _recordingStarting = MutableStateFlow(false)
    private val _displaysOff = MutableStateFlow(false)
    val displaysOff: StateFlow<Boolean> = _displaysOff.asStateFlow()

    private val _statusBarState = MutableStateFlow(PanelStatusBarState())
    /** Arranging the panel, shared by the panel and the page on the top screen. */
    val editor = PanelEditor(EditStore())
    private val _editDone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Done on the panel, or the panel closed while it was edited: the page on the top screen closes too. */
    val editDone: SharedFlow<Unit> = _editDone.asSharedFlow()
    private val _setupPreviewActive = MutableStateFlow(false)
    val setupPreviewActive: StateFlow<Boolean> = _setupPreviewActive.asStateFlow()
    /** Setup is on the top screen. Home then leaves setup in place of closing the panel. Read on AYN's binder thread. */
    @Volatile var setupInFront = false
    /** Setup shows on the top screen and goes on below, so its part comes back when the player closes their panel. */
    val setupHasBottom: Boolean get() = setupInFront && _setupPreviewActive.value
    /** The player's own panel is open over setup's part of the bottom screen, which waits under it as it is. */
    private val _panelOverSetup = MutableStateFlow(false)
    val panelOverSetup: StateFlow<Boolean> = _panelOverSetup.asStateFlow()
    /** The Settings page the present setup step asked for, or null. */
    private var setupPage: Int? = null
    /** Our keyboard is on the bottom screen. */
    val keyboardOpen = MutableStateFlow(false)
    /** Presses of the AYN button while setup had the bottom screen. Setup answers them. */
    val aynPressesInSetup = MutableStateFlow(0)
    private val _setupCompanion = MutableStateFlow(SetupCompanionState())
    val setupCompanion: StateFlow<SetupCompanionState> = _setupCompanion.asStateFlow()

    private val _stockPerformanceMode = MutableStateFlow(0)
    private val _stockFanMode = MutableStateFlow(4)
    private val _stockFanSpeed = MutableStateFlow(50)
    private val fanSpeedWrites = AtomicInteger()

    private val _uiState = MutableStateFlow(ThorPanelUiState())
    val uiState: StateFlow<ThorPanelUiState> = _uiState.asStateFlow()
    internal val uiStateBuildCount = AtomicInteger()

    @Volatile
    private var overlayVisible: Boolean = false
    private var overlayIdleDimmed: Boolean = false
    @Volatile private var panelUnused: Boolean = false
    private val _gameInFront = MutableStateFlow(false)
    private var statusPollJob: Job? = null
    private var lastRxBytes: Long = -1L
    private var lastRxSampleMs: Long = 0L

    // Hooks wired by ThorPanelService while running.
    @Volatile var onRequestDismissOverlay: ((immediate: Boolean) -> Unit)? = null
    /** Dismisses the panel because the bottom screen is turning off (remembering to bring it back on wake). */
    @Volatile var onRequestDismissOverlayForScreenOff: (() -> Unit)? = null
    /** Shows the panel again at once on [tab] after it was hidden only for a capture of the bottom screen. */
    @Volatile var onRequestReshowOverlay: ((tab: Int) -> Unit)? = null
    @Volatile var onRequestReserveScreenRecord: (() -> Long?)? = null
    @Volatile var onRequestStartScreenRecord: ((gen: Long, targetMode: Int, restoreTab: Int?, restorePage: Int?) -> Unit)? = null
    @Volatile var onRequestStopScreenRecord: (() -> Unit)? = null
    @Volatile var onRequestDisplaysOff: ((off: Boolean) -> Unit)? = null
    /** A controller shortcut uses the press of the AYN button that is down, so it does nothing else. */
    @Volatile var onAynButtonClaimed: (() -> Unit)? = null
    /** Opens the panel, or closes it, as a press of the AYN button does. */
    @Volatile var onRequestTogglePanel: (() -> Unit)? = null
    /** Not the main thread: a slow frame there would hold up a press the game waits for. Starts with the first shortcut. */
    private val buttonHandler by lazy { Handler(android.os.HandlerThread("voima-buttons").apply { start() }.looper) }
    /** Which presses the system and the game get, asked for each one while the panel service runs. */
    val buttonGate = ButtonGate(
        now = android.os.SystemClock::elapsedRealtime,
        later = { ms, block -> buttonHandler.postDelayed(block, ms) },
        cancel = { buttonHandler.removeCallbacks(it) },
    )
    /** Debug-only hook to feed ThorPanelService.onButton directly through the real ButtonGate. */
    @Volatile var debugButton: ((String, Boolean) -> Boolean)? = null
    /** The buttons to ask AYN's mapping service for, and the ones it asks about now. */
    val wantedButtons = MutableStateFlow(setOf(ButtonGate.HOME))
    val heardButtons = MutableStateFlow(emptySet<Int>())
    private val _keepsHomeLock = MutableStateFlow(prefs.getBoolean(KEY_KEEPS_HOME_LOCK, false))
    /**
     * AYN's Home lock is off only because the shortcuts keep to it themselves ([fi.voima.thor.core.helper.Request.HomeLock]).
     * Stored, so a crash of both the app and the helper doesn't pass for the player's choice.
     */
    val keepsHomeLock: StateFlow<Boolean> = _keepsHomeLock.asStateFlow()

    fun setKeepsHomeLock(keeps: Boolean) {
        if (keeps == _keepsHomeLock.value) return
        prefs.putBoolean(KEY_KEEPS_HOME_LOCK, keeps)
        _keepsHomeLock.value = keeps
    }

    /** The player wants one press of Home to do nothing, and two to go home: AYN's own setting, whoever keeps to it now. Never without that setting. */
    val homeNeedsTwo: Flow<Boolean> by lazy {
        combine(watchSystemInt(KEY_HOME_LOCK, MutableStateFlow(1)), keepsHomeLock) { lock, kept -> firmware.has(KEY_HOME_LOCK) && (kept || lock == 1) }.distinctUntilChanged()
    }
    /** Runs what the player picked for the AYN button. */
    @Volatile var onShortcutAction: ((ShortcutPick) -> Unit)? = null
    /** Opens the keyboard and touchpad over the panel. */
    @Volatile var onRequestKeyboard: (() -> Unit)? = null
    /** Turns a bottom screen on that went off by itself, without the panel, and then runs the shortcut that needs it. */
    @Volatile var onRequestUnusedBottomScreen: ((then: () -> Unit) -> Unit)? = null
    /**
     * Opens the bottom panel on its Settings page for the app, which then leaves it open: only the player closes it. With
     * [always] an open panel goes to that page too. On the lock screen it waits for the unlock: Android starts the app's
     * window again while it still says locked.
     */
    @Volatile var onRequestShowForApp: ((always: Boolean) -> Unit)? = null

    fun onDisplaysOffChanged(off: Boolean) {
        _displaysOff.value = off
    }

    val callbacks: ThorPanelCallbacks = ThorPanelCallbacks(
        onSelectTab = { tab ->
            selectTab(tab)
        },
        onTasksClick = {
            _activeDialog.value = null
            val tab = _activeTab.value
            val page = shownQuickTogglePage
            onRequestDismissOverlay?.invoke(false)
            val reshowGen = screenshotReshowGen.get()
            recentAppsOr {
                prefs.writeAsync {
                    val ok = overviewProxyBinder.toggleBottomRecents()
                    if (!ok) {
                        // Root can take seconds to say no, and the screen may be off by then.
                        scope.launch(Dispatchers.Main.immediate) {
                            if (screenshotReshowGen.get() == reshowGen) reshowAfterCapture(tab, page)
                        }
                        emitToast(str(R.string.couldnt_open_recent_apps))
                    }
                }
            }
        },
        onCloseClick = { onRequestDismissOverlay?.invoke(false) },
        onReportClick = {
            _activeDialog.value = null
            launchTopScreenApp(PanelOverlayHost.EXTRA_OPEN_PROBLEM_REPORT, str(R.string.report_a_problem))
        },
        onEditClick = {
            _activeDialog.value = null
            val inSetup = onEditInSetup
            if (inSetup != null) inSetup() else launchTopScreenApp(PanelOverlayHost.EXTRA_OPEN_ASSISTANT_SETTINGS, str(R.string.edit_panel))
        },
        mediaOutputs = { select ->
            withContext(Dispatchers.IO) {
                val outputs = bridge.worker.mediaOutputs(select) ?: appContext.mediaOutputs()
                if (select != null) VoimaSpeakers.outputPicked()
                outputs
            }
        },
        remoteRoutes = { player, session, target ->
            withContext(Dispatchers.IO) {
                if (MediaAccess.granted(appContext)) bridge.worker.remoteRoutes(player, session, target) else null
            }
        },
        onOpenPlayer = { player ->
            // The panel's own screen, where the island was tapped; the game on top keeps running.
            val pm = appContext.packageManager
            val appName = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(player, 0)).toString()
            }.getOrDefault(player)
            val intent = pm.getLaunchIntentForPackage(player)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val bottom = runCatching { ActivityOptions.makeBasic().setLaunchDisplayId(Thor.BOTTOM_DISPLAY).toBundle() }.getOrNull()
            val launched = intent != null && bottom != null && runCatching {
                appContext.startActivity(intent, bottom)
                true
            }.getOrDefault(false)
            if (launched) {
                onRequestDismissOverlay?.invoke(false)
            } else {
                emitToast(str(R.string.couldnt_open_x, appName))
            }
        },
        onStopRecordingClick = {
            onRequestStopScreenRecord?.invoke()
        },
        onConfirmCleanMemory = {
            runCleanMemory()
        },
        onConfirmDisableController = {
            prefs.writeAsync {
                if (!controls.setControllerStyle(ControllerStyle.DISABLED)) {
                    emitToast(str(R.string.couldnt_turn_off_built_in_controller))
                }
            }
        },
        onSelectDisplayMode = { targetMode ->
            if (targetMode == DisplayMode.TOP_ONLY &&
                controls.state.value.displayMode != DisplayMode.TOP_ONLY &&
                !noMoreCloseTip
            ) {
                _activeDialog.value = PanelDialog.CloseBottomScreenTip
            } else {
                switchDisplayMode(targetMode, saveCloseTip = false)
            }
        },
        onSwapScreensClick = {
            runSwapScreens()
        },
        onSwapScreensLongClick = {
            if (!editing) handleQuickTileLongClick(PanelTile.SWAP_SCREENS)
        },
        // Brightness setters queue their own latest-value-wins display writes; going through
        // prefs.writeAsync would put every drag step behind refreshAll and other panel jobs.
        onDualBrightnessChange = { pct, temp ->
            PanelEvents.slider("Both brightness", pct, temp)
            controls.setDualBrightness(pct, temp)
        },
        onTopBrightnessChange = { pct, temp ->
            PanelEvents.slider("Top brightness", pct, temp)
            controls.setTopBrightness(pct, temp)
        },
        onBottomBrightnessChange = { pct, temp ->
            PanelEvents.slider("Bottom brightness", pct, temp)
            controls.setBottomBrightness(pct, temp)
        },
        onStickLightsSliderChange = { pct, temp ->
            val lights = LightsPanelContract.delegate
            if (lights != null) {
                lights.setBrightness(pct)
            } else {
                controls.setStockLightsBrightness(pct, temp)
            }
        },
        onDualVolumeChange = { pct, temp ->
            PanelEvents.slider("Both volume", pct, temp)
            controls.setDualVolume(pct, temp)
        },
        onTopVolumeChange = { pct, temp ->
            PanelEvents.slider("Top volume", pct, temp)
            controls.setPrimaryVolume(pct, temp)
        },
        onBottomVolumeChange = { pct, temp ->
            PanelEvents.slider("Bottom volume", pct, temp)
            controls.setSecondaryVolume(pct, temp)
        },
        onVolumeIconClick = { slider ->
            PanelEvents.record("Volume", "speaker of ${slider.name.lowercase()} tapped")
            controls.toggleMute(slider)
        },
        onToggleRefreshRate = {
            if (Thor.has(Feature.REFRESH_RATE)) refreshRate.toggleRefreshRate()
        },
        onToggleTempUnit = {
            tempFahrenheit = !tempFahrenheit
        },
        onQuickTileClick = { tile ->
            if (!editing) handleQuickTileClick(tile)
        },
        onQuickTileLongClick = { tile ->
            if (!editing) handleQuickTileLongClick(tile)
        },
        editor = editor,
        onEditDone = { _editDone.tryEmit(Unit) },
        onQuickTogglePageChanged = { page ->
            shownQuickTogglePage = page
            if (rememberLastQuickTogglePage) {
                _rememberedQuickTogglePage.value = page
            }
            readUnannounced()
        },
        onPageRequestHandled = { seq ->
            _pageRequest.update { if (it?.seq == seq) null else it }
        },
        onDismissDialog = {
            _activeDialog.value = null
        },
        onSelectPerformanceMode = { mode ->
            val power = PowerPanelContract.delegate
            if (power != null) {
                power.setPerformanceMode(mode)
            } else {
                prefs.writeAsync {
                    // Selecting High Performance (2) when fan is off (0) requires switching fan to Smart (4) first.
                    if (mode == 2 && _stockFanMode.value == 0) {
                        if (!writeSystemInt(KEY_FAN_MODE, 4)) {
                            emitToast(str(R.string.couldnt_change_performance_mode))
                            return@writeAsync
                        }
                        _stockFanMode.value = 4
                    }
                    if (writeSystemInt(KEY_PERFORMANCE_MODE, mode)) {
                        _stockPerformanceMode.value = mode
                    } else {
                        emitToast(str(R.string.couldnt_change_performance_mode))
                    }
                }
            }
        },
        onSelectFanMode = { mode ->
            val power = PowerPanelContract.delegate
            if (power != null) {
                power.setFanMode(mode)
            } else {
                prefs.writeAsync {
                    if (writeSystemInt(KEY_FAN_MODE, mode)) {
                        _stockFanMode.value = mode
                    } else {
                        emitToast(str(R.string.couldnt_change_fan_mode))
                    }
                }
            }
        },
        onCustomFanSpeedChange = { speed, temp ->
            val power = PowerPanelContract.delegate
            if (power != null) {
                power.setCustomFanSpeed(speed, temp)
            } else {
                fanSpeedWrites.incrementAndGet()
                _stockFanSpeed.value = speed
                prefs.writeAsync {
                    // With a newer speed waiting this one is out of date: the fan would only trail behind the finger.
                    val ok = fanSpeedWrites.get() > 1 || writeSystemInt(KEY_FAN_SPEED, speed)
                    fanSpeedWrites.decrementAndGet()
                    if (!ok && !temp) {
                        refreshStockPowerAndFan()
                        emitToast(str(R.string.couldnt_set_fan_speed))
                    }
                }
            }
        },
        onSelectFocusMode = { mode ->
            prefs.writeAsync {
                if (!controls.setFocusLock(mode)) {
                    emitToast(str(R.string.couldnt_change_focus_mode))
                }
            }
        },
        onSelectControllerStyle = { style ->
            if (style == ControllerStyle.DISABLED && controls.state.value.controllerStyle != ControllerStyle.DISABLED) {
                _activeDialog.value = PanelDialog.ConfirmDisableController
            } else {
                prefs.writeAsync {
                    if (!controls.setControllerStyle(style)) {
                        emitToast(str(R.string.couldnt_change_controller_layout))
                    }
                }
            }
        },
        onSelectTheme = { id ->
            themeId = id
        },
        onSelectCustomAccent = { argb ->
            customAccentArgb = argb
        },
        onSelectTriggerMode = { mode ->
            prefs.writeAsync {
                if (!controls.setTriggerMode(mode)) {
                    emitToast(str(R.string.couldnt_change_trigger_mode))
                }
            }
        },
        onSelectMinimizeTarget = { minimizeTarget = it },
        onSelectFpsTarget = { option ->
            HostTilesContract.delegate?.choose(HostTileId.FPS_TARGET, option)
        },
        onCaptureScreenshot = { target, combineBoth ->
            screenshotCombineBoth = combineBoth
            _activeDialog.value = null
            triggerScreenshotCapture(target, combineBoth)
        },
        onScreenshotCombineChange = { combine ->
            screenshotCombineBoth = combine
        },
        onStartScreenRecord = ::startRecording,
        onRecordInternalAudioChange = { enabled ->
            recordInternalAudio = enabled
        },
        onRecordMicrophoneChange = { enabled ->
            recordMicrophone = enabled
        },
        onRecordFpsChange = { fps ->
            recordFps = if (fps == 30) 30 else 60
        },
        onSaveReplay = { optionId ->
            _activeDialog.value = null
            ReplayPanelContract.delegate?.save(optionId)
        },
        onReplayEnabledChange = { enabled ->
            ReplayPanelContract.delegate?.setEnabled(enabled)
        },
        onLightsSetSticks = { sticks ->
            val lights = LightsPanelContract.delegate
            if (lights != null) {
                lights.setSticks(sticks)
            } else {
                prefs.writeAsync {
                    if (!controls.setStockLightsEnabled(sticks != Sticks.OFF)) {
                        emitToast(str(R.string.couldnt_change_stick_lights))
                    }
                }
            }
        },
        onLightsSetBrightness = { pct, temp ->
            val lights = LightsPanelContract.delegate
            if (lights != null) {
                lights.setBrightness(pct)
            } else {
                controls.setStockLightsBrightness(pct, temp)
            }
        },
        onLightsPickChip = { chipId ->
            LightsPanelContract.delegate?.pick(chipId)
        },
        onLightsSetSameColour = { same -> LightsPanelContract.delegate?.setSameColour(same) },
        onLightsPickColour = { right, colour -> LightsPanelContract.delegate?.pickColour(right, colour) },
        onLightsOpenInApp = {
            val lights = LightsPanelContract.delegate
            if (lights != null && lights.openApp()) {
                _activeDialog.value = null
            } else {
                launchTopScreenApp(PanelOverlayHost.EXTRA_OPEN_LIGHTS, str(R.string.lights), dismissDialogOnSuccess = true)
            }
        },
        onConfirmCloseBottomScreen = { doNotShowAgain ->
            _activeDialog.value = null
            switchDisplayMode(DisplayMode.TOP_ONLY, saveCloseTip = doNotShowAgain)
        },
        onIdleDimChanged = { dimmed ->
            onOverlayIdleDimChanged(dimmed)
        },
        onUnusedChanged = ::onPanelUnusedChanged,
    )

    private val linkedVolume = LinkedVolumeListener(appContext) { prefs.writeAsync { controls.onExternalVolumeChanged() } }

    init {
        controls.onNotice = ::emitToast
        appContext.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                systemDark.value = newConfig.isNight()
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        })
        startUiStateAggregation()
        followLinkedVolume()
        scope.launch { layoutStore.layout.collect { updateTelemetryLifecycle() } }
    }

    // -------------------------------------------------------------------------
    // Public read/write API for the app's `ui/assistant/` pages
    // -------------------------------------------------------------------------

    val layout: StateFlow<PanelLayout> get() = layoutStore.layout

    fun setLayout(next: PanelLayout) = layoutStore.set(next)
    fun updateLayout(transform: (PanelLayout) -> PanelLayout): PanelLayout = layoutStore.update(transform)

    fun getTileOrderState() = prefs.tileOrder(computeSupportedTileKeys())

    fun placeTile(key: String, index: Int): TileOrderState {
        val supported = computeSupportedTileKeys()
        return prefs.updateTiles(supported) { TileOrder.place(it, key, index, supported) }
    }

    fun setTileEnabled(key: String, enabled: Boolean): TileOrderState {
        val supported = computeSupportedTileKeys()
        return prefs.updateTiles(supported) { TileOrder.toggleEnabled(it, key, enabled, supported) }
    }

    fun addTileLast(key: String): TileOrderState =
        prefs.updateTiles(computeSupportedTileKeys()) { TileOrder.addLast(it, key) }

    fun moveTile(fromIndex: Int, toIndex: Int) =
        prefs.updateTiles(computeSupportedTileKeys()) { TileOrder.move(it, fromIndex, toIndex) }

    fun restoreTiles(saved: TileOrderState, expected: TileOrderState? = null): TileOrderState {
        val supported = computeSupportedTileKeys()
        return prefs.updateTiles(supported) {
            if (expected != null && it != expected) it
            else TileOrder.normalize(
                saved.orderCsv(), saved.disabledCsv(), saved.knownCsv(), supported, pageStartsCsv = saved.pageStartsCsv(),
            )
        }
    }

    fun resetTileOrder(): TileOrderState {
        val supported = computeSupportedTileKeys()
        return prefs.updateTiles(supported) { TileOrder.normalize(null, null, null, supported) }
    }

    /**
     * Dismisses any active panel overlay/preview/edit mode, clears CE + DE panel preferences and layout,
     * and resets in-memory panel UI state back to clean defaults.
     */
    fun resetToDefaults() {
        _activeDialog.value = null
        setEditing(false)
        setSetupCompanion(SetupCompanionState(active = false))
        controls.setExtraDim(false)
        scope.launch { onRequestDismissOverlay?.invoke(true) }
        prefs.clearAll()
        layoutStore.clearAll(appContext)
        // Setup starts over, and until it is finished the stock panel has the AYN button. Left frozen it would also
        // stall every screen broadcast, as the service thaws it only while it takes over.
        prefs.writeAsync { handBackStock() }
        _activeTab.value = initialTabFromPrefs()
        _rememberedQuickTogglePage.value = 0
        shownQuickTogglePage = 0
        _pageRequest.value = null
    }

    var themeId: Int
        get() = PanelThemeId.migrate(prefs.getInt(PanelPrefs.KEY_APP_THEME_MODE, PanelThemeId.DEFAULT))
        set(value) {
            val id = PanelThemeId.migrate(value)
            prefs.putInt(PanelPrefs.KEY_APP_THEME_MODE, id)
            writeSystemThemeMode()
        }

    /** AYN's own panel is dark or light as ours is. */
    private val systemThemeMode: Int get() = PanelThemeId.toSystemThemeMode(themeId, customThemeColors)

    private fun writeSystemThemeMode() {
        val mode = systemThemeMode
        prefs.writeAsync { writeSystemInt(KEY_TCC_THEME_MODE, mode) }
    }

    var panelStyle: PanelStyle
        get() = prefs.panelStyle
        set(value) { prefs.panelStyle = value }

    var customAccentArgb: Int
        get() = prefs.getInt(PanelPrefs.KEY_CUSTOM_ACCENT_ARGB, PanelThemes.DEFAULT_CUSTOM_ACCENT.toArgb())
        set(value) = prefs.putInt(PanelPrefs.KEY_CUSTOM_ACCENT_ARGB, value)

    var customThemeColors: CustomThemeColors
        get() = prefs.customThemeColors
        set(value) {
            val before = systemThemeMode
            prefs.customThemeColors = value
            if (systemThemeMode != before) writeSystemThemeMode()
        }

    var panelFont: PanelFont
        get() = prefs.panelFont
        set(value) { prefs.panelFont = value }

    var overlayTransparencyPercent: Int
        get() = prefs.getInt(PanelPrefs.KEY_OVERLAY_TRANSPARENCY_PERCENT, 0).coerceIn(0, 100)
        set(value) = prefs.putInt(PanelPrefs.KEY_OVERLAY_TRANSPARENCY_PERCENT, value.coerceIn(0, 100))

    var overlayCardTransparencyPercent: Int
        get() = prefs.getInt(PanelPrefs.KEY_OVERLAY_CARD_TRANSPARENCY_PERCENT, 0).coerceIn(0, 100)
        set(value) = prefs.putInt(PanelPrefs.KEY_OVERLAY_CARD_TRANSPARENCY_PERCENT, value.coerceIn(0, 100))

    var overlayBlurPercent: Int
        get() = prefs.getInt(PanelPrefs.KEY_OVERLAY_BLUR_PERCENT, DEFAULT_BLUR_PERCENT).coerceIn(0, 100)
        set(value) = prefs.putInt(PanelPrefs.KEY_OVERLAY_BLUR_PERCENT, value.coerceIn(0, 100))

    var oledPixelShift: Boolean
        get() = prefs.oledPixelShift
        set(value) { prefs.oledPixelShift = value }

    var oledIdleAutoDim: Boolean
        get() = prefs.oledIdleAutoDim
        set(value) { prefs.oledIdleAutoDim = value }

    var bottomOffWhenIdle: Boolean
        get() = prefs.bottomOffWhenIdle
        set(value) { prefs.bottomOffWhenIdle = value }

    var hwShortPressEnabled: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_HW_SHORT_PRESS_ENABLED, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_HW_SHORT_PRESS_ENABLED, value)

    var hwLongPressEnabled: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_HW_LONG_PRESS_ENABLED, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_HW_LONG_PRESS_ENABLED, value)

    /**
     * What a press of the AYN button does, or null for nothing; the panel unless something else was picked. The switches of
     * the press and the hold stay apart from their actions, for builds from before the choice.
     */
    var hwPressAction: ShortcutPick?
        get() = if (hwShortPressEnabled) aynPick(PanelPrefs.KEY_HW_PRESS_ACTION, PanelPrefs.KEY_HW_PRESS_SCREEN) ?: ShortcutPick(ShortcutAction.PANEL) else null
        set(value) {
            putAynPick(PanelPrefs.KEY_HW_PRESS_ACTION, PanelPrefs.KEY_HW_PRESS_SCREEN, value)
            hwShortPressEnabled = value != null
        }

    /** What a hold of the AYN button does, or null for nothing; the bottom screen off unless something else was picked. */
    var hwHoldAction: ShortcutPick?
        get() = if (hwLongPressEnabled) aynPick(PanelPrefs.KEY_HW_HOLD_ACTION, PanelPrefs.KEY_HW_HOLD_SCREEN) ?: ShortcutPick(ShortcutAction.BOTTOM_SCREEN) else null
        set(value) {
            putAynPick(PanelPrefs.KEY_HW_HOLD_ACTION, PanelPrefs.KEY_HW_HOLD_SCREEN, value)
            hwLongPressEnabled = value != null
        }

    /** What two quick presses of the AYN button do, or null for nothing. */
    var hwDoublePressAction: ShortcutPick?
        get() = aynPick(PanelPrefs.KEY_HW_DOUBLE_PRESS_ACTION, PanelPrefs.KEY_HW_DOUBLE_PRESS_SCREEN)
        set(value) = putAynPick(PanelPrefs.KEY_HW_DOUBLE_PRESS_ACTION, PanelPrefs.KEY_HW_DOUBLE_PRESS_SCREEN, value)

    /** An older build changes only the action, so the screen is kept with the action it was picked for and counts for no other. */
    private fun aynPick(actionKey: String, screenKey: String): ShortcutPick? {
        val action = prefs.getString(actionKey)
        return ShortcutPick.decode(action, prefs.getString(screenKey)?.substringAfter("$action ", ""))
    }

    private fun putAynPick(actionKey: String, screenKey: String, pick: ShortcutPick?) {
        prefs.putString(actionKey, pick?.encode().orEmpty())
        prefs.putString(screenKey, pick?.screen?.let { "${pick.encode()} ${it.name}" }.orEmpty())
    }

    var rememberLastTab: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_REMEMBER_LAST_TAB, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_REMEMBER_LAST_TAB, value)

    var rememberLastQuickTogglePage: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_REMEMBER_LAST_QUICK_TOGGLE_PAGE, true)
        set(value) {
            prefs.putBoolean(PanelPrefs.KEY_REMEMBER_LAST_QUICK_TOGGLE_PAGE, value)
            if (!value) _rememberedQuickTogglePage.value = 0
        }

    var noMoreCloseTip: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_NO_MORE_CLOSE_TIP, false)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_NO_MORE_CLOSE_TIP, value)

    var showLedBrightnessSlider: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_LED_BRIGHTNESS_SLIDER, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_LED_BRIGHTNESS_SLIDER, value)

    var showSwapScreensButton: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_SWAP_SCREENS_BUTTON, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_SWAP_SCREENS_BUTTON, value)

    /** Packages Swap Screens leaves where they are, such as a game launcher that isn't Android's home app. */
    var swapStayApps: Set<String>
        get() = prefs.getString(PanelPrefs.KEY_SWAP_STAY_APPS).orEmpty().split(',').filterTo(mutableSetOf()) { it.isNotBlank() }
        set(value) = prefs.putString(PanelPrefs.KEY_SWAP_STAY_APPS, value.sorted().joinToString(","))

    /** The packages the Home button and the Home shortcuts open on each screen; null for Android's own home. */
    var homeAppTop: String?
        get() = prefs.getString(PanelPrefs.KEY_HOME_APP_TOP)?.ifBlank { null }
        set(value) = prefs.putString(PanelPrefs.KEY_HOME_APP_TOP, value)

    var homeAppBottom: String?
        get() = prefs.getString(PanelPrefs.KEY_HOME_APP_BOTTOM)?.ifBlank { null }
        set(value) = prefs.putString(PanelPrefs.KEY_HOME_APP_BOTTOM, value)

    fun homeApp(display: Int): String? = if (display == Thor.BOTTOM_DISPLAY) homeAppBottom else homeAppTop

    /** Voimathor's recent apps comes in the place of Android's on the top screen. */
    var replaceAndroidsRecents: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_REPLACE_ANDROIDS_RECENTS, true)
        set(value) {
            prefs.putBoolean(PanelPrefs.KEY_REPLACE_ANDROIDS_RECENTS, value)
            scope.launch { androidsRecents.sync() }
        }

    /** Both screens always have the same volume, whatever changes it. */
    var linkVolume: Boolean
        get() = controls.volumesLinked
        set(value) = controls.linkVolumes(value)

    val homeAppPicked: Boolean get() = homeAppTop != null || homeAppBottom != null

    /** Every text field opens the bottom screen's keyboard in place of the player's own. */
    var keyboardForTextFields: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_KEYBOARD_FOR_TEXT_FIELDS, false)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_KEYBOARD_FOR_TEXT_FIELDS, value)

    /** Letter order for Type; [fi.voima.thor.panel.keyboard.TypeLayout.AUTO] follows the Thor's language. */
    var keyboardLayout: fi.voima.thor.panel.keyboard.TypeLayout
        get() = fi.voima.thor.panel.keyboard.TypeLayout.fromId(prefs.getString(PanelPrefs.KEY_KEYBOARD_LAYOUT))
        set(value) {
            val before = keyboardLayout
            if (value == fi.voima.thor.panel.keyboard.TypeLayout.RUSSIAN && before != value) keyboardLatin = before
            keyboardRussian = null
            prefs.putString(PanelPrefs.KEY_KEYBOARD_LAYOUT, value.id)
        }

    /** What [keyboardLayout] was before Russian was chosen: the letters its language key goes back to. */
    var keyboardLatin: fi.voima.thor.panel.keyboard.TypeLayout
        get() = fi.voima.thor.panel.keyboard.TypeLayout.fromId(prefs.getString(PanelPrefs.KEY_KEYBOARD_LATIN))
        set(value) = prefs.putString(PanelPrefs.KEY_KEYBOARD_LATIN, value.id)

    /** Where Type's language key left it: Russian or not. Null when that is what [keyboardLayout] starts with. */
    var keyboardRussian: Boolean?
        get() = if (prefs.contains(PanelPrefs.KEY_KEYBOARD_RUSSIAN)) prefs.getBoolean(PanelPrefs.KEY_KEYBOARD_RUSSIAN, false) else null
        set(value) = if (value == null) prefs.remove(PanelPrefs.KEY_KEYBOARD_RUSSIAN) else prefs.putBoolean(PanelPrefs.KEY_KEYBOARD_RUSSIAN, value)

    var keyboardPlace: fi.voima.thor.panel.keyboard.KeyPlace
        get() = fi.voima.thor.panel.keyboard.KeyPlace.fromId(prefs.getString(PanelPrefs.KEY_KEYBOARD_PLACE))
        set(value) = prefs.putString(PanelPrefs.KEY_KEYBOARD_PLACE, value.id)

    /** The keyboard's own theme and accent. */
    var keyboardColours: fi.voima.thor.panel.keyboard.KeyboardColours
        get() = fi.voima.thor.panel.keyboard.KeyboardColours(
            fi.voima.thor.panel.keyboard.KeyboardColours.knownTheme(prefs.getInt(PanelPrefs.KEY_KEYBOARD_THEME, 0)) ?: 0,
            fi.voima.thor.panel.keyboard.KeyboardColours.knownAccent(prefs.getInt(PanelPrefs.KEY_KEYBOARD_ACCENT, 0)) ?: 0,
        )
        set(value) {
            prefs.putInt(PanelPrefs.KEY_KEYBOARD_THEME, value.theme)
            prefs.putInt(PanelPrefs.KEY_KEYBOARD_ACCENT, value.accent)
        }

    /** Which of Type, Game and Touchpad the keyboard shows, in the bar's order. Never empty. */
    var keyboardModes: List<fi.voima.thor.panel.keyboard.KeyboardMode>
        get() = fi.voima.thor.panel.keyboard.KeyboardMode.parse(prefs.getString(PanelPrefs.KEY_KEYBOARD_MODES))
        set(value) = prefs.putString(PanelPrefs.KEY_KEYBOARD_MODES, fi.voima.thor.panel.keyboard.KeyboardMode.store(value))

    /** Type opens for text fields only while it is shown; otherwise they get the player's own keyboard. */
    val keyboardTakesTextFields: Boolean
        get() = keyboardForTextFields && fi.voima.thor.panel.keyboard.KeyboardMode.TYPE in keyboardModes

    /** A short tick of the motor as a key of Type goes down. */
    var keyboardVibrate: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_KEYBOARD_VIBRATE, false)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_KEYBOARD_VIBRATE, value)

    /** The controller types while Type is open for a text field. */
    var keyboardController: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_KEYBOARD_CONTROLLER, false)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_KEYBOARD_CONTROLLER, value)

    /** A finger can draw a word over the letters of Type. */
    var keyboardSwipe: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_KEYBOARD_SWIPE, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_KEYBOARD_SWIPE, value)

    /** The touchpad touches the top screen instead of being a mouse, for games that take none. */
    var touchpadTouches: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_TOUCHPAD_TOUCHES, false)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_TOUCHPAD_TOUCHES, value)

    /** The Touchpad page has one for scrolling under the left thumb, beside the one for the pointer. */
    var twoTouchpads: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_TWO_TOUCHPADS, false)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_TWO_TOUCHPADS, value)

    var showEditButton: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_EDIT_BUTTON, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_EDIT_BUTTON, value)

    var showTasksButton: Boolean
        get() = Thor.has(Feature.RECENTS) && prefs.getBoolean(PanelPrefs.KEY_SHOW_TASKS_BUTTON, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_TASKS_BUTTON, value)

    /** The fan modes in the panel's Fan menu, by [FanMode.value]. The mode in use shows there either way. */
    var fanMenu: Set<Int>
        get() = prefs.getString(PanelPrefs.KEY_FAN_MENU).orEmpty().split(',').mapNotNullTo(mutableSetOf()) { it.toIntOrNull() }
            .ifEmpty { FanMode.PANEL_MENU.mapTo(mutableSetOf()) { it.value } }
        set(value) = prefs.putString(PanelPrefs.KEY_FAN_MENU, value.sorted().joinToString(","))

    /** Status bar download speed; off skips the traffic counters. */
    var showNetworkSpeed: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_NETWORK_SPEED, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_NETWORK_SPEED, value)

    /** The "2 h 10 min left" line under the battery; off skips the battery current reads. */
    var showBatteryTimeLeft: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_BATTERY_TIME_LEFT, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_BATTERY_TIME_LEFT, value)

    /** The FPS card's frame-time graph; off keeps no frame history. */
    var showFrameTimeGraph: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_FRAME_TIME_GRAPH, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_FRAME_TIME_GRAPH, value)

    /** The status bar's Bluetooth and Wi-Fi icons; off skips the Bluetooth, Wi-Fi and network queries. */
    var showConnectionIcons: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_CONNECTION_ICONS, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_CONNECTION_ICONS, value)

    var accurateGameFps: Boolean
        get() = prefs.accurateGameFps
        set(value) {
            prefs.accurateGameFps = value
            updateTelemetryLifecycle()
        }

    var cpuFreqScalingMode: Boolean
        get() = prefs.cpuFreqScalingMode
        set(value) { prefs.cpuFreqScalingMode = value }

    var tempFahrenheit: Boolean
        get() = prefs.tempFahrenheit
        set(value) { prefs.tempFahrenheit = value }

    var minimizeTarget: MinimizeTarget
        get() = prefs.minimizeTarget
        set(value) { prefs.minimizeTarget = value }

    var screenshotTargetMode: Int
        get() = prefs.screenshotTargetMode
        set(value) { prefs.screenshotTargetMode = value }

    var screenshotCombineBoth: Boolean
        get() = prefs.screenshotCombineBoth
        set(value) { prefs.screenshotCombineBoth = value }

    var recordInternalAudio: Boolean
        get() = prefs.getBoolean(KEY_RECORD_INTERNAL_AUDIO, true)
        set(value) = prefs.putBoolean(KEY_RECORD_INTERNAL_AUDIO, value)

    var recordMicrophone: Boolean
        get() = prefs.getBoolean(KEY_RECORD_MIC_AUDIO, false)
        set(value) = prefs.putBoolean(KEY_RECORD_MIC_AUDIO, value)

    var recordFps: Int
        get() = prefs.getInt(KEY_RECORD_FPS, 60)
        set(value) = prefs.putInt(KEY_RECORD_FPS, value)

    var replaceStockPreferred: Boolean
        get() = Thor.has(Feature.STOCK_TAKEOVER) && prefs.getBoolean(KEY_REPLACE_STOCK_ASSISTANT, true)
        set(value) {
            prefs.putBoolean(KEY_REPLACE_STOCK_ASSISTANT, value)
            prefs.writeAsync { bridge.updateWatchdogState(value) }
        }

    /**
     * This panel stands in for the stock one: the player wants that, and setup is finished. Setup already runs the
     * service for its preview, while the stock panel is still the one the AYN button opens.
     */
    val takesOverStock: Boolean
        get() = Thor.has(Feature.STOCK_TAKEOVER) && replaceStockPreferred && DirectBootOnboarding.isDone(appContext)

    /**
     * Switches the AYN button between this panel and the stock one. Off hands it back to stock and
     * returns `true` only after the daemon has verified stock is running again. Blocking; call off the main thread.
     */
    fun applyReplaceStock(replace: Boolean): Boolean {
        prefs.putBoolean(KEY_REPLACE_STOCK_ASSISTANT, replace)
        bridge.updateWatchdogState(replace)
        return if (replace) {
            bridge.setStockSuppressionActive(true)
            bridge.suppressStockAssistant()
        } else {
            bridge.resumeStockAssistant()
        }
    }

    /** Ends the takeover without touching the player's setting: the daemon wakes the stock panel and starts it again. */
    internal fun handBackStock() {
        bridge.updateWatchdogState(false)
        bridge.setStockSuppressionActive(false)
    }

    // -------------------------------------------------------------------------
    // Overlay / service lifecycle hooks
    // -------------------------------------------------------------------------

    fun prepareForOverlayOpen(forcedTab: Int? = null) {
        _activeDialog.value = null
        val targetTab = when {
            !layoutStore.layout.value.modePageShown -> 1
            forcedTab != null -> forcedTab.coerceIn(0, 1)
            rememberLastTab -> _activeTab.value.coerceIn(0, 1)
            else -> if (layoutStore.layout.value.startPage == StartPage.SETTINGS) 1 else 0
        }
        _activeTab.value = targetTab
        val visibleTileKeys = TileOrder.visibleTiles(
            state = getTileOrderState(),
            dualScreenMode = controls.state.value.displayMode == DisplayMode.DUAL,
            availableKeys = computeSupportedTileKeys(),
        )
        val includeCast = PanelTile.SCREEN_CAST.key in visibleTileKeys ||
            controls.state.value.screenCast.active ||
            controls.state.value.screenCast.connecting
        val includeMic = PanelTile.MIC_MUTE.key in visibleTileKeys || controls.state.value.micMuted
        // Register before queuing refreshAll so any outside change during a slow open still queues after it,
        // without re-reading settings, connectivity, and refresh rate again when the window attaches.
        outsideChanges.start(catchUp = false)
        prefs.writeAsync {
            controls.refreshAll(includePrivilegedCast = includeCast, includePrivilegedMic = includeMic)
            refreshRate.refresh()
            if (PowerPanelContract.delegate == null) refreshStockPowerAndFan()
        }
        if (targetTab == 1) {
            scope.launch(Dispatchers.IO) { HostTilesContract.delegate?.refresh() }
        }
    }

    /** Undoes [prepareForOverlayOpen]'s observer registration when the overlay window fails to attach. */
    fun cancelPreparedOverlayOpen() {
        if (!overlayVisible) outsideChanges.stop()
    }

    /** The Settings page the panel shows now, or null when the panel is hidden or on Mode. */
    fun visibleQuickTogglePage(): Int? = shownQuickTogglePage.takeIf { overlayVisible && _activeTab.value == 1 }

    /**
     * Turns an already visible Settings carousel to [page]. A hidden panel, the Mode tab or an open dialog stay as
     * they are: the request never wakes the display or changes the start tab.
     */
    fun requestQuickTogglePage(page: Int) {
        if (visibleQuickTogglePage() == null || _activeDialog.value != null) return
        _pageRequest.value = QuickTogglePageRequest(page, ++pageRequestSeq)
    }

    private val editing: Boolean get() = editor.state.value.active

    /**
     * Starts or ends arranging the panel. Starting opens the panel when it is hidden and stops its tiles and cards from
     * acting; ending leaves it open. [select] opens that part, [tile] the page with that tile.
     * Without [onPanel] the panel stays as it is, and the app shows its own to arrange.
     */
    fun setEditing(active: Boolean, select: PanelPart? = null, tile: String? = null, onPanel: Boolean = true) {
        if (active) {
            _panelOverSetup.value = false
            _activeDialog.value = null
            editor.open(select, tile)
            editor.showTilePage(if (tile == null) shownQuickTogglePage else editor.state.value.tilePage)
            _activeTab.value = editor.state.value.selected?.let { layoutStore.layout.value.pageOf(it) } ?: PanelGrid.SETTINGS_PAGE
            if (onPanel) onRequestShowForApp?.invoke(true)
        } else if (editing) {
            val page = editor.state.value.tilePage
            editor.close()
            if (!layoutStore.layout.value.modePageShown) _activeTab.value = PanelGrid.SETTINGS_PAGE
            _pageRequest.value = QuickTogglePageRequest(page, ++pageRequestSeq)
            // A tile that was just added may not have been read yet.
            if (overlayVisible) scope.launch(Dispatchers.IO) { HostTilesContract.delegate?.refresh() }
        }
        updateTelemetryLifecycle()
    }

    /** Opens the panel while the player changes it in the app. One that is open already stays on its page. */
    fun showForApp() {
        onRequestShowForApp?.invoke(false)
    }

    /** Opens the panel on the page with [tile], which shows what the player just changed in the app. Without that tile it stays closed. */
    fun showTileForApp(tile: PanelTile) {
        if (overlayVisible || layout.value.pageOf(PanelPart.TILES) == null) return
        val page = _uiState.value.tilePagesShown.indexOfFirst { page -> page.any { it.tile == tile } }
        if (page < 0) return
        onRequestShowForApp?.invoke(false)
        if (layout.value.pageOf(PanelPart.TILES) == PanelGrid.SETTINGS_PAGE) _pageRequest.value = QuickTogglePageRequest(page, ++pageRequestSeq)
    }

    private fun endEditWithPanel() {
        if (!editing) return
        editor.close()
        _editDone.tryEmit(Unit)
    }

    private inner class EditStore : PanelEditStore {
        override var layout: PanelLayout
            get() = layoutStore.layout.value
            set(value) = layoutStore.set(value)

        private fun shownTiles() = TileOrder.visibleTiles(
            state = getTileOrderState(),
            dualScreenMode = controls.state.value.displayMode == DisplayMode.DUAL,
            availableKeys = computeSupportedTileKeys(),
        )

        override fun tilePages(layout: PanelLayout) = TileOrder.pages(getTileOrderState(), shownTiles(), layout.perPage)

        override fun saveTilePages(pages: List<List<String>>) {
            val shown = shownTiles().toSet()
            prefs.updateTiles(computeSupportedTileKeys()) { TileOrder.withPages(it, pages, shown, layout.perPage) }
        }

        override fun snapshot() = PanelEditSnapshot(
            layout, getTileOrderState(), listOf(showFrameTimeGraph, tempFahrenheit, showSwapScreensButton, showLedBrightnessSlider),
        )

        override fun restore(snapshot: PanelEditSnapshot) {
            layout = snapshot.layout
            restoreTiles(snapshot.tiles)
            val (graph, fahrenheit, swap, sticks) = snapshot.details
            showFrameTimeGraph = graph
            tempFahrenheit = fahrenheit
            showSwapScreensButton = swap
            showLedBrightnessSlider = sticks
        }
    }

    /**
     * Updates the Display 4 Setup Companion state.
     *
     * When [state.active] is true, ensures Display 4 setup preview is open and mirrors [state] onto Display 4.
     * When false, clears the companion state, which leaves the panel itself on Display 4.
     */
    fun setSetupCompanion(state: SetupCompanionState) {
        if (state.active) {
            val toPanel = state.kind == SetupCompanionKind.LIVE_PANEL && _setupCompanion.value.kind != state.kind
            // The panel may have been left on Mode.
            if (toPanel && !_panelOverSetup.value) _activeTab.value = PanelGrid.SETTINGS_PAGE
            _setupCompanion.value = state
            setSetupPreviewMode(true)
        } else {
            _setupCompanion.value = SetupCompanionState()
            setSetupPreviewMode(false)
        }
    }

    /**
     * Enters or exits dual-screen live setup preview on Display 4.
     *
     * Entering switches the panel to the Settings tab and opens the bottom panel at 1:1 scale if hidden.
     * Exiting clears preview mode and leaves the panel open.
     */
    fun setSetupPreviewMode(active: Boolean) {
        if (active) {
            if (_setupPreviewActive.value) return
            _activeDialog.value = null
            _activeTab.value = 1
            _setupPreviewActive.value = true
            onRequestShowForApp?.invoke(true)
            setupPage?.let(::showForSetupStep)
        } else {
            _panelOverSetup.value = false
            _setupPreviewActive.value = false
            _setupCompanion.value = SetupCompanionState()
        }
    }

    /**
     * Opens the player's own panel over setup's part of the bottom screen, or closes it. Both are in one window, so setup's
     * part is there at once and as it was. While the player arranges the panel, either one ends that.
     */
    fun showPanelOverSetup(open: Boolean, forcedTab: Int? = null) {
        if (!_setupPreviewActive.value) return
        if (editing) {
            endEditWithPanel()
            return
        }
        if (open) {
            prepareForOverlayOpen(forcedTab)
            _panelOverSetup.value = true
        } else if (_panelOverSetup.value) {
            _panelOverSetup.value = false
            _activeDialog.value = null
            if (!rememberLastQuickTogglePage) _rememberedQuickTogglePage.value = 0
            if (_setupCompanion.value.kind == SetupCompanionKind.LIVE_PANEL) _activeTab.value = PanelGrid.SETTINGS_PAGE
            setupPage?.let(::showForSetupStep)
        }
        updateTelemetryLifecycle()
    }

    /** What Edit does while setup is on the step it belongs to: setup opens its own editor. */
    var onEditInSetup: (() -> Unit)? = null

    /** For a setup step whose choices are on the panel: Settings page [page] with no menu open. Null only closes the menu. */
    fun showForSetupStep(page: Int?) {
        setupPage = page
        // The player's own panel stays as they have it.
        if (!_setupPreviewActive.value || _panelOverSetup.value) return
        _activeDialog.value = null
        if (page == null) return
        _activeTab.value = PanelGrid.SETTINGS_PAGE
        _pageRequest.value = QuickTogglePageRequest(page, ++pageRequestSeq)
    }

    /** Called by [ThorPanelService] once hooks are wired if setup requested preview before the service started. */
    fun onServiceAttachedForSetupPreview() {
        if (_setupPreviewActive.value) onRequestShowForApp?.invoke(true)
    }

    private val outsideChanges = OutsideChanges(
        appContext,
        object : OutsideChanges.Heard {
            override fun thorSettings() = readThorSettings()
            override fun stockLights() {
                if (LightsPanelContract.delegate == null) prefs.writeAsync { controls.refreshStockLights() }
            }
            override fun refreshRate() = prefs.writeAsync { this@PanelRuntime.refreshRate.refresh() }
            override fun fanSpeed() {
                if (PowerPanelContract.delegate == null) prefs.writeAsync { refreshStockFanSpeed() }
            }
            override fun screenCast() {
                // Only a root process of its own can tell, so not for a panel without the tile.
                if (_uiState.value.quickTiles.any { it.tile == PanelTile.SCREEN_CAST }) prefs.writeAsync { controls.refreshScreenCast() }
            }
            override fun connectivity() = prefs.writeAsync { controls.onExternalConnectivityChanged() }
            override fun microphone() = prefs.writeAsync { controls.onExternalMicrophoneMuteChanged() }
            override fun volume() = prefs.writeAsync { controls.onExternalVolumeChanged() }
            override fun vpn() { HostTilesContract.delegate?.onVpnChanged() }
        },
    )
    private val settingsReadWaiting = AtomicBoolean()

    /** One read answers for every change that came in before it. */
    private fun readThorSettings() {
        if (!settingsReadWaiting.compareAndSet(false, true)) return
        prefs.writeAsync {
            settingsReadWaiting.set(false)
            controls.refreshThorSettings()
        }
    }

    private val onBrightness: (Int) -> Unit = { displayId ->
        prefs.writeAsync { controls.onExternalDisplayBrightnessChanged(displayId) }
    }

    /** An open panel shows the brightness, and Extra Dim ends when a screen is turned up. Nothing else needs a worker for it. */
    private fun watchBrightness(): Boolean =
        bridge.watchExternalBrightness(onBrightness.takeIf { overlayVisible || controls.state.value.extraDim })

    /**
     * Extra Dim is on only while something would tell that it has to end: a helper that stopped, or a screen that was turned up.
     * False when one of the helpers isn't there. Lets go of both once it is off. Call it on the prefs thread.
     */
    fun followExtraDim(): Boolean {
        val end: () -> Unit = { controls.setExtraDim(false) }
        return bridge.watchEnd(end.takeIf { controls.state.value.extraDim }) && watchBrightness()
    }

    /**
     * What the controls show, for a page with the Thor's own settings. [outsideChanges] hears only while the panel is open,
     * so the page hears for itself, and nothing does once it is gone.
     */
    val thorSettings: Flow<ThorControlState> = channelFlow {
        val resolver = appContext.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = readThorSettings()
        }
        ThorSystemControls.WATCHED_KEYS.forEach { resolver.registerContentObserver(Settings.System.getUriFor(it), false, observer) }
        readThorSettings()
        launch { controls.state.collect { send(it) } }
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    fun onOverlayVisibilityChanged(visible: Boolean) {
        overlayVisible = visible
        panelUnused = false
        if (visible) {
            overlayIdleDimmed = false
            outsideChanges.start()
            startStatusBarPolling()
            prefs.writeAsync { watchBrightness() }
        } else {
            overlayIdleDimmed = false
            outsideChanges.stop()
            prefs.writeAsync { watchBrightness() }
            if (!rememberLastQuickTogglePage) _rememberedQuickTogglePage.value = 0
            _pageRequest.value = null
            _activeDialog.value = null
            HostTilesContract.delegate?.onPanelHidden()
            endEditWithPanel()
            _panelOverSetup.value = false
            if (_setupPreviewActive.value) {
                _setupPreviewActive.value = false
                _setupCompanion.value = SetupCompanionState()
            }
            stopStatusBarPolling()
        }
        updateTelemetryLifecycle()
    }

    /** Pauses telemetry and status bar polling while the panel is dimmed by Dim when idle, resuming on first touch. The last readings stay. */
    fun onOverlayIdleDimChanged(dimmed: Boolean) {
        if (overlayIdleDimmed == dimmed) return
        overlayIdleDimmed = dimmed
        if (dimmed) {
            stopStatusBarPolling()
        } else if (overlayVisible) {
            startStatusBarPolling()
        }
        updateTelemetryLifecycle()
    }

    /** Bottom screen off when idle: nobody touches the open panel, or somebody does again. */
    fun onPanelUnusedChanged(unused: Boolean) {
        panelUnused = unused
        if (unused) scope.launch(Dispatchers.IO) { turnOffUnusedBottomScreen() }
    }

    private fun turnOffUnusedBottomScreen() {
        // Without the AYN button there is no sure way back.
        if (!takesOverStock) return
        val recording = _recordingState.value
        if (recording.recording && recording.targetMode != ScreenRecordState.RECORD_TARGET_TOP) return
        // The panel can be open over a game or a video. When root doesn't answer, there may be one.
        val app = TopScreen.app(appContext, Thor.BOTTOM_DISPLAY)
        if (app.isFailure || app.getOrNull() != null) {
            PanelEvents.record("Bottom screen", if (app.isFailure) "not used, stays on: root doesn't answer" else "not used, stays on: an app is open")
            return
        }
        // A game on the top screen can draw a second picture here without a task.
        val pictures = RootClient.shared.run(
            "dumpsys window windows | grep -A3 'mDisplayId=${Thor.BOTTOM_DISPLAY} ' | grep 'ty=PRESENTATION' | wc -l",
        )?.trim()
        if (pictures != "0") {
            PanelEvents.record("Bottom screen", if (pictures == null) "not used, stays on: root doesn't answer" else "not used, stays on: a second picture is open")
            return
        }
        prefs.writeAsync {
            // Root takes a moment, and a touch, the keyboard or closing the panel ends it meanwhile.
            if (!panelUnused || !bottomOffWhenIdle || controls.state.value.displayMode != DisplayMode.DUAL) return@writeAsync
            val off = controls.setDisplayMode(DisplayMode.TOP_ONLY, unused = true)
            PanelEvents.record("Bottom screen", if (off) "off, not used" else "not used, couldn't turn off")
        }
    }

    fun setRecordingStarting(starting: Boolean) {
        _recordingStarting.value = starting
    }

    fun restorePanelPageAfterFailedStart(tab: Int, page: Int) {
        reshowAfterCapture(tab, page)
    }

    fun updateRecordingState(state: ScreenRecordState) {
        VoimaSpeakers.setOwnAudioCapture(OwnAudioCapture.SCREEN_RECORD, state.recording && state.internalAudioActive)
        _recordingState.value = state
        _statusBarState.update {
            it.copy(
                isRecording = state.recording,
                recordingElapsedText = formatRecordingElapsed(state.elapsedMs),
            )
        }
    }

    fun emitToast(message: String) {
        if (message.isNotBlank()) {
            _toasts.tryEmit(message)
        }
    }

    fun selectTab(tab: Int) {
        val effective = if (!editing && !layoutStore.layout.value.modePageShown) 1 else tab.coerceIn(0, 1)
        _activeTab.value = effective
        if (effective == 1 && overlayVisible) {
            scope.launch(Dispatchers.IO) { HostTilesContract.delegate?.refresh() }
        }
        readUnannounced()
        updateTelemetryLifecycle()
    }

    private var workerFpsTrackingRequested: Boolean = false

    fun updateTelemetryLifecycle() {
        val curLayout = layoutStore.layout.value
        val page = if (!editing && !curLayout.modePageShown) PanelGrid.SETTINGS_PAGE else _activeTab.value
        val activelyVisible = overlayVisible && !overlayIdleDimmed
        // While the player edits, any part can come onto the page.
        fun shown(vararg parts: PanelPart) = activelyVisible && (editing || parts.any { curLayout.pageOf(it) == page })
        val wantFps = shown(PanelPart.FPS)
        val wantHardware = shown(PanelPart.TEMP, PanelPart.FAN, PanelPart.GAUGES, PanelPart.LINE)
        val wantWorkerFps = wantFps && accurateGameFps

        if (wantWorkerFps != workerFpsTrackingRequested) {
            workerFpsTrackingRequested = wantWorkerFps
            prefs.writeAsync { bridge.setFpsTrackingActive(wantWorkerFps) }
        }

        if (wantFps || wantHardware) {
            telemetry.update(
                pollFps = wantFps,
                pollHardware = wantHardware,
                accurateGameFps = { accurateGameFps },
                cpuFreqScalingMode = { cpuFreqScalingMode },
                peakRefreshRate = { refreshRate.currentRefreshRateHz.value },
                showFrameTimes = { PanelPart.FPS in layoutStore.layout.value && showFrameTimeGraph },
            )
        } else if (overlayVisible && overlayIdleDimmed) {
            telemetry.pause()
        } else {
            telemetry.stop()
        }
    }

    // -------------------------------------------------------------------------
    // Internal state aggregation & actions
    // -------------------------------------------------------------------------

    /** Also after a reset or a restored backup. */
    private fun followLinkedVolume() = scope.launch {
        prefs.revision.map { controls.volumesLinked }.distinctUntilChanged().collect { linked ->
            linkedVolume.listen(linked)
            if (linked) controls.learnVolumes()
        }
    }

    private fun startUiStateAggregation() {
        // The snapshots hold the names of the modes, so a new language builds them again.
        val powerStateFlow = combine(PowerPanelContract.delegateFlow, Words.language) { delegate, _ -> delegate }.flatMapLatest { delegate ->
            if (delegate == null) {
                // The Thor's own modes: they change behind the panel too (power handing back, AYN's settings), so
                // they are watched while no host owns them. An observer costs nothing until a value changes.
                combine(
                    watchSystemInt(KEY_PERFORMANCE_MODE, _stockPerformanceMode),
                    watchSystemInt(KEY_FAN_MODE, _stockFanMode),
                ) { p, f ->
                    PowerSnapshot(
                        options = PowerPanelContract.STOCK_PERFORMANCE_OPTIONS,
                        fanOptions = PowerPanelContract.STOCK_FAN_OPTIONS,
                        performanceMode = p,
                        fanMode = f,
                        hostOwned = false,
                    )
                }
            } else {
                combine(
                    combine(delegate.performanceMode, delegate.fanMode, delegate.gameScope, delegate.fanCurveActive) { p, f, g, c ->
                        PowerCoreSlice(p, f, g, c)
                    },
                    delegate.performanceOptionsFlow,
                    delegate.fanOptionsFlow,
                ) { slice, livePerfOptions, liveFanOptions ->
                    PowerSnapshot(
                        options = livePerfOptions,
                        fanOptions = liveFanOptions.ifEmpty { PowerPanelContract.STOCK_FAN_OPTIONS },
                        performanceMode = slice.performanceMode,
                        fanMode = slice.fanMode,
                        hostOwned = true,
                        gameScope = slice.gameScope,
                        fanCurveActive = slice.fanCurveActive,
                    )
                }
            }
        }

        val fanSpeedFlow = PowerPanelContract.delegateFlow.flatMapLatest { delegate ->
            delegate?.fanSpeed ?: _stockFanSpeed
        }.distinctUntilChanged()

        val replayStateFlow = ReplayPanelContract.delegateFlow.flatMapLatest { delegate ->
            if (delegate == null) {
                flowOf(ReplaySnapshot(present = false))
            } else {
                combine(
                    delegate.tile,
                    delegate.enabled,
                    delegate.saveOptions,
                    delegate.defaultOption,
                ) { tile, enabled, options, def ->
                    ReplaySnapshot(
                        present = true,
                        tile = tile,
                        enabled = enabled,
                        saveOptions = options,
                        defaultOption = def,
                    )
                }
            }
        }

        val lightsStateFlow = LightsPanelContract.delegateFlow.flatMapLatest { delegate ->
            delegate?.state ?: flowOf<LightsPanelState?>(null)
        }

        val hostTilesFlow = HostTilesContract.delegateFlow.flatMapLatest { delegate ->
            delegate?.tiles ?: flowOf<Map<HostTileId, HostTileState>>(emptyMap())
        }

        val coreFlow = combine(
            prefs.uiRevision,
            layoutStore.layout,
            controls.state.distinctUntilChangedBy { it.withoutSliders() },
            refreshRate.currentRefreshRateHz,
            _displaysOff,
        ) { _, layout, ctrl, hz, displaysOff ->
            CoreSnapshot(layout, ctrl, hz, displaysOff)
        }

        val overlayMetaFlow = combine(
            _activeTab,
            _rememberedQuickTogglePage,
            _activeDialog,
            _statusBarState,
            _pageRequest,
        ) { tab, page, dialog, status, request ->
            OverlayMetaSnapshot(tab, page, dialog, status, request)
        }

        val delegateFlow = combine(
            powerStateFlow,
            replayStateFlow,
            lightsStateFlow.distinctUntilChangedBy { it?.copy(brightness = 0) },
            hostTilesFlow,
        ) { power, replay, lights, hostTiles ->
            DelegateSnapshot(power, replay, lights, hostTiles)
        }

        val controlSlidersFlow = controls.state.map { c ->
            ControlSliderSnapshot(
                dualBrightness = c.dualBrightness,
                topBrightness = c.topBrightness,
                bottomBrightness = c.bottomBrightness,
                isDualBrightnessActive = c.isDualBrightnessActive,
                dualVolume = c.dualVolume,
                topVolume = c.primaryVolume,
                bottomVolume = c.secondaryVolume,
                isDualVolumeActive = c.isDualVolumeActive,
                stockLightsBrightness = c.stockLightsBrightness,
            )
        }.distinctUntilChanged()

        val lightsBrightnessFlow = lightsStateFlow.map { it?.brightness }.distinctUntilChanged()

        val sliderFlow = combine(controlSlidersFlow, lightsBrightnessFlow, fanSpeedFlow) { c, lightsBrightness, fanSpeed ->
            SliderSnapshot(
                dualBrightness = c.dualBrightness,
                topBrightness = c.topBrightness,
                bottomBrightness = c.bottomBrightness,
                isDualBrightnessActive = c.isDualBrightnessActive,
                dualVolume = c.dualVolume,
                topVolume = c.topVolume,
                bottomVolume = c.bottomVolume,
                isDualVolumeActive = c.isDualVolumeActive,
                stockLightsBrightness = c.stockLightsBrightness,
                lightsBrightness = lightsBrightness,
                customFanSpeed = fanSpeed,
            )
        }

        // FPS, clock, navigation and continuous slider updates reuse the tile list and resolved palette.
        val recordingFlow = combine(_recordingState, _recordingStarting) { state, _ -> state }
        val controlsUi = combine(coreFlow, recordingFlow, delegateFlow, systemDark, Words.language) { core, recording, delegates, dark, _ ->
            buildUiState(core, recording, delegates, dark)
        }
        val panelOverlayFlow = combine(editor.state, _setupPreviewActive, _setupCompanion, _panelOverSetup) { edit, preview, companion, over ->
            // On a step that shows the panel itself, the player's own takes its place.
            val shown = if (over && companion.kind == SetupCompanionKind.LIVE_PANEL) SetupCompanionState() else companion
            SetupBelow(edit, preview && !over, shown, over)
        }
        scope.launch {
            combine(controlsUi, sliderFlow, overlayMetaFlow, telemetry.snapshot, panelOverlayFlow) { ui, sliders, meta, telemetry, (edit, setupPreview, companion, over) ->
                ui.copy(
                    dualBrightness = sliders.dualBrightness,
                    topBrightness = sliders.topBrightness,
                    bottomBrightness = sliders.bottomBrightness,
                    isDualBrightnessActive = sliders.isDualBrightnessActive,
                    dualVolume = sliders.dualVolume,
                    topVolume = sliders.topVolume,
                    bottomVolume = sliders.bottomVolume,
                    isDualVolumeActive = sliders.isDualVolumeActive,
                    stockLightsBrightness = sliders.stockLightsBrightness,
                    lightsState = ui.lightsState?.let { l ->
                        sliders.lightsBrightness?.let { b -> if (l.brightness == b) l else l.copy(brightness = b) } ?: l
                    },
                    customFanSpeed = sliders.customFanSpeed,
                    activeTab = meta.activeTab,
                    initialQuickTogglePage = meta.rememberedPage,
                    pageRequest = meta.pageRequest,
                    activeDialog = meta.activeDialog,
                    statusBar = meta.statusBar,
                    telemetry = telemetry,
                    edit = edit,
                    layout = edit.layout ?: ui.layout,
                    setupPreviewActive = setupPreview,
                    setupCompanion = companion,
                    panelOverSetup = over,
                )
            }.collect { _uiState.value = it }
        }
    }

    private data class SetupBelow(
        val edit: PanelEditState,
        val preview: Boolean,
        val companion: SetupCompanionState,
        val panelOver: Boolean,
    )

    private fun ThorControlState.withoutSliders(): ThorControlState = copy(
        topBrightness = 0,
        bottomBrightness = 0,
        dualBrightness = 0,
        isDualBrightnessActive = false,
        primaryVolume = 0,
        secondaryVolume = 0,
        dualVolume = 0,
        isDualVolumeActive = false,
        stockLightsBrightness = 0,
    )

    private fun Configuration.isNight() = uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun buildUiState(
        core: CoreSnapshot,
        recording: ScreenRecordState,
        delegates: DelegateSnapshot,
        systemDark: Boolean,
    ): ThorPanelUiState {
        uiStateBuildCount.incrementAndGet()
        val currentThemeId = themeId
        val accentArgb = customAccentArgb
        val customColors = customThemeColors
        val palette = PanelThemes.resolve(
            themeId = currentThemeId,
            systemDark = systemDark,
            customAccentArgb = accentArgb,
            customColors = customColors,
        )

        val supportedKeys = computeSupportedTileKeys(
            replayPresent = delegates.replay.present,
            hostTiles = delegates.hostTiles,
        )
        val tileOrderState = prefs.tileOrder(supportedKeys)
        val dualScreen = core.controls.displayMode == DisplayMode.DUAL
        val visibleKeys = TileOrder.visibleTiles(
            state = tileOrderState,
            dualScreenMode = dualScreen,
            availableKeys = supportedKeys,
        )
        val quickTiles = visibleKeys.mapNotNull { key ->
            val tile = PanelTile.fromKey(key) ?: return@mapNotNull null
            buildQuickToggleTileUi(tile, core, recording, delegates)
        }

        return ThorPanelUiState(
            palette = palette,
            themeId = currentThemeId,
            style = panelStyle,
            font = panelFont,
            customAccentArgb = accentArgb,
            customColors = customColors,
            systemDark = systemDark,
            mediaEnabled = prefs.getBoolean(MediaAccess.ENABLED, false),
            wallpaperVersion = prefs.getLong(PanelWallpaper.VERSION, 0),
            backgroundBlurPercent = overlayBlurPercent,
            softenWallpaper = prefs.getBoolean(PanelWallpaper.SOFTEN, true),
            backgroundTransparencyPercent = overlayTransparencyPercent,
            cardTransparencyPercent = overlayCardTransparencyPercent,
            oledPixelShift = oledPixelShift,
            oledIdleAutoDim = oledIdleAutoDim,
            bottomOffWhenIdle = bottomOffWhenIdle,
            gameInFront = _gameInFront.value,
            layout = core.layout,
            showSwapScreensButton = showSwapScreensButton,
            showStickLightsSlider = showLedBrightnessSlider,
            showTasksButton = showTasksButton,
            showCloseButton = !Thor.has(Feature.MAKER_BUTTON) || Thor.isDuo(),
            showReportButton = Thor.underTest(),
            showEditButton = showEditButton,
            displayMode = core.controls.displayMode,
            focusLock = core.controls.focusLock,
            dualBrightness = core.controls.dualBrightness,
            topBrightness = core.controls.topBrightness,
            bottomBrightness = core.controls.bottomBrightness,
            isDualBrightnessActive = core.controls.isDualBrightnessActive,
            dualVolume = core.controls.dualVolume,
            topVolume = core.controls.primaryVolume,
            bottomVolume = core.controls.secondaryVolume,
            isDualVolumeActive = core.controls.isDualVolumeActive,
            stockLightsOn = core.controls.stockLightsOn,
            stockLightsBrightness = core.controls.stockLightsBrightness,
            lightsState = delegates.lights,
            refreshRateHz = core.refreshRateHz,
            tempFahrenheit = tempFahrenheit,
            availableTileKeys = supportedKeys,
            quickTiles = quickTiles,
            tilePages = TileOrder.pages(tileOrderState, visibleKeys, core.layout.perPage),
            performanceOptions = delegates.power.options,
            gameScope = delegates.power.gameScope,
            performanceMode = delegates.power.performanceMode,
            fanMode = delegates.power.fanMode,
            fanOptions = delegates.power.run {
                val menu = fanMenu
                // LineageOS has modes of its own under the same numbers, and no page to pick them on.
                if (hostOwned && Thor.has(Feature.POWER)) fanOptions.filter { it.id in menu || it.id == fanMode } else fanOptions
            },
            fanCurveActive = delegates.power.fanCurveActive,
            fpsTarget = delegates.hostTiles[HostTileId.FPS_TARGET]?.takeIf { it.options.isNotEmpty() },
            fpsBadge = delegates.hostTiles[HostTileId.FPS_TARGET]?.badge,
            controllerStyle = core.controls.controllerStyle,
            triggerMode = core.controls.triggerMode,
            minimizeTarget = minimizeTarget,
            screenshotDefaultTarget = screenshotTargetMode,
            screenshotCombineBoth = screenshotCombineBoth,
            recordInternalAudio = recordInternalAudio,
            recordMicrophone = recordMicrophone,
            recordFps = recordFps,
            replaySaveOptions = delegates.replay.saveOptions,
            replayDefaultOption = delegates.replay.defaultOption,
            replayEnabled = delegates.replay.enabled,
        )
    }

    private fun buildQuickToggleTileUi(
        tile: PanelTile,
        core: CoreSnapshot,
        recording: ScreenRecordState,
        delegates: DelegateSnapshot,
    ): QuickToggleTileUi {
        val ctrl = core.controls
        return when (tile) {
            PanelTile.FOCUS_LOCK -> {
                val label = when (ctrl.focusLock) {
                    DisplayMode.FOCUS_TOP -> str(R.string.focus_top)
                    DisplayMode.FOCUS_BOTTOM -> str(R.string.focus_bottom)
                    else -> str(R.string.focus_auto)
                }
                QuickToggleTileUi(
                    tile, label = label, active = ctrl.focusLock != DisplayMode.FOCUS_AUTO,
                    icon = PanelIcons.forTile(tile, ctrl.focusLock),
                )
            }
            PanelTile.PERFORMANCE_MODE -> {
                val opt = delegates.power.options.firstOrNull { it.id == delegates.power.performanceMode }
                val label = opt?.label ?: tile.defaultLabel
                val active = if (delegates.power.hostOwned) opt != null else delegates.power.performanceMode > 0
                QuickToggleTileUi(tile, label = label, active = active)
            }
            PanelTile.FAN_CONTROL -> {
                val opt = delegates.power.fanOptions.firstOrNull { it.id == delegates.power.fanMode }
                QuickToggleTileUi(
                    tile,
                    label = when {
                        delegates.power.fanCurveActive -> str(R.string.custom_curve)
                        delegates.power.fanMode == 0 -> str(R.string.off)
                        else -> opt?.label ?: tile.defaultLabel
                    },
                    active = delegates.power.fanMode != 0,
                )
            }
            PanelTile.CLEAR_MEMORY -> QuickToggleTileUi(tile, label = str(R.string.clean_memory), active = false)
            PanelTile.CONTROLLER_STYLE -> {
                val label = when (ctrl.controllerStyle) {
                    ControllerStyle.XBOX -> str(R.string.xbox_abxy)
                    ControllerStyle.ODIN -> str(R.string.nintendo_bayx)
                    ControllerStyle.DISABLED -> str(R.string.disabled)
                }
                QuickToggleTileUi(tile, label = label, active = ctrl.controllerStyle != ControllerStyle.DISABLED)
            }
            PanelTile.CHARGING_SEPARATION -> QuickToggleTileUi(
                tile,
                label = panelStyle.pick(str(R.string.direct_power_supply), str(R.string.bypass_charging)),
                active = ctrl.chargingSeparation,
            )
            PanelTile.VIBRATION -> QuickToggleTileUi(
                tile,
                label = panelStyle.pick(str(R.string.system_vibration), str(R.string.system_vibration_2)),
                active = ctrl.vibrationEnabled,
            )
            PanelTile.AMBIENT_LIGHT -> {
                val lights = delegates.lights
                if (lights != null) {
                    QuickToggleTileUi(tile, label = lights.title, active = lights.sticksOn)
                } else {
                    QuickToggleTileUi(tile, label = str(R.string.stick_lights), active = ctrl.stockLightsOn)
                }
            }
            PanelTile.FORCE_LANDSCAPE -> QuickToggleTileUi(
                tile,
                label = panelStyle.pick(str(R.string.force_landscape), str(R.string.bottom_landscape)),
                active = ctrl.forceLandscape,
            )
            PanelTile.THEME_MODE -> {
                val currentId = themeId
                val label = when (currentId) {
                    PanelThemeId.FOLLOW_SYSTEM -> str(R.string.system_theme)
                    PanelThemeId.STOCK_LIGHT -> str(R.string.light_theme)
                    PanelThemeId.STOCK_DARK, PanelThemeId.LEGACY_DARK -> str(R.string.dark_theme)
                    else -> PanelThemes.resolve(currentId).name
                }
                val active = currentId != PanelThemeId.STOCK_LIGHT && currentId != PanelThemeId.FOLLOW_SYSTEM
                QuickToggleTileUi(tile, label = label, active = active)
            }
            PanelTile.REFRESH_RATE -> QuickToggleTileUi(
                tile,
                label = "${core.refreshRateHz} Hz",
                active = core.refreshRateHz >= RefreshRateController.HIGH_RATE_THRESHOLD_HZ,
            )
            PanelTile.WIFI -> QuickToggleTileUi(tile, label = "Wi-Fi", active = ctrl.wifiEnabled)
            PanelTile.BLUETOOTH -> QuickToggleTileUi(tile, label = str(R.string.bluetooth), active = ctrl.bluetoothEnabled)
            PanelTile.DO_NOT_DISTURB -> QuickToggleTileUi(tile, label = str(R.string.do_not_disturb), active = ctrl.dndEnabled)
            PanelTile.AIRPLANE_MODE -> QuickToggleTileUi(tile, label = str(R.string.airplane_mode), active = ctrl.airplaneModeEnabled)
            PanelTile.SCREEN_CAST -> {
                val label = when {
                    !ctrl.screenCast.deviceName.isNullOrBlank() -> ctrl.screenCast.deviceName
                    ctrl.screenCast.connecting -> str(R.string.connecting)
                    else -> str(R.string.screen_cast)
                }
                QuickToggleTileUi(tile, label = label, active = ctrl.screenCast.active || ctrl.screenCast.connecting)
            }
            PanelTile.TOUCH_LOCK -> QuickToggleTileUi(
                tile,
                label = if (ctrl.touchLock) str(R.string.touch_locked) else str(R.string.touch_lock),
                active = ctrl.touchLock,
            )
            PanelTile.SCREENSHOT -> {
                val label = when (screenshotTargetMode) {
                    0 -> str(R.string.screenshot_top)
                    1 -> str(R.string.screenshot_bottom)
                    2 -> str(R.string.screenshot_both)
                    else -> str(R.string.screenshot)
                }
                QuickToggleTileUi(tile, label = label, active = false)
            }
            PanelTile.SCREEN_RECORD -> {
                val starting = _recordingStarting.value
                val label = when {
                    recording.recording -> str(R.string.stop_x, formatRecordingElapsed(recording.elapsedMs))
                    starting -> str(R.string.starting)
                    else -> str(R.string.record_screen)
                }
                QuickToggleTileUi(
                    tile = tile,
                    label = label,
                    active = recording.recording,
                    enabled = !starting || recording.recording,
                )
            }
            PanelTile.INSTANT_REPLAY -> {
                val rt = delegates.replay.tile
                QuickToggleTileUi(tile, label = rt.label, active = rt.active)
            }
            PanelTile.SWAP_SCREENS -> QuickToggleTileUi(tile, label = str(R.string.swap_screens), active = false)
            PanelTile.KEYBOARD -> QuickToggleTileUi(tile, label = str(R.string.keyboard), active = false)
            PanelTile.TRIGGER_MODE -> {
                val label = when (ctrl.triggerMode) {
                    TriggerMode.ANALOG -> panelStyle.pick(str(R.string.trigger_analog), str(R.string.triggers_analog))
                    TriggerMode.DIGITAL -> panelStyle.pick(str(R.string.trigger_digital), str(R.string.triggers_digital))
                    TriggerMode.BOTH -> panelStyle.pick(str(R.string.trigger_both), str(R.string.triggers_both))
                }
                QuickToggleTileUi(tile, label = label, active = ctrl.triggerMode != TriggerMode.BOTH)
            }
            PanelTile.CHARGE_LIMIT_80 -> QuickToggleTileUi(
                tile,
                label = ctrl.chargeCap?.let { str(R.string.charge_limit_x, it) }
                    ?: if (ctrl.chargeLimit80) str(R.string.t_80_charge_limit) else str(R.string.charge_limit),
                active = ctrl.chargeCap != null || ctrl.chargeLimit80,
            )
            PanelTile.GAMEPAD_MOUSE_MODE -> QuickToggleTileUi(tile, label = str(R.string.mouse_mode), active = ctrl.gamepadMouseMode)
            PanelTile.KEY_MAPPER -> QuickToggleTileUi(tile, label = str(R.string.key_mapper), active = ctrl.keyMapperEnabled)
            PanelTile.KEEP_SCREEN_ON -> QuickToggleTileUi(tile, label = str(R.string.keep_screen_on), active = ctrl.keepScreenOn)
            PanelTile.PREVENT_ACCIDENTAL_HOME -> QuickToggleTileUi(tile, label = str(R.string.home_lock), active = ctrl.preventAccidentalHome || keepsHomeLock.value)
            PanelTile.ULTRA_BLACK -> QuickToggleTileUi(tile, label = str(R.string.ultra_black), active = ctrl.ultraBlack)
            PanelTile.MINIMIZE -> QuickToggleTileUi(tile, label = minimizeTarget.tileLabel, active = false)
            PanelTile.EXTRA_DIM -> QuickToggleTileUi(tile, label = str(R.string.extra_dim), active = ctrl.extraDim)
            PanelTile.CLEAR_ALL_TASKS -> QuickToggleTileUi(tile, label = str(R.string.clear_all_tasks), active = false)
            PanelTile.DISPLAYS_OFF -> QuickToggleTileUi(tile, label = str(R.string.turn_off_displays), active = core.displaysOff)
            PanelTile.MIC_MUTE -> QuickToggleTileUi(
                tile = tile,
                label = when (ctrl.micMuteState) {
                    fi.voima.thor.panel.controls.MicMuteState.MUTED -> str(R.string.mic_muted)
                    fi.voima.thor.panel.controls.MicMuteState.UNMUTED -> str(R.string.mute_mic)
                    fi.voima.thor.panel.controls.MicMuteState.UNKNOWN -> str(R.string.mic_status_unknown)
                },
                active = ctrl.micMuted,
                icon = PanelIcons.forMicMuted(ctrl.micMuted),
            )
            PanelTile.MUTE,
            PanelTile.NIGHT_LIGHT,
            PanelTile.PERF_OVERLAY,
            PanelTile.CLOSE_GAME,
            PanelTile.FPS_TARGET,
            PanelTile.WIRELESS_DEBUGGING,
            PanelTile.SLEEP,
            PanelTile.MANAGE_SLEEP,
            PanelTile.TAILSCALE,
            -> {
                val hostId = HostTileId.fromKey(tile.key)
                val hostState = hostId?.let { delegates.hostTiles[it] }
                QuickToggleTileUi(
                    tile = tile,
                    label = hostState?.label ?: tile.defaultLabel,
                    active = hostState?.active ?: false,
                    icon = PanelIcons.forTile(tile),
                )
            }
        }
    }

    /** What the taps on a tile that are still on their way ask for, and how many there are. */
    private class Asked(val on: Boolean, val taps: Int, val until: Long = 0L)
    private val asked = HashMap<PanelTile, Asked>()

    /** Call it with [asked] held. */
    private fun onItsWay(tile: PanelTile): Asked? =
        asked[tile]?.takeIf { it.taps > 0 || SystemClock.elapsedRealtime() < it.until }

    /** What [tile] will be once its taps are through, or null when none is on its way. */
    internal fun askedFor(tile: PanelTile): Boolean? = synchronized(asked) { onItsWay(tile)?.on }

    /**
     * Turns [tile] around, in the background. A second tap can come before Android has done the first: it turns that one
     * around, not the state from before both.
     */
    private fun turn(tile: PanelTile, on: Boolean, set: (Boolean) -> Unit) {
        val next = synchronized(asked) {
            val before = onItsWay(tile)
            (!(before?.on ?: on)).also { asked[tile] = Asked(it, (before?.taps ?: 0) + 1) }
        }
        NAMES_IN_REPORT[tile]?.let { recordTile(it, next) }
        prefs.writeAsync {
            try {
                set(next)
            } finally {
                synchronized(asked) {
                    val left = asked.getValue(tile)
                    val until = if (tile in LATE) SystemClock.elapsedRealtime() + LATE_MS else 0L
                    asked[tile] = Asked(left.on, left.taps - 1, until)
                }
            }
        }
    }

    private fun handleQuickTileClick(tile: PanelTile) {
        val ctrl = controls.state.value
        when (tile) {
            PanelTile.FOCUS_LOCK -> _activeDialog.value = PanelDialog.FocusMode
            PanelTile.PERFORMANCE_MODE -> _activeDialog.value = PanelDialog.PerformanceMode
            PanelTile.FAN_CONTROL -> _activeDialog.value = PanelDialog.FanControl
            PanelTile.FPS_TARGET -> {
                // A menu of the targets the screen holds; without a readable rate the press says why there is none.
                if (_uiState.value.fpsTarget != null) _activeDialog.value = PanelDialog.FpsTarget
                else HostTilesContract.delegate?.press(HostTileId.FPS_TARGET)
            }
            PanelTile.CLEAR_MEMORY -> _activeDialog.value = PanelDialog.ConfirmCleanMemory
            PanelTile.CONTROLLER_STYLE -> _activeDialog.value = PanelDialog.ControllerStyle
            PanelTile.CHARGING_SEPARATION -> turn(tile, ctrl.chargingSeparation) { on ->
                if (!controls.setChargingSeparation(on)) {
                    emitToast(str(R.string.couldnt_change_bypass_charging))
                } else if (isUserUnlocked()) {
                    fi.voima.thor.power.charge.ChargeLimiter.get(appContext).onSetByHand()
                }
            }
            PanelTile.VIBRATION -> turn(tile, ctrl.vibrationEnabled) { on ->
                if (!controls.setVibrationEnabled(on)) {
                    emitToast(str(R.string.couldnt_change_system_vibration))
                }
            }
            PanelTile.AMBIENT_LIGHT -> {
                LightsPanelContract.delegate?.refresh()
                _activeDialog.value = PanelDialog.Lights
            }
            PanelTile.FORCE_LANDSCAPE -> turn(tile, ctrl.forceLandscape) { on ->
                if (!controls.setForceLandscape(on)) {
                    emitToast(str(R.string.couldnt_change_bottom_landscape))
                }
            }
            PanelTile.THEME_MODE -> _activeDialog.value = PanelDialog.ThemeMode
            PanelTile.REFRESH_RATE -> if (Thor.has(Feature.REFRESH_RATE)) refreshRate.toggleRefreshRate()
            PanelTile.WIFI -> turn(tile, ctrl.wifiEnabled) { on ->
                if (!controls.setWifiEnabled(on)) {
                    emitToast(str(R.string.couldnt_change_wi_fi))
                }
            }
            PanelTile.BLUETOOTH -> turn(tile, ctrl.bluetoothEnabled) { on ->
                if (!controls.setBluetoothEnabled(on)) {
                    emitToast(str(R.string.couldnt_change_bluetooth))
                }
            }
            PanelTile.DO_NOT_DISTURB -> turn(tile, ctrl.dndEnabled) { on ->
                if (!controls.setDoNotDisturb(on)) {
                    emitToast(str(R.string.couldnt_change_do_not_disturb))
                }
            }
            PanelTile.AIRPLANE_MODE -> turn(tile, ctrl.airplaneModeEnabled) { on ->
                if (!controls.setAirplaneMode(on)) {
                    emitToast(str(R.string.couldnt_change_airplane_mode))
                }
            }
            PanelTile.SCREEN_CAST -> {
                if (ctrl.screenCast.active || ctrl.screenCast.connecting) {
                    prefs.writeAsync {
                        controls.disconnectScreenCast()
                        scope.launch {
                            delay(ThorSystemControls.CAST_SETTLE_WINDOW_MS + 50L)
                            prefs.writeAsync {
                                val after = controls.readScreenCastInfo()
                                if (after.active || after.connecting) {
                                    controls.refreshAll(includePrivilegedCast = true)
                                    emitToast(str(R.string.couldnt_disconnect_screen_cast))
                                }
                            }
                        }
                    }
                } else {
                    if (openCastSettings()) {
                        onRequestDismissOverlay?.invoke(false)
                    }
                }
            }
            PanelTile.TOUCH_LOCK -> {
                if (ctrl.displayMode != DisplayMode.DUAL) {
                    emitToast(str(R.string.touch_lock_needs_both_screens))
                    return
                }
                val next = !ctrl.touchLock
                if (next && hwPressAction?.action != ShortcutAction.PANEL) {
                    emitToast(str(R.string.touch_lock_needs_press_to_open_or_close_the))
                    return
                }
                prefs.writeAsync {
                    val ok = controls.setTouchLock(next)
                    if (ok) {
                        scope.launch(Dispatchers.Main.immediate) {
                            onRequestDismissOverlay?.invoke(false)
                        }
                        emitToast(if (next) str(R.string.touch_locked_2) else str(R.string.touch_unlocked))
                    } else {
                        emitToast(str(R.string.couldnt_change_touch_lock))
                    }
                }
            }
            PanelTile.SCREENSHOT -> {
                if (!isUserUnlocked()) {
                    emitToast(str(R.string.unlock_device_first))
                    return
                }
                val target = screenshotTargetMode
                if (target in 0..2) {
                    triggerScreenshotCapture(target, screenshotCombineBoth)
                } else {
                    _activeDialog.value = PanelDialog.Screenshot
                }
            }
            PanelTile.SCREEN_RECORD -> {
                if (_recordingState.value.recording) {
                    onRequestStopScreenRecord?.invoke()
                } else if (_recordingStarting.value) {
                    return
                } else if (!isUserUnlocked()) {
                    emitToast(str(R.string.unlock_device_first))
                } else {
                    _activeDialog.value = PanelDialog.ScreenRecord
                }
            }
            PanelTile.INSTANT_REPLAY -> ReplayPanelContract.delegate?.press()
            PanelTile.SWAP_SCREENS -> runSwapScreens()
            PanelTile.KEYBOARD -> onRequestKeyboard?.invoke()
            PanelTile.TRIGGER_MODE -> _activeDialog.value = PanelDialog.TriggerMode
            PanelTile.CHARGE_LIMIT_80 -> {
                if (!isUserUnlocked()) {
                    emitToast(str(R.string.unlock_device_first))
                    return
                }
                fi.voima.thor.power.charge.ChargeLimiter.get(appContext).toggleFromTile()
            }
            PanelTile.GAMEPAD_MOUSE_MODE -> turn(tile, ctrl.gamepadMouseMode) { on ->
                if (controls.setGamepadMouseMode(on)) {
                    if (on) emitToast(str(R.string.mouse_mode_on_tap_mouse_mode_to_turn_off))
                } else {
                    emitToast(str(R.string.couldnt_change_mouse_mode))
                }
            }
            PanelTile.KEY_MAPPER -> turn(tile, ctrl.keyMapperEnabled) { on ->
                if (!controls.setKeyMapperEnabled(on)) {
                    emitToast(str(R.string.couldnt_change_key_mapper))
                }
            }
            PanelTile.KEEP_SCREEN_ON -> turn(tile, ctrl.keepScreenOn) { on ->
                if (!controls.setKeepScreenOn(on)) {
                    emitToast(str(R.string.couldnt_change_keep_screen_on))
                }
            }
            PanelTile.PREVENT_ACCIDENTAL_HOME -> prefs.writeAsync {
                val on = ctrl.preventAccidentalHome || keepsHomeLock.value
                if (on) setKeepsHomeLock(false)
                if (!controls.setPreventAccidentalHome(!on)) {
                    emitToast(str(R.string.couldnt_change_home_lock))
                }
            }
            PanelTile.ULTRA_BLACK -> turn(tile, ctrl.ultraBlack) { on ->
                if (!controls.setUltraBlack(on)) {
                    emitToast(str(R.string.couldnt_change_ultra_black))
                }
            }
            PanelTile.MINIMIZE -> onShortcutAction?.invoke(ShortcutPick(minimizeTarget.action))
            PanelTile.EXTRA_DIM -> {
                controls.setExtraDim(!ctrl.extraDim)
                if (!ctrl.extraDim) prefs.writeAsync { if (followExtraDim()) controls.limitExtraDim() else controls.extraDimFailed() }
            }
            PanelTile.CLEAR_ALL_TASKS -> runClearAllTasks()
            PanelTile.DISPLAYS_OFF -> {
                val next = !_displaysOff.value
                if (next) {
                    _activeDialog.value = null
                }
                onRequestDisplaysOff?.invoke(next)
            }
            PanelTile.MIC_MUTE -> turn(tile, ctrl.micMuted) { on ->
                if (!controls.setMicrophoneMuted(on)) {
                    emitToast(str(R.string.couldnt_change_microphone_mute))
                }
            }
            PanelTile.MUTE,
            PanelTile.NIGHT_LIGHT,
            PanelTile.PERF_OVERLAY,
            PanelTile.CLOSE_GAME,
            PanelTile.WIRELESS_DEBUGGING,
            PanelTile.SLEEP,
            PanelTile.MANAGE_SLEEP,
            PanelTile.TAILSCALE,
            -> {
                val hostId = HostTileId.fromKey(tile.key)
                val delegate = HostTilesContract.delegate
                if (hostId != null && delegate != null) {
                    delegate.press(hostId)
                } else if (tile == PanelTile.SLEEP) {
                    prefs.writeAsync {
                        val ok = bridge.lockScreen()
                        if (ok) {
                            scope.launch(Dispatchers.Main.immediate) {
                                onRequestDismissOverlay?.invoke(true)
                            }
                        } else {
                            emitToast(str(R.string.couldnt_put_thor_to_sleep))
                        }
                    }
                }
            }
        }
    }

    private fun handleQuickTileLongClick(tile: PanelTile) {
        when (val action = resolveLongPressAction(tile)) {
            is LongPressAction.Dialog -> {
                if ((action.dialog == PanelDialog.Screenshot || action.dialog == PanelDialog.ScreenRecord) && !isUserUnlocked()) {
                    emitToast(str(R.string.unlock_device_first))
                    return
                }
                _activeDialog.value = action.dialog
            }
            is LongPressAction.SystemSettings -> {
                if (openSystemSettings(action.actions, action.destinationName)) {
                    _activeDialog.value = null
                    onRequestDismissOverlay?.invoke(false)
                }
            }
            is LongPressAction.OpenAppExtra -> {
                if (action.offered) launchTopScreenApp(action.extraKey, action.destinationName, dismissDialogOnSuccess = true)
            }
            is LongPressAction.OpenApp -> {
                if (startApp(appContext.packageManager.getLaunchIntentForPackage(action.packageName))) {
                    _activeDialog.value = null
                    onRequestDismissOverlay?.invoke(false)
                } else {
                    emitToast(str(R.string.couldnt_open_x, action.name))
                }
            }
            LongPressAction.None -> Unit
        }
    }

    private fun launchTopScreenApp(
        extraKey: String,
        destinationName: String,
        dismissDialogOnSuccess: Boolean = false,
    ) {
        if (controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) {
            emitToast(str(R.string.turn_on_the_top_screen_first))
            return
        }
        prefs.writeAsync {
            val ok = PanelOverlayHost.launchActivityOnTopDisplay(
                context = appContext,
                bridge = bridge,
                booleanExtraKey = extraKey,
            )
            if (ok) {
                scope.launch(Dispatchers.Main.immediate) {
                    if (dismissDialogOnSuccess) _activeDialog.value = null
                    // Appearance shows its changes on the open panel.
                    if (extraKey != PanelOverlayHost.EXTRA_OPEN_APPEARANCE) onRequestDismissOverlay?.invoke(false)
                }
            } else {
                emitToast(str(R.string.couldnt_open_x, destinationName))
            }
        }
    }

    fun runCleanMemory() {
        prefs.writeAsync {
            emitToast(cleanMemoryText(controls.clearMemory()))
        }
    }

    // Swap and Clear all leave the panel open: the panel is an overlay above both apps' tasks, and the toast confirms.
    fun swapScreens() = runSwapScreens()

    fun openRecents(eager: Boolean = false) = recentAppsOr(eager) {
        val display = if (controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY
        prefs.writeAsync {
            if (!overviewProxyBinder.toggleRecents(display)) emitToast(str(R.string.couldnt_open_recent_apps))
        }
    }

    /** The app's own recent apps, or Android's through [androids] when that can't open or the top screen is off. */
    private fun recentAppsOr(eager: Boolean = false, androids: () -> Unit) {
        scope.launch {
            val instead = { androidsRecents.leaveAlone(); androids() }
            if (controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) instead() else recentApps.toggle(eager = eager, instead = instead)
        }
    }

    private fun startRecording(target: Int) {
        _activeDialog.value = null
        if (!isUserUnlocked()) {
            emitToast(str(R.string.unlock_device_first))
            return
        }
        val gen = onRequestReserveScreenRecord?.invoke() ?: return
        // A recording of the bottom screen would film the panel for its whole length, so only that closes it.
        if (!overlayVisible || !ScreenshotTarget.fromValue(target).capturesBottom) {
            onRequestStartScreenRecord?.invoke(gen, target, null, null)
            return
        }
        val tab = _activeTab.value
        val page = shownQuickTogglePage
        onRequestDismissOverlay?.invoke(false)
        scope.launch {
            delay(CAPTURE_HIDE_DELAY_MS)
            onRequestStartScreenRecord?.invoke(gen, target, tab, page)
        }
    }

    /** Records the screen with the game, as the Record screen tile does without its question. */
    fun toggleRecording() {
        if (_recordingState.value.recording) onRequestStopScreenRecord?.invoke()
        else if (!_recordingStarting.value) {
            startRecording((if (controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) ScreenshotTarget.BOTTOM else ScreenshotTarget.TOP).value)
        }
    }

    /** The next power mode in the panel's list, whose name shows as it is picked. */
    fun nextPerformanceMode() {
        if (PowerPanelContract.delegate?.readAndStep(ofFan = false, say = ::emitToast) == true) return
        next(_uiState.value.performanceOptions, _uiState.value.performanceMode, callbacks.onSelectPerformanceMode)
    }

    /** Never Off: that would stop the fan in the middle of a game. */
    fun nextFanMode() {
        if (PowerPanelContract.delegate?.readAndStep(ofFan = true, say = ::emitToast) == true) return
        next(_uiState.value.fanOptions.filter { it.id != FanMode.OFF.value }, _uiState.value.fanMode, callbacks.onSelectFanMode)
    }

    private fun next(options: List<PerformanceOption>, now: Int, select: (Int) -> Unit) {
        val pick = options.getOrNull((options.indexOfFirst { it.id == now } + 1) % options.size.coerceAtLeast(1)) ?: return
        select(pick.id)
        emitToast(pick.label)
    }

    /** The brightness of [screen], or the screens' together while they go together, else the one with the game. */
    fun stepBrightness(by: Int, screen: ShortcutScreen? = null) {
        val c = controls.state.value
        when {
            screen == ShortcutScreen.TOP -> controls.setTopBrightness(c.topBrightness + by)
            screen == ShortcutScreen.BOTTOM -> controls.setBottomBrightness(c.bottomBrightness + by)
            c.displayMode == DisplayMode.BOTTOM_ONLY -> controls.setBottomBrightness(c.bottomBrightness + by)
            c.isDualBrightnessActive -> controls.setDualBrightness(c.dualBrightness + by)
            else -> controls.setTopBrightness(c.topBrightness + by)
        }
    }

    /** A tile's press, for tiles that act at once instead of opening a menu on the panel. */
    fun pressTile(tile: PanelTile) = handleQuickTileClick(tile)

    /** Android's settings, on the same screen as [openRecents]. */
    fun openAndroidSettings() {
        if (!startApp(Intent(android.provider.Settings.ACTION_SETTINGS))) emitToast(str(R.string.could_not_open_androids_settings))
    }

    /** On the top screen, or on the bottom one when only that is on. */
    private fun startApp(intent: Intent?): Boolean {
        val display = if (controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY
        return intent != null && runCatching {
            appContext.startActivity(
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle(),
            )
        }.isSuccess
    }

    /** Off, and on again when it is off, as the AYN button does it. */
    fun toggleBottomScreen() {
        val off = controls.state.value.displayMode != DisplayMode.TOP_ONLY
        PanelEvents.record("Bottom screen", "${if (off) "off" else "on"} from a shortcut")
        if (off) (onRequestDismissOverlayForScreenOff ?: { onRequestDismissOverlay?.invoke(true) }).invoke()
        prefs.writeAsync {
            if (!controls.setDisplayMode(if (off) DisplayMode.TOP_ONLY else DisplayMode.DUAL)) {
                emitToast(if (off) str(R.string.couldnt_turn_off_bottom_screen) else str(R.string.couldnt_turn_on_bottom_screen))
            }
        }
    }

    private fun runSwapScreens() {
        _activeDialog.value = null
        if (controls.state.value.displayMode != DisplayMode.DUAL) {
            emitToast(str(R.string.swap_screens_needs_both_screens))
            return
        }
        prefs.writeAsync {
            val result = controls.swapScreens(swapStayApps)
            PowerPanelContract.delegate?.onScreensSwapped()
            val msg = when (result) {
                1 -> str(R.string.swapped_screens)
                0 -> str(R.string.nothing_to_swap)
                2 -> str(R.string.moved_one_app_the_other_couldnt_move)
                else -> str(R.string.couldnt_swap_screens)
            }
            emitToast(msg)
        }
    }

    fun runClearAllTasks() {
        _activeDialog.value = null
        prefs.writeAsync {
            val count = controls.clearAllTasks()
            val msg = when {
                count < 0 -> str(R.string.couldnt_clear_background_tasks)
                count == 0 -> str(R.string.no_background_tasks_to_clear)
                else -> plural(R.plurals.background_tasks_cleared, count)
            }
            emitToast(msg)
        }
    }

    private fun isUserUnlocked(): Boolean = runCatching {
        appContext.getSystemService(android.os.UserManager::class.java)?.isUserUnlocked != false
    }.getOrDefault(false)

    /**
     * A controller hold: the Screenshot tile's capture without its dialog. "Ask every time" takes the top screen, or the
     * bottom one when only that is on.
     */
    fun takeScreenshot() {
        if (!isUserUnlocked()) {
            emitToast(str(R.string.unlock_device_first))
            return
        }
        val target = screenshotTargetMode.takeIf { it in 0..2 }
            ?: (if (controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) ScreenshotTarget.BOTTOM else ScreenshotTarget.TOP).value
        triggerScreenshotCapture(target, screenshotCombineBoth)
    }

    /** A test puts its own here. */
    internal var screenshotSound = ScreenshotSound(appContext)

    private val screenshotReshowGen = AtomicLong(0L)

    /** The panel stays closed after a screenshot or a failed Recent apps still under way (the screen went off). */
    fun cancelPendingScreenshotReshow() {
        screenshotReshowGen.incrementAndGet()
    }

    /**
     * Takes the screenshot with the panel left open. Only a capture of the bottom screen would show the panel, so for
     * that one the panel steps aside just for the capture and comes straight back on the same tab and tile page. It is
     * back before the picture is saved; the message comes after that.
     */
    private fun triggerScreenshotCapture(target: Int, combineBoth: Boolean) {
        if (!isUserUnlocked()) {
            emitToast(str(R.string.unlock_device_first))
            return
        }
        val targetEnum = ScreenshotTarget.fromValue(target)
        val hideForCapture = overlayVisible && targetEnum.capturesBottom
        // A capture that finds the panel closed leaves it to an earlier one that is still going to bring it back.
        val reshowGen = if (hideForCapture) screenshotReshowGen.incrementAndGet() else screenshotReshowGen.get()
        val tab = _activeTab.value
        val page = shownQuickTogglePage
        if (hideForCapture) onRequestDismissOverlay?.invoke(true)
        scope.launch {
            if (hideForCapture) delay(CAPTURE_HIDE_DELAY_MS)
            prefs.writeAsync {
                val failed = str(R.string.screenshot_failed)
                try {
                    bridge.captureScreenshot(targetEnum, combineBoth) { result ->
                        val saved = result.getOrNull()
                        emitToast(saved?.message ?: failed)
                        if (saved != null) {
                            val ours = _recordingStarting.value || _recordingState.value.recording
                            screenshotSound.saved(if (ours) true else saved.recording)
                        }
                    }
                } catch (_: Throwable) {
                    emitToast(failed)
                } finally {
                    if (hideForCapture && screenshotReshowGen.get() == reshowGen) {
                        scope.launch {
                            if (screenshotReshowGen.get() == reshowGen) reshowAfterCapture(tab, page)
                        }
                    }
                }
            }
        }
    }

    private fun reshowAfterCapture(tab: Int, page: Int) {
        // The next ordinary hide puts the remembered page back to the first when "Reopen on the last tile page" is off.
        _rememberedQuickTogglePage.value = page
        onRequestReshowOverlay?.invoke(tab)
    }

    private fun openCastSettings(): Boolean =
        openSystemSettings(CAST_SETTINGS_ACTIONS, str(R.string.screen_cast))

    private fun openSystemSettings(actions: List<String>, destinationName: String): Boolean {
        val pm = appContext.packageManager
        val bottomOptions = runCatching {
            ActivityOptions.makeBasic().setLaunchDisplayId(Thor.BOTTOM_DISPLAY).toBundle()
        }.getOrNull()
        var resolvedAny = false
        for (action in actions) {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(pm) == null) continue
            resolvedAny = true
            val startedOnBottom = bottomOptions != null && runCatching {
                appContext.startActivity(intent, bottomOptions)
                true
            }.getOrDefault(false)
            if (startedOnBottom) return true
        }
        emitToast(if (resolvedAny) str(R.string.couldnt_open_x, destinationName) else str(R.string.these_settings_arent_available_on_this_thor))
        return false
    }

    internal fun computeSupportedTileKeys(
        replayPresent: Boolean = ReplayPanelContract.delegate != null,
        hostTiles: Map<HostTileId, HostTileState> = HostTilesContract.delegate?.tiles?.value.orEmpty(),
    ): Set<String> {
        val result = LinkedHashSet<String>()
        for (tile in PanelTile.entries) {
            if (!firmware.offers(tile)) continue
            when (tile) {
                PanelTile.INSTANT_REPLAY -> if (replayPresent) result.add(tile.key)
                PanelTile.SLEEP -> result.add(tile.key)
                PanelTile.MUTE,
                PanelTile.NIGHT_LIGHT,
                PanelTile.PERF_OVERLAY,
                PanelTile.CLOSE_GAME,
                PanelTile.FPS_TARGET,
                PanelTile.WIRELESS_DEBUGGING,
                PanelTile.MANAGE_SLEEP,
                PanelTile.TAILSCALE,
                -> {
                    val id = HostTileId.fromKey(tile.key)
                    val state = id?.let { hostTiles[it] }
                    if (state != null && state.supported) {
                        result.add(tile.key)
                    }
                }
                else -> result.add(tile.key)
            }
        }
        return result
    }

    private fun startStatusBarPolling() {
        stopStatusBarPolling()
        statusPollJob = scope.launch(Dispatchers.IO) {
            lastRxBytes = if (showNetworkSpeed) TrafficStats.getTotalRxBytes() else -1L
            lastRxSampleMs = System.currentTimeMillis()
            while (isActive) {
                val sampled = sampleStatusBar()
                // The recording badge belongs to updateRecordingState, which can run while this samples.
                _statusBarState.update {
                    sampled.copy(isRecording = it.isRecording, recordingElapsedText = it.recordingElapsedText)
                }
                readUnannounced()
                // Android can lock with the screen on, and tells nobody. The panel would stay open out of sight.
                if (controls.isLockScreenOn()) scope.launch { onRequestDismissOverlay?.invoke(true) }
                delay(statusPollIntervalMs)
            }
        }
    }

    /** The tiles no one tells about a change, read on a timer and as they come on screen. */
    private fun readUnannounced() {
        // On the writers' queue, so a reading from before a press can't replace what the press set.
        if (onScreen(PanelTile.ULTRA_BLACK)) prefs.writeAsync { controls.refreshUltraBlack() }
    }

    internal fun onScreen(tile: PanelTile): Boolean {
        val ui = _uiState.value
        val tab = if (layoutStore.layout.value.modePageShown) _activeTab.value else PanelGrid.SETTINGS_PAGE
        if (!overlayVisible || layoutStore.layout.value.pageOf(PanelPart.TILES) != tab) return false
        return ui.tilePagesShown.getOrNull(shownQuickTogglePage).orEmpty().any { it.tile == tile }
    }

    /** Lives with the runtime, so the estimate survives the panel closing and the switch going off and on. */
    private val discharge = DischargeHistory(SystemClock::elapsedRealtime)

    private fun stopStatusBarPolling() {
        statusPollJob?.cancel()
        statusPollJob = null
    }

    @SuppressLint("MissingPermission")
    private fun sampleStatusBar(): PanelStatusBarState {
        val clock = clockText(Date(), DateFormat.is24HourFormat(appContext))

        val batteryIntent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val batteryPct = ((level * 100) / scale).coerceIn(0, 100)
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val directPower = (batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0 &&
            Settings.System.getInt(appContext.contentResolver, ThorSystemControls.KEY_IS_CHARGING_SEPARATION, 0) == 1

        // What is switched off is not read at all (Bottom screen > Show on the panel).
        val speedShown = showNetworkSpeed
        val iconsShown = showConnectionIcons
        val caps = if (speedShown || iconsShown) {
            val cm = appContext.getSystemService(ConnectivityManager::class.java)
            runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        } else null
        val hasInternet = speedShown && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val wifiConnected = iconsShown && caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

        val wifiLevel = if (wifiConnected) {
            val wm = appContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            val rssi = runCatching { wm?.connectionInfo?.rssi ?: -50 }.getOrDefault(-50)
            WifiManager.calculateSignalLevel(rssi, 4).coerceIn(0, 3)
        } else {
            0
        }

        val btConnected = iconsShown && runCatching {
            val bm = appContext.getSystemService(BluetoothManager::class.java)
            val adapter = bm?.adapter
            if (adapter != null && adapter.isEnabled) {
                adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothAdapter.STATE_CONNECTED ||
                    adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothAdapter.STATE_CONNECTED ||
                    adapter.getProfileConnectionState(BluetoothProfile.HID_DEVICE) == BluetoothAdapter.STATE_CONNECTED ||
                    adapter.getProfileConnectionState(BLUETOOTH_HID_HOST) == BluetoothAdapter.STATE_CONNECTED
            } else {
                false
            }
        }.getOrDefault(false)

        val rxPerSec = if (speedShown) {
            val nowMs = System.currentTimeMillis()
            val curRx = TrafficStats.getTotalRxBytes()
            val rate = if (lastRxBytes >= 0L && curRx >= lastRxBytes && nowMs > lastRxSampleMs) {
                ((curRx - lastRxBytes).toDouble() * 1000.0) / (nowMs - lastRxSampleMs).toDouble()
            } else {
                0.0
            }
            lastRxBytes = curRx
            lastRxSampleMs = nowMs
            rate
        } else {
            lastRxBytes = -1L
            0.0
        }

        return PanelStatusBarState(
            clockText = clock,
            bluetoothConnected = btConnected,
            networkConnected = hasInternet,
            networkRxBytesPerSec = rxPerSec,
            wifiConnected = wifiConnected,
            wifiLevel = wifiLevel,
            batteryPercent = batteryPct,
            batteryCharging = charging,
            directPower = directPower,
            batteryMinutes = when {
                directPower || status != BatteryManager.BATTERY_STATUS_DISCHARGING -> {
                    discharge.clear()
                    null
                }
                // Off reads nothing and keeps the last estimate for when it comes back on.
                !showBatteryTimeLeft -> null
                else -> appContext.getSystemService(BatteryManager::class.java)?.let {
                    discharge.sample(
                        it.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
                        it.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
                    )
                }
            },
        )
    }

    /** [state], kept equal to the `Settings.System` [key] while collected; a missing or unreadable key keeps it. */
    private fun watchSystemInt(key: String, state: MutableStateFlow<Int>): Flow<Int> = channelFlow {
        val resolver = appContext.contentResolver
        fun read() {
            runCatching { Settings.System.getInt(resolver, key) }.getOrNull()?.let { state.value = it }
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                read()
            }
        }
        resolver.registerContentObserver(Settings.System.getUriFor(key), false, observer)
        read()
        launch { state.collect { send(it) } }
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    private fun refreshStockPowerAndFan() {
        if (PowerPanelContract.delegate != null) return
        _stockPerformanceMode.value = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_PERFORMANCE_MODE, 0)
        _stockFanMode.value = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_FAN_MODE, 4)
        refreshStockFanSpeed()
    }

    private fun refreshStockFanSpeed() {
        if (PowerPanelContract.delegate != null) return
        // While the slider moves, its own value is newer than the setting. Its last write is heard too.
        if (fanSpeedWrites.get() > 0) return
        _stockFanSpeed.value = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_FAN_SPEED, 50)
    }

    private fun writeSystemInt(key: String, value: Int): Boolean {
        if (!firmware.has(key)) return false
        val direct = runCatching {
            Settings.System.putInt(appContext.contentResolver, key, value)
        }.getOrDefault(false)
        if (direct) return true
        return bridge.putSetting(SettingsNamespace.SYSTEM, key, value.toString())
    }

    private fun initialTabFromPrefs(): Int {
        val curLayout = layoutStore.layout.value
        if (!curLayout.modePageShown) return 1
        return if (curLayout.startPage == StartPage.SETTINGS) 1 else 0
    }

    private data class CoreSnapshot(
        val layout: PanelLayout,
        val controls: ThorControlState,
        val refreshRateHz: Int,
        val displaysOff: Boolean,
    )

    private data class OverlayMetaSnapshot(
        val activeTab: Int,
        val rememberedPage: Int,
        val activeDialog: PanelDialog?,
        val statusBar: PanelStatusBarState,
        val pageRequest: QuickTogglePageRequest?,
    )

    private data class PowerCoreSlice(
        val performanceMode: Int,
        val fanMode: Int,
        val gameScope: fi.voima.thor.panel.host.PanelGameScope?,
        val fanCurveActive: Boolean,
    )

    private data class PowerSnapshot(
        val options: List<PerformanceOption>,
        val fanOptions: List<PerformanceOption>,
        val performanceMode: Int,
        val fanMode: Int,
        val hostOwned: Boolean,
        val gameScope: fi.voima.thor.panel.host.PanelGameScope? = null,
        val fanCurveActive: Boolean = false,
    )

    private data class ControlSliderSnapshot(
        val dualBrightness: Int,
        val topBrightness: Int,
        val bottomBrightness: Int,
        val isDualBrightnessActive: Boolean,
        val dualVolume: Int,
        val topVolume: Int,
        val bottomVolume: Int,
        val isDualVolumeActive: Boolean,
        val stockLightsBrightness: Int,
    )

    private data class SliderSnapshot(
        val dualBrightness: Int,
        val topBrightness: Int,
        val bottomBrightness: Int,
        val isDualBrightnessActive: Boolean,
        val dualVolume: Int,
        val topVolume: Int,
        val bottomVolume: Int,
        val isDualVolumeActive: Boolean,
        val stockLightsBrightness: Int,
        val lightsBrightness: Int?,
        val customFanSpeed: Int,
    )

    private data class ReplaySnapshot(
        val present: Boolean,
        val tile: ReplayTileState = ReplayTileState(label = str(R.string.instant_replay), active = false),
        val enabled: Boolean = false,
        val saveOptions: List<ReplaySaveOption> = emptyList(),
        val defaultOption: Int = 0,
    )

    private data class DelegateSnapshot(
        val power: PowerSnapshot,
        val replay: ReplaySnapshot,
        val lights: LightsPanelState?,
        val hostTiles: Map<HostTileId, HostTileState>,
    )

    private fun recordTile(kind: String, on: Boolean) {
        PanelEvents.record(kind, "${if (on) "on" else "off"} from the panel tile")
    }

    private fun switchDisplayMode(targetMode: Int, saveCloseTip: Boolean) {
        recordDisplayMode(targetMode)
        if (targetMode == DisplayMode.TOP_ONLY) {
            (onRequestDismissOverlayForScreenOff ?: { onRequestDismissOverlay?.invoke(true) }).invoke()
        }
        prefs.writeAsync {
            val ok = controls.setDisplayMode(targetMode)
            if (ok) {
                if (saveCloseTip) {
                    noMoreCloseTip = true
                }
            } else {
                emitToast(str(R.string.couldnt_switch_display_mode))
            }
        }
    }

    private fun recordDisplayMode(mode: Int) {
        PanelEvents.record("Display mode", "${ThorSystemControls.displayModeName(mode)} from the panel")
    }

    companion object {
        /** Android's `navigation_mode` for swipes; the others have buttons. */
        private const val GESTURES = 2

        const val KEY_PERFORMANCE_MODE = "performance_mode"
        const val KEY_FAN_MODE = "fan_mode"
        private const val KEY_KEEPS_HOME_LOCK = "shortcuts_keep_home_lock"
        const val KEY_HOME_LOCK = ThorSystemControls.KEY_PREVENT_PRESS_HOME_ACCIDENTALLY
        const val KEY_FAN_SPEED = "fan_speed"
        const val KEY_TCC_THEME_MODE = "tcc_theme_mode"

        /** After a switch Android gives the old state for a while: Bluetooth both ways, Wi-Fi when it goes on. */
        private val LATE = setOf(PanelTile.WIFI, PanelTile.BLUETOOTH)
        private const val LATE_MS = 2_000L

        /** The tiles whose changes the bug report lists. */
        private val NAMES_IN_REPORT = mapOf(PanelTile.WIFI to "Wi-Fi", PanelTile.BLUETOOTH to "Bluetooth", PanelTile.DO_NOT_DISTURB to "Do Not Disturb")

        /** `BluetoothProfile.HID_HOST`, hidden in the SDK: controllers, mice and keyboards connected to the Thor. */
        private const val BLUETOOTH_HID_HOST = 4
        const val KEY_RECORD_INTERNAL_AUDIO = "screen_record_internal_audio"
        const val KEY_RECORD_MIC_AUDIO = "screen_record_mic_audio"
        const val KEY_RECORD_FPS = "screen_record_fps"
        const val KEY_REPLACE_STOCK_ASSISTANT = "replace_stock_assistant"

        const val DEFAULT_BLUR_PERCENT = 30
        const val STATUS_POLL_INTERVAL_MS = 2_000L
        @Volatile internal var statusPollIntervalMs = STATUS_POLL_INTERVAL_MS
        const val CAPTURE_HIDE_DELAY_MS = 280L

        @Volatile
        private var instance: PanelRuntime? = null
        @Volatile
        private var instanceApp: Context? = null

        /** Returns the native daemon client if [PanelRuntime] is already initialized and connected, without creating it. */
        fun daemonIfConnected(): PanelDaemonClient? = instance?.bridge?.daemon?.takeIf { it.isConnected }

        fun get(context: Context): PanelRuntime {
            val app = context.applicationContext
            instance?.takeIf { instanceApp === app }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { instanceApp === app } ?: PanelRuntime(app).also {
                    instance = it
                    instanceApp = app
                }
            }
        }

        /** Resets the live runtime if initialized, or clears CE + DE panel stores directly if not. */
        fun reset(context: Context) {
            val app = context.applicationContext
            val live = instance?.takeIf { instanceApp === app }
            if (live != null) {
                live.resetToDefaults()
                return
            }
            runCatching { app.getSharedPreferences(PanelPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit() }
            runCatching {
                app.createDeviceProtectedStorageContext()
                    .getSharedPreferences(PanelPrefs.PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().clear().commit()
            }
            runCatching { app.getSharedPreferences(PanelLayoutStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit() }
            runCatching {
                app.createDeviceProtectedStorageContext()
                    .getSharedPreferences(PanelLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().clear().commit()
            }
        }

        fun onForegroundAppChanged(context: Context, pkg: String?) {
            val rt = get(context)
            val home = rt.homeAppTop?.takeIf { it.isNotEmpty() } ?: OverviewProxyBinder.resolveHomePackage(context)
            if (pkg == home) rt.wallpaperDim.onHomeVisible()
        }

        fun onForegroundGameChanged(context: Context, inGame: Boolean) {
            val rt = get(context)
            if (rt._gameInFront.value != inGame) {
                rt._gameInFront.value = inGame
                rt._uiState.update { it.copy(gameInFront = inGame) }
            }
        }

        fun formatRecordingElapsed(elapsedMs: Long): String {
            val totalSeconds = (elapsedMs.coerceAtLeast(0L) / 1_000L).toInt()
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }
    }
}

/** The status bar's clock: "23:33" or "11:33 PM". Chinese puts the part of the day first. */
internal fun clockText(now: Date, hours24: Boolean): String =
    SimpleDateFormat(if (hours24) "HH:mm" else DateFormat.getBestDateTimePattern(Words.locale, "hma"), Words.locale).format(now)

internal fun cleanMemoryText(result: ClearMemoryResult): String = when (result.killedCount) {
    -1 -> str(R.string.couldnt_close_background_apps)
    0 -> str(R.string.no_background_apps_closed_x_free, result.availableRamGbFormatted)
    else -> plural(R.plurals.background_apps_closed, result.killedCount, result.availableRamGbFormatted)
}
