package fi.voima.thor.panel.root

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSession
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceControl
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.panel.controls.DisplayBrightnessInfo
import fi.voima.thor.panel.controls.ScreenCastInfo
import fi.voima.thor.panel.media.MediaOutput
import fi.voima.thor.panel.media.MediaOutputs
import fi.voima.thor.panel.media.RemoteRoutes
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * In-app client for the on-demand UID 0 Java worker ([PanelWorkerMain]).
 *
 * Launches the worker via `RootClient` (`PServerBinder`), receives its `IBinder` from
 * [PanelBinderProvider], verifies protocol version, links to death, and exposes typed RPCs.
 */
class PanelWorkerClient(
    private val context: Context,
    private val root: RootClient = RootClient.shared,
) {
    private val clientToken = Binder()
    private val spawnLock = Any()
    /** The screens that are off now, by their transaction, and whether the worker shows its own cover there. */
    private val covered = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
    @Volatile private var displayWakeCallbackBinder: Binder? = null
    @Volatile private var lastSpawnElapsedMs: Long = 0L
    @Volatile private var screenOn = true
    @Volatile private var brightnessListener: ((Int) -> Unit)? = null
    /** The worker ended while the screen is on, or none came for the brightness as the screen went on. With the screen off it may end. */
    @Volatile var onEnded: (() -> Unit)? = null
    /** The panel shows game fps. A worker that starts meanwhile is told, whoever started it. */
    @Volatile private var fpsWanted = false
    /** How often [getGameFps] may still start a worker, so one that never comes up is not tried for as long as the panel is open. */
    private val fpsStartsLeft = AtomicInteger(0)
    private val startsLeft = AtomicInteger(0)
    private val brightnessCallback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == WorkerProtocol.TX_ON_BRIGHTNESS_CHANGED) {
                data.enforceInterface(WorkerProtocol.BRIGHTNESS_CALLBACK_DESCRIPTOR)
                val displayId = data.readInt()
                brightnessListener?.invoke(displayId)
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    val isConnected: Boolean
        get() = activeBinder.get()?.isBinderAlive == true

    /**
     * Returns the live, registered worker binder, spawning a worker if needed. Only a binder that passed
     * [verifyAndRegister] is ever published to [activeBinder], so every caller's worker has this client's
     * death link and exits with it. Concurrent callers wait for the one spawn in progress.
     */
    fun ensureConnected(): IBinder? {
        activeBinder.get()?.takeIf { it.isBinderAlive }?.let { return it }
        synchronized(spawnLock) {
            val existing = activeBinder.get()
            if (existing != null && existing.isBinderAlive) return existing
            activeBinder.compareAndSet(existing, null)

            val now = SystemClock.elapsedRealtime()
            if (now - lastSpawnElapsedMs < SPAWN_COOLDOWN_MS) return null
            lastSpawnElapsedMs = now
            return spawnAndRegister()
        }
    }

    private fun spawnAndRegister(): IBinder? {
        val latch = CountDownLatch(1)
        pendingBinder.set(null)
        pendingLatch.set(latch)
        try {
            val apkPath = context.applicationInfo.sourceDir
            val deDir = context.createDeviceProtectedStorageContext().filesDir
            val script = buildLaunchScript(apkPath)
            val launchRes = root.runScript(deDir, LAUNCHER_SCRIPT_NAME, script)
            if (launchRes.isFailure) {
                Log.w(TAG, "Failed to launch Java worker", launchRes.exceptionOrNull())
                return null
            }
            latch.await(SPAWN_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val binder = pendingBinder.getAndSet(null)?.takeIf { it.isBinderAlive } ?: return null
            if (!verifyAndRegister(binder)) {
                shutdownBinder(binder)
                return null
            }
            activeBinder.set(binder)
            if (brightnessListener != null && screenOn) sendBrightnessCallback(binder, brightnessCallback)
            if (fpsWanted) sendFpsTracking(binder, true)
            displayWakeCallbackBinder?.let { sendDisplayWake(binder, it) }
            covered.forEach { (screen, showCoverWindow) -> sendCovered(binder, screen, true, showCoverWindow) }
            return binder
        } finally {
            pendingLatch.set(null)
            // A binder that arrived after the wait gave up is never used; tell that worker to exit.
            pendingBinder.getAndSet(null)?.let { shutdownBinder(it) }
        }
    }

    private fun verifyAndRegister(binder: IBinder): Boolean {
        val version = transact(binder, WorkerProtocol.TX_PING, {}, { reply ->
            reply.readInt()
        }) ?: return false
        if (version != WorkerProtocol.PROTOCOL_VERSION) {
            Log.w(TAG, "Worker protocol mismatch: $version")
            return false
        }
        val linked = runCatching {
            binder.linkToDeath({
                activeBinder.compareAndSet(binder, null)
                if (screenOn) onEnded?.invoke()
                restartIfNeeded()
            }, 0)
        }.isSuccess
        if (!linked) return false
        return transact(binder, WorkerProtocol.TX_REGISTER_CLIENT, { data ->
            data.writeStrongBinder(clientToken)
        }, { reply ->
            reply.readInt() != 0
        }) == true
    }

    private fun shutdownBinder(binder: IBinder) {
        transact(binder, WorkerProtocol.TX_SHUTDOWN, {}, {})
    }

    fun setInteractive(interactive: Boolean): Boolean {
        val wakes = interactive && !screenOn
        screenOn = interactive
        val binder = activeBinder.get()?.takeIf { it.isBinderAlive }
        val sent = binder != null && transact(binder, WorkerProtocol.TX_SET_INTERACTIVE, { data ->
            data.writeInt(if (interactive) 1 else 0)
        }, { true }) == true
        val waited = wakes && brightnessListener != null && onEnded != null && waitUntilAStartIsAllowed()
        if (interactive && brightnessListener != null && !registerBrightnessCallback()) onEnded?.invoke()
        // Nobody told about a screen that was turned up during the wait.
        else if (waited) listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY).forEach { brightnessListener?.invoke(it) }
        return sent
    }

    /** The second of two quick wakes comes too soon for another start, which [onEnded] would take for a worker that is gone. True if it had to wait. */
    private fun waitUntilAStartIsAllowed(): Boolean {
        val left = lastSpawnElapsedMs + SPAWN_COOLDOWN_MS - SystemClock.elapsedRealtime()
        if (isConnected || left <= 0) return false
        SystemClock.sleep(minOf(left, SPAWN_COOLDOWN_MS))
        return true
    }

    /**
     * Reports brightness changes on the Thor's two screens, whoever made them, to [listener] on a binder
     * thread; `null` stops. Only active while [listener] is set (while the panel is open or Extra Dim is on);
     * passing `null` unpins the worker without spawning one.
     */
    fun watchBrightness(listener: ((Int) -> Unit)?): Boolean {
        brightnessListener = listener
        if (listener == null) {
            val binder = activeBinder.get()?.takeIf { it.isBinderAlive } ?: return true
            return sendBrightnessCallback(binder, null)
        }
        return !screenOn || registerBrightnessCallback()
    }

    private fun registerBrightnessCallback(): Boolean {
        val existing = activeBinder.get()?.takeIf { it.isBinderAlive }
        if (existing != null) return sendBrightnessCallback(existing, brightnessCallback)
        return ensureConnected() != null
    }

    private fun sendBrightnessCallback(binder: IBinder, callback: IBinder?): Boolean =
        transact(binder, WorkerProtocol.TX_SET_BRIGHTNESS_CALLBACK, { data ->
            data.writeStrongBinder(callback)
        }, { reply ->
            reply.readInt() != 0
        }) == true

    fun shutdown() {
        // Ended on purpose, so nothing is left to start another one for.
        displayWakeCallbackBinder = null
        covered.clear()
        val binder = activeBinder.getAndSet(null) ?: return
        shutdownBinder(binder)
    }

    fun setBrightness(displayId: Int, brightness: Float, temporary: Boolean): Boolean {
        val binder = ensureConnected() ?: return false
        return transact(binder, WorkerProtocol.TX_SET_BRIGHTNESS, { data ->
            data.writeInt(displayId)
            data.writeFloat(brightness)
            data.writeInt(if (temporary) 1 else 0)
        }, { reply ->
            reply.readInt() != 0
        }) == true
    }

    fun getBrightness(displayId: Int): DisplayBrightnessInfo? {
        val binder = ensureConnected() ?: return null
        return transact(binder, WorkerProtocol.TX_GET_BRIGHTNESS, { data ->
            data.writeInt(displayId)
        }, { reply ->
            if (reply.readInt() == 0) null
            else {
                val arr = reply.createFloatArray()
                if (arr != null && arr.size >= 4) {
                    DisplayBrightnessInfo(arr[0], arr[1], arr[2], arr[3])
                } else null
            }
        })
    }

    fun getPinScreenMode(): Int {
        val binder = ensureConnected() ?: return -1
        return transact(binder, WorkerProtocol.TX_GET_PIN_SCREEN_MODE, {}, { it.readInt() }) ?: -1
    }

    fun setPinScreenMode(mode: Int): Boolean {
        val binder = ensureConnected() ?: return false
        return transact(binder, WorkerProtocol.TX_SET_PIN_SCREEN_MODE, { it.writeInt(mode) }, { it.readInt() != 0 }) == true
    }

    fun setTopScreenBlanked(blank: Boolean, showCoverWindow: Boolean): Boolean =
        setCovered(WorkerProtocol.TX_SET_TOP_SCREEN_BLANKED, blank, showCoverWindow)

    fun setBottomScreenBlanked(blank: Boolean, showCoverWindow: Boolean): Boolean =
        setCovered(WorkerProtocol.TX_SET_BOTTOM_SCREEN_BLANKED, blank, showCoverWindow)

    /** [screen] is the transaction for one of the two screens. The next worker covers it as well until it is uncovered. */
    private fun setCovered(screen: Int, blank: Boolean, showCoverWindow: Boolean): Boolean {
        if (blank) {
            covered[screen] = showCoverWindow
            startsLeft.set(MAX_NEEDED_STARTS)
        } else {
            covered.remove(screen)
            // Without a worker there is no cover either, so none is started just to hear that.
            if (!isConnected) return true
        }
        val binder = ensureConnected()
        if (binder == null) {
            restartIfNeeded()
            return false
        }
        return sendCovered(binder, screen, blank, showCoverWindow)
    }

    private fun sendCovered(binder: IBinder, screen: Int, blank: Boolean, showCoverWindow: Boolean): Boolean =
        transact(binder, screen, { data ->
            data.writeInt(if (blank) 1 else 0)
            data.writeInt(if (showCoverWindow) 1 else 0)
        }, { it.readInt() != 0 }) == true

    /**
     * Sends the IWindowSession transaction [code] with [data] to [sessionBinder] as root, copying the live parcels both
     * ways (they hold Binders and fds). The root helper does it when it answers, and else the worker, which this starts and
     * waits for. True when it was delivered and [reply] holds the session's reply, false when the worker refused it, null
     * when no worker could be reached.
     *
     * With [workerNext] the window needs the worker before its first frame, so it goes there straight away.
     */
    fun relayWindowSessionTransact(
        sessionBinder: IBinder,
        code: Int,
        data: Parcel,
        reply: Parcel?,
        flags: Int,
        workerNext: Boolean = false,
    ): Boolean? {
        val helper = if (workerNext) null else HelperRelay.answering()
        if (helper != null) {
            if (WindowSessionRelay.send(helper, sessionBinder, code, data, reply, flags) == true) return true
            if (!helper.isBinderAlive) HelperRelay.drop(helper)
        }
        val binder = ensureConnected() ?: return null
        return WindowSessionRelay.send(binder, sessionBinder, code, data, reply, flags)
            .also { if (it == null && !binder.isBinderAlive) activeBinder.compareAndSet(binder, null) }
    }

    /** Leaves [surface] out of screenshots and the replay mirror; it still shows on its own screen. */
    fun skipScreenshot(surface: SurfaceControl): Boolean {
        val binder = ensureConnected() ?: return false
        return transact(binder, WorkerProtocol.TX_SKIP_SCREENSHOT, { it.writeTypedObject(surface, 0) }, { it.readInt() != 0 }) == true
    }

    /** Non-blocking variant for UI/relayout threads: applies immediately only when a worker binder is already live. */
    fun skipScreenshotIfConnected(surface: SurfaceControl): Boolean? {
        val binder = activeBinder.get()?.takeIf { it.isBinderAlive } ?: return null
        return transact(binder, WorkerProtocol.TX_SKIP_SCREENSHOT, { it.writeTypedObject(surface, 0) }, { it.readInt() != 0 }) == true
    }

    fun swapDisplayTasks(stay: Set<String>): Int {
        val binder = ensureConnected() ?: return -1
        return transact(binder, WorkerProtocol.TX_SWAP_DISPLAY_TASKS, { it.writeStringArray(stay.toTypedArray()) }, { it.readInt() }) ?: -1
    }

    /** 1 when the top screen's app got the focus, 0 when it had it already, -1 when that failed. */
    fun focusTopScreen(): Int {
        val binder = ensureConnected() ?: return -1
        return transact(binder, WorkerProtocol.TX_FOCUS_TOP_SCREEN, {}, { it.readInt() }) ?: -1
    }

    /** The binder of the running service [component] that others bound with [action]; null while it doesn't run. */
    fun runningService(action: String, component: ComponentName): IBinder? {
        val binder = ensureConnected() ?: return null
        return transact(binder, WorkerProtocol.TX_RUNNING_SERVICE, { data ->
            data.writeString(action)
            data.writeString(component.flattenToString())
        }, { it.readStrongBinder() })
    }

    /** Whether [recentTasks] can ask a root process that runs already. */
    val recentTasksReady: Boolean get() = HelperRelay.live != null || isConnected

    /** Whether the persistent root helper is live (required for token-scoped StatusBar disable flags and evdev fds). */
    val helperReady: Boolean get() = HelperRelay.live != null
    val helper: Any? get() = HelperRelay.live

    /**
     * One request of the recent apps screen, to the root helper when it runs and else to the worker. Null when neither answered.
     * It can wait on Android for good, so call it on a thread that may be left behind.
     */
    fun <T : Any> recentTasks(
        op: Int,
        task: Int = -1,
        display: Int = -1,
        helperOnly: Boolean = false,
        extra: ((Parcel) -> Unit)? = null,
        read: (Parcel) -> T?,
    ): T? {
        // A new helper takes the place of one that is gone, and a request that was carried out can be sent again.
        val targets = if (helperOnly) listOf({ HelperRelay.live }) else listOf({ HelperRelay.live }, ::ensureConnected)
        for (root in targets) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(WorkerProtocol.DESCRIPTOR)
                data.writeInt(op)
                data.writeInt(task)
                data.writeInt(display)
                extra?.invoke(data)
                if (root()?.transact(WorkerProtocol.TX_RECENT_TASKS, data, reply, 0) != true) continue
                reply.readException()
                return read(reply)
            } catch (t: Exception) {
                Log.w(TAG, "Recent apps request $op failed", t)
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
        return null
    }

    fun clearAllRecentTasks(): Int {
        val binder = ensureConnected() ?: return -1
        return transact(binder, WorkerProtocol.TX_CLEAR_ALL_RECENT_TASKS, {}, { it.readInt() }) ?: -1
    }

    /** How many apps were closed, -1 when that failed. */
    fun closeBackgroundApps(): Int {
        val binder = ensureConnected() ?: return -1
        return transact(binder, WorkerProtocol.TX_CLOSE_BACKGROUND_APPS, {}, { it.readInt() }) ?: -1
    }

    fun setFpsTrackingActive(active: Boolean): Boolean {
        fpsWanted = active
        fpsStartsLeft.set(if (active) MAX_FPS_STARTS else 0)
        val existing = activeBinder.get()?.takeIf { it.isBinderAlive }
        if (existing != null) return sendFpsTracking(existing, active)
        return active && ensureConnected() != null
    }

    private fun sendFpsTracking(binder: IBinder, active: Boolean): Boolean =
        transact(binder, WorkerProtocol.TX_SET_FPS_TRACKING_ACTIVE, {
            it.writeInt(if (active) 1 else 0)
        }, { it.readInt() != 0 }) == true

    fun getGameFps(): Float? {
        val binder = activeBinder.get()?.takeIf { it.isBinderAlive } ?: startForFps() ?: return null
        return transact(binder, WorkerProtocol.TX_GET_GAME_FPS, {}, { it.readFloat() })
    }

    private fun startForFps(): IBinder? {
        if (!fpsWanted || SystemClock.elapsedRealtime() - lastSpawnElapsedMs < SPAWN_COOLDOWN_MS) return null
        if (fpsStartsLeft.getAndUpdate { maxOf(0, it - 1) } == 0) return null
        return ensureConnected()
    }

    fun getSurfaceFlingerFlips(connectIfNeeded: Boolean = false): Long? {
        val binder = if (connectIfNeeded) ensureConnected() else activeBinder.get()?.takeIf { it.isBinderAlive }
        if (binder == null) return null
        val flips = transact(binder, WorkerProtocol.TX_GET_SF_FLIPS, {}, { it.readLong() }) ?: return null
        return flips.takeIf { it >= 0L }
    }

    fun putSetting(namespace: String, key: String, value: String): Boolean {
        if (!WatchdogPolicy.isValidSettingNamespace(namespace) || !WatchdogPolicy.isValidSettingKey(key)) {
            return false
        }
        val binder = activeBinder.get()?.takeIf { it.isBinderAlive } ?: return false
        return transact(binder, WorkerProtocol.TX_PUT_SETTING, { data ->
            data.writeString(namespace)
            data.writeString(key)
            data.writeString(value)
        }, { reply ->
            reply.readInt() != 0
        }) == true
    }

    /** Has the worker take the pixels and keep them under [id] until [saveScreenshot], which has to follow. */
    fun takeScreenshot(id: Int, targetMode: Int): Boolean {
        val binder = ensureConnected() ?: return false
        return transact(binder, WorkerProtocol.TX_CAPTURE_SCREENSHOT, { data ->
            data.writeInt(id)
            data.writeInt(targetMode)
        }, { it.readInt() != 0 }) == true
    }

    /** Has the worker write PNGs into files the app opened; see [WorkerProtocol.TX_SAVE_SCREENSHOT]. */
    fun saveScreenshot(
        id: Int,
        top: ParcelFileDescriptor?,
        bottom: ParcelFileDescriptor?,
        both: ParcelFileDescriptor?,
    ): ShotAnswer {
        // A worker that starts now doesn't have the pixels.
        val binder = activeBinder.get()?.takeIf { it.isBinderAlive } ?: return ShotAnswer(false, null)
        return transact(binder, WorkerProtocol.TX_SAVE_SCREENSHOT, { data ->
            data.writeInt(id)
            for (f in listOf(top, bottom, both)) {
                data.writeInt(if (f != null) 1 else 0)
                if (f != null) data.writeFileDescriptor(f.fileDescriptor)
            }
        }, { reply ->
            ShotAnswer(
                saved = reply.readInt() != 0,
                recording = when (reply.readInt()) {
                    WorkerProtocol.RECORDING_YES -> true
                    WorkerProtocol.RECORDING_NO -> false
                    else -> null
                },
            )
        }) ?: ShotAnswer(false, null)
    }

    fun getScreenCastState(): ScreenCastInfo? {
        val binder = ensureConnected() ?: return null
        return transact(binder, WorkerProtocol.TX_GET_SCREEN_CAST_STATE, {}, { reply ->
            ScreenCastInfo(
                active = reply.readInt() != 0,
                connecting = reply.readInt() != 0,
                deviceName = reply.readString(),
            )
        })
    }

    fun disconnectScreenCast(): Boolean {
        val binder = ensureConnected() ?: return false
        return transact(binder, WorkerProtocol.TX_DISCONNECT_SCREEN_CAST, {}, { it.readInt() != 0 }) == true
    }

    fun remoteRoutes(player: String, session: MediaSession.Token?, target: String?): RemoteRoutes? {
        val binder = ensureConnected() ?: return null
        return transact(binder, WorkerProtocol.TX_REMOTE_ROUTES, {
            it.writeString(player)
            it.writeTypedObject(session, 0)
            it.writeString(target)
        }, { reply ->
            val name = reply.readString()
            RemoteRoutes(name, buildMap {
                repeat(reply.readInt()) { put(reply.readString().orEmpty(), reply.readString().orEmpty()) }
            })
        })
    }

    fun mediaOutputs(select: Int?): MediaOutputs? {
        val binder = ensureConnected() ?: return null
        return transact(binder, WorkerProtocol.TX_MEDIA_OUTPUTS, { it.writeInt(select ?: 0) }, { reply ->
            val available = reply.readBoolean()
            val manual = reply.readBoolean()
            val devices = List(reply.readInt()) {
                MediaOutput(reply.readInt(), reply.readString().orEmpty(), MediaOutput.Kind.entries[reply.readInt()],
                    reply.readBoolean(), reply.readInt().takeIf { it >= 0 })
            }
            MediaOutputs(devices, manual, available)
        })
    }

    fun isMicrophoneMuted(): Boolean? {
        val binder = ensureConnected() ?: return null
        val raw = transact(binder, WorkerProtocol.TX_GET_MIC_MUTED, {}, { it.readInt() }) ?: return null
        return when (raw) {
            1 -> true
            0 -> false
            else -> null
        }
    }

    fun setMicrophoneMuted(muted: Boolean): Boolean {
        val binder = ensureConnected() ?: return false
        return transact(binder, WorkerProtocol.TX_SET_MIC_MUTED, { data ->
            data.writeInt(if (muted) 1 else 0)
        }, { it.readInt() != 0 }) == true
    }

    fun startScreenRecord(
        targetMode: Int,
        internalAudio: Boolean,
        micAudio: Boolean,
        fps: Int,
        outputPath: String,
    ): Pair<Boolean, ScreenRecordState>? {
        val binder = ensureConnected() ?: return null
        return transact(binder, WorkerProtocol.TX_START_SCREEN_RECORD, { data ->
            data.writeInt(targetMode)
            data.writeInt(if (internalAudio) 1 else 0)
            data.writeInt(if (micAudio) 1 else 0)
            data.writeInt(fps)
            data.writeString(outputPath)
        }, { reply ->
            val started = reply.readInt() != 0
            started to readRecordState(reply)
        })
    }

    fun stopScreenRecord(reason: String = "user"): ScreenRecordState? =
        (stopScreenRecordResult(reason) as? ScreenRecordQueryResult.Ok)?.state

    fun stopScreenRecordResult(reason: String = "user"): ScreenRecordQueryResult {
        val binder = activeBinder.get()?.takeIf { it.isBinderAlive }
            ?: return ScreenRecordQueryResult.WorkerDead
        val state = transact(binder, WorkerProtocol.TX_STOP_SCREEN_RECORD, { data ->
            data.writeString(reason)
        }, ::readRecordState)
        return when {
            state != null -> ScreenRecordQueryResult.Ok(state)
            !binder.isBinderAlive -> ScreenRecordQueryResult.WorkerDead
            else -> ScreenRecordQueryResult.TransactFailed
        }
    }

    fun getScreenRecordState(): ScreenRecordState? =
        (getScreenRecordStateResult() as? ScreenRecordQueryResult.Ok)?.state

    fun getScreenRecordStateResult(): ScreenRecordQueryResult {
        val binder = activeBinder.get()?.takeIf { it.isBinderAlive }
            ?: return ScreenRecordQueryResult.WorkerDead
        val state = transact(binder, WorkerProtocol.TX_GET_SCREEN_RECORD_STATE, {}, ::readRecordState)
        return when {
            state != null -> ScreenRecordQueryResult.Ok(state)
            !binder.isBinderAlive -> ScreenRecordQueryResult.WorkerDead
            else -> ScreenRecordQueryResult.TransactFailed
        }
    }

    fun setDisplayWakeOnKey(enabled: Boolean, onWake: (() -> Unit)? = null): Boolean {
        if (!enabled) {
            displayWakeCallbackBinder = null
            val binder = activeBinder.get()?.takeIf { it.isBinderAlive } ?: return true
            return sendDisplayWake(binder, null)
        }
        val callback = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == WorkerProtocol.TX_ON_DISPLAY_WAKE_KEY) {
                    data.enforceInterface(WorkerProtocol.DISPLAY_WAKE_CALLBACK_DESCRIPTOR)
                    onWake?.invoke()
                    return true
                }
                return super.onTransact(code, data, reply, flags)
            }
        }
        startsLeft.set(MAX_NEEDED_STARTS)
        // Kept before a worker is there: one that starts later gets it from here.
        displayWakeCallbackBinder = callback
        val binder = ensureConnected()
        if (binder == null) {
            restartIfNeeded()
            return false
        }
        return sendDisplayWake(binder, callback)
    }

    private fun sendDisplayWake(binder: IBinder, callback: IBinder?): Boolean =
        transact(binder, WorkerProtocol.TX_SET_DISPLAY_WAKE_ON_KEY, { data ->
            data.writeStrongBinder(callback)
        }, { reply ->
            reply.readInt() != 0
        }) == true

    /**
     * Starts a worker for a window that is about to open and needs one. Without the root helper, adding the window waits
     * for it on the main thread, so what is started before that is not waited for. Returns at once.
     */
    fun startAhead() {
        if (isConnected) return
        Thread({ ensureConnected() }, "voima-worker-ahead").apply { isDaemon = true; start() }
    }

    /**
     * With the displays off, or one screen covered, nothing else asks for a worker. Without one no controller button turns
     * the displays on, and the covered screen has lost its cover and shows the status bar again.
     */
    private fun restartIfNeeded() {
        fun needed() = displayWakeCallbackBinder != null || covered.isNotEmpty()
        if (!needed()) return
        Thread({
            // A start is refused this soon after the last one, so it is tried again after that time.
            while (needed() && startsLeft.getAndUpdate { maxOf(0, it - 1) } > 0) {
                if (ensureConnected() != null) break
                Thread.sleep(SPAWN_COOLDOWN_MS)
            }
        }, "voima-needed-worker").apply { isDaemon = true; start() }
    }

    private fun readRecordState(reply: Parcel): ScreenRecordState {
        val recording = reply.readInt() != 0
        val targetMode = reply.readInt()
        val elapsedMs = reply.readLong()
        val outputPath = reply.readString()
        val lastStopReason = reply.readString()
        val internalAudioActive = if (reply.dataAvail() >= 4) reply.readInt() != 0 else false
        val micAudioActive = if (reply.dataAvail() >= 4) reply.readInt() != 0 else false
        return ScreenRecordState(
            recording = recording,
            targetMode = targetMode,
            elapsedMs = elapsedMs,
            outputPath = outputPath,
            lastStopReason = lastStopReason,
            internalAudioActive = internalAudioActive,
            micAudioActive = micAudioActive,
        )
    }

    private inline fun <T> transact(
        binder: IBinder,
        code: Int,
        writeArgs: (Parcel) -> Unit,
        readReply: (Parcel) -> T,
    ): T? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(WorkerProtocol.DESCRIPTOR)
            writeArgs(data)
            if (!binder.transact(code, data, reply, 0)) return null
            reply.readException()
            readReply(reply)
        } catch (t: Throwable) {
            Log.w(TAG, "Worker transact code=$code failed", t)
            if (!binder.isBinderAlive) activeBinder.compareAndSet(binder, null)
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    companion object {
        private const val TAG = "PanelWorkerClient"
        private const val LAUNCHER_SCRIPT_NAME = "launch_panel_worker.sh"
        private const val SPAWN_COOLDOWN_MS = 1_500L
        private const val SPAWN_WAIT_TIMEOUT_MS = 3_000L
        private const val MAX_FPS_STARTS = 3
        private const val MAX_NEEDED_STARTS = 3

        private val activeBinder = AtomicReference<IBinder?>(null)
        private val pendingLatch = AtomicReference<CountDownLatch?>(null)
        private val pendingBinder = AtomicReference<IBinder?>(null)

        internal fun buildLaunchScript(apkPath: String): String = buildString {
            append("#!/system/bin/sh\n")
            append("CLASSPATH=").append(RootClient.quote(apkPath))
            append(" nohup /system/bin/app_process -Xms2m -Xmx48m /system/bin ")
            append(PanelWorkerMain::class.java.name)
            append(" --worker-only </dev/null >/dev/null 2>&1 &\n")
        }

        /**
         * Hands a newly started worker's binder to the spawn waiting for it. Returns `false`, so the worker
         * exits, when no spawn is waiting (a late or unsolicited worker) or one already got its binder.
         */
        internal fun onBinderReceived(binder: IBinder): Boolean {
            val latch = pendingLatch.get() ?: return false
            if (!pendingBinder.compareAndSet(null, binder)) return false
            latch.countDown()
            return true
        }
    }
}

/** [recording]: whether something records or casts the screen, null when that isn't known. */
data class ShotAnswer(val saved: Boolean, val recording: Boolean?)

sealed interface ScreenRecordQueryResult {
    data class Ok(val state: ScreenRecordState) : ScreenRecordQueryResult
    data object WorkerDead : ScreenRecordQueryResult
    data object TransactFailed : ScreenRecordQueryResult
}
