package fi.voima.thor.panel.service

import fi.voima.thor.core.Feature
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.str
import fi.voima.thor.core.Words
import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.ViewConfiguration
import androidx.core.app.NotificationCompat
import fi.voima.thor.BuildConfig
import fi.voima.thor.R
import fi.voima.thor.core.Thor
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.panel.keyboard.KeyboardHost
import fi.voima.thor.ui.MainActivity
import fi.voima.thor.panel.controls.MappingServiceBinder
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.ReplayPanelContract
import fi.voima.thor.panel.model.AynButtonAction
import fi.voima.thor.panel.model.AynButtonMachine
import fi.voima.thor.panel.model.ButtonGate
import fi.voima.thor.panel.model.AynButtonSetup
import fi.voima.thor.panel.model.AynButtonState
import fi.voima.thor.panel.model.WakePress
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelWakeRestore
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.overlay.attachPreferringPrivilegedType
import fi.voima.thor.power.helper.TwoWayPresses
import fi.voima.thor.power.overlay.Notices
import fi.voima.thor.power.overlay.PrivilegedAttach
import fi.voima.thor.panel.overlay.ExtraDim
import fi.voima.thor.panel.overlay.ExtraDimHost
import fi.voima.thor.panel.overlay.ScreenBlankingHost
import fi.voima.thor.panel.root.HelperRelay
import fi.voima.thor.panel.root.ScreenRecordQueryResult
import fi.voima.thor.panel.root.ScreenRecordState
import fi.voima.thor.replay.Replay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Parsed explicit action handled by [ThorPanelService.onStartCommand]. */
enum class PanelServiceAction(val action: String) {
    START(ThorPanelService.ACTION_START),
    TOGGLE_OVERLAY(ThorPanelService.ACTION_TOGGLE_OVERLAY),
    SHOW_OVERLAY(ThorPanelService.ACTION_SHOW_OVERLAY),
    SHOW_MODE(ThorPanelService.ACTION_SHOW_MODE),
    SHOW_SETTINGS(ThorPanelService.ACTION_SHOW_SETTINGS),
    HIDE_OVERLAY(ThorPanelService.ACTION_HIDE_OVERLAY),
    STOP_SCREEN_RECORD(ThorPanelService.ACTION_STOP_SCREEN_RECORD),
    HARDWARE_KEY(ThorPanelService.ACTION_HARDWARE_KEY),
    ;

    companion object {
        fun fromIntent(intent: Intent?): PanelServiceAction? {
            val act = intent?.action ?: return null
            return entries.firstOrNull { it.action == act }
        }
    }
}

/**
 * Single persistent `START_STICKY` foreground service for Voimathor on AYN Thor (Android 13).
 *
 * Responsibilities:
 * - Posts the one-line `"Voimathor running"` foreground notification and invokes
 *   [onForegroundStarted] in `onCreate`.
 * - Switches to the live chronometer recording notification with a "Stop Recording" action while
 *   manual screen recording is active, posted once. A 2 s poll follows the recording and toasts on `low_storage`.
 * - Runs the Android 13 serial high-priority (`999`) / low-priority (`-999`) ordered screen
 *   broadcast dance to thaw (`SIGCONT`) and refreeze (`SIGSTOP`) the windowless stock assistant.
 * - Handles `DUMP`-guarded `action.tcc.button.key.event` hardware button events via
 *   [AynButtonMachine], `ACTION_CLOSE_SYSTEM_DIALOGS` (`homekey`), and [MappingServiceBinder]
 *   Home-key dismissals.
 * - Routes host delegate message streams ([ReplayPanelContract], [HostTilesContract],
 *   [LightsPanelContract]) and panel action feedback to the shared [Notices] banner, and tells it which screens are
 *   blanked and how to attach above the panel on the bottom screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThorPanelService : Service() {

    private lateinit var serviceScope: CoroutineScope
    private lateinit var runtime: PanelRuntime
    private lateinit var overlayHost: PanelOverlayHost
    private lateinit var blankingHost: ScreenBlankingHost
    private val wakeRestore = PanelWakeRestore()
    private lateinit var dimHost: ExtraDimHost
    private var keyboard: KeyboardHost? = null
    private var mappingBinder: MappingServiceBinder? = null

    private var buttonState: AynButtonState = AynButtonState()
    private val countsHolds = AynButtonMachine.countsHolds(Build.DISPLAY)
    private val wakePress = WakePress()
    private var recordingPollJob: Job? = null
    private lateinit var screenRecordCoordinator: ScreenRecordCoordinator
    @Volatile private var pendingRecordRestoreTab: Int? = null
    @Volatile private var pendingRecordRestorePage: Int? = null
    private var postWakeStockCheckJob: Job? = null
    @Volatile private var bootstrapRetryJob: Job? = null

    /** A press made as the player unlocks, see [openIfUnlocking]. */
    private var unlockingPress: Job? = null

    /** The app asked for the panel on the lock screen, and with what. See [showForApp]. */
    private var appWaitsForUnlock: Boolean? = null

    /** Set at create when the overlay was up as the process died; the first START shows it again. */
    private var restoreOverlay = false
    private var receiversRegistered: Boolean = false
    private var settingsObserverRegistered: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())

    private val chargingPowerLimitUri: Uri by lazy {
        Settings.System.getUriFor(ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT)
    }
    private val displayModeUri: Uri by lazy {
        if (Thor.isLineageThor) Settings.Secure.getUriFor(ThorSystemControls.KEY_LINEAGE_SCREEN_MODE)
        else Settings.System.getUriFor(ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE)
    }
    private val navigationModeUri: Uri by lazy {
        Settings.Secure.getUriFor("navigation_mode")
    }

    private val systemSettingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            when (uri) {
                chargingPowerLimitUri -> runtime.prefs.writeAsync {
                    runtime.controls.onExternalChargingPowerLimitChanged()
                }
                displayModeUri -> runtime.prefs.writeAsync {
                    val before = runtime.controls.state.value.displayMode
                    val after = runtime.controls.onExternalDisplayModeChanged()
                    if (after != before) {
                        PanelEvents.record("Display mode", "${ThorSystemControls.displayModeName(after)}, changed outside the panel")
                    }
                }
                navigationModeUri -> runtime.androidsRecents.sync()
            }
        }
    }

    private var thorOsButton: ThorOsButtonWatcher? = null
    private var thorOsPower: ThorOsPowerControls? = null
    private var thorOsLights: ThorOsLights? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        keyboard?.refreshTypingLayout()
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true

        ensureNotificationChannel(this)
        startForeground(NOTIFICATION_ID, buildIdleNotification(this))
        onForegroundStarted?.invoke(applicationContext)

        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        runtime = PanelRuntime.get(applicationContext)
        if (BuildConfig.DEBUG) runtime.debugButton = ::onButton

        blankingHost = ScreenBlankingHost(
            context = applicationContext,
            bridge = runtime.bridge,
            onDisplaysOffChanged = { off ->
                runtime.onDisplaysOffChanged(off)
                // Falling asleep ends it too, before Android locks. Waking brings the panel back then.
                if (!off && getSystemService(PowerManager::class.java)?.isInteractive != false) maybeRestorePanelOnWake()
            },
            isTouchLocked = { runtime.controls.state.value.touchLock },
            isBottomUnused = { runtime.controls.run { state.value.bottomUnused && !touchLockComesBack } },
            onCoverTapped = { turnUnusedBottomScreenOn("a touch") },
            onWokenByKey = { wakePress.wokenByKey(SystemClock.elapsedRealtime()) },
        )
        dimHost = ExtraDimHost(
            context = applicationContext,
            installSession = { runtime.bridge.installWindowSessionProxy() },
            onFailed = { runtime.controls.extraDimFailed() },
        )
        runtime.bridge.installWindowSessionProxy()
        Notices.attachPanel(
            context = applicationContext,
            topBlanked = {
                blankingHost.isTopBlanked ||
                    runtime.controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY
            },
            bottomBlanked = {
                blankingHost.isBottomBlanked ||
                    runtime.controls.state.value.displayMode == DisplayMode.TOP_ONLY
            },
            attach = PrivilegedAttach { wm, view, lp ->
                runtime.bridge.installWindowSessionProxy()
                attachPreferringPrivilegedType(wm, view, lp, TAG, "Notice")
            },
        )
        overlayHost = PanelOverlayHost(
            context = applicationContext,
            bridge = runtime.bridge,
            uiState = runtime.uiState,
            callbacks = runtime.callbacks,
            onVisibilityChanged = { visible ->
                runtime.onOverlayVisibilityChanged(visible)
                OverlayMemory.set(applicationContext, visible)
            },
            onTouchLockBypassChanged = { bypassed ->
                runtime.controls.touchLockBypassActive = bypassed || keyboard?.liftsTouchLock == true
            },
        )
        keyboard = KeyboardHost(
            context = applicationContext,
            runtime = runtime,
            isTouchLocked = ::isDualModeTouchLocked,
            panelShowing = { overlayHost.isShowing },
            onOpened = { hideOverlay(immediate = true) },
        )
        runtime.onRequestKeyboard = ::toggleKeyboard
        runtime.onRequestUnusedBottomScreen = { then -> useUnusedBottomScreen("a shortcut", then) }

        runtime.onRequestDismissOverlay = { immediate ->
            if (immediate) hideOverlay(immediate = true) else closePanel()
        }
        runtime.onRequestDismissOverlayForScreenOff = ::hideOverlayForScreenOff
        runtime.onRequestReshowOverlay = { tab ->
            showOverlay(forcedTab = tab, immediate = true)
        }
        screenRecordCoordinator = ScreenRecordCoordinator(
            enqueueWorker = { block -> runtime.prefs.writeAsync(block) },
            postMain = { block -> serviceScope.launch { block() } },
            startOnWorker = { targetMode ->
                val wantMic = runtime.recordMicrophone
                if (wantMic && runtime.controls.readMicrophoneMuted()) {
                    runtime.emitToast(str(R.string.microphone_is_muted_unmute_it_to_record))
                }
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
                if (!moviesDir.exists()) moviesDir.mkdirs()
                val outPath = File(moviesDir, "Voimathor_${stamp}.mp4").absolutePath
                runtime.bridge.startScreenRecord(
                    targetMode = targetMode,
                    internalAudio = runtime.recordInternalAudio,
                    micAudio = wantMic,
                    fps = runtime.recordFps,
                    outputPath = outPath,
                )
            },
            stopOnWorker = { reason -> runtime.bridge.stopScreenRecordResult(reason) },
            currentOutputPath = { runtime.recordingState.value.outputPath },
            scanOutputFile = { path ->
                if (File(path).exists()) {
                    runCatching {
                        MediaScannerConnection.scanFile(
                            applicationContext,
                            arrayOf(path),
                            arrayOf("video/mp4"),
                            null,
                        )
                    }
                }
            },
            onCancelPoll = {
                recordingPollJob?.cancel()
                recordingPollJob = null
            },
            onResumePoll = {
                startRecordingPollLoop()
            },
            onStarted = { state ->
                pendingRecordRestoreTab = null
                pendingRecordRestorePage = null
                runtime.updateRecordingState(state)
                updateNotification(buildRecordingNotification(this@ThorPanelService, state))
                startRecordingPollLoop()
                val missingInternal = runtime.recordInternalAudio && !state.internalAudioActive
                val missingMic = runtime.recordMicrophone && !state.micAudioActive
                when {
                    missingInternal && missingMic -> runtime.emitToast(str(R.string.recording_without_sound))
                    missingInternal && !runtime.recordMicrophone -> runtime.emitToast(str(R.string.recording_without_sound))
                    missingInternal -> runtime.emitToast(str(R.string.recording_without_game_audio))
                    missingMic -> runtime.emitToast(str(R.string.recording_without_microphone))
                }
            },
            onStartFailed = { state ->
                val message = if (state?.lastStopReason == STOP_REASON_LOW_STORAGE) {
                    str(R.string.free_up_space_to_record)
                } else {
                    str(R.string.could_not_start_screen_recording)
                }
                runtime.emitToast(message)
                val tab = pendingRecordRestoreTab
                val page = pendingRecordRestorePage
                pendingRecordRestoreTab = null
                pendingRecordRestorePage = null
                val awake = getSystemService(PowerManager::class.java)?.isInteractive != false
                if (awake && tab != null && page != null) {
                    serviceScope.launch(Dispatchers.Main.immediate) {
                        runtime.restorePanelPageAfterFailedStart(tab, page)
                    }
                }
            },
            onStopped = { reason ->
                runtime.updateRecordingState(ScreenRecordState(recording = false))
                updateNotification(buildIdleNotification(this@ThorPanelService))
                noticeEarlyEnd(reason)
            },
            onStopFailed = {
                runtime.emitToast(str(R.string.could_not_stop_recording_tap_stop_to_retry))
            },
            onWorkerLost = {
                notice(str(R.string.screen_recording_stopped_unexpectedly))
            },
            onStartingChanged = { starting ->
                runtime.setRecordingStarting(starting)
            },
        )
        runtime.onRequestReserveScreenRecord = {
            screenRecordCoordinator.reserveStart()
        }
        runtime.onRequestStartScreenRecord = { gen, targetMode, restoreTab, restorePage ->
            pendingRecordRestoreTab = restoreTab
            pendingRecordRestorePage = restorePage
            screenRecordCoordinator.startReserved(gen, targetMode)
        }
        runtime.onRequestStopScreenRecord = {
            stopScreenRecord("user")
        }
        runtime.onRequestDisplaysOff = { off ->
            blankingHost.setDisplaysOff(off) { ok ->
                if (off) {
                    if (ok) {
                        hideOverlayForScreenOff()
                    } else {
                        runtime.emitToast(str(R.string.couldnt_turn_off_displays))
                    }
                }
            }
        }
        runtime.onRequestShowForApp = ::showForApp
        runtime.onServiceAttachedForSetupPreview()

        runtime.onRequestTogglePanel = {
            val pressedAtMs = SystemClock.elapsedRealtime()
            mainHandler.post { pressPanel(pressedAtMs) }
        }
        runtime.onAynButtonClaimed = { mainHandler.post(::claimAynButton) }
        mappingBinder = MappingServiceBinder(
            applicationContext,
            onListening = { names ->
                val codes = names.mapNotNullTo(mutableSetOf()) { ButtonGate.NAMES[it] }
                runtime.buttonGate.listening(codes)
                runtime.heardButtons.value = codes
            },
            fromRoot = { runtime.bridge.worker.runningService(MappingServiceBinder.ACTION_MAPPING_SERVICE, MappingServiceBinder.COMPONENT) },
            onButton = ::onButton,
        )
        mappingBinder?.connect()
        if (Thor.has(Feature.RECENTS)) runtime.overviewProxyBinder.bind()

        bootstrapPrivilegedState()
        turnUnusedBottomScreenOn("Voimathor started")
        startCollectors()
        registerDynamicReceivers()
        HelperRelay.onChange = { runtime.scope.launch { runtime.androidsRecents.sync() } }
        serviceScope.launch {
            runtime.controls.state.map { it.displayMode }.distinctUntilChanged().collect {
                runtime.androidsRecents.sync()
            }
        }
        restoreOverlay = OverlayMemory.takeRestore(applicationContext)
        if (Thor.isLineageThor) {
            thorOsLights = ThorOsLights(serviceScope).also { it.start() }
            thorOsPower = ThorOsPowerControls(serviceScope, onError = runtime::emitToast).also { it.start() }
            thorOsButton = ThorOsButtonWatcher {
                mainHandler.post {
                    val power = getSystemService(PowerManager::class.java)
                    val keyguard = getSystemService(android.app.KeyguardManager::class.java)
                    if (isRunning && power?.isInteractive == true && keyguard?.isKeyguardLocked != true) {
                        pressPanel(SystemClock.elapsedRealtime())
                    }
                }
            }.also { it.start(serviceScope) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val restore = restoreOverlay
        restoreOverlay = false
        when (PanelServiceAction.fromIntent(intent)) {
            PanelServiceAction.START, null -> {
                onForegroundStarted?.invoke(applicationContext)
                runtime.prefs.writeAsync {
                    runtime.bridge.initialize(runtime.takesOverStock)
                }
                // The process died with the overlay up (an app update kills it without a hide): show it again.
                if (restore && !overlayHost.isShowing) {
                    if (showOverlay(forcedTab = null)) {
                        serviceScope.launch {
                            delay(OverlayMemory.PROVEN_AFTER_MS)
                            if (overlayHost.isShowing) OverlayMemory.proven(applicationContext)
                        }
                    } else {
                        // Locking closes the panel, so there is nothing to bring back and this was no failed attempt.
                        OverlayMemory.set(applicationContext, false)
                    }
                }
            }
            PanelServiceAction.TOGGLE_OVERLAY -> toggleOverlay()
            PanelServiceAction.SHOW_OVERLAY -> openPanel(forcedTab = null)
            PanelServiceAction.SHOW_MODE -> openPanel(forcedTab = 0)
            PanelServiceAction.SHOW_SETTINGS -> openPanel(forcedTab = 1)
            PanelServiceAction.HIDE_OVERLAY -> closePanel()
            PanelServiceAction.STOP_SCREEN_RECORD -> stopScreenRecord("user")
            PanelServiceAction.HARDWARE_KEY -> {
                val actionDown = intent?.getBooleanExtra(EXTRA_KEY_ACTION_DOWN, false) ?: false
                val isLongPress = (intent?.getBooleanExtra(EXTRA_KEY_IS_LONG_PRESS, false) ?: false) ||
                    (intent?.getBooleanExtra(EXTRA_ALT_IS_LONG_PRESS, false) ?: false)
                handleHardwareKeyEvent(actionDown, isLongPress)
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Do not stop the service; ensure root helper and stock suppression stay enforced.
        runtime.prefs.writeAsync {
            runtime.bridge.initialize(runtime.takesOverStock)
            if (runtime.takesOverStock) {
                runtime.bridge.setStockSuppressionActive(true)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::overlayHost.isInitialized) {
            overlayHost.onTrimMemory(level)
        }
    }

    override fun onDestroy() {
        thorOsButton?.stop()
        thorOsButton = null
        thorOsPower?.stop()
        thorOsPower = null
        thorOsLights?.stop()
        thorOsLights = null
        isRunning = false
        mainHandler.removeCallbacks(buttonWait)
        mainHandler.removeCallbacks(holdDue)
        unregisterDynamicReceivers()
        recordingPollJob?.cancel()
        postWakeStockCheckJob?.cancel()

        if (::runtime.isInitialized) {
            runtime.debugButton = null
            HelperRelay.onChange = null
            runtime.androidsRecents.stop()
            // The runtime outlives the service, and the next one must not start dimmed.
            runtime.controls.setExtraDim(false)
            runtime.prefs.writeAsync { runtime.bridge.watchExternalBrightness(null) }
            runtime.onRequestDismissOverlay = null
            runtime.onRequestDismissOverlayForScreenOff = null
            runtime.onRequestReshowOverlay = null
            runtime.onRequestReserveScreenRecord = null
            runtime.onRequestStartScreenRecord = null
            runtime.onRequestStopScreenRecord = null
            runtime.onRequestDisplaysOff = null
            runtime.onRequestKeyboard = null
            runtime.onRequestUnusedBottomScreen = null
            runtime.onAynButtonClaimed = null
            runtime.onRequestTogglePanel = null
            runtime.onRequestShowForApp = null
            runtime.setEditing(false)
            runtime.setSetupPreviewMode(false)
            runtime.telemetry.stop()
            runtime.refreshRate.unregister()
            runtime.overviewProxyBinder.unbind()
        }
        mappingBinder?.disconnect()
        mappingBinder = null
        keyboard?.destroy()
        keyboard = null

        if (::overlayHost.isInitialized) {
            overlayHost.hide(immediate = true, shouldRestoreTouchLock = { isDualModeTouchLocked() })
        }
        if (::blankingHost.isInitialized) {
            blankingHost.releaseAll()
            Replay.onTopScreenCovered(false)
        }
        if (::dimHost.isInitialized) dimHost.release()
        Notices.detachPanel()
        if (::serviceScope.isInitialized) {
            serviceScope.cancel()
        }
        super.onDestroy()
    }

    // -------------------------------------------------------------------------
    // Overlay show / hide / toggle
    // -------------------------------------------------------------------------

    /** False when it should have opened and the lock screen is on. */
    private fun toggleOverlay(): Boolean {
        if (!panelOpen) return openPanel(forcedTab = null)
        closePanel()
        return true
    }

    /** Whether the player's panel is what the bottom screen shows, and not setup's part. */
    private val panelOpen: Boolean
        get() = overlayHost.staysOpen && (!runtime.setupHasBottom || runtime.panelOverSetup.value)

    /** As [showOverlay], but over setup's part of the bottom screen when that is up. */
    private fun openPanel(forcedTab: Int?): Boolean {
        if (!runtime.setupHasBottom || !overlayHost.staysOpen || runtime.controls.isLockScreenOn()) return showOverlay(forcedTab)
        refreshThorOsControls()
        runtime.showPanelOverSetup(true, forcedTab)
        return true
    }

    private fun refreshThorOsControls() {
        thorOsPower?.refreshPanel()
        thorOsLights?.refresh()
    }

    private fun closePanel() {
        wakeRestore.onManualChange()
        if (runtime.setupHasBottom && overlayHost.staysOpen) runtime.showPanelOverSetup(false) else hideOverlay(immediate = false)
    }

    private fun hideOverlayForScreenOff() {
        wakeRestore.onScreenGoingOff(panelOpen && !runtime.setupHasBottom)
        hideOverlay(immediate = true)
    }

    private fun maybeRestorePanelOnWake() {
        val mode = runtime.controls.state.value.displayMode
        if (wakeRestore.consumeOnWake(
                bottomScreenOn = mode != DisplayMode.TOP_ONLY,
                displaysOff = blankingHost.isDisplaysOff,
                lockScreenOn = runtime.controls.isLockScreenOn(),
                panelOpen = panelOpen,
            )
        ) {
            showOverlay(forcedTab = null, immediate = true)
        }
    }

    /**
     * False when the lock screen is on, where the panel stays closed whoever asks: Android can show a copy of the top
     * screen there instead, with the panel open out of sight.
     */
    private fun showOverlay(forcedTab: Int?, immediate: Boolean = false): Boolean {
        wakeRestore.onManualChange()
        if (runtime.controls.isLockScreenOn()) {
            hideOverlay(immediate = true)
            return false
        }
        refreshThorOsControls()
        keyboard?.close("closed: the panel opened", animate = false, panelOpens = true)
        // Explicit show wakes displays out of OLED-off mode first if active.
        if (blankingHost.isDisplaysOff) {
            blankingHost.setDisplaysOff(false)
        }
        // Asked in this order: the screen can come on in between, and then the lock is back already.
        val touchLocked = runtime.controls.touchLockComesBack || isDualModeTouchLocked()
        // Explicit show wakes bottom screen first if blanked.
        if (runtime.controls.state.value.displayMode == DisplayMode.TOP_ONLY) {
            // Before the screen comes on, or that would lock the open panel.
            if (touchLocked) runtime.controls.touchLockBypassActive = true
            runtime.prefs.writeAsync {
                runtime.controls.setDisplayMode(DisplayMode.DUAL)
            }
        }
        // Turned around on its way out, it comes back as it was.
        if (forcedTab != null || !overlayHost.isShowing) runtime.prepareForOverlayOpen(forcedTab = forcedTab)
        mappingBinder?.connect()
        overlayHost.show(
            blurPercent = runtime.overlayBlurPercent,
            backgroundTransparencyPercent = runtime.overlayTransparencyPercent,
            dualModeTouchLocked = touchLocked,
            immediate = immediate,
            onFailed = runtime::cancelPreparedOverlayOpen,
        )
        return true
    }

    private fun showForApp(always: Boolean) {
        if (!always && overlayHost.isShowing) return
        if (!showOverlay(forcedTab = 1)) appWaitsForUnlock = always || appWaitsForUnlock == true
    }

    /**
     * A press on the lock screen is dropped, but one made during the unlock animation is the first after unlocking. The
     * two look alike until the animation ends, which is then less than its own length away.
     */
    private fun openIfUnlocking(pressedAtMs: Long) {
        unlockingPress = serviceScope.launch {
            do {
                delay(UNLOCK_CHECK_MS)
                if (!runtime.controls.isLockScreenOn()) {
                    if (!overlayHost.isShowing) showOverlay(forcedTab = null)
                    return@launch
                }
            } while (SystemClock.elapsedRealtime() - pressedAtMs < UNLOCK_ANIMATION_MS)
            PanelEvents.record("AYN button", "the lock screen is on: the panel stays closed")
        }
    }

    private fun hideOverlay(immediate: Boolean) {
        // Now, not once it has slid away: until then the bottom screen could still go off as unused.
        runtime.onPanelUnusedChanged(false)
        overlayHost.hide(
            immediate = immediate,
            shouldRestoreTouchLock = { isDualModeTouchLocked() && keyboard?.liftsTouchLock != true },
        )
    }

    private fun isDualModeTouchLocked(): Boolean {
        val ctrl = runtime.controls.state.value
        return ctrl.displayMode == DisplayMode.DUAL && ctrl.touchLock && !blankingHost.isDisplaysOff
    }

    // -------------------------------------------------------------------------
    // Hardware AYN button handling
    // -------------------------------------------------------------------------

    private fun handleHardwareKeyEvent(keyActionDown: Boolean, isLongPress: Boolean) {
        if (!Thor.has(Feature.MAKER_BUTTON)) return
        val nowElapsedMs = SystemClock.elapsedRealtime()
        if (keyActionDown && !isLongPress && runtime.setupHasBottom) runtime.aynPressesInSetup.update { it + 1 }
        if (runtime.takesOverStock) {
            // A press opens the panel and a hold covers the bottom screen; both need the worker.
            if (keyActionDown && !isLongPress) {
                runtime.bridge.worker.startAhead()
                // When the stock panel is running again it answers this press too, so the daemon looks now.
                runtime.prefs.writeAsync { if (runtime.bridge.isDaemonConnected) runtime.bridge.setStockSuppressionActive(true) }
            }
            dispatchHardwareKeyEvent(
                keyActionDown = keyActionDown,
                isLongPress = isLongPress,
                nowElapsedMs = nowElapsedMs,
                stockDisabledAndActive = false,
            )
            return
        }
        // Avoid blocking the main thread on transient daemon IPC when stock replacement is off.
        runtime.prefs.writeAsync {
            val active = runtime.bridge.isStockAssistantActive()
            serviceScope.launch(Dispatchers.Main) {
                dispatchHardwareKeyEvent(
                    keyActionDown = keyActionDown,
                    isLongPress = isLongPress,
                    nowElapsedMs = nowElapsedMs,
                    stockDisabledAndActive = !runtime.takesOverStock && active,
                )
            }
        }
    }

    /** From AYN's mapping service, on a binder thread. True keeps the event from the system. */
    private fun onButton(name: String, down: Boolean): Boolean {
        val code = ButtonGate.NAMES[name] ?: return false
        if (!down) return runtime.buttonGate.up(code).also { logBack(code, "up", it) }
        val closesPanel = code == ButtonGate.HOME && !runtime.buttonGate.rules.homeLeft && overlayHost.isShowing && !blankingHost.isBottomBlanked &&
            (!runtime.setupHasBottom || runtime.panelOverSetup.value)
        if (closesPanel) mainHandler.post { closePanel() }
        val kept = runtime.buttonGate.down(code, closesPanel, types = KeyboardHost.current?.typesNow(code) == true)
        // Whoever answers it, Android or another app, would open under the recent apps screen.
        if (code == ButtonGate.HOME && !kept) runtime.recentApps.dismiss()
        logBack(code, "down", kept)
        return kept
    }

    private fun logBack(code: Int, event: String, kept: Boolean) {
        if (BuildConfig.DEBUG && code == ButtonGate.BACK) Log.d(TwoWayPresses.TAG, "AYN's service asked: $event, ${if (kept) "kept" else "let through"}")
    }

    private fun dispatchHardwareKeyEvent(
        keyActionDown: Boolean,
        isLongPress: Boolean,
        nowElapsedMs: Long,
        stockDisabledAndActive: Boolean,
    ) {
        val displaysOff = blankingHost.isDisplaysOff
        if (wakePress.owns(keyActionDown, displaysOff, nowElapsedMs)) {
            if (displaysOff && keyActionDown) {
                PanelEvents.record("AYN button", "press: wake the displays")
                blankingHost.setDisplaysOff(false)
            }
            // The hold that turned the displays off ends here. Left as it is, it would take the next press with it.
            if (!keyActionDown) buttonState = buttonState.copy(consumed = false)
            return
        }
        // A press after a wait that is due but late is a press of its own.
        val since = buttonState.waitingSinceMs
        if (keyActionDown && since != null && nowElapsedMs - since > AynButtonMachine.DOUBLE_PRESS_MS) endButtonWait()
        val result = AynButtonMachine.onKeyEvent(buttonState, keyActionDown, isLongPress, nowElapsedMs, buttonSetup(stockDisabledAndActive))
        val wasDownSince = buttonState.downSinceMs
        buttonState = result.nextState
        if (buttonState.waitingSinceMs == null) mainHandler.removeCallbacks(buttonWait)
        if (buttonState.downSinceMs != wasDownSince) {
            mainHandler.removeCallbacks(holdDue)
            if (buttonState.downSinceMs != null) {
                mainHandler.postDelayed(holdDue, ViewConfiguration.getLongPressTimeout() + AynButtonMachine.HOLD_MARGIN_MS)
            }
        }
        act(result.action, if (isLongPress) "hold" else "press", nowElapsedMs)
    }

    /** The press that is down belongs to a controller shortcut: its hold and its release do nothing. */
    private fun claimAynButton() {
        if (!runtime.takesOverStock) return
        mainHandler.removeCallbacks(buttonWait)
        mainHandler.removeCallbacks(holdDue)
        buttonState = AynButtonMachine.claim(buttonState)
    }

    /** Only on firmware that may not report a hold. The daemon says whether the button is down; without an answer it is no hold. */
    private val holdDue = Runnable {
        val downSinceMs = buttonState.downSinceMs ?: return@Runnable
        serviceScope.launch(Dispatchers.IO) {
            val down = runtime.bridge.isAynButtonDown()
            withContext(Dispatchers.Main) {
                val stillDown = down && !blankingHost.isDisplaysOff
                val result = AynButtonMachine.onHoldDue(buttonState, downSinceMs, stillDown, buttonSetup(stockHasButton = false))
                buttonState = result.nextState
                act(result.action, "hold", downSinceMs)
            }
        }
    }

    private val buttonWait = Runnable { endButtonWait() }

    private fun endButtonWait() {
        mainHandler.removeCallbacks(buttonWait)
        val now = SystemClock.elapsedRealtime()
        val pressedAtMs = buttonState.waitingSinceMs ?: now
        val result = AynButtonMachine.onWaitOver(buttonState, now, buttonSetup(stockHasButton = false))
        buttonState = result.nextState
        act(result.action, "press", pressedAtMs)
    }

    private fun buttonSetup(stockHasButton: Boolean) = AynButtonSetup(
        press = runtime.hwPressAction != null,
        hold = runtime.hwHoldAction != null,
        doublePress = runtime.hwDoublePressAction != null,
        bottomScreenBlanked = runtime.controls.state.value.displayMode == DisplayMode.TOP_ONLY,
        stockHasButton = stockHasButton,
        countsHolds = countsHolds,
    )

    private fun turnBottomScreenOff(gesture: String) {
        PanelEvents.record("AYN button", "$gesture: turn the bottom screen off")
        keyboard?.close("closed: the bottom screen went off", animate = false)
        hideOverlayForScreenOff()
        runtime.prefs.writeAsync {
            if (!runtime.controls.setDisplayMode(DisplayMode.TOP_ONLY)) {
                runtime.emitToast(str(R.string.couldnt_turn_off_bottom_screen))
            }
        }
    }

    /** Only when it went off by itself: one the player turned off stays off. */
    private fun turnUnusedBottomScreenOn(why: String) {
        if (!runtime.controls.state.value.bottomUnused) return
        PanelEvents.record("Bottom screen", "on again: $why")
        turnBottomScreenOn()
    }

    private fun turnBottomScreenOn(then: () -> Unit = {}) = runtime.prefs.writeAsync {
        if (runtime.controls.setDisplayMode(DisplayMode.DUAL)) {
            serviceScope.launch { then() }
        } else {
            runtime.emitToast(str(R.string.couldnt_turn_on_bottom_screen))
        }
    }

    private val toggleKeyboardNow = Runnable { keyboard?.toggle() }

    private fun toggleKeyboard() {
        if (!runtime.controls.state.value.bottomUnused) {
            // Android holds the controller's buttons back until the tap is over, and opening takes long. At the front, so that
            // nothing already waiting, like a press of the AYN button, comes in between.
            mainHandler.removeCallbacks(toggleKeyboardNow)
            mainHandler.postAtFrontOfQueue(toggleKeyboardNow)
            return
        }
        // Only once the screen is on: the touch lock is back by then, and the keyboard lifts it.
        useUnusedBottomScreen("the keyboard") { keyboard?.toggle() }
    }

    private fun useUnusedBottomScreen(why: String, then: () -> Unit) {
        // Or the panel that was open comes back with the screen, over the app or closing the keyboard.
        wakeRestore.onManualChange()
        PanelEvents.record("Bottom screen", "on again: $why")
        turnBottomScreenOn(then)
    }

    private fun runPicked(gesture: String, pick: ShortcutPick?) {
        if (pick == null) return
        PanelEvents.record("AYN button", "$gesture: ${pick.action.name.lowercase()}")
        runtime.onShortcutAction?.invoke(pick)
    }

    /** What a press of the AYN button does by itself: it opens or closes the panel, and closes the keyboard first. */
    private fun pressPanel(pressedAtMs: Long) {
        unlockingPress?.cancel()
        if (keyboard?.isOpen == true) {
            keyboard?.close("closed with the AYN button")
            return
        }
        if (!toggleOverlay()) {
            // Dropped, so it doesn't count as the press before the next one either.
            buttonState = buttonState.copy(lastShortPressAtMs = null)
            openIfUnlocking(pressedAtMs)
        }
        runtime.prefs.writeAsync {
            runtime.controls.restoreImePinOnUnlock()
        }
    }

    private fun act(action: AynButtonAction, gesture: String, pressedAtMs: Long) {
        when (action) {
            AynButtonAction.IGNORE, AynButtonAction.NO_OP -> Unit
            AynButtonAction.WAIT -> mainHandler.postDelayed(buttonWait, AynButtonMachine.DOUBLE_PRESS_MS)
            AynButtonAction.DOUBLE_PRESS -> runPicked("double press", runtime.hwDoublePressAction)
            AynButtonAction.HOLD -> {
                val picked = runtime.hwHoldAction
                // A hold only turns the bottom screen off: the press that follows is the way back.
                val alreadyOff = runtime.controls.state.value.displayMode == DisplayMode.TOP_ONLY
                if (picked?.action != ShortcutAction.BOTTOM_SCREEN) runPicked(gesture, picked) else if (!alreadyOff) turnBottomScreenOff(gesture)
            }
            AynButtonAction.WAKE_BOTTOM_SCREEN -> {
                PanelEvents.record("AYN button", "$gesture: turn the bottom screen on")
                turnBottomScreenOn()
            }
            AynButtonAction.PRESS -> if (keyboard?.isOpen == true || runtime.hwPressAction?.action == ShortcutAction.PANEL) {
                PanelEvents.record("AYN button", "$gesture: ${if (keyboard?.isOpen == true) "close the keyboard" else if (panelOpen) "close the panel" else "open the panel"}")
                pressPanel(pressedAtMs)
            } else {
                runPicked(gesture, runtime.hwPressAction)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Manual Screen Recording + 2 s poll
    // -------------------------------------------------------------------------

    private fun startScreenRecord(targetMode: Int) {
        screenRecordCoordinator.start(targetMode)
    }

    private fun stopScreenRecord(reason: String) {
        screenRecordCoordinator.stop(reason)
    }

    /** Says why a recording ended before the player stopped it. */
    private fun noticeEarlyEnd(reason: String?) = when (reason) {
        STOP_REASON_LOW_STORAGE -> notice(str(R.string.recording_stopped_low_storage))
        STOP_REASON_ERROR -> notice(str(R.string.recording_stopped_encoder_error))
        STOP_REASON_UNFINISHED -> notice(str(R.string.the_recording_could_not_be_finished_and_may))
        else -> Unit
    }

    private fun startRecordingPollLoop() {
        recordingPollJob?.cancel()
        recordingPollJob = serviceScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(recordingPollIntervalMs)
                val query = runtime.bridge.getScreenRecordStateResult()
                when (query) {
                    ScreenRecordQueryResult.TransactFailed -> continue
                    ScreenRecordQueryResult.WorkerDead -> {
                        val outPath = runtime.recordingState.value.outputPath
                        if (!outPath.isNullOrBlank() && File(outPath).exists()) {
                            runCatching {
                                MediaScannerConnection.scanFile(
                                    applicationContext,
                                    arrayOf(outPath),
                                    arrayOf("video/mp4"),
                                    null,
                                )
                            }
                        }
                        launch(Dispatchers.Main.immediate) {
                            screenRecordCoordinator.onExternalStop()
                            runtime.updateRecordingState(ScreenRecordState(recording = false))
                            updateNotification(buildIdleNotification(this@ThorPanelService))
                            notice(str(R.string.screen_recording_stopped_unexpectedly))
                        }
                        break
                    }
                    is ScreenRecordQueryResult.Ok -> {
                        val state = query.state
                        if (!state.recording) {
                            val outPath = state.outputPath
                            if (!outPath.isNullOrBlank() && File(outPath).exists()) {
                                runCatching {
                                    MediaScannerConnection.scanFile(
                                        applicationContext,
                                        arrayOf(outPath),
                                        arrayOf("video/mp4"),
                                        null,
                                    )
                                }
                            }
                            launch(Dispatchers.Main.immediate) {
                                screenRecordCoordinator.onExternalStop()
                                runtime.updateRecordingState(state)
                                updateNotification(buildIdleNotification(this@ThorPanelService))
                                noticeEarlyEnd(state.lastStopReason)
                            }
                            break
                        } else {
                            // The notification's chronometer runs by itself, so only the panel's badge follows the poll.
                            launch(Dispatchers.Main.immediate) { runtime.updateRecordingState(state) }
                        }
                    }
                }
            }
        }
    }

    private fun updateNotification(notification: Notification) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    // -------------------------------------------------------------------------
    // Startup & reactive collectors
    // -------------------------------------------------------------------------

    /** Also tries again by itself: root can be late after a start, and the stock panel answers the button until then. */
    private fun bootstrapPrivilegedState(retriesMs: List<Long> = BOOTSTRAP_RETRIES_MS) {
        bootstrapRetryJob?.cancel()
        runtime.prefs.writeAsync {
            val replaceStock = runtime.takesOverStock
            val connected = runtime.bridge.initialize(replaceStock)
            val pm = getSystemService(PowerManager::class.java)
            runtime.bridge.setInteractive(pm?.isInteractive ?: true)
            if (connected) {
                runtime.bridge.installWindowSessionProxy()
                if (replaceStock) {
                    runtime.bridge.setStockSuppressionActive(true)
                    runtime.bridge.suppressStockAssistant()
                }
                runtime.controls.restoreImePinOnUnlock()
            } else if (retriesMs.isNotEmpty()) {
                bootstrapRetryJob = serviceScope.launch {
                    delay(retriesMs.first())
                    if (!runtime.bridge.isDaemonConnected) bootstrapPrivilegedState(retriesMs.drop(1))
                }
            }
            runtime.controls.refreshAll(includePrivilegedCast = false)
            runtime.refreshRate.refresh()
        }
    }

    private fun notice(text: String) = Notices.show(applicationContext, text)

    private fun startCollectors() {
        serviceScope.launch {
            // A binder call, which AYN's service answers while it may be asking about a press.
            // Home has to close the recent apps screen, also when its presses are left to other apps.
            combine(runtime.wantedButtons, runtime.recentApps.isOpen) { codes, open -> if (open) codes + ButtonGate.HOME else codes }.distinctUntilChanged().collect { codes ->
                withContext(Dispatchers.IO) { mappingBinder?.listen(ButtonGate.NAMES.filterValues { it in codes }.keys) }
            }
        }

        // Display mode -> apply top/bottom blanking overlays and detach overlay on Top only.
        serviceScope.launch {
            runtime.controls.state
                .map { it.displayMode }
                .distinctUntilChanged()
                .collect { mode ->
                    if (mode == DisplayMode.TOP_ONLY && overlayHost.isShowing) {
                        hideOverlayForScreenOff()
                    }
                    if (mode != DisplayMode.DUAL) keyboard?.close("closed: one screen", animate = false)
                    Replay.onTopScreenCovered(mode == DisplayMode.BOTTOM_ONLY)
                    blankingHost.applyDisplayMode(mode) { failedMode ->
                        if (failedMode != DisplayMode.DUAL) {
                            runtime.prefs.writeAsync {
                                runtime.controls.setDisplayMode(DisplayMode.DUAL)
                                runtime.emitToast(str(R.string.couldnt_switch_display_mode))
                            }
                        }
                    }
                    if (mode != DisplayMode.TOP_ONLY) {
                        maybeRestorePanelOnWake()
                    }
                }
        }

        // Extra Dim -> a black layer over both screens.
        serviceScope.launch {
            runtime.controls.state
                .map { it.extraDim }
                .distinctUntilChanged()
                .dropWhile { !it }
                .collect { on ->
                    val dim = if (on) ExtraDim.DARKEST else 0f
                    dimHost.set(Thor.TOP_DISPLAY, dim)
                    dimHost.set(Thor.BOTTOM_DISPLAY, dim)
                    overlayHost.extraDim = dim
                    keyboard?.extraDim = dim
                    if (!on) runtime.prefs.writeAsync { runtime.followExtraDim() }
                }
        }

        // Backdrop transparency & blur -> update live overlay window.
        serviceScope.launch {
            runtime.prefs.revision
                .map { runtime.overlayBlurPercent to runtime.overlayTransparencyPercent }
                .distinctUntilChanged()
                .collect { (blur, transparency) ->
                    if (overlayHost.isShowing) overlayHost.updateBackdropBlur(blur, transparency)
                }
        }

        // What decides whether the keyboard can open for a text field.
        serviceScope.launch {
            combine(
                runtime.prefs.revision.map { runtime.keyboardTakesTextFields to runtime.takesOverStock },
                runtime.controls.state.map { it.displayMode },
                runtime.displaysOff,
                runtime.bridge.daemon.connection,
            ) { setting, mode, off, connected -> listOf(setting, mode, off, connected) }
                .distinctUntilChanged()
                .collect {
                    if (runtime.displaysOff.value) keyboard?.close("closed: displays off", animate = false)
                    keyboard?.reconcile()
                }
        }

        serviceScope.launch {
            runtime.prefs.revision.map { runtime.keyboardLayout }.distinctUntilChanged().collect {
                keyboard?.refreshTypingLayout()
            }
        }

        // A daemon that ends while the screen is on is started again. With the screen off the next wake does it.
        serviceScope.launch {
            var wasConnected = false
            var lastRestart = -DAEMON_RESTART_GAP_MS
            runtime.bridge.daemon.connection.collectLatest { connected ->
                if (connected) wasConnected = true
                if (connected || !wasConnected) return@collectLatest
                delay(maxOf(DAEMON_LOST_DELAY_MS, lastRestart + DAEMON_RESTART_GAP_MS - SystemClock.elapsedRealtime()))
                if (getSystemService(PowerManager::class.java)?.isInteractive == false) return@collectLatest
                lastRestart = SystemClock.elapsedRealtime()
                bootstrapPrivilegedState()
            }
        }

        // Internal panel action feedback.
        serviceScope.launch {
            runtime.toasts.collect(::notice)
        }

        // Host delegate message streams (Replay, HostTiles, Lights).
        serviceScope.launch {
            ReplayPanelContract.delegateFlow
                .flatMapLatest { it?.messages ?: emptyFlow() }
                .collect(::notice)
        }
        serviceScope.launch {
            HostTilesContract.delegateFlow
                .flatMapLatest { it?.messages ?: emptyFlow() }
                .collect(::notice)
        }
        serviceScope.launch {
            LightsPanelContract.delegateFlow
                .flatMapLatest { it?.messages ?: emptyFlow() }
                .collect(::notice)
        }
    }

    // -------------------------------------------------------------------------
    // Dynamic BroadcastReceivers (Android 13 serial ordered dance + DUMP-guarded)
    // -------------------------------------------------------------------------

    private val highPriorityScreenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val replaceStock = runtime.takesOverStock
            if (replaceStock) {
                // The unlock goes to everyone at once, so no receiver is the last to get it.
                runtime.bridge.thawStock(ordered = action != Intent.ACTION_USER_PRESENT)
            }
            when (action) {
                Intent.ACTION_SCREEN_OFF -> {
                    runtime.prefs.writeAsync {
                        runtime.controls.saveImePinForSleep()
                    }
                    screenRecordCoordinator.stopIfActiveOrPending("screen_off")
                }
                Intent.ACTION_SHUTDOWN, ACTION_REBOOT -> {
                    keyboard?.beforeShutdown()
                    // The mode is stored in Android, and the Thor would start with the bottom screen off.
                    if (runtime.controls.state.value.bottomUnused) runtime.controls.setDisplayMode(DisplayMode.DUAL)
                    runtime.controls.saveAndClearImePinForLockOrShutdown()
                    screenRecordCoordinator.stopIfActiveOrPending("shutdown")
                }
            }
        }
    }

    private val lowPriorityScreenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (runtime.takesOverStock) {
                runtime.bridge.refreezeStock()
            }
        }
    }

    private val systemEventsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_AYN_BUTTON_KEY_EVENT -> {
                    val actionDown = intent.getBooleanExtra(EXTRA_KEY_ACTION_DOWN, false)
                    val isLongPress = intent.getBooleanExtra(EXTRA_KEY_IS_LONG_PRESS, false) ||
                        intent.getBooleanExtra(EXTRA_ALT_IS_LONG_PRESS, false)
                    handleHardwareKeyEvent(actionDown, isLongPress)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    runtime.cancelPendingScreenshotReshow()
                    // Android can deliver this seconds late, after the wake. What was opened since then stays.
                    if (getSystemService(PowerManager::class.java)?.isInteractive != true) {
                        unlockingPress?.cancel()
                        appWaitsForUnlock = null
                        wakeRestore.onScreenGoingOff(panelOpen && !runtime.setupHasBottom)
                        overlayHost.onScreenOff(shouldRestoreTouchLock = { isDualModeTouchLocked() })
                        keyboard?.close("closed: the screen went off", animate = false)
                    }
                    keyboard?.reconcile()
                    // Also when late: covers from before the sleep would leave both screens black after the wake.
                    blankingHost.onScreenOff()
                    runtime.prefs.writeAsync {
                        runtime.bridge.setInteractive(false)
                    }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    if (intent.action == Intent.ACTION_SCREEN_ON) thorOsButton?.screenOn()
                    blankingHost.onScreenOn()
                    turnUnusedBottomScreenOn("the Thor woke up")
                    keyboard?.reconcile()
                    runtime.prefs.writeAsync {
                        runtime.bridge.setInteractive(true)
                        runtime.controls.restoreImePinOnUnlock()
                    }
                    schedulePostWakeStockCheck()
                    maybeRestorePanelOnWake()
                    appWaitsForUnlock?.takeIf { intent.action == Intent.ACTION_USER_PRESENT }?.let { always ->
                        appWaitsForUnlock = null
                        showForApp(always)
                    }
                }
                Intent.ACTION_CLOSE_SYSTEM_DIALOGS -> {
                    val reason = intent.getStringExtra(EXTRA_CLOSE_SYSTEM_DIALOGS_REASON)
                    if (reason == REASON_HOME_KEY && overlayHost.isShowing) {
                        wakeRestore.onManualChange()
                        hideOverlay(immediate = false)
                    }
                    if (reason == REASON_RECENT_APPS) runtime.androidsRecents.swipeStarted()
                }
            }
        }
    }

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                Words.recheck()
                if (!runtime.recordingState.value.recording) {
                    getSystemService(NotificationManager::class.java)
                        ?.notify(NOTIFICATION_ID, buildIdleNotification(this@ThorPanelService))
                }
                // Before the unlock Android hides apps that don't run in Direct Boot, so these were refused.
                mappingBinder?.connect()
                runtime.overviewProxyBinder.bind()
                keyboard?.reconcile()
                runtime.prefs.writeAsync {
                    runtime.prefs.onUserUnlocked()
                    runtime.layoutStore.importLegacyIfUnlocked(applicationContext)
                }
            }
        }
    }

    private fun schedulePostWakeStockCheck() {
        postWakeStockCheckJob?.cancel()
        postWakeStockCheckJob = serviceScope.launch {
            delay(POST_WAKE_STOCK_CHECK_DELAY_MS)
            // The broadcasts of this wake went through the daemon, so one that ended is known by now. Without it a frozen
            // stock panel stays frozen through the next ones, and every reading takes a root shell.
            if (!runtime.bridge.isDaemonConnected) {
                bootstrapPrivilegedState()
            } else if (runtime.takesOverStock) {
                runtime.prefs.writeAsync {
                    if (runtime.bridge.isStockAssistantActive()) {
                        runtime.bridge.suppressStockAssistant()
                    }
                }
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerDynamicReceivers() {
        if (receiversRegistered) return

        val highFilter = IntentFilter().apply {
            priority = HIGH_PRIORITY_SCREEN_RECEIVER
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SHUTDOWN)
            addAction(ACTION_REBOOT)
        }
        registerReceiver(highPriorityScreenReceiver, highFilter, Context.RECEIVER_EXPORTED)

        val lowFilter = IntentFilter().apply {
            priority = LOW_PRIORITY_SCREEN_RECEIVER
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(lowPriorityScreenReceiver, lowFilter, Context.RECEIVER_EXPORTED)

        val sysEventsFilter = IntentFilter().apply {
            addAction(ACTION_AYN_BUTTON_KEY_EVENT)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
        }
        registerReceiver(
            systemEventsReceiver,
            sysEventsFilter,
            Manifest.permission.DUMP,
            null,
            Context.RECEIVER_EXPORTED,
        )

        val unlockFilter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
        registerReceiver(userUnlockedReceiver, unlockFilter, Context.RECEIVER_NOT_EXPORTED)

        runCatching {
            val cr = contentResolver
            cr.registerContentObserver(chargingPowerLimitUri, false, systemSettingsObserver)
            cr.registerContentObserver(displayModeUri, false, systemSettingsObserver)
            cr.registerContentObserver(navigationModeUri, false, systemSettingsObserver)
            settingsObserverRegistered = true
        }

        receiversRegistered = true
    }

    private fun unregisterDynamicReceivers() {
        if (!receiversRegistered) return
        receiversRegistered = false
        runCatching { unregisterReceiver(highPriorityScreenReceiver) }
        runCatching { unregisterReceiver(lowPriorityScreenReceiver) }
        runCatching { unregisterReceiver(systemEventsReceiver) }
        runCatching { unregisterReceiver(userUnlockedReceiver) }
        if (settingsObserverRegistered) {
            settingsObserverRegistered = false
            runCatching { contentResolver.unregisterContentObserver(systemSettingsObserver) }
        }
    }

    companion object {
        private const val TAG = "ThorPanelService"

        const val CHANNEL_ID: String = "voima_panel_service"
        const val CHANNEL_NAME: String = "Voimathor"
        const val NOTIFICATION_ID: Int = 1001
        val IDLE_NOTIFICATION_TITLE: String get() = str(R.string.voimathor_running)

        const val ACTION_START: String = "fi.voima.thor.panel.action.START"
        const val ACTION_TOGGLE_OVERLAY: String = "fi.voima.thor.panel.action.TOGGLE_OVERLAY"
        const val ACTION_SHOW_OVERLAY: String = "fi.voima.thor.panel.action.SHOW_OVERLAY"
        const val ACTION_SHOW_MODE: String = "fi.voima.thor.panel.action.SHOW_MODE"
        const val ACTION_SHOW_SETTINGS: String = "fi.voima.thor.panel.action.SHOW_SETTINGS"
        const val ACTION_HIDE_OVERLAY: String = "fi.voima.thor.panel.action.HIDE_OVERLAY"
        const val ACTION_STOP_SCREEN_RECORD: String = "fi.voima.thor.panel.action.STOP_SCREEN_RECORD"
        const val ACTION_HARDWARE_KEY: String = "fi.voima.thor.panel.action.HARDWARE_KEY"

        const val ACTION_AYN_BUTTON_KEY_EVENT: String = "action.tcc.button.key.event"
        const val ACTION_REBOOT: String = "android.intent.action.REBOOT"

        const val EXTRA_KEY_ACTION_DOWN: String = "key_action_down"
        const val EXTRA_KEY_IS_LONG_PRESS: String = "key_isLongPress"
        const val EXTRA_ALT_IS_LONG_PRESS: String = "isLongPress"
        const val EXTRA_CLOSE_SYSTEM_DIALOGS_REASON: String = "reason"
        const val REASON_HOME_KEY: String = "homekey"
        const val REASON_RECENT_APPS: String = "recentapps"

        const val STOP_REASON_LOW_STORAGE: String = "low_storage"
        const val STOP_REASON_ERROR: String = "error"
        const val STOP_REASON_UNFINISHED: String = "unfinished"
        const val RECORDING_POLL_INTERVAL_MS: Long = 2_000L
        @Volatile internal var recordingPollIntervalMs: Long = RECORDING_POLL_INTERVAL_MS

        /** Android 13's unlock animation takes 275 ms. Longer would also take presses from before the unlock. */
        const val UNLOCK_ANIMATION_MS: Long = 250L
        private const val UNLOCK_CHECK_MS = 25L
        const val POST_WAKE_STOCK_CHECK_DELAY_MS: Long = 500L
        val BOOTSTRAP_RETRIES_MS: List<Long> = listOf(5_000L, 30_000L)

        /** The client registers again by itself first, and an update's change of daemon takes a moment. */
        private const val DAEMON_LOST_DELAY_MS = 2_000L

        /** A daemon that keeps ending is started no more often than this. */
        private const val DAEMON_RESTART_GAP_MS = 30_000L

        const val HIGH_PRIORITY_SCREEN_RECEIVER: Int = IntentFilter.SYSTEM_HIGH_PRIORITY - 1 // 999
        const val LOW_PRIORITY_SCREEN_RECEIVER: Int = IntentFilter.SYSTEM_LOW_PRIORITY + 1 // -999

        @Volatile
        var isRunning: Boolean = false
            internal set

        /**
         * Host startup hook invoked immediately after `startForeground(...)` in [onCreate].
         * `VoimaApp` wires this to start Sleep, Lights, Power, and the updater under this single
         * persistent foreground service.
         */
        @Volatile
        var onForegroundStarted: ((Context) -> Unit)? = null

        fun ensureNotificationChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        fun buildIdleNotification(context: Context): Notification {
            val launchIntent = (context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: Intent(context, MainActivity::class.java).apply {
                    action = Intent.ACTION_MAIN
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
            }
            val contentIntent = PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.panel_ic_dual_screen_display)
                .setContentTitle(IDLE_NOTIFICATION_TITLE)
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(contentIntent)
                .apply {
                    // Without the maker's button this is how the panel opens while a game is on top.
                    if (!Thor.has(Feature.MAKER_BUTTON) || Thor.isDuo()) addAction(0, str(R.string.open_the_panel), panelIntent(context))
                }
                .build()
        }

        private fun panelIntent(context: Context): PendingIntent = PendingIntent.getForegroundService(
            context, 1, Intent(context, ThorPanelService::class.java).setAction(ACTION_TOGGLE_OVERLAY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun buildRecordingNotification(context: Context, state: ScreenRecordState): Notification {
            val screenLabel = when (state.targetMode) {
                ScreenRecordState.RECORD_TARGET_TOP -> str(R.string.recording_top_screen)
                ScreenRecordState.RECORD_TARGET_BOTTOM -> str(R.string.recording_bottom_screen)
                ScreenRecordState.RECORD_TARGET_BOTH -> str(R.string.recording_both_screens)
                else -> str(R.string.recording_screen)
            }
            val stopIntent = Intent(context, ThorPanelService::class.java).apply {
                action = ACTION_STOP_SCREEN_RECORD
            }
            val stopPendingIntent = PendingIntent.getService(
                context,
                1,
                stopIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.panel_ic_qs_screen_record)
                .setContentTitle(str(R.string.screen_recording))
                .setContentText(screenLabel)
                .setOngoing(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - state.elapsedMs.coerceAtLeast(0L))
                .addAction(0, str(R.string.stop_recording), stopPendingIntent)
                .build()
        }
    }
}
