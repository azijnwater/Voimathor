package fi.voima.thor.panel.service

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
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import fi.voima.thor.R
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
import fi.voima.thor.panel.overlay.PanelToastHost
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
 * - Routes host delegate toast streams ([ReplayPanelContract], [HostTilesContract],
 *   [LightsPanelContract]) and panel action feedback to [PanelToastHost].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThorPanelService : Service() {

    private lateinit var serviceScope: CoroutineScope
    private lateinit var runtime: PanelRuntime
    private lateinit var overlayHost: PanelOverlayHost
    private lateinit var blankingHost: ScreenBlankingHost
    private lateinit var toastHost: PanelToastHost
    private var mappingBinder: MappingServiceBinder? = null

    private var buttonState: AynButtonState = AynButtonState()
    private var recordingPollJob: Job? = null
    private var postWakeStockCheckJob: Job? = null
    private var receiversRegistered: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true

        ensureNotificationChannel(this)
        startForeground(NOTIFICATION_ID, buildIdleNotification(this))
        onForegroundStarted?.invoke(applicationContext)

        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        runtime = PanelRuntime.get(applicationContext)

        blankingHost = ScreenBlankingHost(applicationContext, runtime.bridge)
        toastHost = PanelToastHost(
            context = applicationContext,
            bridge = runtime.bridge,
            isBottomBlanked = {
                blankingHost.isBottomBlanked ||
                    runtime.controls.state.value.displayMode == DisplayMode.TOP_ONLY
            },
        )
        overlayHost = PanelOverlayHost(
            context = applicationContext,
            bridge = runtime.bridge,
            uiState = runtime.uiState,
            callbacks = runtime.callbacks,
            onVisibilityChanged = { visible ->
                runtime.onOverlayVisibilityChanged(visible)
            },
        )

        runtime.onRequestDismissOverlay = { immediate ->
            hideOverlay(immediate = immediate)
        }
        runtime.onRequestStartScreenRecord = { targetMode ->
            startScreenRecord(targetMode)
        }
        runtime.onRequestStopScreenRecord = {
            stopScreenRecord("user")
        }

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (PanelServiceAction.fromIntent(intent)) {
            PanelServiceAction.START, null -> {
                runtime.prefs.writeAsync {
                    runtime.bridge.initialize(runtime.replaceStockPreferred)
                }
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
            overlayHost.onTrimMemory(level, shouldRestoreTouchLock = isDualModeTouchLocked())
        }
    }

    override fun onDestroy() {
        isRunning = false
        unregisterDynamicReceivers()
        recordingPollJob?.cancel()
        postWakeStockCheckJob?.cancel()

        if (::runtime.isInitialized) {
            runtime.onRequestDismissOverlay = null
            runtime.onRequestStartScreenRecord = null
            runtime.onRequestStopScreenRecord = null
            runtime.telemetry.stop()
            runtime.refreshRate.unregister()
            runtime.overviewProxyBinder.unbind()
        }
        mappingBinder?.disconnect()
        mappingBinder = null

        if (::overlayHost.isInitialized) {
            overlayHost.hide(immediate = true, shouldRestoreTouchLock = isDualModeTouchLocked())
        }
        if (::blankingHost.isInitialized) {
            blankingHost.releaseAll()
        }
        if (::toastHost.isInitialized) {
            toastHost.dismiss()
        }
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

    private fun showOverlay(forcedTab: Int?) {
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
            immediate = false,
        )
    }

    private fun hideOverlay(immediate: Boolean) {
        overlayHost.hide(
            immediate = immediate,
            shouldRestoreTouchLock = isDualModeTouchLocked(),
        )
    }

    private fun isDualModeTouchLocked(): Boolean {
        val ctrl = runtime.controls.state.value
        return ctrl.displayMode == DisplayMode.DUAL && ctrl.touchLock
    }

    // -------------------------------------------------------------------------
    // Hardware AYN button handling
    // -------------------------------------------------------------------------

    private fun handleHardwareKeyEvent(keyActionDown: Boolean, isLongPress: Boolean) {
        val replaceStock = runtime.replaceStockPreferred
        val stockDisabledAndActive = !replaceStock && runtime.bridge.isStockAssistantActive()
        val bottomBlanked = runtime.controls.state.value.displayMode == DisplayMode.TOP_ONLY

        val result = AynButtonMachine.onKeyEvent(
            state = buttonState,
            keyActionDown = keyActionDown,
            isLongPress = isLongPress,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            shortPressEnabled = runtime.hwShortPressEnabled,
            longPressEnabled = runtime.hwLongPressEnabled,
            bottomScreenBlanked = bottomBlanked,
            stockTakeoverDisabledAndStockActive = stockDisabledAndActive,
        )
        buttonState = result.nextState

        when (result.action) {
            AynButtonAction.IGNORE, AynButtonAction.NO_OP -> Unit
            AynButtonAction.BLANK_BOTTOM_SCREEN -> {
                hideOverlay(immediate = true)
                runtime.prefs.writeAsync {
                    runtime.controls.setDisplayMode(DisplayMode.TOP_ONLY)
                }
            }
            AynButtonAction.WAKE_BOTTOM_SCREEN -> {
                runtime.prefs.writeAsync {
                    runtime.controls.setDisplayMode(DisplayMode.DUAL)
                }
            }
            AynButtonAction.TOGGLE_PANEL -> {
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
                            toastHost.show("Recording stopped: low storage")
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
            val replaceStock = runtime.replaceStockPreferred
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
            runtime.prefs.revision.collect {
                if (overlayHost.isShowing) {
                    overlayHost.updateBackdropBlur(
                        blurPercent = runtime.overlayBlurPercent,
                        backgroundTransparencyPercent = runtime.overlayTransparencyPercent,
                    )
                }
            }
        }

        // Internal panel action toasts.
        serviceScope.launch {
            runtime.toasts.collect { msg -> toastHost.show(msg) }
        }

        // Host delegate toast streams (Replay, HostTiles, Lights).
        serviceScope.launch {
            ReplayPanelContract.delegateFlow
                .flatMapLatest { it?.messages ?: emptyFlow() }
                .collect { msg -> toastHost.show(msg) }
        }
        serviceScope.launch {
            HostTilesContract.delegateFlow
                .flatMapLatest { it?.messages ?: emptyFlow() }
                .collect { msg -> toastHost.show(msg) }
        }
        serviceScope.launch {
            LightsPanelContract.delegateFlow
                .flatMapLatest { it?.messages ?: emptyFlow() }
                .collect { msg -> toastHost.show(msg) }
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
                    overlayHost.onScreenOff(shouldRestoreTouchLock = isDualModeTouchLocked())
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

        receiversRegistered = true
    }

    private fun unregisterDynamicReceivers() {
        if (!receiversRegistered) return
        receiversRegistered = false
        runCatching { unregisterReceiver(highPriorityScreenReceiver) }
        runCatching { unregisterReceiver(lowPriorityScreenReceiver) }
        runCatching { unregisterReceiver(systemEventsReceiver) }
        runCatching { unregisterReceiver(userUnlockedReceiver) }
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
            val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
            }
            val contentIntent = launchIntent?.let {
                PendingIntent.getActivity(
                    context,
                    0,
                    it,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.panel_ic_dual_screen_display)
                .setContentTitle(IDLE_NOTIFICATION_TITLE)
                .setOngoing(true)
                .setSilent(true)
                .apply {
                    if (contentIntent != null) setContentIntent(contentIntent)
                }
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
