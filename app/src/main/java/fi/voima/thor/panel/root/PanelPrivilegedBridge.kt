package fi.voima.thor.panel.root

import android.content.Context
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.util.Log
import android.view.SurfaceControl
import android.view.WindowManager
import fi.voima.thor.R
import fi.voima.thor.core.Feature
import fi.voima.thor.core.HardwareGate
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.str
import fi.voima.thor.panel.controls.DisplayBrightnessInfo
import fi.voima.thor.panel.controls.PrivilegedControlBackend
import fi.voima.thor.panel.controls.RootShellControlBackend
import fi.voima.thor.panel.controls.SavedScreenshot
import fi.voima.thor.panel.controls.ScreenCastInfo
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.power.overlay.WindowSpec
import fi.voima.thor.replay.CaptureFolders
import fi.voima.thor.replay.CaptureKind
import fi.voima.thor.replay.CaptureOutput
import fi.voima.thor.replay.ReplaySettings
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Primary [PrivilegedControlBackend] implementation combining:
 * 1. [PanelDaemonClient] (always-on C++ PIE daemon for fast sysfs/props/settings/watchdog/stock ops)
 * 2. [PanelWorkerClient] (on-demand UID 0 Java worker for Android 13 hidden-API ops)
 * 3. [RootShellControlBackend] (`PServerBinder` fallback when daemon/worker are unavailable)
 *
 * Also exposes stock-suppression, broadcast-freeze, screen-blanking, FPS-tracking, manual
 * screen-recording, and [WindowSessionProxy] hooks for the panel foreground service.
 */
class PanelPrivilegedBridge(
    private val context: Context,
    val daemon: PanelDaemonClient = PanelDaemonClient(context),
    val worker: PanelWorkerClient = PanelWorkerClient(context),
    private val shellFallback: RootShellControlBackend = RootShellControlBackend(RootClient.shared),
) : PrivilegedControlBackend {

    private val firmware = VendorFirmware.of(context)

    val isDaemonConnected: Boolean get() = daemon.isConnected

    fun initialize(replaceStockPreferred: Boolean = true): Boolean {
        return daemon.ensureConnected(replaceStockPreferred)
    }

    fun setInteractive(interactive: Boolean) {
        daemon.setDeviceInteractive(interactive)
        worker.setInteractive(interactive)
    }

    fun updateWatchdogState(replaceStockPreferred: Boolean) {
        daemon.updateWatchdogState(replaceStockPreferred)
    }

    /** Off, the maker's own panel is never stopped, frozen, killed or started from here. */
    private val takesOverStock: Boolean get() = Thor.has(Feature.STOCK_TAKEOVER)

    fun setStockSuppressionActive(active: Boolean): Boolean =
        takesOverStock && daemon.setStockSuppressionActive(active)

    fun isStockAssistantActive(): Boolean =
        takesOverStock && daemon.isStockAssistantActive() ?: false

    fun isAynButtonDown(): Boolean =
        daemon.isAynButtonDown() ?: false

    fun suppressStockAssistant(): Boolean =
        takesOverStock && daemon.suppressStockAssistant()

    /** True when the maker's panel is back, or was never taken over. */
    fun resumeStockAssistant(): Boolean =
        !takesOverStock || daemon.resumeStockAssistant()

    fun thawStock(ordered: Boolean): Boolean = takesOverStock && daemon.thawStock(ordered)

    fun refreezeStock(): Boolean = takesOverStock && daemon.refreezeStock()

    fun setTopScreenBlanked(blank: Boolean, showCoverWindow: Boolean = true): Boolean =
        worker.setTopScreenBlanked(blank, showCoverWindow)

    fun setBottomScreenBlanked(blank: Boolean, showCoverWindow: Boolean = true): Boolean =
        worker.setBottomScreenBlanked(blank, showCoverWindow)

    fun setDisplayWakeOnKey(enabled: Boolean, onWake: (() -> Unit)? = null): Boolean =
        worker.setDisplayWakeOnKey(enabled, onWake)

    fun watchExternalBrightness(onChanged: ((displayId: Int) -> Unit)?): Boolean =
        worker.watchBrightness(onChanged)

    /** Calls [onEnd] when the daemon or the worker ends, see their own. Null stops it. False when there is no daemon now. */
    fun watchEnd(onEnd: (() -> Unit)?): Boolean {
        worker.onEnded = onEnd
        return daemon.watchEnd(onEnd)
    }

    fun setFpsTrackingActive(active: Boolean): Boolean =
        worker.setFpsTrackingActive(active)

    fun startScreenRecord(
        targetMode: Int,
        internalAudio: Boolean,
        micAudio: Boolean,
        fps: Int,
        outputPath: String,
    ): Pair<Boolean, ScreenRecordState>? =
        worker.startScreenRecord(targetMode, internalAudio, micAudio, fps, outputPath)

    fun stopScreenRecord(reason: String = "user"): ScreenRecordState? =
        worker.stopScreenRecord(reason)

    fun stopScreenRecordResult(reason: String = "user"): ScreenRecordQueryResult =
        worker.stopScreenRecordResult(reason)

    fun getScreenRecordState(): ScreenRecordState? =
        worker.getScreenRecordState()

    fun getScreenRecordStateResult(): ScreenRecordQueryResult =
        worker.getScreenRecordStateResult()

    fun getDiagnostics(): DaemonDiagnostics? =
        daemon.getDiagnostics()

    fun installWindowSessionProxy(): Boolean =
        WindowSessionProxy.install(worker)

    fun shutdown() {
        worker.shutdown()
        daemon.disconnect()
    }

    // ---- PrivilegedControlBackend ----

    override fun putSetting(namespace: SettingsNamespace, key: String, value: String): Boolean {
        if (namespace == SettingsNamespace.SYSTEM && !firmware.has(key)) return false
        if (worker.isConnected && worker.putSetting(namespace.cliName, key, value)) return true
        if (daemon.putSystemSetting(namespace.cliName, key, value)) return true
        return shellFallback.putSetting(namespace, key, value)
    }

    override fun getSetting(namespace: SettingsNamespace, key: String): String? =
        shellFallback.getSetting(namespace, key)

    override fun getSystemProperty(key: String): String? =
        daemon.getSystemProp(key) ?: shellFallback.getSystemProperty(key)

    override fun setSystemProperty(key: String, value: String): Boolean {
        if (key == ThorSystemControls.PROP_TEMP_DISABLED_TOUCH && !firmware.hasTouchSwitch()) return false
        if (WatchdogPolicy.isAllowedWritableProp(key) && daemon.setSystemProp(key, value)) {
            return true
        }
        return shellFallback.setSystemProperty(key, value)
    }

    override fun readSysfsOrProc(path: String): String? {
        if (!HardwareGate.mayRead(path)) return null
        if (WatchdogPolicy.isAllowedReadPath(path)) {
            daemon.readFile(path)?.let { return it }
        }
        return shellFallback.readSysfsOrProc(path)
    }

    override fun readSysfsOrProcBatch(paths: List<String>): List<String?> {
        if (paths.isEmpty()) return emptyList()
        if (daemon.isConnected && paths.all { WatchdogPolicy.isAllowedReadPath(it) && HardwareGate.mayRead(it) }) {
            val batch = daemon.readFilesBatch(paths)
            if (batch != null && batch.size == paths.size) {
                return batch
            }
        }
        return paths.map { readSysfsOrProc(it) }
    }

    override val brightnessReady: Boolean get() = worker.isConnected

    override fun getDisplayBrightnessInfo(displayId: Int): DisplayBrightnessInfo? =
        worker.getBrightness(displayId)?.takeIf { it.known } ?: shellFallback.getDisplayBrightnessInfo(displayId)

    override fun setTemporaryDisplayBrightness(displayId: Int, linear: Float): Boolean =
        worker.setBrightness(displayId, linear, temporary = true)

    override fun setDisplayBrightness(displayId: Int, linear: Float): Boolean {
        if (worker.setBrightness(displayId, linear, temporary = false)) return true
        return shellFallback.setDisplayBrightness(displayId, linear)
    }

    override fun getImePinMode(): Int = worker.getPinScreenMode()

    override fun getImePinModeIfReady(): Int = if (worker.isConnected) worker.getPinScreenMode() else -1

    override fun setImePinMode(mode: Int): Boolean = worker.setPinScreenMode(mode)

    override fun swapDisplayTasks(stay: Set<String>): Int = worker.swapDisplayTasks(stay)

    fun focusTopScreen(): Int = worker.focusTopScreen()

    override fun clearRecentTasks(): Int = worker.clearAllRecentTasks()

    override fun closeBackgroundApps(): Int = worker.closeBackgroundApps()

    override fun lockScreen(): Boolean {
        if (daemon.lockScreen()) return true
        return shellFallback.lockScreen()
    }

    override fun setWifiEnabled(enabled: Boolean): Boolean = shellFallback.setWifiEnabled(enabled)

    override fun setBluetoothEnabled(enabled: Boolean): Boolean = shellFallback.setBluetoothEnabled(enabled)

    override fun setDoNotDisturb(enabled: Boolean): Boolean = shellFallback.setDoNotDisturb(enabled)

    override fun setAirplaneMode(enabled: Boolean): Boolean = shellFallback.setAirplaneMode(enabled)

    override fun isMicrophoneMuted(): Boolean? = worker.isMicrophoneMuted() ?: shellFallback.isMicrophoneMuted()

    override fun setMicrophoneMuted(muted: Boolean): Boolean =
        worker.setMicrophoneMuted(muted) || shellFallback.setMicrophoneMuted(muted)

    override fun getSurfaceFlingerFlips(): Long? {
        if (worker.isConnected) {
            worker.getSurfaceFlingerFlips()?.let { return it }
        }
        daemon.getSurfaceFlingerFlips()?.let { return it.toLong() and 0xFFFF_FFFFL }
        return shellFallback.getSurfaceFlingerFlips()
    }

    override fun getPerGameFps(): Float? = worker.getGameFps()

    override fun getScreenCastInfo(): ScreenCastInfo? = worker.getScreenCastState()

    override fun disconnectScreenCast(): Boolean = worker.disconnectScreenCast()

    private val shotIds = AtomicInteger()

    /** One that is being saved and one that waits for it: each holds up to 14 MB of pixels in the worker. */
    private val shotSlots = Semaphore(2)
    private val shotSaving = Any()

    override fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean, onSaved: (Result<SavedScreenshot>) -> Unit) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val mode = when (target) {
            ScreenshotTarget.TOP, ScreenshotTarget.ASK -> 0
            ScreenshotTarget.BOTTOM -> 1
            ScreenshotTarget.BOTH -> 2
        }
        val slot = shotSlots.tryAcquire(SHOT_SLOT_WAIT_MS, TimeUnit.MILLISECONDS)
        val id = shotIds.incrementAndGet()
        if (!slot || !worker.takeScreenshot(id, mode)) {
            if (slot) shotSlots.release()
            onSaved(Result.failure(IllegalStateException("Screenshot capture failed")))
            return
        }
        Thread({
            val result = try {
                synchronized(shotSaving) { saveScreenshot(id, mode, combineBoth, stamp) }
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                shotSlots.release()
            }
            onSaved(result)
        }, "voima-screenshot").start()
    }

    private fun saveScreenshot(id: Int, mode: Int, combineBoth: Boolean, stamp: String): Result<SavedScreenshot> {
        // The files are opened here, in the default folder or the picked one, and the worker only writes into them.
        val names = when {
            mode == 2 && combineBoth -> listOf(null, null, "both")
            mode == 2 -> listOf("top", "bottom", null)
            mode == 1 -> listOf(null, "bottom", null)
            else -> listOf("top", null, null)
        }
        val settings = ReplaySettings.get(context)
        val tree = settings.value.shotTree
        val outputs = mutableListOf<CaptureOutput?>()
        try {
            for (name in names) outputs += name?.let { CaptureFolders.open(context, CaptureKind.SHOT, tree, "Screenshot_${stamp}_$it.png") }
        } catch (t: Throwable) {
            outputs.forEach { it?.abort() }
            worker.saveScreenshot(id, null, null, null)
            return Result.failure(t)
        }
        try {
            val answer = worker.saveScreenshot(id, outputs[0]?.pfd, outputs[1]?.pfd, outputs[2]?.pfd)
            val opened = outputs.filterNotNull()
            if (!answer.saved) {
                opened.forEach { it.abort() }
                return Result.failure(IllegalStateException("Screenshot save failed"))
            }
            val committed = mutableListOf<CaptureOutput>()
            try {
                for (out in opened) {
                    out.commit()
                    committed += out
                }
            } catch (t: Throwable) {
                opened.filter { it !in committed }.forEach { it.abort() }
                return Result.failure(t)
            }
            val first = opened.first()
            if (first.lost) settings.update { if (it.shotTree == tree) it.copy(shotTree = null) else it }
            return Result.success(SavedScreenshot(screenshotSavedText(first.folder.takeIf { first.missing }), answer.recording))
        } catch (t: Throwable) {
            outputs.forEach { it?.abort() }
            return Result.failure(t)
        }
    }

    override fun sendInputKeyEvent(displayId: Int, keyCode: Int): Boolean =
        shellFallback.sendInputKeyEvent(displayId, keyCode)

    override fun runShellCommand(command: String): Result<String?> =
        shellFallback.runShellCommand(command)

    private companion object {
        /** A save takes a few seconds. One that is stuck, such as on a failing card, must not hold the panel's buttons for good. */
        const val SHOT_SLOT_WAIT_MS = 15_000L
    }
}

/** [insteadIn]: where it went because the player's own folder isn't available. */
internal fun screenshotSavedText(insteadIn: String?): String =
    if (insteadIn == null) str(R.string.screenshot_saved) else str(R.string.screenshot_saved_to_x_instead, insteadIn)

/**
 * Wraps `WindowManagerGlobal.sWindowSession` in a dynamic proxy that relays `addToDisplay*`
 * calls for `lp.type == 2021` (`TYPE_BOOT_PROGRESS`) through the root helper or the UID 0 [PanelWorkerClient].
 *
 * This allows Voimathor's bottom-screen panel overlay to remain visible above apps that set
 * `PRIVATE_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS`.
 *
 * The relay forwards the live Binder parcel (it carries the IWindow Binder, and the reply an InputChannel
 * fd), so it can't be marshalled to bytes. Which transaction is the add is not looked up by code: the app
 * can't read the hidden `TRANSACTION_*` fields, so every transaction made while a type 2021 add is under
 * way on this thread is relayed, and the root process checks the code against its own list.
 */
object WindowSessionProxy {
    private const val TAG = "WindowSessionProxy"
    private const val TYPE_BOOT_PROGRESS = 2021
    @Volatile private var installed = false

    @Synchronized
    fun install(worker: PanelWorkerClient): Boolean {
        if (installed) return true
        return runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val getSession = wmgClass.getMethod("getWindowSession")
            val original = getSession.invoke(null) as? IInterface ?: return false
            if (Proxy.isProxyClass(original.javaClass)) {
                installed = true
                return true
            }
            val field = wmgClass.getDeclaredField("sWindowSession")
            field.isAccessible = true
            field.set(null, relayed(original, worker))
            installed = true
            Log.i(TAG, "Installed the type 2021 window session relay")
            true
        }.onFailure {
            Log.w(TAG, "Failed to install WindowSessionProxy", it)
        }.getOrDefault(false)
    }

    /** What the add under way on a thread may go through. */
    private enum class Relay { ANY, WORKER }

    /** [original], an IWindowSession, with its type 2021 adds sent as root. */
    internal fun relayed(original: IInterface, worker: PanelWorkerClient): Any {
        val sessionInterface = Class.forName("android.view.IWindowSession")
        val stubClass = Class.forName("android.view.IWindowSession\$Stub")
        val originalBinder = original.asBinder()

        val relayActive = ThreadLocal<Relay>()
        val proxiedBinder = Proxy.newProxyInstance(
            IBinder::class.java.classLoader,
            arrayOf(IBinder::class.java),
        ) { _, method, args ->
            if (method.name == "transact" && args != null && args.size == 4 && relayActive.get() != null) {
                val code = args[0] as Int
                val data = args[1] as Parcel
                val reply = args[2] as? Parcel
                val flags = args[3] as Int
                when (worker.relayWindowSessionTransact(originalBinder, code, data, reply, flags, relayActive.get() == Relay.WORKER)) {
                    true -> return@newProxyInstance true
                    false -> Log.w(TAG, "Worker refused the type 2021 relay (code=$code)")
                    null -> Log.w(TAG, "Root worker unavailable for the type 2021 relay")
                }
                // Sent as the app, the add is denied and the caller falls back to type 2038.
            }
            invokeUnwrapped(method, originalBinder, args)
        } as IBinder

        val relayedSession = stubClass.getMethod("asInterface", IBinder::class.java)
            .invoke(null, proxiedBinder)

        // Windows that must stay out of captures, by their IWindow Binder; marked at add, flagged at relayout.
        val uncaptured = Collections.synchronizedMap(WeakHashMap<IBinder, Unit>())
        return Proxy.newProxyInstance(
            sessionInterface.classLoader,
            arrayOf(sessionInterface),
        ) { _, method, args ->
            val lp = args?.firstOrNull { it is WindowManager.LayoutParams } as? WindowManager.LayoutParams
            val window = (args?.firstOrNull() as? IInterface)?.asBinder()
            if (method.name.startsWith("addToDisplay") && window != null && lp != null && !WindowSpec.inCaptures(lp.title)) {
                uncaptured[window] = Unit
            }
            if (method.name.startsWith("addToDisplay") && lp?.type == TYPE_BOOT_PROGRESS) {
                // Only the worker can keep a window out of captures, and it has to before the first frame.
                relayActive.set(if (WindowSpec.inCaptures(lp.title)) Relay.ANY else Relay.WORKER)
                try {
                    return@newProxyInstance invokeUnwrapped(method, relayedSession, args)
                } finally {
                    relayActive.remove()
                }
            }
            val result = invokeUnwrapped(method, original, args)
            // relayout hands back the window's surface, made new each time the window is shown again. The flag
            // goes on before relayout returns, so before the window draws its first frame on that surface.
            if (method.name.startsWith("relayout") && window != null && uncaptured.containsKey(window)) {
                (args.firstOrNull { it is SurfaceControl } as? SurfaceControl)?.takeIf { it.isValid }?.let { sc ->
                    when (worker.skipScreenshotIfConnected(sc)) {
                        true -> Unit
                        false -> Log.w(TAG, "Surface not marked skip-screenshot; it can show in captures")
                        null -> {
                            // Worker exited on idle: connect and mark off the UI thread so relayout never blocks.
                            Thread({
                                if (sc.isValid && !worker.skipScreenshot(sc)) {
                                    Log.w(TAG, "Surface not marked skip-screenshot; it can show in captures")
                                }
                            }, "voima-skip-shot").apply { isDaemon = true; start() }
                        }
                    }
                }
            }
            if (method.name == "remove" && window != null) uncaptured.remove(window)
            result
        }
    }

    private fun invokeUnwrapped(method: java.lang.reflect.Method, target: Any, args: Array<out Any?>?): Any? =
        try {
            if (args == null) method.invoke(target) else method.invoke(target, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException ?: e
        }
}
