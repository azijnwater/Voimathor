package fi.voima.thor.panel.root

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.SurfaceControl
import android.view.View
import android.view.WindowManager
import fi.voima.thor.core.Thor
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/**
 * On-demand UID 0 Java `app_process` worker for Android 13 Thor hidden-API operations.
 *
 * Launched via `PServerBinder`:
 * `CLASSPATH=<apkPath> exec /system/bin/app_process -Xusejit:false -Xms2m -Xmx48m /system/bin fi.voima.thor.panel.root.PanelWorkerMain --worker-only`
 */
object PanelWorkerMain {
    private const val TAG = "PanelWorkerMain"
    private const val APP_PACKAGE = "fi.voima.thor"
    private const val IDLE_TIMEOUT_MS = 30_000L
    /** A worker whose client never registered (late or rejected handoff) exits after this. */
    private const val REGISTRATION_TIMEOUT_MS = 10_000L
    private const val STATUS_BAR_DISABLE_FLAGS = 0x00970000
    private const val TYPE_BOOT_PROGRESS = 2021
    private const val SURFACE_FLINGER_ADD_FPS_LISTENER = 57
    private const val SURFACE_FLINGER_REMOVE_FPS_LISTENER = 58
    private const val PORT_TOP_DISPLAY = 131
    private const val PORT_BOTTOM_DISPLAY = 132

    private lateinit var mainHandler: Handler
    private var systemContext: Context? = null
    private var allowedAppUid: Int = -1
    @Volatile private var interactive: Boolean = true
    @Volatile private var lastActivityElapsedMs: Long = 0L
    private var startedElapsedMs: Long = 0L

    private val clientToken = AtomicReference<IBinder?>(null)
    private var topCoverView: View? = null
    private var topCoverWm: WindowManager? = null
    private var bottomCoverView: View? = null
    private var bottomCoverWm: WindowManager? = null
    private val statusBarToken = Binder()
    private var lastSavedTopBrightness: Float = 0.4f
    private var lastSavedBottomBrightness: Float = 0.4f

    // FPS tracking state.
    private val fpsTrackingActive = AtomicBoolean(false)
    @Volatile private var currentFpsTaskId: Int = -1
    @Volatile private var latestFps: Float = -1f
    @Volatile private var latestFpsElapsedMs: Long = 0L
    private var activeFpsListener: IBinder? = null
    private var activeWmFpsCallback: Any? = null

    private val recorder = ManualScreenRecorder { getOrCreateSystemContext() }

    private val allowedWindowSessionCodes: Set<Int> by lazy {
        val codes = mutableSetOf<Int>()
        runCatching {
            val stubClass = Class.forName("android.view.IWindowSession\$Stub")
            for (field in stubClass.declaredFields) {
                if (field.name.startsWith("TRANSACTION_addToDisplay")) {
                    field.isAccessible = true
                    codes += field.getInt(null)
                }
            }
        }
        codes
    }

    @JvmStatic
    fun main(args: Array<String>) {
        exemptHiddenApis()
        Looper.prepareMainLooper()
        mainHandler = Handler(Looper.getMainLooper())
        startedElapsedMs = SystemClock.elapsedRealtime()
        lastActivityElapsedMs = startedElapsedMs
        allowedAppUid = resolveAppUid()

        val service = WorkerBinder()
        if (!deliverBinderToApp(service)) {
            Log.e(TAG, "Failed to deliver worker binder to ${PanelBinderProvider.AUTHORITY}; exiting")
            exitProcess(1)
        }

        scheduleIdleCheck()
        Looper.loop()
    }

    private fun exemptHiddenApis() {
        runCatching {
            val vmRuntimeClass = Class.forName("dalvik.system.VMRuntime")
            val runtime = vmRuntimeClass.getMethod("getRuntime").invoke(null)
            vmRuntimeClass.getMethod("setHiddenApiExemptions", Array<String>::class.java)
                .invoke(runtime, arrayOf("L"))
        }.onFailure {
            Log.e(TAG, "Failed to exempt hidden APIs", it)
        }
    }

    private fun getOrCreateSystemContext(): Context? {
        systemContext?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return initSystemContextOnMain()
        }
        val ref = AtomicReference<Context?>()
        val latch = CountDownLatch(1)
        mainHandler.post {
            ref.set(initSystemContextOnMain())
            latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        return ref.get()
    }

    private fun initSystemContextOnMain(): Context? {
        systemContext?.let { return it }
        return runCatching {
            runCatching {
                Class.forName("android.view.ThreadedRenderer")
                    .getMethod("disable", Boolean::class.javaPrimitiveType)
                    .invoke(null, true)
            }
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = atClass.getMethod("currentActivityThread").invoke(null)
                ?: atClass.getMethod("systemMain").invoke(null)
            val ctx = atClass.getMethod("getSystemContext").invoke(thread) as Context
            ctx.applicationInfo.flags = ctx.applicationInfo.flags and ApplicationInfo.FLAG_HARDWARE_ACCELERATED.inv()
            systemContext = ctx
            ctx
        }.onFailure {
            Log.e(TAG, "Failed to initialize system Context", it)
        }.getOrNull()
    }

    private fun resolveAppUid(): Int = runCatching {
        val pm = getServiceInterface("package", "android.content.pm.IPackageManager") ?: return -1
        val getPackageUid = pm.javaClass.methods.firstOrNull { it.name == "getPackageUid" && it.parameterCount == 3 }
        if (getPackageUid != null) {
            val param1 = getPackageUid.parameterTypes[1]
            val flags: Any = if (param1 == Long::class.javaPrimitiveType) 0L else 0
            (getPackageUid.invoke(pm, APP_PACKAGE, flags, 0) as? Int) ?: -1
        } else {
            -1
        }
    }.getOrDefault(-1)

    private fun deliverBinderToApp(serviceBinder: IBinder): Boolean {
        return runCatching {
            val am = getServiceInterface("activity", "android.app.IActivityManager")
                ?: error("activity service unavailable")
            val token = Binder()
            val holder = am.javaClass.getMethod(
                "getContentProviderExternal",
                String::class.java,
                Int::class.javaPrimitiveType,
                IBinder::class.java,
                String::class.java,
            ).invoke(am, PanelBinderProvider.AUTHORITY, 0, token, "*voima*")
                ?: error("ContentProviderHolder was null")

            try {
                val provider = holder.javaClass.getField("provider").get(holder)
                    ?: error("IContentProvider was null")
                val extras = Bundle().apply { putBinder(PanelBinderProvider.EXTRA_BINDER, serviceBinder) }
                val attrSource = AttributionSource.Builder(0).setPackageName("com.android.shell").build()
                val callMethod = provider.javaClass.getMethod(
                    "call",
                    AttributionSource::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                )
                val result = callMethod.invoke(
                    provider,
                    attrSource,
                    PanelBinderProvider.AUTHORITY,
                    PanelBinderProvider.METHOD_REGISTER_BINDER,
                    null,
                    extras,
                ) as? Bundle
                result?.getBoolean(PanelBinderProvider.EXTRA_ACCEPTED, false) == true
            } finally {
                runCatching {
                    am.javaClass.getMethod(
                        "removeContentProviderExternalAsUser",
                        String::class.java,
                        IBinder::class.java,
                        Int::class.javaPrimitiveType,
                    ).invoke(am, PanelBinderProvider.AUTHORITY, token, 0)
                }
            }
        }.onFailure {
            Log.e(TAG, "Binder handoff failed", it)
        }.getOrDefault(false)
    }

    private fun isPinned(): Boolean {
        val fpsPinned = fpsTrackingActive.get() && interactive
        val coverPinned = topCoverView != null || bottomCoverView != null
        return fpsPinned || coverPinned || recorder.isRecording
    }

    private fun touchActivity() {
        lastActivityElapsedMs = SystemClock.elapsedRealtime()
    }

    private fun scheduleIdleCheck() {
        mainHandler.postDelayed(
            object : Runnable {
                override fun run() {
                    if (clientToken.get() == null && SystemClock.elapsedRealtime() - startedElapsedMs >= REGISTRATION_TIMEOUT_MS) {
                        Log.w(TAG, "No client registered within ${REGISTRATION_TIMEOUT_MS}ms; exiting")
                        cleanupAndExit()
                        return
                    }
                    if (!isPinned() && SystemClock.elapsedRealtime() - lastActivityElapsedMs >= IDLE_TIMEOUT_MS) {
                        Log.i(TAG, "Worker idle for 30s while unpinned; exiting cleanly")
                        cleanupAndExit()
                        return
                    }
                    mainHandler.postDelayed(this, 5_000L)
                }
            },
            5_000L,
        )
    }

    private fun cleanupAndExit() {
        recorder.stop("worker_exit")
        stopFpsTracking()
        runOnMainSync {
            setTopScreenBlankedOnMain(blank = false, showCover = false)
            setBottomScreenBlankedOnMain(blank = false, showCover = false)
        }
        // Restore brightness if left blanked (< 0.005f).
        restoreBrightnessIfBlanked(Thor.TOP_DISPLAY, lastSavedTopBrightness)
        restoreBrightnessIfBlanked(Thor.BOTTOM_DISPLAY, lastSavedBottomBrightness)
        exitProcess(0)
    }

    private fun restoreBrightnessIfBlanked(displayId: Int, saved: Float) {
        val info = getBrightness(displayId)
        if (info != null && info[0] < 0.005f) {
            val target = if (saved > 0.01f) saved else 0.4f
            setBrightness(displayId, target, temporary = false)
        }
    }

    private fun runOnMainSync(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
    }

    private class WorkerBinder : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(WorkerProtocol.DESCRIPTOR)
                return true
            }
            val callingUid = getCallingUid()
            if (callingUid != 0 && (allowedAppUid <= 0 || callingUid != allowedAppUid)) {
                val refreshed = resolveAppUid()
                if (refreshed > 0) allowedAppUid = refreshed
                if (callingUid != 0 && callingUid != allowedAppUid) {
                    throw SecurityException("Unauthorized worker caller uid=$callingUid")
                }
            }
            touchActivity()
            data.enforceInterface(WorkerProtocol.DESCRIPTOR)

            when (code) {
                WorkerProtocol.TX_PING -> {
                    reply?.writeNoException()
                    reply?.writeInt(WorkerProtocol.PROTOCOL_VERSION)
                    reply?.writeInt(Process.myPid())
                    return true
                }
                WorkerProtocol.TX_REGISTER_CLIENT -> {
                    // Registered only with a working death link: without it nothing would end this worker
                    // (or its covers and recording) once the app dies.
                    val token = data.readStrongBinder()
                    val linked = token != null && runCatching {
                        token.linkToDeath({
                            Log.w(TAG, "Client process died; cleaning up worker and exiting")
                            cleanupAndExit()
                        }, 0)
                    }.isSuccess
                    if (linked) clientToken.set(token)
                    reply?.writeNoException()
                    reply?.writeInt(if (linked) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_SET_INTERACTIVE -> {
                    val nowInteractive = data.readInt() != 0
                    interactive = nowInteractive
                    if (!nowInteractive) {
                        if (fpsTrackingActive.get()) {
                            unregisterActiveFpsListener()
                        }
                        if (!isPinned()) {
                            reply?.writeNoException()
                            mainHandler.post { cleanupAndExit() }
                            return true
                        }
                    } else if (fpsTrackingActive.get()) {
                        scheduleFpsPoll()
                    }
                    reply?.writeNoException()
                    return true
                }
                WorkerProtocol.TX_SHUTDOWN -> {
                    reply?.writeNoException()
                    mainHandler.post { cleanupAndExit() }
                    return true
                }
                WorkerProtocol.TX_SET_BRIGHTNESS -> {
                    val displayId = data.readInt()
                    val brightness = data.readFloat()
                    val temporary = data.readInt() != 0
                    if (brightness > 0.01f) {
                        if (displayId == Thor.TOP_DISPLAY) lastSavedTopBrightness = brightness
                        else if (displayId == Thor.BOTTOM_DISPLAY) lastSavedBottomBrightness = brightness
                    }
                    val ok = setBrightness(displayId, brightness, temporary)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_GET_BRIGHTNESS -> {
                    val displayId = data.readInt()
                    val vals = getBrightness(displayId)
                    reply?.writeNoException()
                    if (vals != null) {
                        reply?.writeInt(1)
                        reply?.writeFloatArray(vals)
                    } else {
                        reply?.writeInt(0)
                    }
                    return true
                }
                WorkerProtocol.TX_GET_PIN_SCREEN_MODE -> {
                    val mode = getPinScreenMode()
                    reply?.writeNoException()
                    reply?.writeInt(mode)
                    return true
                }
                WorkerProtocol.TX_SET_PIN_SCREEN_MODE -> {
                    val mode = data.readInt()
                    val ok = setPinScreenMode(mode)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_SET_TOP_SCREEN_BLANKED -> {
                    val blank = data.readInt() != 0
                    val showCover = data.readInt() != 0
                    runOnMainSync { setTopScreenBlankedOnMain(blank, showCover) }
                    reply?.writeNoException()
                    reply?.writeInt(1)
                    return true
                }
                WorkerProtocol.TX_SET_BOTTOM_SCREEN_BLANKED -> {
                    val blank = data.readInt() != 0
                    val showCover = data.readInt() != 0
                    runOnMainSync { setBottomScreenBlankedOnMain(blank, showCover) }
                    reply?.writeNoException()
                    reply?.writeInt(1)
                    return true
                }
                WorkerProtocol.TX_WINDOW_SESSION_TRANSACT -> {
                    val sessionBinder = data.readStrongBinder()
                    val txCode = data.readInt()
                    val txFlags = data.readInt()
                    val payloadBytes = data.createByteArray() ?: ByteArray(0)
                    val (ok, replyBytes) = relayWindowSessionTransact(sessionBinder, txCode, txFlags, payloadBytes)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    reply?.writeByteArray(replyBytes)
                    return true
                }
                WorkerProtocol.TX_SWAP_DISPLAY_TASKS -> {
                    val swapped = swapDisplayTasks()
                    reply?.writeNoException()
                    reply?.writeInt(if (swapped) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_CLEAR_ALL_RECENT_TASKS -> {
                    val cleared = clearAllRecentTasks()
                    reply?.writeNoException()
                    reply?.writeInt(cleared)
                    return true
                }
                WorkerProtocol.TX_SET_FPS_TRACKING_ACTIVE -> {
                    val active = data.readInt() != 0
                    setFpsTrackingActive(active)
                    reply?.writeNoException()
                    reply?.writeInt(1)
                    return true
                }
                WorkerProtocol.TX_GET_GAME_FPS -> {
                    val fps = getGameFps()
                    reply?.writeNoException()
                    reply?.writeFloat(fps)
                    return true
                }
                WorkerProtocol.TX_CAPTURE_SCREENSHOT -> {
                    val targetMode = data.readInt()
                    val topPath = data.readString()
                    val bottomPath = data.readString()
                    val combinedPath = data.readString()
                    val ok = captureScreenshot(targetMode, topPath, bottomPath, combinedPath)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_GET_SCREEN_CAST_STATE -> {
                    val (casting, connecting, deviceName) = getScreenCastState()
                    reply?.writeNoException()
                    reply?.writeInt(if (casting) 1 else 0)
                    reply?.writeInt(if (connecting) 1 else 0)
                    reply?.writeString(deviceName)
                    return true
                }
                WorkerProtocol.TX_DISCONNECT_SCREEN_CAST -> {
                    val disconnected = disconnectScreenCast()
                    reply?.writeNoException()
                    reply?.writeInt(if (disconnected) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_START_SCREEN_RECORD -> {
                    val targetMode = data.readInt()
                    val internalAudio = data.readInt() != 0
                    val micAudio = data.readInt() != 0
                    val fps = data.readInt()
                    val outputPath = data.readString() ?: ""
                    val started = recorder.start(targetMode, internalAudio, micAudio, fps, outputPath)
                    val state = recorder.getState()
                    reply?.writeNoException()
                    reply?.writeInt(if (started) 1 else 0)
                    writeRecordState(reply, state)
                    return true
                }
                WorkerProtocol.TX_STOP_SCREEN_RECORD -> {
                    val reason = data.readString() ?: "user"
                    val state = recorder.stop(reason)
                    reply?.writeNoException()
                    writeRecordState(reply, state)
                    return true
                }
                WorkerProtocol.TX_GET_SCREEN_RECORD_STATE -> {
                    val state = recorder.getState()
                    reply?.writeNoException()
                    writeRecordState(reply, state)
                    return true
                }
                else -> return super.onTransact(code, data, reply, flags)
            }
        }
    }

    private fun writeRecordState(reply: Parcel?, state: ScreenRecordState) {
        if (reply == null) return
        reply.writeInt(if (state.recording) 1 else 0)
        reply.writeInt(state.targetMode)
        reply.writeLong(state.elapsedMs)
        reply.writeString(state.outputPath)
        reply.writeString(state.lastStopReason)
    }

    // ---- System service reflection helpers ----

    private fun getServiceBinder(name: String): IBinder? = runCatching {
        Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, name) as? IBinder
    }.getOrNull()

    private fun getServiceInterface(serviceName: String, interfaceName: String): Any? = runCatching {
        val binder = getServiceBinder(serviceName) ?: return null
        Class.forName("$interfaceName\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
    }.getOrNull()

    // ---- Brightness ----

    private fun setBrightness(displayId: Int, brightness: Float, temporary: Boolean): Boolean = runCatching {
        val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager") ?: return false
        val method = if (temporary) "setTemporaryBrightness" else "setBrightness"
        dm.javaClass.getMethod(method, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType)
            .invoke(dm, displayId, brightness)
        true
    }.getOrDefault(false)

    private fun getBrightness(displayId: Int): FloatArray? = runCatching {
        val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager") ?: return null
        val raw = dm.javaClass.getMethod("getBrightness", Int::class.javaPrimitiveType)
            .invoke(dm, displayId) as Float
        var min = 0f
        var max = 1f
        var adjusted = raw
        runCatching {
            val info = dm.javaClass.getMethod("getBrightnessInfo", Int::class.javaPrimitiveType)
                .invoke(dm, displayId)
            if (info != null) {
                val c = info.javaClass
                min = c.getField("brightnessMinimum").getFloat(info)
                max = c.getField("brightnessMaximum").getFloat(info)
                adjusted = c.getField("adjustedBrightness").getFloat(info)
            }
        }
        floatArrayOf(raw, min, max, adjusted)
    }.getOrNull()

    // ---- IME Pin Screen Mode ----

    private fun getPinScreenMode(): Int = runCatching {
        val wm = getServiceInterface("window", "android.view.IWindowManager") ?: return -1
        wm.javaClass.getMethod("getPinScreenMode").invoke(wm) as Int
    }.getOrDefault(-1)

    private fun setPinScreenMode(mode: Int): Boolean = runCatching {
        val wm = getServiceInterface("window", "android.view.IWindowManager") ?: return false
        wm.javaClass.getMethod("setPinScreenMode", Int::class.javaPrimitiveType).invoke(wm, mode)
        true
    }.getOrDefault(false)

    // ---- Screen blanking cover windows ----

    private fun setTopScreenBlankedOnMain(blank: Boolean, showCover: Boolean) {
        // Hide/restore status bar expand, notification icons/alerts, system info, and clock.
        runCatching {
            val sb = getServiceInterface("statusbar", "com.android.internal.statusbar.IStatusBarService")
            sb?.javaClass?.getMethod("disable", Int::class.javaPrimitiveType, IBinder::class.java, String::class.java)
                ?.invoke(sb, if (blank) STATUS_BAR_DISABLE_FLAGS else 0, statusBarToken, "android")
        }

        if (blank && showCover) {
            if (topCoverView != null) return
            val ctx = getOrCreateSystemContext() ?: return
            val dm = ctx.getSystemService(DisplayManager::class.java) ?: return
            val display = dm.getDisplay(Thor.TOP_DISPLAY) ?: return
            val displayCtx = ctx.createDisplayContext(display)
            val wm = displayCtx.getSystemService(WindowManager::class.java) ?: return
            val view = View(displayCtx).apply { setBackgroundColor(Color.BLACK) }
            @Suppress("DEPRECATION")
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                TYPE_BOOT_PROGRESS,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR,
                PixelFormat.OPAQUE,
            ).apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = "VoimaTopBlankCover"
            }
            runCatching {
                wm.addView(view, lp)
                topCoverView = view
                topCoverWm = wm
            }
        } else {
            val v = topCoverView
            val wm = topCoverWm
            topCoverView = null
            topCoverWm = null
            if (v != null && wm != null) {
                runCatching { wm.removeViewImmediate(v) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun setBottomScreenBlankedOnMain(blank: Boolean, showCover: Boolean) {
        if (blank && showCover) {
            if (bottomCoverView != null) return
            val ctx = getOrCreateSystemContext() ?: return
            val dm = ctx.getSystemService(DisplayManager::class.java) ?: return
            val display = dm.getDisplay(Thor.BOTTOM_DISPLAY) ?: return
            val displayCtx = ctx.createDisplayContext(display)
            val wm = displayCtx.getSystemService(WindowManager::class.java) ?: return
            val size = Point(1240, 1080)
            runCatching { display.getRealSize(size) }
            val w = if (size.x > 0) size.x else 1240
            val h = if (size.y > 0) size.y else 1080
            val view = View(displayCtx).apply { setBackgroundColor(Color.BLACK) }
            // Intentionally omit FLAG_LAYOUT_NO_LIMITS on Display 4 so WMS doesn't lay out at Display 0's 1920px width.
            val lp = WindowManager.LayoutParams(
                w,
                h,
                TYPE_BOOT_PROGRESS,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR,
                PixelFormat.OPAQUE,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = "VoimaBottomBlankCover"
            }
            runCatching {
                wm.addView(view, lp)
                bottomCoverView = view
                bottomCoverWm = wm
            }
        } else {
            val v = bottomCoverView
            val wm = bottomCoverWm
            bottomCoverView = null
            bottomCoverWm = null
            if (v != null && wm != null) {
                runCatching { wm.removeViewImmediate(v) }
            }
        }
    }

    // ---- IWindowSession relay for type 2021 overlays ----

    private fun relayWindowSessionTransact(
        sessionBinder: IBinder?,
        txCode: Int,
        txFlags: Int,
        payloadBytes: ByteArray,
    ): Pair<Boolean, ByteArray> {
        if (sessionBinder == null) return false to ByteArray(0)
        val descriptor = runCatching { sessionBinder.interfaceDescriptor }.getOrNull()
        if (descriptor != "android.view.IWindowSession") {
            return false to ByteArray(0)
        }
        if (txCode !in allowedWindowSessionCodes) {
            return false to ByteArray(0)
        }
        val fwdData = Parcel.obtain()
        val fwdReply = Parcel.obtain()
        val token = Binder.clearCallingIdentity()
        return try {
            fwdData.unmarshall(payloadBytes, 0, payloadBytes.size)
            fwdData.setDataPosition(0)
            // Verify the forwarded parcel carries the IWindowSession interface token.
            fwdData.enforceInterface("android.view.IWindowSession")
            fwdData.setDataPosition(0)
            val ok = sessionBinder.transact(txCode, fwdData, fwdReply, txFlags)
            ok to fwdReply.marshall()
        } catch (t: Throwable) {
            Log.w(TAG, "window_session_transact failed", t)
            false to ByteArray(0)
        } finally {
            Binder.restoreCallingIdentity(token)
            fwdData.recycle()
            fwdReply.recycle()
        }
    }

    // ---- Display task swap & recent task clear ----

    private fun swapDisplayTasks(): Boolean = runCatching {
        val atm = getServiceInterface("activity_task", "android.app.IActivityTaskManager") ?: return false
        val topTaskId = findTopVisibleStandardTaskId(atm, Thor.TOP_DISPLAY)
        val botTaskId = findTopVisibleStandardTaskId(atm, Thor.BOTTOM_DISPLAY)
        if (topTaskId < 0 && botTaskId < 0) return false

        val moveMethod = atm.javaClass.getMethod(
            "moveRootTaskToDisplay",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        var moved = false
        if (topTaskId >= 0) {
            moveMethod.invoke(atm, topTaskId, Thor.BOTTOM_DISPLAY)
            moved = true
        }
        if (botTaskId >= 0) {
            moveMethod.invoke(atm, botTaskId, Thor.TOP_DISPLAY)
            moved = true
        }
        moved
    }.onFailure { Log.w(TAG, "swapDisplayTasks failed", it) }.getOrDefault(false)

    private fun findTopVisibleStandardTaskId(atm: Any, displayId: Int): Int {
        val infos = atm.javaClass.getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
            .invoke(atm, displayId) as? List<*> ?: return -1
        for (info in infos) {
            if (info == null) continue
            val c = info.javaClass
            val visible = runCatching { c.getField("visible").getBoolean(info) }.getOrDefault(false)
            if (!visible) continue
            val activityType = runCatching {
                val cfg = c.getField("configuration").get(info)
                val winCfg = cfg.javaClass.getField("windowConfiguration").get(cfg)
                winCfg.javaClass.getMethod("getActivityType").invoke(winCfg) as Int
            }.getOrDefault(1)
            if (activityType != 1) continue // ACTIVITY_TYPE_STANDARD == 1
            val topActivity = runCatching { c.getField("topActivity").get(info) }.getOrNull()
            val pkg = topActivity?.javaClass?.getMethod("getPackageName")?.invoke(topActivity) as? String
            if (pkg in EXCLUDED_TASK_PACKAGES) continue
            val taskId = runCatching { c.getField("taskId").getInt(info) }.getOrDefault(-1)
            if (taskId >= 0) return taskId
        }
        return -1
    }

    private fun clearAllRecentTasks(): Int = runCatching {
        val atm = getServiceInterface("activity_task", "android.app.IActivityTaskManager") ?: return -1
        val launchers = resolveLauncherPackages()
        val parceled = atm.javaClass.getMethod(
            "getRecentTasks",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).invoke(atm, 256, 2 /* RECENT_IGNORE_UNAVAILABLE */, 0)
        val list = parceled?.javaClass?.getMethod("getList")?.invoke(parceled) as? List<*> ?: return 0
        val removeMethod = atm.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType)
        var cleared = 0
        for (task in list) {
            if (task == null) continue
            val c = task.javaClass
            val baseIntent = runCatching { c.getField("baseIntent").get(task) as? Intent }.getOrNull()
            val pkg = baseIntent?.component?.packageName ?: baseIntent?.`package`
            if (pkg != null && (pkg in EXCLUDED_TASK_PACKAGES || pkg in launchers)) continue
            val taskId = runCatching { c.getField("persistentId").getInt(task) }.getOrDefault(-1)
            if (taskId >= 0 && runCatching { removeMethod.invoke(atm, taskId) as? Boolean }.getOrDefault(false) == true) {
                cleared++
            }
        }
        cleared
    }.onFailure { Log.w(TAG, "clearAllRecentTasks failed", it) }.getOrDefault(-1)

    @SuppressLint("QueryPermissionsNeeded")
    private fun resolveLauncherPackages(): Set<String> {
        val ctx = getOrCreateSystemContext() ?: return emptySet()
        val pm = ctx.packageManager
        val result = mutableSetOf<String>()
        for (cat in listOf(Intent.CATEGORY_HOME, Intent.CATEGORY_SECONDARY_HOME)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(cat)
            runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                    .mapNotNull { it.activityInfo?.packageName }
                    .forEach { result += it }
            }
        }
        return result
    }

    // ---- FPS Tracking ----

    private fun setFpsTrackingActive(active: Boolean) {
        val prev = fpsTrackingActive.getAndSet(active)
        if (active && !prev) {
            scheduleFpsPoll()
        } else if (!active) {
            stopFpsTracking()
        }
    }

    private fun stopFpsTracking() {
        fpsTrackingActive.set(false)
        unregisterActiveFpsListener()
        currentFpsTaskId = -1
        latestFps = -1f
        latestFpsElapsedMs = 0L
    }

    private fun scheduleFpsPoll() {
        mainHandler.post(
            object : Runnable {
                override fun run() {
                    if (!fpsTrackingActive.get() || !interactive) return
                    refreshFpsTargetTask()
                    mainHandler.postDelayed(this, 1_000L)
                }
            },
        )
    }

    private fun refreshFpsTargetTask() {
        val atm = getServiceInterface("activity_task", "android.app.IActivityTaskManager") ?: return
        val topBlanked = topCoverView != null
        val targetTaskId = if (!topBlanked) {
            findTopVisibleStandardTaskId(atm, Thor.TOP_DISPLAY).takeIf { it >= 0 }
                ?: findTopVisibleStandardTaskId(atm, Thor.BOTTOM_DISPLAY)
        } else {
            findTopVisibleStandardTaskId(atm, Thor.BOTTOM_DISPLAY)
        }
        if (targetTaskId == currentFpsTaskId) return
        unregisterActiveFpsListener()
        currentFpsTaskId = targetTaskId
        latestFps = -1f
        latestFpsElapsedMs = 0L
        if (targetTaskId >= 0) {
            registerFpsListenerForTask(targetTaskId)
        }
    }

    private fun registerFpsListenerForTask(taskId: Int) {
        val sf = getServiceBinder("SurfaceFlinger")
        if (sf != null) {
            val listener = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == IBinder.FIRST_CALL_TRANSACTION) {
                        runCatching {
                            data.enforceInterface("android.gui.IFpsListener")
                            val fps = data.readFloat()
                            latestFps = fps
                            latestFpsElapsedMs = SystemClock.elapsedRealtime()
                        }
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            val added = try {
                data.writeInterfaceToken("android.ui.ISurfaceComposer")
                data.writeInt(taskId)
                data.writeStrongBinder(listener)
                sf.transact(SURFACE_FLINGER_ADD_FPS_LISTENER, data, reply, 0)
            } catch (_: Throwable) {
                false
            } finally {
                data.recycle()
                reply.recycle()
            }
            if (added) {
                activeFpsListener = listener
                return
            }
        }
        // Fallback: IWindowManager.registerTaskFpsCallback(taskId, ITaskFpsCallback)
        runCatching {
            val wm = getServiceInterface("window", "android.view.IWindowManager") ?: return
            val cbInterface = Class.forName("android.window.ITaskFpsCallback")
            val stubClass = Class.forName("android.window.ITaskFpsCallback\$Stub")
            val proxy = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == IBinder.FIRST_CALL_TRANSACTION) {
                        runCatching {
                            data.enforceInterface("android.window.ITaskFpsCallback")
                            latestFps = data.readFloat()
                            latestFpsElapsedMs = SystemClock.elapsedRealtime()
                        }
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
            val cb = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, proxy)
            wm.javaClass.getMethod("registerTaskFpsCallback", Int::class.javaPrimitiveType, cbInterface)
                .invoke(wm, taskId, cb)
            activeWmFpsCallback = cb
        }
    }

    private fun unregisterActiveFpsListener() {
        val listener = activeFpsListener
        activeFpsListener = null
        if (listener != null) {
            val sf = getServiceBinder("SurfaceFlinger")
            if (sf != null) {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken("android.ui.ISurfaceComposer")
                    data.writeStrongBinder(listener)
                    sf.transact(SURFACE_FLINGER_REMOVE_FPS_LISTENER, data, reply, 0)
                } catch (_: Throwable) {
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }
        }
        val wmCb = activeWmFpsCallback
        activeWmFpsCallback = null
        if (wmCb != null) {
            runCatching {
                val wm = getServiceInterface("window", "android.view.IWindowManager") ?: return
                val cbInterface = Class.forName("android.window.ITaskFpsCallback")
                wm.javaClass.getMethod("unregisterTaskFpsCallback", cbInterface).invoke(wm, wmCb)
            }
        }
    }

    private fun getGameFps(): Float {
        if (currentFpsTaskId < 0) return -1f
        val ts = latestFpsElapsedMs
        if (ts == 0L || SystemClock.elapsedRealtime() - ts > 1_600L) return 0f
        return latestFps
    }

    // ---- Screenshot capture ----

    private fun captureScreenshot(
        targetMode: Int,
        topPath: String?,
        bottomPath: String?,
        combinedPath: String?,
    ): Boolean {
        val needTop = targetMode == 0 || targetMode == 2
        val needBottom = targetMode == 1 || targetMode == 2

        if (needTop && (topPath == null || !WatchdogPolicy.isValidScreenshotPath(topPath))) return false
        if (needBottom && (bottomPath == null || !WatchdogPolicy.isValidScreenshotPath(bottomPath))) return false
        if (combinedPath != null && !WatchdogPolicy.isValidScreenshotPath(combinedPath)) return false

        File(WatchdogPolicy.SCREENSHOT_DIR_PREFIX).mkdirs()

        val topOk = if (needTop) captureSingleDisplay(Thor.TOP_DISPLAY, topPath!!) else true
        val botOk = if (needBottom) captureSingleDisplay(Thor.BOTTOM_DISPLAY, bottomPath!!) else true
        if (!topOk || !botOk) return false

        if (targetMode == 2 && combinedPath != null && topPath != null && bottomPath != null) {
            return stitchCombinedPng(topPath, bottomPath, combinedPath)
        }
        return true
    }

    private fun captureSingleDisplay(displayId: Int, destPath: String): Boolean {
        val physId = resolvePhysicalDisplayId(displayId)
        if (physId != null) {
            val ok = runCatching {
                val proc = ProcessBuilder("/system/bin/screencap", "-p", "-d", physId.toString()).start()
                val outFile = File(destPath)
                proc.inputStream.use { inp -> FileOutputStream(outFile).use { out -> inp.copyTo(out) } }
                val exited = proc.waitFor(5, TimeUnit.SECONDS)
                if (!exited) proc.destroyForcibly()
                exited && proc.exitValue() == 0 && outFile.length() > 0
            }.getOrDefault(false)
            if (ok) return true
        }
        // Fallback: SurfaceControl.captureDisplay(DisplayCaptureArgs)
        return captureViaSurfaceControl(displayId, physId, destPath)
    }

    private fun resolvePhysicalDisplayId(displayId: Int): Long? {
        runCatching {
            val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager") ?: return@runCatching
            val info = dm.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(dm, displayId)
            val uniqueId = info?.javaClass?.getField("uniqueId")?.get(info) as? String
            if (uniqueId != null && uniqueId.startsWith("local:")) {
                uniqueId.removePrefix("local:").toLongOrNull()?.let { return it }
            }
        }
        val port = if (displayId == Thor.BOTTOM_DISPLAY) PORT_BOTTOM_DISPLAY else PORT_TOP_DISPLAY
        return runCatching {
            val proc = ProcessBuilder("/system/bin/dumpsys", "SurfaceFlinger", "--display-id").start()
            val text = proc.inputStream.bufferedReader().readText()
            proc.waitFor(3, TimeUnit.SECONDS)
            Regex("""Display\s+(\d+)\s+\(HWC display \d+\):\s+port=$port\b""").find(text)
                ?.groupValues?.get(1)?.toLongOrNull()
        }.getOrNull()
    }

    private fun captureViaSurfaceControl(displayId: Int, physId: Long?, destPath: String): Boolean = runCatching {
        val sc = SurfaceControl::class.java
        val token = if (physId != null) {
            sc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType).invoke(null, physId) as? IBinder
        } else {
            sc.getMethod("getInternalDisplayToken").invoke(null) as? IBinder
        } ?: return false
        val argsBuilderClass = Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs\$Builder")
        val builder = argsBuilderClass.getConstructor(IBinder::class.java).newInstance(token)
        val args = argsBuilderClass.getMethod("build").invoke(builder)
        val argsClass = Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs")
        val buffer = sc.getMethod("captureDisplay", argsClass).invoke(null, args) ?: return false
        val bmp = buffer.javaClass.getMethod("asBitmap").invoke(buffer) as? Bitmap ?: return false
        val sw = bmp.copy(Bitmap.Config.ARGB_8888, false)
        try {
            FileOutputStream(destPath).use { sw.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            sw.recycle()
            bmp.recycle()
        }
    }.getOrDefault(false)

    private fun stitchCombinedPng(topPath: String, bottomPath: String, combinedPath: String): Boolean {
        val topBmp = BitmapFactory.decodeFile(topPath) ?: return false
        val botBmp = BitmapFactory.decodeFile(bottomPath) ?: run { topBmp.recycle(); return false }
        val width = maxOf(topBmp.width, botBmp.width)
        val height = topBmp.height + botBmp.height
        val combined = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(combined)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(topBmp, ((width - topBmp.width) / 2f), 0f, null)
            canvas.drawBitmap(botBmp, ((width - botBmp.width) / 2f), topBmp.height.toFloat(), null)
            FileOutputStream(combinedPath).use { combined.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to stitch combined screenshot", t)
            false
        } finally {
            combined.recycle()
            topBmp.recycle()
            botBmp.recycle()
        }
    }

    // ---- Screen Cast state & disconnect ----

    private fun getScreenCastState(): Triple<Boolean, Boolean, String?> {
        // 1. Wi-Fi Display
        runCatching {
            val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager")
            val status = dm?.javaClass?.getMethod("getWifiDisplayStatus")?.invoke(dm)
            if (status != null) {
                val activeState = status.javaClass.getMethod("getActiveDisplayState").invoke(status) as Int
                if (activeState == 1 || activeState == 2) { // CONNECTING=1, CONNECTED=2
                    val activeDisp = status.javaClass.getMethod("getActiveDisplay").invoke(status)
                    val name = activeDisp?.javaClass?.getMethod("getFriendlyDisplayName")?.invoke(activeDisp) as? String
                    return Triple(activeState == 2, activeState == 1, name)
                }
            }
        }
        // 2. Active MediaProjection
        runCatching {
            val mp = getServiceInterface("media_projection", "android.media.projection.IMediaProjectionManager")
            val info = mp?.javaClass?.getMethod("getActiveProjectionInfo")?.invoke(mp)
            if (info != null) {
                val pkg = info.javaClass.getMethod("getPackageName").invoke(info) as? String
                return Triple(true, false, pkg)
            }
        }
        // 3. MediaRouter2Manager remote sessions (@SystemApi, via reflection)
        runCatching {
            val ctx = getOrCreateSystemContext()
            if (ctx != null) {
                val mrmClass = Class.forName("android.media.MediaRouter2Manager")
                val mrm = mrmClass.getMethod("getInstance", Context::class.java).invoke(null, ctx)
                val sessions = mrmClass.getMethod("getRemoteSessions").invoke(mrm) as? List<*>
                val remote = sessions?.firstOrNull()
                if (remote != null) {
                    val name = remote.javaClass.getMethod("getName").invoke(remote)?.toString()
                    return Triple(true, false, name)
                }
            }
        }
        return Triple(false, false, null)
    }

    private fun disconnectScreenCast(): Boolean {
        var didAny = false
        runCatching {
            val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager")
            dm?.javaClass?.getMethod("disconnectWifiDisplay")?.invoke(dm)
            didAny = true
        }
        runCatching {
            val mp = getServiceInterface("media_projection", "android.media.projection.IMediaProjectionManager")
            mp?.javaClass?.getMethod("stopActiveProjection")?.invoke(mp)
            didAny = true
        }
        runCatching {
            val ctx = getOrCreateSystemContext()
            if (ctx != null) {
                val mrmClass = Class.forName("android.media.MediaRouter2Manager")
                val sessionClass = Class.forName("android.media.RoutingSessionInfo")
                val mrm = mrmClass.getMethod("getInstance", Context::class.java).invoke(null, ctx)
                val sessions = mrmClass.getMethod("getRemoteSessions").invoke(mrm) as? List<*> ?: emptyList<Any>()
                val releaseMethod = mrmClass.getMethod("releaseSession", sessionClass)
                for (session in sessions) {
                    if (session != null) {
                        releaseMethod.invoke(mrm, session)
                        didAny = true
                    }
                }
            }
        }
        return didAny
    }

    private val EXCLUDED_TASK_PACKAGES = setOf(
        APP_PACKAGE,
        Thor.STOCK_ASSISTANT,
        "com.android.systemui",
    )
}
