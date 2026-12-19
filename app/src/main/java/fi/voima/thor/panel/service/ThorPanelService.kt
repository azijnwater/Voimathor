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
import android.hardware.display.DisplayManager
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
    private var postWakeStockCheckJob: Job? = null

    /** Set at create when the overlay was up as the process died; the first START shows it again. */
    private var restoreOverlay = false
    private var receiversRegistered: Boolean = false
    private var displayListenerRegistered: Boolean = false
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

    private val brightnessDisplayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Thor.TOP_DISPLAY || displayId == Thor.BOTTOM_DISPLAY) {
                runtime.prefs.writeAsync {
                    runtime.controls.onExternalDisplayBrightnessChanged(displayId)
                }
            }
        }
    }

    private val systemSettingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            when (uri) {
                chargingPowerLimitUri -> runtime.prefs.writeAsync {
                    runtime.controls.onExternalChargingPowerLimitChanged()
                }
                secondaryVolumeUri -> runtime.prefs.writeAsync {
                    runtime.controls.onExternalVolumeChanged()
                }
                displayModeUri -> runtime.prefs.writeAsync {
                    val before = runtime.controls.state.value.displayMode
                    runtime.controls.refreshAll()
                    val after = runtime.controls.state.value.displayMode
                    if (after != before) {
                        PanelEvents.record("Display mode", "${ThorSystemControls.displayModeName(after)}, changed outside the panel")
                    }
                }
            }
        }
    }

    private val externalControlsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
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
                    runtime.controls.refreshAll()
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
        )

        runtime.onRequestDismissOverlay = { immediate ->
            hideOverlay(immediate = immediate)
        }
        runtime.onRequestReshowOverlay = { tab ->
            showOverlay(forcedTab = tab, immediate = true)
        }
        runtime.onRequestStartScreenRecord = { targetMode ->
            startScreenRecord(targetMode)
        }
        runtime.onRequestStopScreenRecord = {
            stopScreenRecord("user")
        }
        runtime.onRequestDisplaysOff = { off ->
            blankingHost.setDisplaysOff(off)
            if (off) {
                hideOverlay(immediate = true)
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
            runtime.onRequestDismissOverlay = null
            runtime.onRequestReshowOverlay = null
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
        if (!keyActionDown && wokeDisplaysOnButtonDown) {
            wokeDisplaysOnButtonDown = false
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
                    runtime.controls.setDisplayMode(DisplayMode.TOP_ONLY)
                }
            }
            AynButtonAction.WAKE_BOTTOM_SCREEN -> {
                PanelEvents.record("AYN button", "$gesture: turn the bottom screen on")
                runtime.prefs.writeAsync {
                    runtime.controls.setDisplayMode(DisplayMode.DUAL)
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
        runtime.prefs.writeAsync {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            if (!moviesDir.exists()) moviesDir.mkdirs()
            val outPath = File(moviesDir, "Voimathor_${stamp}.mp4").absolutePath

            val started = runtime.bridge.startScreenRecord(
                targetMode = targetMode,
                internalAudio = runtime.recordInternalAudio,
                micAudio = runtime.recordMicrophone,
                fps = runtime.recordFps,
                outputPath = outPath,
            )
            if (started != null && started.first) {
                val state = started.second
                serviceScope.launch {
                    runtime.updateRecordingState(state)
                    updateNotification(buildRecordingNotification(this@ThorPanelService, state))
                    startRecordingPollLoop()
                }
            } else {
                runtime.emitToast("Could not start screen recording")
            }
        }
    }

    private fun stopScreenRecord(reason: String) {
        recordingPollJob?.cancel()
        recordingPollJob = null
        runtime.prefs.writeAsync {
            val state = runtime.bridge.stopScreenRecord(reason)
            val completedPath = state?.outputPath ?: runtime.recordingState.value.outputPath
            if (!completedPath.isNullOrBlank() && File(completedPath).exists()) {
                runCatching {
                    MediaScannerConnection.scanFile(
                        applicationContext,
                        arrayOf(completedPath),
                        arrayOf("video/mp4"),
                        null,
                    )
                }
            }
            serviceScope.launch {
                runtime.updateRecordingState(ScreenRecordState(recording = false))
                updateNotification(buildIdleNotification(this@ThorPanelService))
            }
        }
    }

    private fun startRecordingPollLoop() {
        recordingPollJob?.cancel()
        recordingPollJob = serviceScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(RECORDING_POLL_INTERVAL_MS)
                val state = runtime.bridge.getScreenRecordState() ?: continue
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
                        runtime.updateRecordingState(state)
                        updateNotification(buildIdleNotification(this@ThorPanelService))
                        if (state.lastStopReason == STOP_REASON_LOW_STORAGE) {
                            notice("Recording stopped: low storage")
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
            runtime.controls.refreshAll()
            runtime.refreshRate.refresh()
        }
    }

    private fun notice(text: String) = Notices.show(applicationContext, text)

    private fun startCollectors() {
        // Display mode -> apply top/bottom blanking overlays.
        serviceScope.launch {
            runtime.controls.state
                .map { it.displayMode }
                .distinctUntilChanged()
                .collect { mode ->
                    blankingHost.applyDisplayMode(mode)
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
                    if (runtime.recordingState.value.recording) {
                        stopScreenRecord("screen_off")
                    }
                }
                Intent.ACTION_SHUTDOWN, ACTION_REBOOT -> {
                    runtime.controls.saveAndClearImePinForLockOrShutdown()
                    if (runtime.recordingState.value.recording) {
                        stopScreenRecord("shutdown")
                    }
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

        getSystemService(DisplayManager::class.java)?.let { dm ->
            ThorSystemControls.registerBrightnessDisplayListener(dm, brightnessDisplayListener, mainHandler)
            displayListenerRegistered = true
        }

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
        if (displayListenerRegistered) {
            displayListenerRegistered = false
            runCatching {
                getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(brightnessDisplayListener)
            }
        }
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
