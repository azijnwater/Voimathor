package fi.voima.thor.panel.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import fi.voima.thor.R
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.ui.MainActivity
import fi.voima.thor.panel.controls.MappingServiceBinder
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.ReplayPanelContract
import fi.voima.thor.panel.model.AynButtonAction
import fi.voima.thor.panel.model.AynButtonMachine
import fi.voima.thor.panel.model.AynButtonState
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.overlay.attachPreferringPrivilegedType
import fi.voima.thor.power.overlay.Notices
import fi.voima.thor.power.overlay.PrivilegedAttach
import fi.voima.thor.panel.overlay.ScreenBlankingHost
import fi.voima.thor.panel.root.ScreenRecordQueryResult
import fi.voima.thor.panel.root.ScreenRecordState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
 *   manual screen recording is active, polling every 2 s and toasting on `low_storage`.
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
    private var mappingBinder: MappingServiceBinder? = null

    private var buttonState: AynButtonState = AynButtonState()
    private var wokeDisplaysOnButtonDown: Boolean = false
    private var recordingPollJob: Job? = null
    private lateinit var screenRecordCoordinator: ScreenRecordCoordinator
    @Volatile private var pendingRecordRestoreTab: Int? = null
    @Volatile private var pendingRecordRestorePage: Int? = null
    private var postWakeStockCheckJob: Job? = null

    /** Set at create when the overlay was up as the process died; the first START shows it again. */
    private var restoreOverlay = false
    private var receiversRegistered: Boolean = false
    private var settingsObserverRegistered: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())

    private val chargingPowerLimitUri: Uri by lazy {
        Settings.System.getUriFor(ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT)
    }
    private val secondaryVolumeUri: Uri by lazy {
        Settings.System.getUriFor(ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL)
    }
    private val displayModeUri: Uri by lazy {
        Settings.System.getUriFor(ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE)
    }

    private val systemSettingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            when (uri) {
                chargingPowerLimitUri -> runtime.prefs.writeAsync {
                    runtime.controls.onExternalChargingPowerLimitChanged()
                }
                secondaryVolumeUri -> if (::overlayHost.isInitialized && overlayHost.isShowing) {
                    runtime.prefs.writeAsync {
                        runtime.controls.onExternalVolumeChanged()
                    }
                }
                displayModeUri -> runtime.prefs.writeAsync {
                    val before = runtime.controls.state.value.displayMode
                    val after = runtime.controls.onExternalDisplayModeChanged()
                    if (after != before) {
                        PanelEvents.record("Display mode", "${ThorSystemControls.displayModeName(after)}, changed outside the panel")
                    }
                }
            }
        }
    }

    private val externalControlsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Skip panel-only reads while the overlay is hidden; opening refreshes once.
            if (!::overlayHost.isInitialized || !overlayHost.isShowing) return
            when (intent?.action) {
                ACTION_VOLUME_CHANGED -> {
                    val stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                    if (stream == -1 || stream == AudioManager.STREAM_MUSIC) {
                        runtime.prefs.writeAsync {
                            runtime.controls.onExternalVolumeChanged()
                        }
                    }
                }
                AudioManager.ACTION_MICROPHONE_MUTE_CHANGED -> runtime.prefs.writeAsync {
                    runtime.controls.onExternalMicrophoneMuteChanged()
                }
                WifiManager.WIFI_STATE_CHANGED_ACTION,
                BluetoothAdapter.ACTION_STATE_CHANGED,
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED,
                Intent.ACTION_AIRPLANE_MODE_CHANGED,
                -> runtime.prefs.writeAsync {
                    runtime.controls.onExternalConnectivityChanged()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true

        ensureNotificationChannel(this)
        startForeground(NOTIFICATION_ID, buildIdleNotification(this))
        onForegroundStarted?.invoke(applicationContext)

        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        runtime = PanelRuntime.get(applicationContext)

        blankingHost = ScreenBlankingHost(
            context = applicationContext,
            bridge = runtime.bridge,
            onDisplaysOffChanged = { off -> runtime.onDisplaysOffChanged(off) },
            isTouchLocked = { runtime.controls.state.value.touchLock },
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
                runtime.controls.touchLockBypassActive = bypassed
            },
        )

        runtime.onRequestDismissOverlay = { immediate ->
            hideOverlay(immediate = immediate)
        }
        runtime.onRequestReshowOverlay = { tab ->
            showOverlay(forcedTab = tab, immediate = true)
        }
        screenRecordCoordinator = ScreenRecordCoordinator(
            enqueueWorker = { block -> runtime.prefs.writeAsync(block) },
            postMain = { block -> serviceScope.launch { block() } },
            startOnWorker = { targetMode ->
                val wantMic = runtime.recordMicrophone
                if (wantMic && runtime.controls.readMicrophoneMuted()) {
                    runtime.emitToast("Microphone is muted — unmute it to record voice")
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
                    missingInternal && missingMic -> runtime.emitToast("Recording without sound")
                    missingInternal && !runtime.recordMicrophone -> runtime.emitToast("Recording without sound")
                    missingInternal -> runtime.emitToast("Recording without game audio")
                    missingMic -> runtime.emitToast("Recording without microphone")
                }
            },
            onStartFailed = { state ->
                val message = if (state?.lastStopReason == STOP_REASON_LOW_STORAGE) {
                    "Free up space to record"
                } else {
                    "Could not start screen recording"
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
            onStopped = {
                runtime.updateRecordingState(ScreenRecordState(recording = false))
                updateNotification(buildIdleNotification(this@ThorPanelService))
            },
            onStopFailed = {
                runtime.emitToast("Could not stop recording — tap Stop to retry")
            },
            onWorkerLost = {
                notice("Screen recording stopped unexpectedly")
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
                        hideOverlay(immediate = true)
                    } else {
                        runtime.emitToast("Couldn't turn off displays")
                    }
                }
            }
        }
        runtime.onRequestShowForTileEdit = {
            val wasHidden = !overlayHost.isShowing
            showOverlay(forcedTab = 1)
            wasHidden
        }
        runtime.onRequestHideAfterTileEdit = {
            hideOverlay(immediate = false)
        }
        runtime.onRequestShowForSetupPreview = {
            val wasHidden = !overlayHost.isShowing
            showOverlay(forcedTab = 1)
            wasHidden
        }
        runtime.onRequestHideAfterSetupPreview = {
            hideOverlay(immediate = false)
        }
        runtime.onServiceAttachedForSetupPreview()

        mappingBinder = MappingServiceBinder(applicationContext) {
            if (overlayHost.isShowing && !blankingHost.isBottomBlanked) {
                hideOverlay(immediate = false)
                true
            } else {
                false
            }
        }
        mappingBinder?.connect()
        runtime.overviewProxyBinder.bind()

        bootstrapPrivilegedState()
        startCollectors()
        registerDynamicReceivers()
        restoreOverlay = OverlayMemory.wasShowing(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val restore = restoreOverlay
        restoreOverlay = false
        when (PanelServiceAction.fromIntent(intent)) {
            PanelServiceAction.START, null -> {
                onForegroundStarted?.invoke(applicationContext)
                runtime.prefs.writeAsync {
                    runtime.bridge.initialize(runtime.replaceStockPreferred)
                }
                // The process died with the overlay up (an app update kills it without a hide): show it again.
                if (restore && !overlayHost.isShowing) showOverlay(forcedTab = null)
            }
            PanelServiceAction.TOGGLE_OVERLAY -> toggleOverlay()
            PanelServiceAction.SHOW_OVERLAY -> showOverlay(forcedTab = null)
            PanelServiceAction.SHOW_MODE -> showOverlay(forcedTab = 0)
            PanelServiceAction.SHOW_SETTINGS -> showOverlay(forcedTab = 1)
            PanelServiceAction.HIDE_OVERLAY -> hideOverlay(immediate = false)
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
            runtime.bridge.initialize(runtime.replaceStockPreferred)
            if (runtime.replaceStockPreferred) {
                runtime.bridge.setStockSuppressionActive(true)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::overlayHost.isInitialized) {
            overlayHost.onTrimMemory(level, shouldRestoreTouchLock = { isDualModeTouchLocked() })
        }
    }

    override fun onDestroy() {
        isRunning = false
        unregisterDynamicReceivers()
        recordingPollJob?.cancel()
        postWakeStockCheckJob?.cancel()

        if (::runtime.isInitialized) {
            runtime.prefs.writeAsync { runtime.bridge.watchExternalBrightness(null) }
            runtime.onRequestDismissOverlay = null
            runtime.onRequestReshowOverlay = null
            runtime.onRequestReserveScreenRecord = null
            runtime.onRequestStartScreenRecord = null
            runtime.onRequestStopScreenRecord = null
            runtime.onRequestDisplaysOff = null
            runtime.onRequestShowForTileEdit = null
            runtime.onRequestHideAfterTileEdit = null
            runtime.onRequestShowForSetupPreview = null
            runtime.onRequestHideAfterSetupPreview = null
            runtime.setTileEditMode(false)
            runtime.setSetupPreviewMode(false)
            runtime.telemetry.stop()
            runtime.refreshRate.unregister()
            runtime.overviewProxyBinder.unbind()
        }
        mappingBinder?.disconnect()
        mappingBinder = null

        if (::overlayHost.isInitialized) {
            overlayHost.hide(immediate = true, shouldRestoreTouchLock = { isDualModeTouchLocked() })
        }
        if (::blankingHost.isInitialized) {
            blankingHost.releaseAll()
        }
        Notices.detachPanel()
        if (::serviceScope.isInitialized) {
            serviceScope.cancel()
        }
        super.onDestroy()
    }

    // -------------------------------------------------------------------------
    // Overlay show / hide / toggle
    // -------------------------------------------------------------------------

    private fun toggleOverlay() {
        if (overlayHost.isShowing) {
            hideOverlay(immediate = false)
        } else {
            showOverlay(forcedTab = null)
        }
    }

    private fun showOverlay(forcedTab: Int?, immediate: Boolean = false) {
        // Explicit show wakes displays out of OLED-off mode first if active.
        if (blankingHost.isDisplaysOff) {
            blankingHost.setDisplaysOff(false)
        }
        // Explicit show wakes bottom screen first if blanked.
        if (runtime.controls.state.value.displayMode == DisplayMode.TOP_ONLY) {
            runtime.prefs.writeAsync {
                runtime.controls.setDisplayMode(DisplayMode.DUAL)
            }
        }
        runtime.prepareForOverlayOpen(forcedTab = forcedTab)
        overlayHost.show(
            blurPercent = runtime.overlayBlurPercent,
            backgroundTransparencyPercent = runtime.overlayTransparencyPercent,
            dualModeTouchLocked = isDualModeTouchLocked(),
            immediate = immediate,
        )
    }

    private fun hideOverlay(immediate: Boolean) {
        overlayHost.hide(
            immediate = immediate,
            shouldRestoreTouchLock = { isDualModeTouchLocked() },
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
        val nowElapsedMs = SystemClock.elapsedRealtime()
        if (runtime.replaceStockPreferred) {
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
                    stockDisabledAndActive = !runtime.replaceStockPreferred && active,
                )
            }
        }
    }

    private fun dispatchHardwareKeyEvent(
        keyActionDown: Boolean,
        isLongPress: Boolean,
        nowElapsedMs: Long,
        stockDisabledAndActive: Boolean,
    ) {
        if (blankingHost.isDisplaysOff) {
            if (keyActionDown) {
                wokeDisplaysOnButtonDown = true
                PanelEvents.record("AYN button", "press: wake the displays")
                blankingHost.setDisplaysOff(false)
            }
            return
        }
        if (wokeDisplaysOnButtonDown) {
            if (!keyActionDown) {
                wokeDisplaysOnButtonDown = false
            }
            return
        }
        val bottomBlanked = runtime.controls.state.value.displayMode == DisplayMode.TOP_ONLY

        val result = AynButtonMachine.onKeyEvent(
            state = buttonState,
            keyActionDown = keyActionDown,
            isLongPress = isLongPress,
            nowElapsedMs = nowElapsedMs,
            shortPressEnabled = runtime.hwShortPressEnabled,
            longPressEnabled = runtime.hwLongPressEnabled,
            bottomScreenBlanked = bottomBlanked,
            stockTakeoverDisabledAndStockActive = stockDisabledAndActive,
        )
        buttonState = result.nextState
        val gesture = if (isLongPress) "hold" else "press"

        when (result.action) {
            AynButtonAction.IGNORE, AynButtonAction.NO_OP -> Unit
            AynButtonAction.BLANK_BOTTOM_SCREEN -> {
                PanelEvents.record("AYN button", "$gesture: turn the bottom screen off")
                hideOverlay(immediate = true)
                runtime.prefs.writeAsync {
                    if (!runtime.controls.setDisplayMode(DisplayMode.TOP_ONLY)) {
                        runtime.emitToast("Couldn't turn off bottom screen")
                    }
                }
            }
            AynButtonAction.WAKE_BOTTOM_SCREEN -> {
                PanelEvents.record("AYN button", "$gesture: turn the bottom screen on")
                runtime.prefs.writeAsync {
                    if (!runtime.controls.setDisplayMode(DisplayMode.DUAL)) {
                        runtime.emitToast("Couldn't turn on bottom screen")
                    }
                }
            }
            AynButtonAction.TOGGLE_PANEL -> {
                PanelEvents.record("AYN button", "$gesture: ${if (overlayHost.isShowing) "close" else "open"} the panel")
                toggleOverlay()
                runtime.prefs.writeAsync {
                    runtime.controls.restoreImePinOnUnlock()
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Manual Screen Recording + 2 s poll & notification swap
    // -------------------------------------------------------------------------

    private fun startScreenRecord(targetMode: Int) {
        screenRecordCoordinator.start(targetMode)
    }

    private fun stopScreenRecord(reason: String) {
        screenRecordCoordinator.stop(reason)
    }

    private fun startRecordingPollLoop() {
        recordingPollJob?.cancel()
        recordingPollJob = serviceScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(RECORDING_POLL_INTERVAL_MS)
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
                            notice("Screen recording stopped unexpectedly")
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
                                when (state.lastStopReason) {
                                    STOP_REASON_LOW_STORAGE -> notice("Recording stopped: low storage")
                                    STOP_REASON_ERROR -> notice("Recording stopped: encoder error")
                                }
                            }
                            break
                        } else {
                            launch(Dispatchers.Main.immediate) {
                                runtime.updateRecordingState(state)
                                updateNotification(buildRecordingNotification(this@ThorPanelService, state))
                            }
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

    private fun bootstrapPrivilegedState() {
        runtime.prefs.writeAsync {
            val replaceStock = runtime.replaceStockPreferred && DirectBootOnboarding.isDone(applicationContext)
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
            }
            runtime.controls.refreshAll(includePrivilegedCast = false)
            runtime.refreshRate.refresh()
        }
    }

    private fun notice(text: String) = Notices.show(applicationContext, text)

    private fun startCollectors() {
        // Display mode -> apply top/bottom blanking overlays and detach overlay on Top only.
        serviceScope.launch {
            runtime.controls.state
                .map { it.displayMode }
                .distinctUntilChanged()
                .collect { mode ->
                    if (mode == DisplayMode.TOP_ONLY && overlayHost.isShowing) {
                        hideOverlay(immediate = true)
                    }
                    blankingHost.applyDisplayMode(mode) { failedMode ->
                        if (failedMode != DisplayMode.DUAL) {
                            runtime.prefs.writeAsync {
                                runtime.controls.setDisplayMode(DisplayMode.DUAL)
                                runtime.emitToast("Couldn't switch display mode")
                            }
                        }
                    }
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
            val replaceStock = runtime.replaceStockPreferred
            if (replaceStock) {
                runtime.bridge.setStockFrozenForBroadcast(frozen = false)
            }
            when (action) {
                Intent.ACTION_SCREEN_OFF -> {
                    runtime.prefs.writeAsync {
                        runtime.controls.saveAndClearImePinForLockOrShutdown()
                    }
                    screenRecordCoordinator.stopIfActiveOrPending("screen_off")
                }
                Intent.ACTION_SHUTDOWN, ACTION_REBOOT -> {
                    runtime.controls.saveAndClearImePinForLockOrShutdown()
                    screenRecordCoordinator.stopIfActiveOrPending("shutdown")
                }
            }
        }
    }

    private val lowPriorityScreenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (runtime.replaceStockPreferred) {
                runtime.bridge.setStockFrozenForBroadcast(frozen = true)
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
                    overlayHost.onScreenOff(shouldRestoreTouchLock = { isDualModeTouchLocked() })
                    blankingHost.onScreenOff()
                    runtime.prefs.writeAsync {
                        runtime.bridge.setInteractive(false)
                    }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    blankingHost.onScreenOn()
                    runtime.prefs.writeAsync {
                        runtime.bridge.setInteractive(true)
                        runtime.controls.restoreImePinOnUnlock()
                    }
                    schedulePostWakeStockCheck()
                }
                Intent.ACTION_CLOSE_SYSTEM_DIALOGS -> {
                    val reason = intent.getStringExtra(EXTRA_CLOSE_SYSTEM_DIALOGS_REASON)
                    if (reason == REASON_HOME_KEY && overlayHost.isShowing) {
                        hideOverlay(immediate = false)
                    }
                }
            }
        }
    }

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                if (!runtime.recordingState.value.recording) {
                    getSystemService(NotificationManager::class.java)
                        ?.notify(NOTIFICATION_ID, buildIdleNotification(this@ThorPanelService))
                }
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
            if (runtime.replaceStockPreferred) {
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

        val externalControlsFilter = IntentFilter().apply {
            addAction(ACTION_VOLUME_CHANGED)
            addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
        }
        registerReceiver(externalControlsReceiver, externalControlsFilter, Context.RECEIVER_NOT_EXPORTED)

        runCatching {
            val cr = contentResolver
            cr.registerContentObserver(chargingPowerLimitUri, false, systemSettingsObserver)
            cr.registerContentObserver(secondaryVolumeUri, false, systemSettingsObserver)
            cr.registerContentObserver(displayModeUri, false, systemSettingsObserver)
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
        runCatching { unregisterReceiver(externalControlsReceiver) }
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
        const val IDLE_NOTIFICATION_TITLE: String = "Voimathor running"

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
        const val ACTION_VOLUME_CHANGED: String = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_VOLUME_STREAM_TYPE: String = "android.media.EXTRA_VOLUME_STREAM_TYPE"

        const val EXTRA_KEY_ACTION_DOWN: String = "key_action_down"
        const val EXTRA_KEY_IS_LONG_PRESS: String = "key_isLongPress"
        const val EXTRA_ALT_IS_LONG_PRESS: String = "isLongPress"
        const val EXTRA_CLOSE_SYSTEM_DIALOGS_REASON: String = "reason"
        const val REASON_HOME_KEY: String = "homekey"

        const val STOP_REASON_LOW_STORAGE: String = "low_storage"
        const val STOP_REASON_ERROR: String = "error"
        const val RECORDING_POLL_INTERVAL_MS: Long = 2_000L
        const val POST_WAKE_STOCK_CHECK_DELAY_MS: Long = 500L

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
                .build()
        }

        fun buildRecordingNotification(context: Context, state: ScreenRecordState): Notification {
            val screenLabel = when (state.targetMode) {
                ScreenRecordState.RECORD_TARGET_TOP -> "Recording top screen"
                ScreenRecordState.RECORD_TARGET_BOTTOM -> "Recording bottom screen"
                ScreenRecordState.RECORD_TARGET_BOTH -> "Recording both screens"
                else -> "Recording screen"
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
                .setContentTitle("Screen Recording")
                .setContentText(screenLabel)
                .setOngoing(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - state.elapsedMs.coerceAtLeast(0L))
                .addAction(0, "Stop Recording", stopPendingIntent)
                .build()
        }
    }
}
