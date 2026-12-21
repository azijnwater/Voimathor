package fi.voima.thor.panel.service

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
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
import fi.voima.thor.panel.controls.AndroidRefreshRateSettingsIo
import fi.voima.thor.panel.controls.AndroidTelemetryDataSource
import fi.voima.thor.panel.controls.AndroidThorPlatformGateway
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.FanControlBinder
import fi.voima.thor.panel.controls.OverviewProxyBinder
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.RefreshRateController
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.TelemetryCollector
import fi.voima.thor.panel.controls.ThorControlState
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.controls.TriggerMode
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
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelLayoutStore
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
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
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.panel.ui.TileEditUiState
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Process-wide singleton wiring all panel subsystems in-process:
 * - [PanelPrefs] (Direct-Boot-safe settings)
 * - [PanelLayoutStore] (`voima_panel_layout`)
 * - [PanelPrivilegedBridge] (C++ daemon + Java worker + shell fallback)
 * - [ThorSystemControls] & [RefreshRateController] & [TelemetryCollector]
 * - Host delegates ([PowerPanelContract], [ReplayPanelContract], [LightsPanelContract], [HostTilesContract])
 *
 * Exposes `StateFlow<ThorPanelUiState>` and [ThorPanelCallbacks] for [ThorPanelScreen], plus a
 * direct reactive read/write API for `:app`'s `ui/assistant/` settings pages at cutover.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PanelRuntime private constructor(
    private val appContext: Context,
) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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

    val fanControlBinder: FanControlBinder = FanControlBinder()
    val overviewProxyBinder: OverviewProxyBinder = OverviewProxyBinder(appContext, bridge)

    val controls: ThorSystemControls = ThorSystemControls(
        prefs = prefs,
        backend = bridge,
        platform = AndroidThorPlatformGateway(appContext),
    )

    val refreshRate: RefreshRateController = RefreshRateController(
        io = AndroidRefreshRateSettingsIo(appContext, bridge),
    )

    val telemetry: TelemetryCollector = TelemetryCollector(
        dataSource = AndroidTelemetryDataSource(appContext, bridge, fanControlBinder),
        scope = scope,
    )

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
    private val _tileEditState = MutableStateFlow(TileEditUiState())
    val tileEditState: StateFlow<TileEditUiState> = _tileEditState.asStateFlow()
    private val _setupPreviewActive = MutableStateFlow(false)
    val setupPreviewActive: StateFlow<Boolean> = _setupPreviewActive.asStateFlow()
    private val _setupCompanion = MutableStateFlow(SetupCompanionState())
    val setupCompanion: StateFlow<SetupCompanionState> = _setupCompanion.asStateFlow()
    private val _activeEditPage = MutableStateFlow(0)
    val activeEditPage: StateFlow<Int> = _activeEditPage.asStateFlow()
    private val _editSlotEvents = MutableSharedFlow<TileEditSlotTap>(extraBufferCapacity = 16)
    val editSlotEvents: SharedFlow<TileEditSlotTap> = _editSlotEvents.asSharedFlow()
    private val _editEmptyPageEvents = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    /** The panel's "+" (true) and "−" (false) page buttons while editing; the top-screen editor owns the page. */
    val editEmptyPageEvents: SharedFlow<Boolean> = _editEmptyPageEvents.asSharedFlow()
    @Volatile private var openedPanelForTileEdit: Boolean = false
    @Volatile private var openedPanelForSetupPreview: Boolean = false

    private val _stockPerformanceMode = MutableStateFlow(0)
    private val _stockFanMode = MutableStateFlow(4)
    private val _stockFanSpeed = MutableStateFlow(50)

    private val _uiState = MutableStateFlow(ThorPanelUiState())
    val uiState: StateFlow<ThorPanelUiState> = _uiState.asStateFlow()

    @Volatile
    private var overlayVisible: Boolean = false
    private var statusPollJob: Job? = null
    private var lastRxBytes: Long = -1L
    private var lastRxSampleMs: Long = 0L

    // Hooks wired by ThorPanelService while running.
    @Volatile var onRequestDismissOverlay: ((immediate: Boolean) -> Unit)? = null
    /** Shows the panel again at once on [tab] after it was hidden only for a capture of the bottom screen. */
    @Volatile var onRequestReshowOverlay: ((tab: Int) -> Unit)? = null
    @Volatile var onRequestReserveScreenRecord: (() -> Long?)? = null
    @Volatile var onRequestStartScreenRecord: ((gen: Long, targetMode: Int, restoreTab: Int?, restorePage: Int?) -> Unit)? = null
    @Volatile var onRequestStopScreenRecord: (() -> Unit)? = null
    @Volatile var onRequestDisplaysOff: ((off: Boolean) -> Unit)? = null
    /** Opens the bottom panel on the Settings tab for dual-screen tile editing; returns true if it was previously hidden. */
    @Volatile var onRequestShowForTileEdit: (() -> Boolean)? = null
    /** Hides the bottom panel after dual-screen tile editing when the editor was what opened it. */
    @Volatile var onRequestHideAfterTileEdit: (() -> Unit)? = null
    /** Opens the bottom panel on the Settings tab for dual-screen setup preview; returns true if it was previously hidden. */
    @Volatile var onRequestShowForSetupPreview: (() -> Boolean)? = null
    /** Hides the bottom panel after dual-screen setup preview when setup was what opened it. */
    @Volatile var onRequestHideAfterSetupPreview: (() -> Unit)? = null

    fun onDisplaysOffChanged(off: Boolean) {
        _displaysOff.value = off
    }

    val callbacks: ThorPanelCallbacks = ThorPanelCallbacks(
        onDismissPanel = {
            _activeDialog.value = null
            if (_tileEditState.value.active) {
                _tileEditState.value = TileEditUiState()
                openedPanelForTileEdit = false
            }
            if (_setupPreviewActive.value) {
                _setupPreviewActive.value = false
                _setupCompanion.value = SetupCompanionState()
                openedPanelForSetupPreview = false
            }
            onRequestDismissOverlay?.invoke(false)
        },
        onSelectTab = { tab ->
            selectTab(tab)
        },
        onTasksClick = {
            _activeDialog.value = null
            val tab = _activeTab.value
            val page = shownQuickTogglePage
            onRequestDismissOverlay?.invoke(false)
            prefs.writeAsync {
                val ok = overviewProxyBinder.toggleBottomRecents()
                if (!ok) {
                    scope.launch(Dispatchers.Main.immediate) {
                        reshowAfterCapture(tab, page)
                    }
                    emitToast("Couldn't open Recent apps")
                }
            }
        },
        onEditClick = {
            _activeDialog.value = null
            launchTopScreenApp(PanelOverlayHost.EXTRA_OPEN_ASSISTANT_SETTINGS, "Edit tiles")
        },
        mediaOutputs = { select ->
            withContext(Dispatchers.IO) {
                bridge.worker.mediaOutputs(select) ?: appContext.mediaOutputs()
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
                emitToast("Couldn't open $appName")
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
                    emitToast("Couldn't turn off built-in controller")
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
                lights.setBrightness(pct.coerceAtLeast(LightsPanelContract.MIN_BRIGHTNESS))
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
        onToggleRefreshRate = {
            refreshRate.toggleRefreshRate()
        },
        onToggleTempUnit = {
            tempFahrenheit = !tempFahrenheit
        },
        onQuickTileClick = { tile ->
            if (!_tileEditState.value.active) {
                handleQuickTileClick(tile)
            }
        },
        onQuickTileLongClick = { tile ->
            if (!_tileEditState.value.active) {
                handleQuickTileLongClick(tile)
            }
        },
        onEditSlotClick = { globalIndex, tileKey ->
            if (_tileEditState.value.active) {
                _editSlotEvents.tryEmit(TileEditSlotTap(globalIndex, tileKey))
            }
        },
        onEditEmptyPage = { add ->
            if (_tileEditState.value.active) _editEmptyPageEvents.tryEmit(add)
        },
        onQuickTogglePageChanged = { page ->
            shownQuickTogglePage = page
            _activeEditPage.value = page
            if (rememberLastQuickTogglePage) {
                _rememberedQuickTogglePage.value = page
            }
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
                            emitToast("Couldn't change performance mode")
                            return@writeAsync
                        }
                        _stockFanMode.value = 4
                    }
                    if (writeSystemInt(KEY_PERFORMANCE_MODE, mode)) {
                        _stockPerformanceMode.value = mode
                    } else {
                        emitToast("Couldn't change performance mode")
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
                        emitToast("Couldn't change fan mode")
                    }
                }
            }
        },
        onCustomFanSpeedChange = { speed, temp ->
            val power = PowerPanelContract.delegate
            if (power != null) {
                power.setCustomFanSpeed(speed)
            } else {
                _stockFanSpeed.value = speed
                if (!temp) {
                    prefs.writeAsync {
                        if (!writeSystemInt(KEY_FAN_SPEED, speed)) {
                            refreshStockPowerAndFan()
                            emitToast("Couldn't set fan speed")
                        }
                    }
                } else {
                    prefs.writeAsync {
                        writeSystemInt(KEY_FAN_SPEED, speed)
                    }
                }
            }
        },
        onSelectFocusMode = { mode ->
            prefs.writeAsync {
                if (!controls.setFocusLock(mode)) {
                    emitToast("Couldn't change focus mode")
                }
            }
        },
        onSelectControllerStyle = { style ->
            if (style == ControllerStyle.DISABLED && controls.state.value.controllerStyle != ControllerStyle.DISABLED) {
                _activeDialog.value = PanelDialog.ConfirmDisableController
            } else {
                prefs.writeAsync {
                    if (!controls.setControllerStyle(style)) {
                        emitToast("Couldn't change controller layout")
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
                    emitToast("Couldn't change trigger mode")
                }
            }
        },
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
        onStartScreenRecord = { target ->
            _activeDialog.value = null
            if (!isUserUnlocked()) {
                emitToast("Unlock device first")
            } else {
                val gen = onRequestReserveScreenRecord?.invoke()
                if (gen != null) {
                    val hidesPanel = overlayVisible && ScreenshotTarget.fromValue(target).capturesBottom
                    val tab = if (hidesPanel) _activeTab.value else null
                    val page = if (hidesPanel) shownQuickTogglePage else null
                    // A recording of the bottom screen would film the panel for its whole length, so only that closes it.
                    if (hidesPanel) {
                        onRequestDismissOverlay?.invoke(false)
                        scope.launch {
                            delay(CAPTURE_HIDE_DELAY_MS)
                            onRequestStartScreenRecord?.invoke(gen, target, tab, page)
                        }
                    } else {
                        onRequestStartScreenRecord?.invoke(gen, target, null, null)
                    }
                }
            }
        },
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
        onLightsSetSticks = { on ->
            val lights = LightsPanelContract.delegate
            if (lights != null) {
                lights.setSticks(on)
            } else {
                prefs.writeAsync {
                    if (!controls.setStockLightsEnabled(on)) {
                        emitToast("Couldn't change stick lights")
                    }
                }
            }
        },
        onLightsSetBrightness = { pct, temp ->
            val lights = LightsPanelContract.delegate
            if (lights != null) {
                lights.setBrightness(pct.coerceAtLeast(LightsPanelContract.MIN_BRIGHTNESS))
            } else {
                controls.setStockLightsBrightness(pct, temp)
            }
        },
        onLightsPickChip = { chipId ->
            LightsPanelContract.delegate?.pick(chipId)
        },
        onLightsOpenInApp = {
            val lights = LightsPanelContract.delegate
            if (lights != null && lights.openApp()) {
                _activeDialog.value = null
            } else {
                launchTopScreenApp(PanelOverlayHost.EXTRA_OPEN_LIGHTS, "Lights", dismissDialogOnSuccess = true)
            }
        },
        onConfirmCloseBottomScreen = { doNotShowAgain ->
            _activeDialog.value = null
            switchDisplayMode(DisplayMode.TOP_ONLY, saveCloseTip = doNotShowAgain)
        },
    )

    init {
        controls.onNotice = ::emitToast
        startUiStateAggregation()
        scope.launch { layoutStore.layout.collect { updateTelemetryLifecycle() } }
    }

    // -------------------------------------------------------------------------
    // Public read/write API for `:app`'s `ui/assistant/` pages at cutover
    // -------------------------------------------------------------------------

    val layout: StateFlow<PanelLayout> get() = layoutStore.layout

    fun setLayout(next: PanelLayout) = layoutStore.set(next)
    fun updateLayout(transform: (PanelLayout) -> PanelLayout): PanelLayout = layoutStore.update(transform)
    fun resetLayout(): PanelLayout = layoutStore.reset()

    fun getTileOrderState() = prefs.tileOrder(computeSupportedTileKeys())

    fun placeTile(key: String, index: Int): TileOrderState {
        val supported = computeSupportedTileKeys()
        return prefs.updateTiles(supported) { TileOrder.place(it, key, index, supported) }
    }

    fun setTileEnabled(key: String, enabled: Boolean): TileOrderState {
        val supported = computeSupportedTileKeys()
        return prefs.updateTiles(supported) { TileOrder.toggleEnabled(it, key, enabled, supported) }
    }

    fun moveTile(fromIndex: Int, toIndex: Int) =
        prefs.updateTiles(computeSupportedTileKeys()) { TileOrder.move(it, fromIndex, toIndex) }

    fun restoreTiles(saved: TileOrderState, expected: TileOrderState? = null): TileOrderState {
        val supported = computeSupportedTileKeys()
        return prefs.updateTiles(supported) {
            if (expected != null && it != expected) it
            else TileOrder.normalize(saved.orderCsv(), saved.disabledCsv(), saved.knownCsv(), supported)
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
        setTileEditMode(false)
        setSetupCompanion(SetupCompanionState(active = false))
        scope.launch { onRequestDismissOverlay?.invoke(true) }
        prefs.clearAll()
        layoutStore.clearAll(appContext)
        _activeTab.value = initialTabFromPrefs()
        _rememberedQuickTogglePage.value = 0
        shownQuickTogglePage = 0
        _activeEditPage.value = 0
        _pageRequest.value = null
    }

    var themeId: Int
        get() = PanelThemeId.migrate(prefs.getInt(PanelPrefs.KEY_APP_THEME_MODE, PanelThemeId.DEFAULT))
        set(value) {
            val id = PanelThemeId.migrate(value)
            prefs.putInt(PanelPrefs.KEY_APP_THEME_MODE, id)
            prefs.writeAsync {
                writeSystemInt(KEY_TCC_THEME_MODE, PanelThemeId.toSystemThemeMode(id))
            }
        }

    var panelStyle: PanelStyle
        get() = prefs.panelStyle
        set(value) { prefs.panelStyle = value }

    var customAccentArgb: Int
        get() = prefs.getInt(PanelPrefs.KEY_CUSTOM_ACCENT_ARGB, PanelThemes.DEFAULT_CUSTOM_ACCENT.toArgb())
        set(value) = prefs.putInt(PanelPrefs.KEY_CUSTOM_ACCENT_ARGB, value)

    var customThemeColors: CustomThemeColors
        get() = prefs.customThemeColors
        set(value) { prefs.customThemeColors = value }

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

    var hwShortPressEnabled: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_HW_SHORT_PRESS_ENABLED, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_HW_SHORT_PRESS_ENABLED, value)

    var hwLongPressEnabled: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_HW_LONG_PRESS_ENABLED, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_HW_LONG_PRESS_ENABLED, value)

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

    var showEditButton: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_EDIT_BUTTON, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_EDIT_BUTTON, value)

    var showTasksButton: Boolean
        get() = prefs.getBoolean(PanelPrefs.KEY_SHOW_TASKS_BUTTON, true)
        set(value) = prefs.putBoolean(PanelPrefs.KEY_SHOW_TASKS_BUTTON, value)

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
        get() = prefs.getBoolean(KEY_REPLACE_STOCK_ASSISTANT, true)
        set(value) {
            prefs.putBoolean(KEY_REPLACE_STOCK_ASSISTANT, value)
            prefs.writeAsync { bridge.updateWatchdogState(value) }
        }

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
        prefs.writeAsync {
            controls.refreshAll(includePrivilegedCast = includeCast, includePrivilegedMic = includeMic)
            refreshRate.refresh()
            refreshStockPowerAndFan()
        }
        if (targetTab == 1) {
            scope.launch(Dispatchers.IO) { HostTilesContract.delegate?.refresh() }
        }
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

    /**
     * Enters or exits dual-screen live tile layout editing on Display 4.
     *
     * Entering switches the panel to the Settings / Quick Toggles tab, opens the bottom panel if hidden
     * (remembering that the editor opened it), and suppresses normal tile hardware actions.
     * Exiting clears edit mode and hides the panel only if the editor opened it.
     */
    fun setTileEditMode(active: Boolean, initialPage: Int = shownQuickTogglePage) {
        if (active) {
            val targetPage = initialPage.coerceAtLeast(0)
            _activeDialog.value = null
            _activeTab.value = 1
            _activeEditPage.value = targetPage
            _tileEditState.value = TileEditUiState(active = true)
            val openedByEditor = onRequestShowForTileEdit?.invoke() ?: false
            if (openedByEditor) {
                openedPanelForTileEdit = true
            }
            _pageRequest.value = QuickTogglePageRequest(targetPage, ++pageRequestSeq)
        } else {
            val wasActive = _tileEditState.value.active
            val shouldHide = openedPanelForTileEdit
            _tileEditState.value = TileEditUiState(active = false)
            openedPanelForTileEdit = false
            if (wasActive && shouldHide) {
                onRequestHideAfterTileEdit?.invoke()
            }
        }
    }

    /** Updates the highlighted selection / picked tile / trailing empty page on Display 4 while in edit mode. */
    fun updateTileEditSelection(
        selectedKey: String?,
        isPickingNewTile: Boolean,
        selectedLabel: String? = null,
        extraEmptyPage: Boolean = false,
    ) {
        _tileEditState.update { cur ->
            if (!cur.active) cur
            else cur.copy(
                selectedKey = selectedKey,
                isPickingNewTile = isPickingNewTile,
                selectedLabel = selectedLabel,
                extraEmptyPage = extraEmptyPage,
            )
        }
    }

    /** Switches both [activeEditPage] and the live Display 4 Settings pager to [page]. */
    fun setActiveEditPage(page: Int) {
        val target = page.coerceAtLeast(0)
        _activeEditPage.value = target
        _pageRequest.value = QuickTogglePageRequest(target, ++pageRequestSeq)
    }

    /**
     * Updates the Display 4 Setup Companion state.
     *
     * When [state.active] is true, ensures Display 4 setup preview is open and mirrors [state] onto Display 4.
     * When false, clears the companion state and tears down Display 4 preview cleanly.
     */
    fun setSetupCompanion(state: SetupCompanionState) {
        if (state.active) {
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
     * Entering switches the panel to the Settings tab and opens the bottom panel at 1:1 scale if hidden
     * (remembering that setup opened it). Exiting clears preview mode and hides the panel only if setup
     * was what opened it.
     */
    fun setSetupPreviewMode(active: Boolean) {
        if (active) {
            if (_setupPreviewActive.value) return
            _activeDialog.value = null
            _activeTab.value = 1
            _setupPreviewActive.value = true
            val openedBySetup = (onRequestShowForSetupPreview ?: onRequestShowForTileEdit)?.invoke() ?: false
            if (openedBySetup) {
                openedPanelForSetupPreview = true
            }
        } else {
            val wasActive = _setupPreviewActive.value
            val shouldHide = openedPanelForSetupPreview
            _setupPreviewActive.value = false
            _setupCompanion.value = SetupCompanionState()
            openedPanelForSetupPreview = false
            if (wasActive && shouldHide) {
                (onRequestHideAfterSetupPreview ?: onRequestHideAfterTileEdit)?.invoke()
            }
        }
    }

    /** Called by [ThorPanelService] once hooks are wired if setup requested preview before the service started. */
    fun onServiceAttachedForSetupPreview() {
        if (!_setupPreviewActive.value) return
        val openedBySetup = (onRequestShowForSetupPreview ?: onRequestShowForTileEdit)?.invoke() ?: false
        if (openedBySetup) {
            openedPanelForSetupPreview = true
        }
    }

    fun onOverlayVisibilityChanged(visible: Boolean) {
        overlayVisible = visible
        if (visible) {
            startStatusBarPolling()
            prefs.writeAsync {
                bridge.watchExternalBrightness { displayId ->
                    prefs.writeAsync { controls.onExternalDisplayBrightnessChanged(displayId) }
                }
            }
        } else {
            prefs.writeAsync { bridge.watchExternalBrightness(null) }
            if (!rememberLastQuickTogglePage) _rememberedQuickTogglePage.value = 0
            _pageRequest.value = null
            _activeDialog.value = null
            HostTilesContract.delegate?.onPanelHidden()
            if (_tileEditState.value.active) {
                _tileEditState.value = TileEditUiState(active = false)
                openedPanelForTileEdit = false
            }
            if (_setupPreviewActive.value) {
                _setupPreviewActive.value = false
                _setupCompanion.value = SetupCompanionState()
                openedPanelForSetupPreview = false
            }
            stopStatusBarPolling()
        }
        updateTelemetryLifecycle()
    }

    fun setRecordingStarting(starting: Boolean) {
        _recordingStarting.value = starting
    }

    fun restorePanelPageAfterFailedStart(tab: Int, page: Int) {
        reshowAfterCapture(tab, page)
    }

    fun updateRecordingState(state: ScreenRecordState) {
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
        val effective = if (!layoutStore.layout.value.modePageShown) 1 else tab.coerceIn(0, 1)
        _activeTab.value = effective
        if (effective == 1 && overlayVisible) {
            scope.launch(Dispatchers.IO) { HostTilesContract.delegate?.refresh() }
        }
        updateTelemetryLifecycle()
    }

    private var workerFpsTrackingRequested: Boolean = false

    fun updateTelemetryLifecycle() {
        val curLayout = layoutStore.layout.value
        val effectiveTab = if (!curLayout.modePageShown) 1 else _activeTab.value
        val onSettings = overlayVisible && effectiveTab == 1
        val wantFps = onSettings && curLayout.fpsCard
        val wantHardware = onSettings && curLayout.readouts != Readouts.OFF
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
                showFrameTimes = { layoutStore.layout.value.fpsCard && showFrameTimeGraph },
            )
        } else if (telemetry.isRunning) {
            telemetry.stop()
        }
    }

    // -------------------------------------------------------------------------
    // Internal state aggregation & actions
    // -------------------------------------------------------------------------

    private fun startUiStateAggregation() {
        val powerStateFlow = PowerPanelContract.delegateFlow.flatMapLatest { delegate ->
            if (delegate == null) {
                // The Thor's own modes: they change behind the panel too (power handing back, AYN's settings), so
                // they are watched while no host owns them. An observer costs nothing until a value changes.
                combine(
                    watchSystemInt(KEY_PERFORMANCE_MODE, _stockPerformanceMode),
                    watchSystemInt(KEY_FAN_MODE, _stockFanMode),
                    _stockFanSpeed,
                ) { p, f, s ->
                    PowerSnapshot(
                        options = PowerPanelContract.STOCK_PERFORMANCE_OPTIONS,
                        fanOptions = PowerPanelContract.STOCK_FAN_OPTIONS,
                        performanceMode = p,
                        fanMode = f,
                        fanSpeed = s,
                        hostOwned = false,
                    )
                }
            } else {
                combine(
                    delegate.performanceMode,
                    delegate.fanMode,
                    delegate.fanSpeed,
                    delegate.performanceScopeNote,
                    delegate.fanCurveActive,
                ) { p, f, s, scopeNote, curveActive ->
                    PowerSnapshot(
                        options = delegate.performanceOptions,
                        fanOptions = delegate.fanOptions.ifEmpty { PowerPanelContract.STOCK_FAN_OPTIONS },
                        performanceMode = p,
                        fanMode = f,
                        fanSpeed = s,
                        hostOwned = true,
                        scopeNote = scopeNote,
                        fanCurveActive = curveActive,
                    )
                }
            }
        }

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
            prefs.revision,
            layoutStore.layout,
            controls.state,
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
            lightsStateFlow,
            hostTilesFlow,
        ) { power, replay, lights, hostTiles ->
            DelegateSnapshot(power, replay, lights, hostTiles)
        }

        // FPS, clock and navigation updates reuse the tile list and resolved palette.
        val recordingFlow = combine(_recordingState, _recordingStarting) { state, _ -> state }
        val controlsUi = combine(coreFlow, recordingFlow, delegateFlow, ::buildUiState)
        val setupFlow = combine(_setupPreviewActive, _setupCompanion) { preview, companion -> preview to companion }
        scope.launch {
            combine(controlsUi, overlayMetaFlow, telemetry.snapshot, _tileEditState, setupFlow) { ui, meta, telemetry, tileEdit, (setupPreview, companion) ->
                ui.copy(
                    activeTab = meta.activeTab,
                    initialQuickTogglePage = meta.rememberedPage,
                    pageRequest = meta.pageRequest,
                    activeDialog = meta.activeDialog,
                    statusBar = meta.statusBar,
                    telemetry = telemetry,
                    tileEdit = tileEdit,
                    setupPreviewActive = setupPreview,
                    setupCompanion = companion,
                )
            }.collect { _uiState.value = it }
        }
    }

    private fun buildUiState(
        core: CoreSnapshot,
        recording: ScreenRecordState,
        delegates: DelegateSnapshot,
    ): ThorPanelUiState {
        val currentThemeId = themeId
        val accentArgb = customAccentArgb
        val customColors = customThemeColors
        val systemDark = (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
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
            mediaEnabled = prefs.getBoolean(MediaAccess.ENABLED, false),
            wallpaperVersion = prefs.getLong(PanelWallpaper.VERSION, 0),
            backgroundBlurPercent = overlayBlurPercent,
            softenWallpaper = prefs.getBoolean(PanelWallpaper.SOFTEN, true),
            backgroundTransparencyPercent = overlayTransparencyPercent,
            cardTransparencyPercent = overlayCardTransparencyPercent,
            oledPixelShift = oledPixelShift,
            oledIdleAutoDim = oledIdleAutoDim,
            layout = core.layout,
            showSwapScreensButton = showSwapScreensButton,
            showStickLightsSlider = showLedBrightnessSlider,
            showTasksButton = showTasksButton,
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
            performanceOptions = delegates.power.options,
            performanceScopeNote = delegates.power.scopeNote,
            performanceMode = delegates.power.performanceMode,
            fanMode = delegates.power.fanMode,
            fanOptions = delegates.power.fanOptions,
            fanCurveActive = delegates.power.fanCurveActive,
            customFanSpeed = delegates.power.fanSpeed,
            fpsTarget = delegates.hostTiles[HostTileId.FPS_TARGET]?.takeIf { it.options.isNotEmpty() },
            fpsBadge = delegates.hostTiles[HostTileId.FPS_TARGET]?.badge,
            controllerStyle = core.controls.controllerStyle,
            triggerMode = core.controls.triggerMode,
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
                    DisplayMode.FOCUS_TOP -> "Focus: Top"
                    DisplayMode.FOCUS_BOTTOM -> "Focus: Bottom"
                    else -> "Focus: Auto"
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
                    label = opt?.label ?: tile.defaultLabel,
                    active = delegates.power.fanMode != 0,
                )
            }
            PanelTile.CLEAR_MEMORY -> QuickToggleTileUi(tile, label = "Clean Memory", active = false)
            PanelTile.CONTROLLER_STYLE -> {
                val label = when (ctrl.controllerStyle) {
                    ControllerStyle.XBOX -> "Xbox (ABXY)"
                    ControllerStyle.ODIN -> "Nintendo (BAYX)"
                    ControllerStyle.DISABLED -> "Disabled"
                }
                QuickToggleTileUi(tile, label = label, active = ctrl.controllerStyle != ControllerStyle.DISABLED)
            }
            PanelTile.CHARGING_SEPARATION -> QuickToggleTileUi(
                tile,
                label = panelStyle.pick("Direct Power Supply", "Bypass charging"),
                active = ctrl.chargingSeparation,
            )
            PanelTile.VIBRATION -> QuickToggleTileUi(
                tile,
                label = panelStyle.pick("System Vibration", "System vibration"),
                active = ctrl.vibrationEnabled,
            )
            PanelTile.AMBIENT_LIGHT -> {
                val lights = delegates.lights
                if (lights != null) {
                    QuickToggleTileUi(tile, label = lights.title, active = lights.sticksOn)
                } else {
                    QuickToggleTileUi(tile, label = "Stick Lights", active = ctrl.stockLightsOn)
                }
            }
            PanelTile.FORCE_LANDSCAPE -> QuickToggleTileUi(
                tile,
                label = panelStyle.pick("Force Landscape", "Bottom landscape"),
                active = ctrl.forceLandscape,
            )
            PanelTile.THEME_MODE -> {
                val currentId = themeId
                val label = when (currentId) {
                    PanelThemeId.FOLLOW_SYSTEM -> "System Theme"
                    PanelThemeId.STOCK_LIGHT -> "Light Theme"
                    PanelThemeId.STOCK_DARK, PanelThemeId.LEGACY_DARK -> "Dark Theme"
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
            PanelTile.BLUETOOTH -> QuickToggleTileUi(tile, label = "Bluetooth", active = ctrl.bluetoothEnabled)
            PanelTile.DO_NOT_DISTURB -> QuickToggleTileUi(tile, label = "Do Not Disturb", active = ctrl.dndEnabled)
            PanelTile.AIRPLANE_MODE -> QuickToggleTileUi(tile, label = "Airplane Mode", active = ctrl.airplaneModeEnabled)
            PanelTile.SCREEN_CAST -> {
                val label = when {
                    !ctrl.screenCast.deviceName.isNullOrBlank() -> ctrl.screenCast.deviceName
                    ctrl.screenCast.connecting -> "Connecting…"
                    else -> "Screen Cast"
                }
                QuickToggleTileUi(tile, label = label, active = ctrl.screenCast.active || ctrl.screenCast.connecting)
            }
            PanelTile.TOUCH_LOCK -> QuickToggleTileUi(
                tile,
                label = if (ctrl.touchLock) "Touch Locked" else "Touch Lock",
                active = ctrl.touchLock,
            )
            PanelTile.SCREENSHOT -> {
                val label = when (screenshotTargetMode) {
                    0 -> "Screenshot: Top"
                    1 -> "Screenshot: Bottom"
                    2 -> "Screenshot: Both"
                    else -> "Screenshot"
                }
                QuickToggleTileUi(tile, label = label, active = false)
            }
            PanelTile.SCREEN_RECORD -> {
                val starting = _recordingStarting.value
                val label = when {
                    recording.recording -> "Stop (${formatRecordingElapsed(recording.elapsedMs)})"
                    starting -> "Starting…"
                    else -> "Record Screen"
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
            PanelTile.SWAP_SCREENS -> QuickToggleTileUi(tile, label = "Swap Screens", active = false)
            PanelTile.TRIGGER_MODE -> {
                val label = when (ctrl.triggerMode) {
                    TriggerMode.ANALOG -> panelStyle.pick("Trigger: Analog", "Triggers: Analog")
                    TriggerMode.DIGITAL -> panelStyle.pick("Trigger: Digital", "Triggers: Digital")
                    TriggerMode.BOTH -> panelStyle.pick("Trigger: Both", "Triggers: Both")
                }
                QuickToggleTileUi(tile, label = label, active = ctrl.triggerMode != TriggerMode.BOTH)
            }
            PanelTile.CHARGE_LIMIT_80 -> QuickToggleTileUi(
                tile,
                label = ctrl.chargeCap?.let { "Charge Limit $it%" }
                    ?: if (ctrl.chargeLimit80) "80% Charge Limit" else "Charge Limit",
                active = ctrl.chargeCap != null || ctrl.chargeLimit80,
            )
            PanelTile.GAMEPAD_MOUSE_MODE -> QuickToggleTileUi(tile, label = "Mouse Mode", active = ctrl.gamepadMouseMode)
            PanelTile.KEY_MAPPER -> QuickToggleTileUi(tile, label = "Key Mapper", active = ctrl.keyMapperEnabled)
            PanelTile.KEEP_SCREEN_ON -> QuickToggleTileUi(tile, label = "Keep Screen On", active = ctrl.keepScreenOn)
            PanelTile.PREVENT_ACCIDENTAL_HOME -> QuickToggleTileUi(tile, label = "Home Lock", active = ctrl.preventAccidentalHome)
            PanelTile.CLEAR_ALL_TASKS -> QuickToggleTileUi(tile, label = "Clear All Tasks", active = false)
            PanelTile.DISPLAYS_OFF -> QuickToggleTileUi(tile, label = "Turn off displays", active = core.displaysOff)
            PanelTile.MIC_MUTE -> QuickToggleTileUi(
                tile = tile,
                label = when (ctrl.micMuteState) {
                    fi.voima.thor.panel.controls.MicMuteState.MUTED -> "Mic Muted"
                    fi.voima.thor.panel.controls.MicMuteState.UNMUTED -> "Mute Mic"
                    fi.voima.thor.panel.controls.MicMuteState.UNKNOWN -> "Mic Status Unknown"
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
            PanelTile.CHARGING_SEPARATION -> prefs.writeAsync {
                if (!controls.setChargingSeparation(!ctrl.chargingSeparation)) {
                    emitToast("Couldn't change bypass charging")
                }
            }
            PanelTile.VIBRATION -> prefs.writeAsync {
                if (!controls.setVibrationEnabled(!ctrl.vibrationEnabled)) {
                    emitToast("Couldn't change system vibration")
                }
            }
            PanelTile.AMBIENT_LIGHT -> {
                LightsPanelContract.delegate?.refresh()
                _activeDialog.value = PanelDialog.Lights
            }
            PanelTile.FORCE_LANDSCAPE -> prefs.writeAsync {
                if (!controls.setForceLandscape(!ctrl.forceLandscape)) {
                    emitToast("Couldn't change bottom landscape")
                }
            }
            PanelTile.THEME_MODE -> _activeDialog.value = PanelDialog.ThemeMode
            PanelTile.REFRESH_RATE -> refreshRate.toggleRefreshRate()
            PanelTile.WIFI -> {
                recordTile("Wi-Fi", !ctrl.wifiEnabled)
                prefs.writeAsync {
                    if (!controls.setWifiEnabled(!ctrl.wifiEnabled)) {
                        emitToast("Couldn't change Wi-Fi")
                    }
                }
            }
            PanelTile.BLUETOOTH -> {
                recordTile("Bluetooth", !ctrl.bluetoothEnabled)
                prefs.writeAsync {
                    if (!controls.setBluetoothEnabled(!ctrl.bluetoothEnabled)) {
                        emitToast("Couldn't change Bluetooth")
                    }
                }
            }
            PanelTile.DO_NOT_DISTURB -> {
                recordTile("Do Not Disturb", !ctrl.dndEnabled)
                prefs.writeAsync {
                    if (!controls.setDoNotDisturb(!ctrl.dndEnabled)) {
                        emitToast("Couldn't change Do Not Disturb")
                    }
                }
            }
            PanelTile.AIRPLANE_MODE -> prefs.writeAsync {
                if (!controls.setAirplaneMode(!ctrl.airplaneModeEnabled)) {
                    emitToast("Couldn't change Airplane Mode")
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
                                    emitToast("Couldn't disconnect Screen Cast")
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
                    emitToast("Touch lock needs both screens")
                    return
                }
                val next = !ctrl.touchLock
                if (next && !hwShortPressEnabled) {
                    emitToast("Enable AYN tap in Bottom screen > Opening to use touch lock")
                    return
                }
                prefs.writeAsync {
                    val ok = controls.setTouchLock(next)
                    if (ok) {
                        scope.launch(Dispatchers.Main.immediate) {
                            onRequestDismissOverlay?.invoke(false)
                        }
                        emitToast(if (next) "Touch locked" else "Touch unlocked")
                    } else {
                        emitToast("Couldn't change touch lock")
                    }
                }
            }
            PanelTile.SCREENSHOT -> {
                if (!isUserUnlocked()) {
                    emitToast("Unlock device first")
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
                    emitToast("Unlock device first")
                } else {
                    _activeDialog.value = PanelDialog.ScreenRecord
                }
            }
            PanelTile.INSTANT_REPLAY -> ReplayPanelContract.delegate?.press()
            PanelTile.SWAP_SCREENS -> runSwapScreens()
            PanelTile.TRIGGER_MODE -> _activeDialog.value = PanelDialog.TriggerMode
            PanelTile.CHARGE_LIMIT_80 -> {
                if (!isUserUnlocked()) {
                    emitToast("Unlock device first")
                    return
                }
                fi.voima.thor.power.charge.ChargeLimiter.get(appContext).toggleFromTile()
            }
            PanelTile.GAMEPAD_MOUSE_MODE -> {
                val next = !ctrl.gamepadMouseMode
                prefs.writeAsync {
                    if (controls.setGamepadMouseMode(next)) {
                        if (next) emitToast("Mouse mode on — tap Mouse Mode to turn off")
                    } else {
                        emitToast("Couldn't change mouse mode")
                    }
                }
            }
            PanelTile.KEY_MAPPER -> prefs.writeAsync {
                if (!controls.setKeyMapperEnabled(!ctrl.keyMapperEnabled)) {
                    emitToast("Couldn't change Key Mapper")
                }
            }
            PanelTile.KEEP_SCREEN_ON -> prefs.writeAsync {
                if (!controls.setKeepScreenOn(!ctrl.keepScreenOn)) {
                    emitToast("Couldn't change Keep Screen On")
                }
            }
            PanelTile.PREVENT_ACCIDENTAL_HOME -> prefs.writeAsync {
                if (!controls.setPreventAccidentalHome(!ctrl.preventAccidentalHome)) {
                    emitToast("Couldn't change Home Lock")
                }
            }
            PanelTile.CLEAR_ALL_TASKS -> runClearAllTasks()
            PanelTile.DISPLAYS_OFF -> {
                val next = !_displaysOff.value
                if (next) {
                    _activeDialog.value = null
                }
                onRequestDisplaysOff?.invoke(next)
            }
            PanelTile.MIC_MUTE -> {
                val next = !ctrl.micMuted
                prefs.writeAsync {
                    if (!controls.setMicrophoneMuted(next)) {
                        emitToast("Couldn't change microphone mute")
                    }
                }
            }
            PanelTile.MUTE,
            PanelTile.NIGHT_LIGHT,
            PanelTile.PERF_OVERLAY,
            PanelTile.CLOSE_GAME,
            PanelTile.WIRELESS_DEBUGGING,
            PanelTile.SLEEP,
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
                            emitToast("Couldn't put Thor to sleep")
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
                    emitToast("Unlock device first")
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
                launchTopScreenApp(action.extraKey, action.destinationName, dismissDialogOnSuccess = true)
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
            emitToast("Turn on the top screen first")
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
                    onRequestDismissOverlay?.invoke(false)
                }
            } else {
                emitToast("Couldn't open $destinationName")
            }
        }
    }

    private fun runCleanMemory() {
        prefs.writeAsync {
            val result = controls.clearMemory()
            val msg = when (result.killedCount) {
                0 -> "No background apps closed (${result.availableRamGbFormatted} free)"
                1 -> "Closed 1 background app (${result.availableRamGbFormatted} free)"
                else -> "Closed ${result.killedCount} background apps (${result.availableRamGbFormatted} free)"
            }
            emitToast(msg)
        }
    }

    // Swap and Clear all leave the panel open: the panel is an overlay above both apps' tasks, and the toast confirms.
    private fun runSwapScreens() {
        _activeDialog.value = null
        if (controls.state.value.displayMode != DisplayMode.DUAL) {
            emitToast("Swap screens needs both screens")
            return
        }
        prefs.writeAsync {
            val result = controls.swapScreens()
            val msg = when (result) {
                1 -> "Swapped screens"
                0 -> "Nothing to swap"
                2 -> "Moved one app; the other couldn't move"
                else -> "Couldn't swap screens"
            }
            emitToast(msg)
        }
    }

    private fun runClearAllTasks() {
        _activeDialog.value = null
        prefs.writeAsync {
            val count = controls.clearAllTasks()
            val msg = when {
                count < 0 -> "Couldn't clear background tasks"
                count == 0 -> "No background tasks to clear"
                count == 1 -> "Cleared 1 background task"
                else -> "Cleared $count background tasks"
            }
            emitToast(msg)
        }
    }

    private fun isUserUnlocked(): Boolean = runCatching {
        appContext.getSystemService(android.os.UserManager::class.java)?.isUserUnlocked != false
    }.getOrDefault(false)

    /** A controller hold: the Screenshot tile's capture without its dialog; "Ask every time" takes the top screen. */
    fun takeScreenshot() {
        if (!isUserUnlocked()) {
            emitToast("Unlock device first")
            return
        }
        val target = screenshotTargetMode.takeIf { it in 0..2 } ?: ScreenshotTarget.TOP.value
        triggerScreenshotCapture(target, screenshotCombineBoth)
    }

    private val screenshotReshowGen = java.util.concurrent.atomic.AtomicLong(0L)

    /** Cancels any pending post-screenshot panel reshow (e.g. on screen-off or explicit display/panel change). */
    fun cancelPendingScreenshotReshow() {
        screenshotReshowGen.incrementAndGet()
    }

    /**
     * Takes the screenshot with the panel left open. Only a capture of the bottom screen would show the panel, so for
     * that one the panel steps aside just for the capture and comes straight back on the same tab and tile page.
     */
    private fun triggerScreenshotCapture(target: Int, combineBoth: Boolean) {
        if (!isUserUnlocked()) {
            emitToast("Unlock device first")
            return
        }
        val targetEnum = ScreenshotTarget.fromValue(target)
        val hideForCapture = overlayVisible && targetEnum.capturesBottom
        val reshowGen = screenshotReshowGen.incrementAndGet()
        val tab = _activeTab.value
        val page = shownQuickTogglePage
        if (hideForCapture) onRequestDismissOverlay?.invoke(true)
        scope.launch {
            if (hideForCapture) delay(CAPTURE_HIDE_DELAY_MS)
            prefs.writeAsync {
                val res = try {
                    bridge.captureScreenshot(targetEnum, combineBoth)
                } catch (t: Throwable) {
                    Result.failure(t)
                } finally {
                    if (hideForCapture && screenshotReshowGen.get() == reshowGen) {
                        scope.launch {
                            if (screenshotReshowGen.get() == reshowGen) reshowAfterCapture(tab, page)
                        }
                    }
                }
                emitToast(res.getOrNull() ?: "Screenshot failed")
            }
        }
    }

    private fun reshowAfterCapture(tab: Int, page: Int) {
        // The next ordinary hide puts the remembered page back to the first when "Reopen on the last tile page" is off.
        _rememberedQuickTogglePage.value = page
        onRequestReshowOverlay?.invoke(tab)
    }

    private fun openCastSettings(): Boolean =
        openSystemSettings(CAST_SETTINGS_ACTIONS, "Screen Cast")

    private fun openSystemSettings(actions: List<String>, destinationName: String = "settings"): Boolean {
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
        emitToast(if (resolvedAny) "Couldn't open $destinationName" else "These settings aren't available on this Thor")
        return false
    }

    private fun computeSupportedTileKeys(
        replayPresent: Boolean = ReplayPanelContract.delegate != null,
        hostTiles: Map<HostTileId, HostTileState> = HostTilesContract.delegate?.tiles?.value.orEmpty(),
    ): Set<String> {
        val result = LinkedHashSet<String>()
        for (tile in PanelTile.entries) {
            when (tile) {
                PanelTile.INSTANT_REPLAY -> if (replayPresent) result.add(tile.key)
                PanelTile.SLEEP -> result.add(tile.key)
                PanelTile.MUTE,
                PanelTile.NIGHT_LIGHT,
                PanelTile.PERF_OVERLAY,
                PanelTile.CLOSE_GAME,
                PanelTile.FPS_TARGET,
                PanelTile.WIRELESS_DEBUGGING,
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
                val snapshot = sampleStatusBar()
                _statusBarState.value = snapshot
                delay(STATUS_POLL_INTERVAL_MS)
            }
        }
    }

    /** Lives with the runtime, so the estimate survives the panel closing and the switch going off and on. */
    private val discharge = DischargeHistory(SystemClock::elapsedRealtime)

    private fun stopStatusBarPolling() {
        statusPollJob?.cancel()
        statusPollJob = null
    }

    @SuppressLint("MissingPermission")
    private fun sampleStatusBar(): PanelStatusBarState {
        val now = Date()
        val pattern = if (DateFormat.is24HourFormat(appContext)) "HH:mm" else "h:mm a"
        val clock = SimpleDateFormat(pattern, Locale.getDefault()).format(now)

        val batteryIntent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val batteryPct = ((level * 100) / scale).coerceIn(0, 100)
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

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
                adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED ||
                    adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED ||
                    adapter.getProfileConnectionState(BluetoothProfile.HID_DEVICE) == BluetoothProfile.STATE_CONNECTED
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

        val rec = _recordingState.value
        return PanelStatusBarState(
            clockText = clock,
            isRecording = rec.recording,
            recordingElapsedText = formatRecordingElapsed(rec.elapsedMs),
            bluetoothConnected = btConnected,
            networkConnected = hasInternet,
            networkRxBytesPerSec = rxPerSec,
            wifiConnected = wifiConnected,
            wifiLevel = wifiLevel,
            batteryPercent = batteryPct,
            batteryCharging = charging,
            batteryMinutes = when {
                status != BatteryManager.BATTERY_STATUS_DISCHARGING -> {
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
        val resolver = appContext.contentResolver
        _stockPerformanceMode.value = runCatching {
            Settings.System.getInt(resolver, KEY_PERFORMANCE_MODE, 0)
        }.getOrDefault(0)
        _stockFanMode.value = runCatching {
            Settings.System.getInt(resolver, KEY_FAN_MODE, 4)
        }.getOrDefault(4)
        _stockFanSpeed.value = runCatching {
            Settings.System.getInt(resolver, KEY_FAN_SPEED, 50)
        }.getOrDefault(50)
    }

    private fun writeSystemInt(key: String, value: Int): Boolean {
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

    private data class PowerSnapshot(
        val options: List<PerformanceOption>,
        val fanOptions: List<PerformanceOption>,
        val performanceMode: Int,
        val fanMode: Int,
        val fanSpeed: Int,
        val hostOwned: Boolean,
        val scopeNote: String? = null,
        val fanCurveActive: Boolean = false,
    )

    private data class ReplaySnapshot(
        val present: Boolean,
        val tile: ReplayTileState = ReplayTileState(label = "Instant Replay", active = false),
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

    internal sealed interface LongPressAction {
        data class Dialog(val dialog: PanelDialog) : LongPressAction
        data class SystemSettings(val actions: List<String>, val destinationName: String = "settings") : LongPressAction
        data class OpenAppExtra(val extraKey: String, val destinationName: String = "Voimathor") : LongPressAction
        data object None : LongPressAction
    }

    private fun recordTile(kind: String, on: Boolean) {
        PanelEvents.record(kind, "${if (on) "on" else "off"} from the panel tile")
    }

    private fun switchDisplayMode(targetMode: Int, saveCloseTip: Boolean) {
        recordDisplayMode(targetMode)
        if (targetMode == DisplayMode.TOP_ONLY) {
            onRequestDismissOverlay?.invoke(true)
        }
        prefs.writeAsync {
            val ok = controls.setDisplayMode(targetMode)
            if (ok) {
                if (saveCloseTip) {
                    noMoreCloseTip = true
                }
            } else {
                emitToast("Couldn't switch display mode")
            }
        }
    }

    private fun recordDisplayMode(mode: Int) {
        PanelEvents.record("Display mode", "${ThorSystemControls.displayModeName(mode)} from the panel")
    }

    companion object {
        val CAST_SETTINGS_ACTIONS: List<String> = listOf(
            Settings.ACTION_CAST_SETTINGS,
            "android.settings.WIFI_DISPLAY_SETTINGS",
            "android.settings.CONNECTED_DEVICE_SETTINGS",
        )

        val DND_SETTINGS_ACTIONS: List<String> = listOf(
            "android.settings.ZEN_MODE_SETTINGS",
            "android.settings.ZEN_MODE_PRIORITY_SETTINGS",
            Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
            Settings.ACTION_SOUND_SETTINGS,
        )

        internal fun resolveLongPressAction(tile: PanelTile): LongPressAction = when (tile) {
            PanelTile.FOCUS_LOCK -> LongPressAction.Dialog(PanelDialog.FocusMode)
            PanelTile.CONTROLLER_STYLE -> LongPressAction.Dialog(PanelDialog.ControllerStyle)
            PanelTile.TRIGGER_MODE -> LongPressAction.Dialog(PanelDialog.TriggerMode)
            PanelTile.SCREENSHOT -> LongPressAction.Dialog(PanelDialog.Screenshot)
            PanelTile.SCREEN_RECORD -> LongPressAction.Dialog(PanelDialog.ScreenRecord)
            PanelTile.INSTANT_REPLAY -> LongPressAction.Dialog(PanelDialog.InstantReplay)

            PanelTile.AMBIENT_LIGHT -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_LIGHTS, "Lights")
            PanelTile.THEME_MODE -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_APPEARANCE, "Appearance")
            PanelTile.FAN_CONTROL -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_FAN, "Fan")
            PanelTile.PERF_OVERLAY -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_OVERLAY, "Overlay")
            PanelTile.SLEEP -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, "Sleep")
            PanelTile.PERFORMANCE_MODE -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, "Performance")
            PanelTile.REFRESH_RATE -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, "Refresh rate")
            PanelTile.FPS_TARGET -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, "Target fps")
            PanelTile.CHARGE_LIMIT_80 -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, "Charge limit")
            PanelTile.CHARGING_SEPARATION -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, "Charging")

            PanelTile.WIFI -> LongPressAction.SystemSettings(listOf(Settings.ACTION_WIFI_SETTINGS), "Wi-Fi settings")
            PanelTile.BLUETOOTH -> LongPressAction.SystemSettings(listOf(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth settings")
            PanelTile.SCREEN_CAST -> LongPressAction.SystemSettings(CAST_SETTINGS_ACTIONS, "Screen Cast settings")
            PanelTile.VIBRATION -> LongPressAction.SystemSettings(listOf(Settings.ACTION_SOUND_SETTINGS), "Sound settings")
            PanelTile.MUTE -> LongPressAction.SystemSettings(listOf(Settings.ACTION_SOUND_SETTINGS), "Sound settings")
            PanelTile.DO_NOT_DISTURB -> LongPressAction.SystemSettings(DND_SETTINGS_ACTIONS, "Do Not Disturb settings")
            PanelTile.AIRPLANE_MODE -> LongPressAction.SystemSettings(listOf(Settings.ACTION_AIRPLANE_MODE_SETTINGS), "Airplane mode settings")
            PanelTile.NIGHT_LIGHT -> LongPressAction.SystemSettings(listOf(Settings.ACTION_NIGHT_DISPLAY_SETTINGS), "Night Light settings")
            PanelTile.WIRELESS_DEBUGGING -> LongPressAction.SystemSettings(listOf(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), "Wireless debugging")
            PanelTile.KEEP_SCREEN_ON -> LongPressAction.SystemSettings(listOf(Settings.ACTION_DISPLAY_SETTINGS), "Display settings")
            PanelTile.MIC_MUTE -> LongPressAction.SystemSettings(listOf(Settings.ACTION_PRIVACY_SETTINGS), "Microphone privacy")

            // Tiles without a settings page of their own do nothing on hold (owner decision).
            else -> LongPressAction.None
        }

        const val KEY_PERFORMANCE_MODE = "performance_mode"
        const val KEY_FAN_MODE = "fan_mode"
        const val KEY_FAN_SPEED = "fan_speed"
        const val KEY_TCC_THEME_MODE = "tcc_theme_mode"
        const val KEY_RECORD_INTERNAL_AUDIO = "screen_record_internal_audio"
        const val KEY_RECORD_MIC_AUDIO = "screen_record_mic_audio"
        const val KEY_RECORD_FPS = "screen_record_fps"
        const val KEY_REPLACE_STOCK_ASSISTANT = "replace_stock_assistant"

        const val DEFAULT_BLUR_PERCENT = 30
        const val STATUS_POLL_INTERVAL_MS = 2_000L
        const val CAPTURE_HIDE_DELAY_MS = 280L
        const val CLOSE_TIP_CONFIRM_DELAY_MS = 100L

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

/** A direct slot tap on Display 4 while dual-screen tile editing is active ([tileKey] is null for an empty `+` slot). */
data class TileEditSlotTap(val globalIndex: Int, val tileKey: String?)
