package fi.voima.thor.panel.root

import android.content.Context
import android.media.MediaScannerConnection
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.util.Log
import android.view.WindowManager
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.panel.controls.DisplayBrightnessInfo
import fi.voima.thor.panel.controls.PrivilegedControlBackend
import fi.voima.thor.panel.controls.RootShellControlBackend
import fi.voima.thor.panel.controls.ScreenCastInfo
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.controls.SettingsNamespace
import java.io.File
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    val isDaemonConnected: Boolean get() = daemon.isConnected
    val isWorkerConnected: Boolean get() = worker.isConnected

    @Volatile var onSavedBrightnessUpdated: ((displayId: Int, linear: Float) -> Unit)? = null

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

    fun setStockSuppressionActive(active: Boolean): Boolean =
        daemon.setStockSuppressionActive(active)

    fun isStockAssistantActive(): Boolean =
        daemon.isStockAssistantActive() ?: false

    fun suppressStockAssistant(): Boolean =
        daemon.suppressStockAssistant()

    fun resumeStockAssistant(): Boolean =
        daemon.resumeStockAssistant()

    fun setStockFrozenForBroadcast(frozen: Boolean): Boolean =
        daemon.setStockFrozenForBroadcast(frozen)

    fun setTopScreenBlanked(blank: Boolean, showCoverWindow: Boolean = true): Boolean =
        worker.setTopScreenBlanked(blank, showCoverWindow)

    fun setBottomScreenBlanked(blank: Boolean, showCoverWindow: Boolean = true): Boolean =
        worker.setBottomScreenBlanked(blank, showCoverWindow)

    fun setDisplayWakeOnKey(enabled: Boolean, onWake: (() -> Unit)? = null): Boolean =
        worker.setDisplayWakeOnKey(enabled, onWake)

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

    fun getScreenRecordState(): ScreenRecordState? =
        worker.getScreenRecordState()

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
        if (worker.isConnected && worker.putSetting(namespace.cliName, key, value)) return true
        if (daemon.putSystemSetting(namespace.cliName, key, value)) return true
        return shellFallback.putSetting(namespace, key, value)
    }

    override fun getSetting(namespace: SettingsNamespace, key: String): String? =
        shellFallback.getSetting(namespace, key)

    override fun getSystemProperty(key: String): String? =
        daemon.getSystemProp(key) ?: shellFallback.getSystemProperty(key)

    override fun setSystemProperty(key: String, value: String): Boolean {
        if (WatchdogPolicy.isAllowedWritableProp(key) && daemon.setSystemProp(key, value)) {
            return true
        }
        return shellFallback.setSystemProperty(key, value)
    }

    override fun readSysfsOrProc(path: String): String? {
        if (WatchdogPolicy.isAllowedReadPath(path)) {
            daemon.readFile(path)?.let { return it }
        }
        return shellFallback.readSysfsOrProc(path)
    }

    override fun readSysfsOrProcBatch(paths: List<String>): List<String?> {
        if (paths.isEmpty()) return emptyList()
        if (daemon.isConnected && paths.all(WatchdogPolicy::isAllowedReadPath)) {
            val batch = daemon.readFilesBatch(paths)
            if (batch != null && batch.size == paths.size) {
                return batch
            }
        }
        return paths.map { readSysfsOrProc(it) }
    }

    override fun getDisplayBrightnessInfo(displayId: Int): DisplayBrightnessInfo? =
        worker.getBrightness(displayId) ?: shellFallback.getDisplayBrightnessInfo(displayId)

    override fun setTemporaryDisplayBrightness(displayId: Int, linear: Float): Boolean =
        worker.setBrightness(displayId, linear, temporary = true)

    override fun setDisplayBrightness(displayId: Int, linear: Float): Boolean {
        if (worker.setBrightness(displayId, linear, temporary = false)) return true
        return shellFallback.setDisplayBrightness(displayId, linear)
    }

    override fun updateSavedDisplayBrightness(displayId: Int, linear: Float): Boolean {
        onSavedBrightnessUpdated?.invoke(displayId, linear)
        return worker.updateSavedBrightness(displayId, linear)
    }

    override fun getImePinMode(): Int = worker.getPinScreenMode()

    override fun setImePinMode(mode: Int): Boolean = worker.setPinScreenMode(mode)

    override fun swapDisplayTasks(): Boolean = worker.swapDisplayTasks()

    override fun clearRecentTasks(): Boolean = worker.clearAllRecentTasks() >= 0

    override fun forceStopPackage(packageName: String): Boolean {
        if (daemon.forceStopPackage(packageName)) return true
        return shellFallback.forceStopPackage(packageName)
    }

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

    override fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean): Result<String> {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val baseDir = WatchdogPolicy.SCREENSHOT_DIR_PREFIX
        val topPath = "${baseDir}Screenshot_${stamp}_top.png"
        val bottomPath = "${baseDir}Screenshot_${stamp}_bottom.png"
        val combinedPath = "${baseDir}Screenshot_${stamp}_both.png"

        val mode = when (target) {
            ScreenshotTarget.TOP -> 0
            ScreenshotTarget.BOTTOM -> 1
            ScreenshotTarget.BOTH -> 2
            ScreenshotTarget.ASK -> 0
        }
        val ok = worker.captureScreenshot(
            targetMode = mode,
            topPath = if (mode == 0 || mode == 2) topPath else null,
            bottomPath = if (mode == 1 || mode == 2) bottomPath else null,
            combinedPath = if (mode == 2 && combineBoth) combinedPath else null,
        )
        if (!ok) {
            return Result.failure(IllegalStateException("Screenshot capture failed"))
        }

        val scanPaths = mutableListOf<String>()
        val resultPath = when {
            mode == 2 && combineBoth -> {
                File(topPath).delete()
                File(bottomPath).delete()
                scanPaths += combinedPath
                combinedPath
            }
            mode == 2 -> {
                scanPaths += topPath
                scanPaths += bottomPath
                topPath
            }
            mode == 1 -> {
                scanPaths += bottomPath
                bottomPath
            }
            else -> {
                scanPaths += topPath
                topPath
            }
        }
        runCatching {
            MediaScannerConnection.scanFile(context, scanPaths.toTypedArray(), arrayOf("image/png"), null)
        }
        return Result.success(resultPath)
    }

    override fun sendInputKeyEvent(displayId: Int, keyCode: Int): Boolean =
        shellFallback.sendInputKeyEvent(displayId, keyCode)

    override fun runShellCommand(command: String): Result<String?> =
        shellFallback.runShellCommand(command)
}

/**
 * Wraps `WindowManagerGlobal.sWindowSession` in a dynamic proxy that relays `addToDisplay*`
 * calls for `lp.type == 2021` (`TYPE_BOOT_PROGRESS`) through the UID 0 [PanelWorkerClient].
 *
 * This allows Voimathor's bottom-screen panel overlay to remain visible above apps that set
 * `PRIVATE_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS`.
 */
object WindowSessionProxy {
    private const val TAG = "WindowSessionProxy"
    private const val TYPE_BOOT_PROGRESS = 2021
    @Volatile private var installed = false

    fun install(worker: PanelWorkerClient): Boolean {
        if (installed) return true
        return runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val getSession = wmgClass.getMethod("getWindowSession")
            val original = getSession.invoke(null) as? IInterface ?: return false
            val sessionInterface = Class.forName("android.view.IWindowSession")
            val originalBinder = original.asBinder()

            val stubClass = Class.forName("android.view.IWindowSession\$Stub")
            val txCodeByName = mutableMapOf<String, Int>()
            for (field in stubClass.declaredFields) {
                if (field.name.startsWith("TRANSACTION_addToDisplay")) {
                    field.isAccessible = true
                    val methodName = field.name.removePrefix("TRANSACTION_")
                    txCodeByName[methodName] = field.getInt(null)
                }
            }

            // Wrap the underlying IBinder so calls for TYPE_BOOT_PROGRESS relay through the UID 0 worker.
            val relayActive = ThreadLocal<Boolean>()
            val proxiedBinder = Proxy.newProxyInstance(
                IBinder::class.java.classLoader,
                arrayOf(IBinder::class.java),
            ) { _, method, args ->
                if (method.name == "transact" && args != null && args.size == 4 && relayActive.get() == true) {
                    val code = args[0] as Int
                    val data = args[1] as Parcel
                    val reply = args[2] as? Parcel
                    val flags = args[3] as Int
                    if (code in txCodeByName.values) {
                        // Known limitation, pending a device-verified rewrite: addToDisplay parcels carry the
                        // IWindow Binder, and Parcel.marshall() throws for any parcel holding Binder objects or
                        // FDs. This relay therefore fails and the caller falls back to type 2038
                        // (attachPreferringPrivilegedType logs it). A working relay must forward the live
                        // parcels with Parcel.appendFrom inside the Binder transaction, both ways.
                        val payload = runCatching { data.marshall() }.getOrElse {
                            Log.w(TAG, "Type 2021 relay cannot marshal addToDisplay (it carries Binder objects)", it)
                            throw IllegalStateException("privileged window relay unavailable", it)
                        }
                        val relayed = worker.windowSessionTransact(originalBinder, code, flags, payload)
                            ?: throw IllegalStateException("privileged window relay: worker unavailable")
                        val (ok, replyBytes) = relayed
                        if (reply != null && replyBytes.isNotEmpty()) {
                            reply.unmarshall(replyBytes, 0, replyBytes.size)
                            reply.setDataPosition(0)
                        }
                        return@newProxyInstance ok
                    }
                }
                if (args == null) method.invoke(originalBinder) else method.invoke(originalBinder, *args)
            } as IBinder

            val relayedSession = stubClass.getMethod("asInterface", IBinder::class.java)
                .invoke(null, proxiedBinder)

            val sessionProxy = Proxy.newProxyInstance(
                sessionInterface.classLoader,
                arrayOf(sessionInterface),
            ) { _, method, args ->
                val isAddToDisplay = method.name.startsWith("addToDisplay")
                val lp = args?.firstOrNull { it is WindowManager.LayoutParams } as? WindowManager.LayoutParams
                if (isAddToDisplay && lp?.type == TYPE_BOOT_PROGRESS) {
                    relayActive.set(true)
                    try {
                        return@newProxyInstance if (args == null) {
                            method.invoke(relayedSession)
                        } else {
                            method.invoke(relayedSession, *args)
                        }
                    } finally {
                        relayActive.set(false)
                    }
                }
                if (args == null) method.invoke(original) else method.invoke(original, *args)
            }

            val field = wmgClass.getDeclaredField("sWindowSession")
            field.isAccessible = true
            field.set(null, sessionProxy)
            installed = true
            true
        }.onFailure {
            Log.w(TAG, "Failed to install WindowSessionProxy", it)
        }.getOrDefault(false)
    }
}
