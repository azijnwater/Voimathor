package fi.voima.thor.panel.root

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaRoute2Info
import android.media.session.MediaSession
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.system.Os
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.SurfaceControl
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethod
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.media.RemoteRoutes
import fi.voima.thor.panel.media.SPOTIFY
import fi.voima.thor.panel.media.mediaOutputs
import fi.voima.thor.panel.media.spotifyDevice
import fi.voima.thor.replay.capture.AndroidAudioPlatform
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileOutputStream
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/**
 * On-demand UID 0 Java `app_process` worker for Android 13 Thor hidden-API operations.
 *
 * Launched via `PServerBinder`:
 * `CLASSPATH=<apkPath> exec /system/bin/app_process -Xms2m -Xmx48m /system/bin fi.voima.thor.panel.root.PanelWorkerMain --worker-only`
 */
object PanelWorkerMain {
    private const val TAG = "PanelWorkerMain"
    private const val APP_PACKAGE = fi.voima.thor.BuildConfig.APPLICATION_ID
    private const val IDLE_TIMEOUT_MS = 30_000L
    /** A worker whose client never registered (late or rejected handoff) exits after this. */
    private const val REGISTRATION_TIMEOUT_MS = 10_000L
    /** Short, because `screencap -p` gets its own 5 s after it. */
    private const val RAW_SCREENCAP_TIMEOUT_MS = 2_000L
    private const val STATUS_BAR_DISABLE_FLAGS = 0x00970000
    private const val TYPE_BOOT_PROGRESS = 2021
    private const val PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000
    private const val SURFACE_FLINGER_ADD_FPS_LISTENER = 57
    private const val SURFACE_FLINGER_REMOVE_FPS_LISTENER = 58
    private const val SURFACE_FLINGER_GET_PAGE_FLIP_COUNT = 1013
    private const val SETTINGS_AUTHORITY = "settings"
    private const val SETTINGS_EXTRA_VALUE = "value"
    private const val SETTINGS_EXTRA_USER = "_user"
    private const val SETTINGS_CALLER_TAG = "voima-panel-worker"
    /** DisplayManager.EVENT_FLAG_DISPLAY_BRIGHTNESS, hidden on Android 13. */
    private const val EVENT_FLAG_DISPLAY_BRIGHTNESS = 8L

    private lateinit var mainHandler: Handler
    private lateinit var fpsScheduler: FpsPollScheduler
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

    // FPS tracking state.
    private val fpsTrackingActive = AtomicBoolean(false)
    private val taskFps = TaskFps()
    private var activeFpsListener: IBinder? = null
    private var activeWmFpsCallback: Any? = null

    private val recorder = ManualScreenRecorder { AndroidAudioPlatform(getOrCreateSystemContext()) }
    internal val shots = HeldShots()
    @Volatile private var rawRefused = false
    private val displayWakeCallback = AtomicReference<IBinder?>(null)
    private val displayWakeWatcher = DisplayWakeInputWatcher(onWake = ::notifyDisplayWakeKey)
    private val brightnessCallback = AtomicReference<IBinder?>(null)
    /** Registered while [brightnessCallback] is set; touched only on the main looper. */
    private var brightnessListener: DisplayManager.DisplayListener? = null

    // Cached direct settings IContentProvider state (avoids /system/bin/settings JVM forks).
    private val settingsProviderLock = Any()
    private val settingsProviderToken: IBinder = Binder()
    private val settingsCallExtras: Bundle by lazy { Bundle().apply { putInt(SETTINGS_EXTRA_USER, 0) } }
    private val settingsAttribution: AttributionSource by lazy {
        val uid = Process.myUid()
        AttributionSource.Builder(uid).setPackageName(if (uid == 0) "root" else "com.android.shell").build()
    }
    private var settingsAm: Any? = null
    private var settingsProvider: Any? = null

    private data class CachedServiceInterface(val binder: IBinder, val iface: Any)

    /** Thread-safe, zero-allocation-on-hit reflection cache for a single method signature. */
    private class CachedMethod(
        private val name: String,
        private vararg val params: Class<*>,
    ) {
        @Volatile private var cachedClass: Class<*>? = null
        @Volatile private var cachedMethod: Method? = null
        @Volatile private var missingClass: Class<*>? = null

        fun resolve(owner: Class<*>): Method? {
            if (cachedClass === owner) return cachedMethod
            if (missingClass === owner) return null
            val m = runCatching { owner.getMethod(name, *params) }.getOrNull()
            if (m != null) {
                cachedMethod = m
                cachedClass = owner
            } else {
                missingClass = owner
            }
            return m
        }

        fun require(owner: Class<*>): Method =
            resolve(owner) ?: throw NoSuchMethodException("${owner.name}.$name")
    }

    /** Thread-safe, zero-allocation-on-hit reflection cache for a single public field. */
    private class CachedField(private val name: String) {
        @Volatile private var cachedClass: Class<*>? = null
        @Volatile private var cachedField: Field? = null
        @Volatile private var missingClass: Class<*>? = null

        fun resolve(owner: Class<*>): Field? {
            if (cachedClass === owner) return cachedField
            if (missingClass === owner) return null
            val f = runCatching { owner.getField(name) }.getOrNull()
            if (f != null) {
                cachedField = f
                cachedClass = owner
            } else {
                missingClass = owner
            }
            return f
        }

        fun require(owner: Class<*>): Field =
            resolve(owner) ?: throw NoSuchFieldException("${owner.name}.$name")
    }

    private val serviceManagerGetService: Method? by lazy {
        runCatching {
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
        }.getOrNull()
    }
    private val serviceBinders = ConcurrentHashMap<String, IBinder>()
    private val serviceInterfaces = ConcurrentHashMap<String, CachedServiceInterface>()
    private val stubAsInterfaceCache = ConcurrentHashMap<String, Method>()

    @Volatile private var pmClassForUid: Class<*>? = null
    @Volatile private var pmGetPackageUidMethod: Method? = null

    private val amGetContentProviderExternal = CachedMethod(
        "getContentProviderExternal",
        String::class.java,
        Int::class.javaPrimitiveType!!,
        IBinder::class.java,
        String::class.java,
    )
    private val amGetRunningAppProcesses = CachedMethod("getRunningAppProcesses")
    private val amGetServices = CachedMethod("getServices", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
    private val amKillBackgroundProcesses =
        CachedMethod("killBackgroundProcesses", String::class.java, Int::class.javaPrimitiveType!!)
    private val audioGetPlaybacks = CachedMethod("getActivePlaybackConfigurations")
    private val playbackGetClientUid = CachedMethod("getClientUid")
    private val playbackGetState = CachedMethod("getPlayerState")
    private val amPeekService = CachedMethod("peekService", Intent::class.java, String::class.java, String::class.java)
    private val amRemoveContentProviderExternalAsUser = CachedMethod(
        "removeContentProviderExternalAsUser",
        String::class.java,
        IBinder::class.java,
        Int::class.javaPrimitiveType!!,
    )
    private val holderProviderField = CachedField("provider")
    private val providerCallMethod = CachedMethod(
        "call",
        AttributionSource::class.java,
        String::class.java,
        String::class.java,
        String::class.java,
        Bundle::class.java,
    )

    private val dmSetBrightness = CachedMethod("setBrightness", Int::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!)
    private val dmSetTemporaryBrightness = CachedMethod("setTemporaryBrightness", Int::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!)
    private val dmGetBrightness = CachedMethod("getBrightness", Int::class.javaPrimitiveType!!)
    private val dmGetBrightnessInfo = CachedMethod("getBrightnessInfo", Int::class.javaPrimitiveType!!)
    private val dmGetDisplayInfo = CachedMethod("getDisplayInfo", Int::class.javaPrimitiveType!!)
    private val dmGetWifiDisplayStatus = CachedMethod("getWifiDisplayStatus")
    private val dmDisconnectWifiDisplay = CachedMethod("disconnectWifiDisplay")
    private val brightnessMinField = CachedField("brightnessMinimum")
    private val brightnessMaxField = CachedField("brightnessMaximum")
    private val brightnessAdjustedField = CachedField("adjustedBrightness")
    private val displayInfoUniqueIdField = CachedField("uniqueId")

    private val wmGetPinScreenMode = CachedMethod("getPinScreenMode")
    private val wmSetPinScreenMode = CachedMethod("setPinScreenMode", Int::class.javaPrimitiveType!!)
    private val sbDisable = CachedMethod("disable", Int::class.javaPrimitiveType!!, IBinder::class.java, String::class.java)
    private val lpSetTrustedOverlay = CachedMethod("setTrustedOverlay")
    private val lpPrivateFlagsField = CachedField("privateFlags")

    private val atmGetAllRootTaskInfosOnDisplay = CachedMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType!!)
    private val atmGetFocusedRootTaskInfo = CachedMethod("getFocusedRootTaskInfo")
    private val atmStartActivityFromRecents =
        CachedMethod("startActivityFromRecents", Int::class.javaPrimitiveType!!, android.os.Bundle::class.java)
    private val taskDisplayIdField = CachedField("displayId")
    private val atmMoveRootTaskToDisplay = CachedMethod("moveRootTaskToDisplay", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
    private val atmGetRecentTasks = CachedMethod(
        "getRecentTasks",
        Int::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!,
    )
    private val atmRemoveTask = CachedMethod("removeTask", Int::class.javaPrimitiveType!!)
    private val taskVisibleField = CachedField("visible")
    private val taskConfigurationField = CachedField("configuration")
    private val cfgWindowConfigurationField = CachedField("windowConfiguration")
    private val winCfgGetActivityType = CachedMethod("getActivityType")
    private val winCfgGetWindowingMode = CachedMethod("getWindowingMode")
    private val taskTopActivityField = CachedField("topActivity")
    private val taskBaseActivityField = CachedField("baseActivity")
    private val componentGetPackageName = CachedMethod("getPackageName")
    private val taskIdField = CachedField("taskId")
    private val parceledListGetList = CachedMethod("getList")
    private val recentBaseIntentField = CachedField("baseIntent")
    private val recentPersistentIdField = CachedField("persistentId")

    private val taskFpsCallbackInterface: Class<*>? by lazy {
        runCatching { Class.forName("android.window.ITaskFpsCallback") }.getOrNull()
    }
    private val taskFpsCallbackAsInterface: Method? by lazy {
        runCatching {
            Class.forName("android.window.ITaskFpsCallback\$Stub").getMethod("asInterface", IBinder::class.java)
        }.getOrNull()
    }
    private val wmRegisterTaskFpsCallback: CachedMethod? by lazy {
        taskFpsCallbackInterface?.let { CachedMethod("registerTaskFpsCallback", Int::class.javaPrimitiveType!!, it) }
    }
    private val wmUnregisterTaskFpsCallback: CachedMethod? by lazy {
        taskFpsCallbackInterface?.let { CachedMethod("unregisterTaskFpsCallback", it) }
    }

    private val scGetPhysicalDisplayToken = CachedMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType!!)
    private val scGetInternalDisplayToken = CachedMethod("getInternalDisplayToken")
    private val displayCaptureArgsClass: Class<*>? by lazy {
        runCatching { Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs") }.getOrNull()
    }
    private val displayCaptureArgsBuilderCtor: Constructor<*>? by lazy {
        runCatching {
            Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs\$Builder").getConstructor(IBinder::class.java)
        }.getOrNull()
    }
    private val displayCaptureArgsBuilderBuild = CachedMethod("build")
    private val scCaptureDisplay: CachedMethod? by lazy {
        displayCaptureArgsClass?.let { CachedMethod("captureDisplay", it) }
    }
    private val screenshotBufferAsBitmap = CachedMethod("asBitmap")

    private val wifiDisplayGetActiveState = CachedMethod("getActiveDisplayState")
    private val wifiDisplayGetActiveDisplay = CachedMethod("getActiveDisplay")
    private val wifiDisplayGetFriendlyName = CachedMethod("getFriendlyDisplayName")
    private val mpGetActiveProjectionInfo = CachedMethod("getActiveProjectionInfo")
    private val mpStopActiveProjection = CachedMethod("stopActiveProjection")
    private val mpInfoGetPackageName = CachedMethod("getPackageName")
    private val mediaRouter2ManagerClass: Class<*>? by lazy {
        runCatching { Class.forName("android.media.MediaRouter2Manager") }.getOrNull()
    }
    private val routingSessionInfoClass: Class<*>? by lazy {
        runCatching { Class.forName("android.media.RoutingSessionInfo") }.getOrNull()
    }
    private val mrmGetInstance = CachedMethod("getInstance", Context::class.java)
    private val mrmGetRemoteSessions = CachedMethod("getRemoteSessions")
    private val mrmReleaseSession: CachedMethod? by lazy {
        routingSessionInfoClass?.let { CachedMethod("releaseSession", it) }
    }
    private val routingSessionGetName = CachedMethod("getName")

    private val spmIsCombinedToggleEnabled = CachedMethod("isCombinedToggleSensorPrivacyEnabled", Int::class.javaPrimitiveType!!)
    private val spmIsToggleEnabled = CachedMethod("isToggleSensorPrivacyEnabled", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
    private val spmSetTogglePrivacy = CachedMethod(
        "setToggleSensorPrivacy",
        Int::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!,
        Boolean::class.javaPrimitiveType!!,
    )
    private val spmSetTogglePrivacyForProfileGroup = CachedMethod(
        "setToggleSensorPrivacyForProfileGroup",
        Int::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!,
        Boolean::class.javaPrimitiveType!!,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        exemptHiddenApis()
        Looper.prepareMainLooper()
        mainHandler = Handler(Looper.getMainLooper())
        fpsScheduler = FpsPollScheduler(
            handler = mainHandler,
            onTick = ::refreshFpsTargetTask,
            onStop = ::clearFpsListenerOnMain,
        )
        if (args.firstOrNull() == "--media-routes") {
            Os.setgid(2000)
            Os.setuid(2000)
            val routes = remoteRoutes(args[1], args.getOrNull(2)) ?: exitProcess(1)
            DataOutputStream(System.out).use { out ->
                out.writeUTF(routes.name.orEmpty())
                out.writeInt(routes.targets.size)
                routes.targets.forEach { (id, name) -> out.writeUTF(id); out.writeUTF(name) }
            }
            exitProcess(0)
        }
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
                val disable = Class.forName("android.view.ThreadedRenderer").methods.firstOrNull {
                    it.name == "disable" && it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
                }
                disable?.invoke(null, true)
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
        val pmClass = pm.javaClass
        val getPackageUid = if (pmClassForUid === pmClass) {
            pmGetPackageUidMethod
        } else {
            val found = pmClass.methods.firstOrNull { it.name == "getPackageUid" && it.parameterCount == 3 }
            pmGetPackageUidMethod = found
            pmClassForUid = pmClass
            found
        }
        if (getPackageUid != null) {
            val param1 = getPackageUid.parameterTypes[1]
            val flags: Any = if (param1 == Long::class.javaPrimitiveType) 0L else 0
            (getPackageUid.invoke(pm, APP_PACKAGE, flags, 0) as? Int) ?: -1
        } else {
            -1
        }
    }.getOrDefault(-1)

    private fun deliverBinderToApp(serviceBinder: IBinder): Boolean =
        runCatching { BinderHandoff.deliver(serviceBinder, PanelBinderProvider.METHOD_REGISTER_BINDER) }
            .onFailure { Log.e(TAG, "Binder handoff failed", it) }
            .getOrDefault(false)

    internal fun isPinned(): Boolean {
        val fpsPinned = fpsTrackingActive.get() && interactive
        val coverPinned = topCoverView != null || bottomCoverView != null
        val brightnessPinned = brightnessCallback.get() != null && interactive
        return fpsPinned || coverPinned || recorder.isRecording || shots.needWorker || displayWakeWatcher.isActive || brightnessPinned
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
        stopDisplayWakeWatcher()
        recorder.stop("worker_exit")
        stopFpsTracking()
        brightnessCallback.set(null)
        releaseSettingsProvider()
        runOnMainSync {
            syncBrightnessListenerOnMain()
            setTopScreenBlankedOnMain(blank = false, showCover = false)
            setBottomScreenBlankedOnMain(blank = false, showCover = false)
        }
        exitProcess(0)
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
        if (!latch.await(3, TimeUnit.SECONDS)) Log.w(TAG, "The main thread is busy; not waiting for it any longer")
    }

    internal class WorkerBinder : Binder() {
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
                    fpsScheduler.setInteractive(nowInteractive)
                    if (!nowInteractive) {
                        if (!isPinned()) {
                            reply?.writeNoException()
                            mainHandler.post { if (!interactive) cleanupAndExit() }
                            return true
                        }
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
                    var done = false
                    runOnMainSync { done = setTopScreenBlankedOnMain(blank, showCover) }
                    reply?.writeNoException()
                    reply?.writeInt(if (done) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_SET_BOTTOM_SCREEN_BLANKED -> {
                    val blank = data.readInt() != 0
                    val showCover = data.readInt() != 0
                    var done = false
                    runOnMainSync { done = setBottomScreenBlankedOnMain(blank, showCover) }
                    reply?.writeNoException()
                    reply?.writeInt(if (done) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_WINDOW_SESSION_TRANSACT -> {
                    val sessionBinder = data.readStrongBinder()
                    val txCode = data.readInt()
                    val txFlags = data.readInt()
                    WindowSessionRelay.forward(sessionBinder, txCode, txFlags, data, reply, WindowSessionRelay.addCodes)
                    return true
                }
                WorkerProtocol.TX_SWAP_DISPLAY_TASKS -> {
                    val result = swapDisplayTasks(data.createStringArray().orEmpty().toSet())
                    reply?.writeNoException()
                    reply?.writeInt(result)
                    return true
                }
                WorkerProtocol.TX_RUNNING_SERVICE -> {
                    val service = runningService(data.readString(), data.readString())
                    reply?.writeNoException()
                    reply?.writeStrongBinder(service)
                    return true
                }
                WorkerProtocol.TX_FOCUS_TOP_SCREEN -> {
                    val result = focusTopScreen()
                    reply?.writeNoException()
                    reply?.writeInt(result)
                    return true
                }
                WorkerProtocol.TX_RECENT_TASKS -> {
                    RecentTasks.android.serve(data, reply)
                    return true
                }
                WorkerProtocol.TX_CLEAR_ALL_RECENT_TASKS -> {
                    val cleared = clearAllRecentTasks()
                    reply?.writeNoException()
                    reply?.writeInt(cleared)
                    return true
                }
                WorkerProtocol.TX_CLOSE_BACKGROUND_APPS -> {
                    val closed = closeBackgroundApps()
                    reply?.writeNoException()
                    reply?.writeInt(closed)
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
                    val id = data.readInt()
                    val ok = takeScreenshot(id, targetMode = data.readInt())
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_SAVE_SCREENSHOT -> {
                    val id = data.readInt()
                    val files = List(3) { if (data.readInt() != 0) data.readFileDescriptor() else null }
                    val ok = try {
                        saveScreenshot(id, files[0], files[1], files[2])
                    } finally {
                        files.forEach { runCatching { it?.close() } }
                    }
                    val recording = if (ok) screenRecorded() else WorkerProtocol.RECORDING_UNKNOWN
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    reply?.writeInt(recording)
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
                    val started = if (WatchdogPolicy.isCanonicalRecordingPath(outputPath)) {
                        recorder.start(targetMode, internalAudio, micAudio, fps, outputPath)
                    } else {
                        Log.w(TAG, "Rejected screen recording path: $outputPath")
                        false
                    }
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
                WorkerProtocol.TX_SKIP_SCREENSHOT -> {
                    val surface = data.readTypedObject(SurfaceControl.CREATOR) ?: return false
                    val ok = skipScreenshot(surface)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_SET_BRIGHTNESS_CALLBACK -> {
                    val ok = setBrightnessCallback(data.readStrongBinder())
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_REMOTE_ROUTES -> {
                    val player = data.readString() ?: return false
                    val session = data.readTypedObject(MediaSession.Token.CREATOR)
                    val target = data.readString()
                    val token = Binder.clearCallingIdentity()
                    val routes = try {
                        val name = if (player == SPOTIFY && session != null) spotifyDevice(session) else null
                        val routes = queryRoutes(player, target)
                        if (name != null && routes?.name == null) RemoteRoutes(name, routes?.targets.orEmpty()) else routes
                    } finally {
                        Binder.restoreCallingIdentity(token)
                    } ?: return false
                    reply?.apply {
                        writeNoException()
                        writeString(routes.name)
                        writeInt(routes.targets.size)
                        routes.targets.forEach { (id, name) -> writeString(id); writeString(name) }
                    }
                    return true
                }
                WorkerProtocol.TX_MEDIA_OUTPUTS -> {
                    val select = data.readInt().takeUnless { it == 0 }
                    val token = Binder.clearCallingIdentity()
                    val outputs = try {
                        getOrCreateSystemContext()?.mediaOutputs(select, privileged = true)
                    } finally {
                        Binder.restoreCallingIdentity(token)
                    } ?: return false
                    reply?.apply {
                        writeNoException()
                        writeBoolean(outputs.available)
                        writeBoolean(outputs.manual)
                        writeInt(outputs.devices.size)
                        outputs.devices.forEach {
                            writeInt(it.id)
                            writeString(it.name)
                            writeInt(it.kind.ordinal)
                            writeBoolean(it.active)
                            writeInt(it.battery ?: -1)
                        }
                    }
                    return true
                }
                WorkerProtocol.TX_GET_MIC_MUTED -> {
                    val muted = getMicrophoneMuted()
                    reply?.writeNoException()
                    reply?.writeInt(when (muted) { true -> 1; false -> 0; null -> -1 })
                    return true
                }
                WorkerProtocol.TX_SET_MIC_MUTED -> {
                    val muted = data.readInt() != 0
                    val ok = setMicrophoneMuted(muted)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                WorkerProtocol.TX_SET_DISPLAY_WAKE_ON_KEY -> {
                    val callback = data.readStrongBinder()
                    setDisplayWakeCallback(callback)
                    reply?.writeNoException()
                    reply?.writeInt(1)
                    return true
                }
                WorkerProtocol.TX_GET_SF_FLIPS -> {
                    val flips = getSurfaceFlingerFlips()
                    reply?.writeNoException()
                    reply?.writeLong(flips ?: -1L)
                    return true
                }
                WorkerProtocol.TX_PUT_SETTING -> {
                    val namespace = data.readString() ?: ""
                    val key = data.readString() ?: ""
                    val value = data.readString() ?: ""
                    val ok = putSetting(namespace, key, value)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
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
        reply.writeInt(if (state.internalAudioActive) 1 else 0)
        reply.writeInt(if (state.micAudioActive) 1 else 0)
    }

    // ---- System service reflection helpers (cached) ----

    private fun getServiceBinder(name: String): IBinder? {
        serviceBinders[name]?.takeIf { it.isBinderAlive }?.let { return it }
        val fresh = runCatching {
            serviceManagerGetService?.invoke(null, name) as? IBinder
        }.getOrNull()
        if (fresh != null && fresh.isBinderAlive) {
            serviceBinders[name] = fresh
        } else {
            serviceBinders.remove(name)
        }
        return fresh
    }

    /** Root passes the check that closes the service to apps. Only what others already bound with the same intent is found. */
    private fun runningService(action: String?, component: String?): IBinder? = runCatching {
        val am = getServiceInterface("activity", "android.app.IActivityManager") ?: error("activity service unavailable")
        val intent = Intent(action).setComponent(ComponentName.unflattenFromString(component.orEmpty()))
        amPeekService.require(am.javaClass).invoke(am, intent, null, "com.android.shell") as? IBinder
    }.onFailure { Log.w(TAG, "running service $component", it) }.getOrNull()

    private fun getServiceInterface(serviceName: String, interfaceName: String): Any? {
        val cacheKey = "$serviceName#$interfaceName"
        val binder = getServiceBinder(serviceName) ?: run {
            serviceInterfaces.remove(cacheKey)
            return null
        }
        val cached = serviceInterfaces[cacheKey]
        if (cached != null && cached.binder === binder && binder.isBinderAlive) {
            return cached.iface
        }
        val iface = runCatching {
            val asInterface = stubAsInterfaceCache[interfaceName] ?: run {
                val m = Class.forName("$interfaceName\$Stub").getMethod("asInterface", IBinder::class.java)
                stubAsInterfaceCache.putIfAbsent(interfaceName, m) ?: m
            }
            asInterface.invoke(null, binder)
        }.getOrNull() ?: return null
        if (binder.isBinderAlive) {
            serviceInterfaces[cacheKey] = CachedServiceInterface(binder, iface)
        }
        return iface
    }

    // ---- Direct Settings IContentProvider write ----

    private fun putSetting(namespace: String, key: String, value: String): Boolean {
        if (!WatchdogPolicy.isValidSettingNamespace(namespace) || !WatchdogPolicy.isValidSettingKey(key)) {
            return false
        }
        synchronized(settingsProviderLock) {
            return runCatching {
                val provider = acquireSettingsProvider() ?: return false
                settingsCallExtras.putString(SETTINGS_EXTRA_VALUE, value)
                providerCallMethod.require(provider.javaClass).invoke(
                    provider,
                    settingsAttribution,
                    SETTINGS_AUTHORITY,
                    "PUT_$namespace",
                    key,
                    settingsCallExtras,
                )
                true
            }.onFailure {
                releaseSettingsProviderLocked()
            }.getOrDefault(false)
        }
    }

    private fun acquireSettingsProvider(): Any? {
        val existing = settingsProvider
        if (existing != null) {
            val alive = (existing as? IInterface)?.asBinder()?.isBinderAlive ?: true
            if (alive) return existing
            releaseSettingsProviderLocked()
        }
        val am = getServiceInterface("activity", "android.app.IActivityManager") ?: return null
        val holder = amGetContentProviderExternal.require(am.javaClass)
            .invoke(am, SETTINGS_AUTHORITY, 0, settingsProviderToken, SETTINGS_CALLER_TAG)
            ?: return null
        val provider = holderProviderField.require(holder.javaClass).get(holder) ?: return null
        settingsAm = am
        settingsProvider = provider
        return provider
    }

    private fun releaseSettingsProvider() {
        synchronized(settingsProviderLock) {
            releaseSettingsProviderLocked()
        }
    }

    private fun releaseSettingsProviderLocked() {
        val am = settingsAm
        settingsAm = null
        settingsProvider = null
        if (am != null) {
            runCatching {
                amRemoveContentProviderExternalAsUser.resolve(am.javaClass)
                    ?.invoke(am, SETTINGS_AUTHORITY, settingsProviderToken, 0)
            }
        }
    }

    // ---- Direct SurfaceFlinger page-flip counter (tx 1013) ----

    private fun getSurfaceFlingerFlips(): Long? {
        val sf = getServiceBinder("SurfaceFlinger") ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("android.ui.ISurfaceComposer")
            if (!sf.transact(SURFACE_FLINGER_GET_PAGE_FLIP_COUNT, data, reply, 0)) return null
            if (reply.dataSize() < 4) return null
            reply.setDataPosition(0)
            reply.readInt().toLong() and 0xFFFF_FFFFL
        } catch (_: Throwable) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    // ---- Brightness ----

    private fun setBrightness(displayId: Int, brightness: Float, temporary: Boolean): Boolean = runCatching {
        val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager") ?: return false
        val method = if (temporary) dmSetTemporaryBrightness else dmSetBrightness
        method.require(dm.javaClass).invoke(dm, displayId, brightness)
        true
    }.getOrDefault(false)

    private fun getBrightness(displayId: Int): FloatArray? = runCatching {
        val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager") ?: return null
        val dmClass = dm.javaClass
        val raw = dmGetBrightness.require(dmClass).invoke(dm, displayId) as Float
        var min = 0f
        var max = 1f
        var adjusted = raw
        runCatching {
            val info = dmGetBrightnessInfo.resolve(dmClass)?.invoke(dm, displayId)
            if (info != null) {
                val c = info.javaClass
                min = brightnessMinField.require(c).getFloat(info)
                max = brightnessMaxField.require(c).getFloat(info)
                adjusted = brightnessAdjustedField.require(c).getFloat(info)
            }
        }
        floatArrayOf(raw, min, max, adjusted)
    }.getOrNull()

    // ---- IME Pin Screen Mode ----

    private fun getPinScreenMode(): Int = runCatching {
        val wm = getServiceInterface("window", "android.view.IWindowManager") ?: return -1
        wmGetPinScreenMode.require(wm.javaClass).invoke(wm) as Int
    }.getOrDefault(-1)

    private fun setPinScreenMode(mode: Int): Boolean = runCatching {
        val wm = getServiceInterface("window", "android.view.IWindowManager") ?: return false
        wmSetPinScreenMode.require(wm.javaClass).invoke(wm, mode)
        true
    }.getOrDefault(false)

    // ---- Screen blanking cover windows ----

    private fun coverNotShown(screen: String, why: String, error: Throwable? = null): Boolean {
        Log.w(TAG, "The cover of the $screen screen is not shown: $why", error)
        return false
    }

    /** False when a cover was asked for and isn't there. */
    private fun setTopScreenBlankedOnMain(blank: Boolean, showCover: Boolean): Boolean {
        // Hide/restore status bar expand, notification icons/alerts, system info, and clock.
        runCatching {
            val sb = getServiceInterface("statusbar", "com.android.internal.statusbar.IStatusBarService")
            if (sb != null) {
                sbDisable.resolve(sb.javaClass)
                    ?.invoke(sb, if (blank) STATUS_BAR_DISABLE_FLAGS else 0, statusBarToken, "android")
            }
        }

        if (blank && showCover) {
            if (topCoverView != null) return true
            val ctx = getOrCreateSystemContext() ?: return coverNotShown("top", "no system context")
            val dm = ctx.getSystemService(DisplayManager::class.java) ?: return coverNotShown("top", "no display service")
            val display = dm.getDisplay(Thor.TOP_DISPLAY) ?: return coverNotShown("top", "the screen is not there")
            val displayCtx = ctx.createDisplayContext(display)
            val wm = displayCtx.getSystemService(WindowManager::class.java) ?: return coverNotShown("top", "no window service")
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
                    WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.OPAQUE,
            ).apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = "VoimaTopBlankCover"
                applyTrustedOverlay(this)
            }
            runCatching {
                wm.addView(view, lp)
                topCoverView = view
                topCoverWm = wm
            }.onFailure { return coverNotShown("top", "the window was refused", it) }
        } else {
            val v = topCoverView
            val wm = topCoverWm
            topCoverView = null
            topCoverWm = null
            if (v != null && wm != null) {
                runCatching { wm.removeViewImmediate(v) }
            }
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun setBottomScreenBlankedOnMain(blank: Boolean, showCover: Boolean): Boolean {
        if (blank && showCover) {
            if (bottomCoverView != null) return true
            val ctx = getOrCreateSystemContext() ?: return coverNotShown("bottom", "no system context")
            val dm = ctx.getSystemService(DisplayManager::class.java) ?: return coverNotShown("bottom", "no display service")
            val display = dm.getDisplay(Thor.BOTTOM_DISPLAY) ?: return coverNotShown("bottom", "the screen is not there")
            val displayCtx = ctx.createDisplayContext(display)
            val wm = displayCtx.getSystemService(WindowManager::class.java) ?: return coverNotShown("bottom", "no window service")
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
                    WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.OPAQUE,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = "VoimaBottomBlankCover"
                applyTrustedOverlay(this)
            }
            runCatching {
                wm.addView(view, lp)
                bottomCoverView = view
                bottomCoverWm = wm
            }.onFailure { return coverNotShown("bottom", "the window was refused", it) }
        } else {
            val v = bottomCoverView
            val wm = bottomCoverWm
            bottomCoverView = null
            bottomCoverWm = null
            if (v != null && wm != null) {
                runCatching { wm.removeViewImmediate(v) }
            }
        }
        return true
    }

    // ---- IWindowSession relay for type 2021 overlays ----

    /**
     * Marks a UID 0 `FLAG_NOT_TOUCHABLE` opaque cover window as a trusted overlay so Android 12+
     * `InputDispatcher` does not drop touches targeting Voimathor's touchable cover view underneath
     * (cross-UID untrusted touch occlusion).
     */
    internal fun applyTrustedOverlay(lp: WindowManager.LayoutParams) {
        val lpClass = lp.javaClass
        val setMethod = lpSetTrustedOverlay.resolve(lpClass)
        val called = setMethod != null && runCatching {
            setMethod.invoke(lp)
            true
        }.getOrDefault(false)
        if (!called) {
            runCatching {
                val field = lpPrivateFlagsField.resolve(lpClass) ?: return
                field.setInt(lp, field.getInt(lp) or PRIVATE_FLAG_TRUSTED_OVERLAY)
            }
        }
    }

    // ---- Display task swap & recent task clear ----

    /** Returns `1` on full swap, `0` if nothing to swap, `2` on partial move (top moved, bottom failed), `-1` on failure. */
    private fun swapDisplayTasks(stay: Set<String>): Int = runCatching {
        val atm = getServiceInterface("activity_task", "android.app.IActivityTaskManager") ?: return -1
        val topTaskId = findTopVisibleStandardTaskId(atm, Thor.TOP_DISPLAY, stay)
        val botTaskId = findTopVisibleStandardTaskId(atm, Thor.BOTTOM_DISPLAY, stay)
        if (topTaskId < 0 && botTaskId < 0) return 0

        val moveMethod = atmMoveRootTaskToDisplay.require(atm.javaClass)
        val topMoved = if (topTaskId >= 0) {
            runCatching { moveMethod.invoke(atm, topTaskId, Thor.BOTTOM_DISPLAY); true }.getOrDefault(false)
        } else {
            false
        }
        val botMoved = if (botTaskId >= 0) {
            runCatching { moveMethod.invoke(atm, botTaskId, Thor.TOP_DISPLAY); true }.getOrDefault(false)
        } else {
            false
        }
        when {
            topTaskId >= 0 && botTaskId >= 0 -> when {
                topMoved && botMoved -> 1
                topMoved || botMoved -> 2
                else -> -1
            }
            topMoved || botMoved -> 1
            else -> -1
        }
    }.onFailure { Log.w(TAG, "swapDisplayTasks failed", it) }.getOrDefault(-1)

    /** The app in front on [displayId], leaving out the packages in [skip]. */
    private fun findTopVisibleStandardTaskId(atm: Any, displayId: Int, skip: Set<String> = emptySet()): Int {
        val infos = atmGetAllRootTaskInfosOnDisplay.require(atm.javaClass)
            .invoke(atm, displayId) as? List<*> ?: return -1
        for (info in infos) {
            if (info == null) continue
            val c = info.javaClass
            val visible = runCatching { taskVisibleField.require(c).getBoolean(info) }.getOrDefault(false)
            if (!visible) continue
            val winCfg = runCatching {
                taskConfigurationField.require(c).get(info)?.let { cfgWindowConfigurationField.require(it.javaClass).get(it) }
            }.getOrNull()
            fun read(getter: CachedMethod) = winCfg?.let { runCatching { getter.require(it.javaClass).invoke(it) as Int }.getOrNull() }
            if ((read(winCfgGetActivityType) ?: ACTIVITY_TYPE_STANDARD) != ACTIVITY_TYPE_STANDARD) continue
            // A picture-in-picture window floats over the app that is really in front.
            if (read(winCfgGetWindowingMode) == WINDOWING_MODE_PINNED) continue
            val topActivity = runCatching { taskTopActivityField.resolve(c)?.get(info) }.getOrNull()
            val pkg = when (topActivity) {
                is ComponentName -> topActivity.packageName
                null -> null
                else -> runCatching {
                    componentGetPackageName.resolve(topActivity.javaClass)?.invoke(topActivity) as? String
                }.getOrNull()
            }
            if (pkg in EXCLUDED_TASK_PACKAGES || pkg in skip) continue
            val taskId = runCatching { taskIdField.require(c).getInt(info) }.getOrDefault(-1)
            if (taskId >= 0) return taskId
        }
        return -1
    }

    /**
     * Keys go to the screen that was used last. Of Android's ways to change that, only starting the top screen's task
     * again from Recents works on the Thor; the task itself isn't restarted.
     */
    private fun focusTopScreen(): Int = runCatching {
        val atm = getServiceInterface("activity_task", "android.app.IActivityTaskManager") ?: return -1
        val focused = atmGetFocusedRootTaskInfo.require(atm.javaClass).invoke(atm)
        if (focused != null && taskDisplayIdField.require(focused.javaClass).getInt(focused) != Thor.BOTTOM_DISPLAY) return 0
        val taskId = findTopVisibleStandardTaskId(atm, Thor.TOP_DISPLAY)
        if (taskId >= 0) {
            atmStartActivityFromRecents.require(atm.javaClass).invoke(atm, taskId, null)
            return 1
        }
        // The home screen is no task Recents can start.
        val ctx = getOrCreateSystemContext() ?: return -1
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(home, android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Thor.TOP_DISPLAY).toBundle())
        1
    }.onFailure { Log.w(TAG, "focusTopScreen failed", it) }.getOrDefault(-1)

    private fun findVisibleTaskIdsOnDisplay(atm: Any, displayId: Int): Set<Int>? {
        val infos = runCatching {
            atmGetAllRootTaskInfosOnDisplay.require(atm.javaClass).invoke(atm, displayId) as? List<*>
        }.getOrNull() ?: return null
        val visibleIds = mutableSetOf<Int>()
        for (info in infos) {
            if (info == null) continue
            val c = info.javaClass
            val visible = runCatching { taskVisibleField.require(c).getBoolean(info) }.getOrDefault(false)
            if (!visible) continue
            val taskId = runCatching { taskIdField.require(c).getInt(info) }.getOrDefault(-1)
            if (taskId >= 0) visibleIds += taskId
        }
        return visibleIds
    }

    private fun clearAllRecentTasks(): Int = runCatching {
        val atm = getServiceInterface("activity_task", "android.app.IActivityTaskManager") ?: return -1
        val atmClass = atm.javaClass
        val topVisible = findVisibleTaskIdsOnDisplay(atm, Thor.TOP_DISPLAY) ?: return -1
        val bottomVisible = findVisibleTaskIdsOnDisplay(atm, Thor.BOTTOM_DISPLAY) ?: return -1
        val visibleTaskIds = topVisible + bottomVisible
        val launchers = resolveLauncherPackages()
        val parceled = atmGetRecentTasks.require(atmClass)
            .invoke(atm, 256, 2 /* RECENT_IGNORE_UNAVAILABLE */, 0)
        val list = parceled?.let { parceledListGetList.resolve(it.javaClass)?.invoke(it) as? List<*> } ?: return 0
        val removeMethod = atmRemoveTask.require(atmClass)
        var cleared = 0
        for (task in list) {
            if (task == null) continue
            val c = task.javaClass
            val baseIntent = runCatching { recentBaseIntentField.resolve(c)?.get(task) as? Intent }.getOrNull()
            val pkg = baseIntent?.component?.packageName ?: baseIntent?.`package`
            if (pkg != null && (pkg in EXCLUDED_TASK_PACKAGES || pkg in launchers)) continue
            val taskId = runCatching { recentPersistentIdField.require(c).getInt(task) }.getOrDefault(-1)
            if (taskId in visibleTaskIds) continue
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

    // ---- Clean Memory ----

    /**
     * Android tells an app only about its own processes; root gets all of them. Whatever can't be read ends this before
     * anything is closed, as an app missing from one of these lists could be the game.
     *
     * killBackgroundProcesses and not a force-stop: Android then looks once more and leaves a process that is in use by
     * now, or that has the closed app's code loaded. A force-stopped app also gets no alarms or messages until it is opened.
     */
    private fun closeBackgroundApps(): Int = runCatching {
        val am = getServiceInterface("activity", "android.app.IActivityManager") ?: error("activity service unavailable")
        val pm = (getOrCreateSystemContext() ?: error("no system context")).packageManager
        fun running() = (amGetRunningAppProcesses.require(am.javaClass).invoke(am) as List<*>)
            .map { it as ActivityManager.RunningAppProcessInfo }
        val processes = running()
        check(processes.any { APP_PACKAGE in it.pkgList.orEmpty() }) { "not the whole list of processes" }
        val services = (amGetServices.require(am.javaClass).invoke(am, Int.MAX_VALUE, 0) as List<*>)
            .map { (it as ActivityManager.RunningServiceInfo).service.packageName }
        val launchers = resolveLauncherPackages().ifEmpty { error("no launcher found") }
        val keyboards = pm.queryIntentServices(Intent(InputMethod.SERVICE_INTERFACE), PackageManager.MATCH_DISABLED_COMPONENTS)
            .map { it.serviceInfo.packageName }.ifEmpty { error("no keyboard found") }

        val apps = appsToClose(
            processes = processes,
            spare = PROTECTED_PACKAGES + services + launchers + keyboards + packagesOnScreens(),
            spareUids = playingUids(),
            isPlayersApp = { isPlayersApp(runCatching { pm.getApplicationInfo(it, 0) }.getOrNull()) },
        )
        if (apps.isEmpty()) return 0
        val close = amKillBackgroundProcesses.require(am.javaClass)
        apps.forEach { close.invoke(am, it, USER_ALL) }
        closedApps(apps, before = processes, after = running())
    }.onFailure { Log.w(TAG, "closeBackgroundApps failed", it) }.getOrDefault(-1)

    private fun packagesOnScreens(): Set<String> {
        val atm = getServiceInterface("activity_task", "android.app.IActivityTaskManager") ?: error("task service unavailable")
        return listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY).flatMap { display ->
            val tasks = atmGetAllRootTaskInfosOnDisplay.require(atm.javaClass).invoke(atm, display) as List<*>
            appsInSight(tasks.map { task ->
                val type = task!!.javaClass
                val configuration = taskConfigurationField.require(type).get(task)!!
                val window = cfgWindowConfigurationField.require(configuration.javaClass).get(configuration)!!
                ScreenTask(
                    packages = listOf(taskTopActivityField, taskBaseActivityField)
                        .mapNotNull { (it.require(type).get(task) as ComponentName?)?.packageName },
                    visible = taskVisibleField.require(type).getBoolean(task),
                    floating = winCfgGetWindowingMode.require(window.javaClass).invoke(window) == WINDOWING_MODE_PINNED,
                )
            })
        }.toSet()
    }

    private fun playingUids(): Set<Int> {
        val audio = getServiceInterface("audio", "android.media.IAudioService") ?: error("audio service unavailable")
        return (audioGetPlaybacks.require(audio.javaClass).invoke(audio) as List<*>)
            .map { it as AudioPlaybackConfiguration }
            .filter { playbackGetState.require(it.javaClass).invoke(it) == PLAYER_STATE_STARTED }
            .map { playbackGetClientUid.require(it.javaClass).invoke(it) as Int }
            .onEach { check(it >= 0) { "Android doesn't say who plays" } }
            .toSet()
    }

    // ---- FPS Tracking ----

    private fun setFpsTrackingActive(active: Boolean) {
        fpsTrackingActive.set(active)
        fpsScheduler.setActive(active)
    }

    private fun stopFpsTracking() {
        fpsTrackingActive.set(false)
        if (::fpsScheduler.isInitialized) {
            fpsScheduler.stopNow()
        } else {
            clearFpsListenerOnMain()
        }
    }

    private fun clearFpsListenerOnMain() {
        unregisterActiveFpsListener()
        taskFps.follow(-1)
    }

    private fun refreshFpsTargetTask() {
        if (!fpsTrackingActive.get() || !interactive) return
        val atm = getServiceInterface("activity_task", "android.app.IActivityTaskManager") ?: return
        val topBlanked = topCoverView != null
        val targetTaskId = if (!topBlanked) {
            findTopVisibleStandardTaskId(atm, Thor.TOP_DISPLAY).takeIf { it >= 0 }
                ?: findTopVisibleStandardTaskId(atm, Thor.BOTTOM_DISPLAY)
        } else {
            findTopVisibleStandardTaskId(atm, Thor.BOTTOM_DISPLAY)
        }
        // Guard against a stop or screen-off arriving while the binder task lookup was in flight.
        if (!fpsTrackingActive.get() || !interactive) return
        if (targetTaskId == taskFps.task) return
        unregisterActiveFpsListener()
        taskFps.follow(targetTaskId)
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
                            taskFps.report(taskId, data.readFloat())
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
            val asInterface = taskFpsCallbackAsInterface ?: return
            val registerMethod = wmRegisterTaskFpsCallback?.resolve(wm.javaClass) ?: return
            val proxy = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == IBinder.FIRST_CALL_TRANSACTION) {
                        runCatching {
                            data.enforceInterface("android.window.ITaskFpsCallback")
                            taskFps.report(taskId, data.readFloat())
                        }
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
            val cb = asInterface.invoke(null, proxy)
            registerMethod.invoke(wm, taskId, cb)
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
                wmUnregisterTaskFpsCallback?.resolve(wm.javaClass)?.invoke(wm, wmCb)
            }
        }
    }

    private fun getGameFps(): Float = taskFps.read()

    // ---- Screenshot capture ----

    /**
     * Takes the pixels of the wanted screens and keeps them under [id] for [saveScreenshot]. No PNG is made here: the panel
     * is away for this, and with both screens the second picture is from the moment the first one is done.
     */
    private fun takeScreenshot(id: Int, targetMode: Int): Boolean {
        val startedMs = SystemClock.elapsedRealtime()
        val displays = when (targetMode) {
            0 -> listOf(Thor.TOP_DISPLAY)
            1 -> listOf(Thor.BOTTOM_DISPLAY)
            else -> listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY)
        }
        val pictures = mutableListOf<ScreenPicture>()
        for (display in displays) {
            pictures += screenPicture(display) ?: run { pictures.forEach { it.recycle() }; return false }
        }
        shots.keep(id, pictures)
        val kinds = pictures.joinToString { if (it.isRaw) "raw" else "png" }
        Log.i(TAG, "Screenshot $id taken in ${SystemClock.elapsedRealtime() - startedMs} ms ($kinds)")
        return true
    }

    /**
     * Writes PNGs into the files the app opened (its default folder or one the user picked): [top] and/or [bottom]
     * for each screen, or both screens stitched into [both]. The worker never picks a path itself. Lets go of the
     * pictures in any case, so without files it only does that.
     */
    private fun saveScreenshot(
        id: Int,
        top: ParcelFileDescriptor?,
        bottom: ParcelFileDescriptor?,
        both: ParcelFileDescriptor?,
    ): Boolean {
        val pictures = shots[id] ?: return false
        val startedMs = SystemClock.elapsedRealtime()
        val single = listOfNotNull(top, bottom)
        return try {
            when {
                both != null && pictures.size == 2 ->
                    FileOutputStream(both.fileDescriptor).use { ScreenPicture.writeBoth(pictures[0], pictures[1], it) }
                both == null && single.size == pictures.size ->
                    pictures.zip(single).all { (picture, file) -> FileOutputStream(file.fileDescriptor).use(picture::writePng) }
                else -> false
            }.also { Log.i(TAG, "Screenshot $id saved=$it in ${SystemClock.elapsedRealtime() - startedMs} ms") }
        } catch (t: Throwable) {
            Log.w(TAG, "Screenshot $id was not saved", t)
            false
        } finally {
            shots.remove(id)
            pictures.forEach { it.recycle() }
        }
    }

    private fun screenPicture(displayId: Int): ScreenPicture? =
        rawScreencap(displayId)?.let { ScreenPicture(it) }
            ?: screencapPng(displayId)?.let { ScreenPicture(it) }
            ?: surfaceControlBitmap(displayId)?.let { ScreenPicture(it) }

    /** `screencap` without a PNG. After one answer that isn't as expected this worker doesn't ask for it again. */
    private fun rawScreencap(displayId: Int): Bitmap? {
        if (rawRefused) return null
        val physId = resolvePhysicalDisplayId(displayId) ?: return null
        return runCatching {
            ProcessBuilder("/system/bin/screencap", "-d", physId.toString()).start()
                .readWithin(RAW_SCREENCAP_TIMEOUT_MS, RawScreencap::read).getOrThrow()
        }.onFailure {
            rawRefused = true
            Log.w(TAG, "Raw screencap can't be used, taking PNGs", it)
        }.getOrNull()
    }

    /** `screencap -p` of one display, read whole, so a failed run never leaves half a file. */
    private fun screencapPng(displayId: Int): ByteArray? {
        val physId = resolvePhysicalDisplayId(displayId) ?: return null
        return runCatching {
            ProcessBuilder("/system/bin/screencap", "-p", "-d", physId.toString()).start()
                .outputWithin(5_000L)?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun resolvePhysicalDisplayId(displayId: Int): Long? {
        runCatching {
            val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager") ?: return@runCatching
            val info = dmGetDisplayInfo.resolve(dm.javaClass)?.invoke(dm, displayId)
            val uniqueId = info?.let { displayInfoUniqueIdField.resolve(it.javaClass)?.get(it) as? String }
            if (uniqueId != null && uniqueId.startsWith("local:")) {
                uniqueId.removePrefix("local:").toLongOrNull()?.let { return it }
            }
        }
        val port = Thor.profile.run { if (displayId == bottomDisplay) bottomPort else topPort }
        return runCatching {
            val text = ProcessBuilder("/system/bin/dumpsys", "SurfaceFlinger", "--display-id").start()
                .outputWithin(3_000L)?.decodeToString() ?: return null
            Regex("""Display\s+(\d+)\s+\(HWC display \d+\):\s+port=$port\b""").find(text)
                ?.groupValues?.get(1)?.toLongOrNull()
        }.getOrNull()
    }

    /** Fallback: SurfaceControl.captureDisplay(DisplayCaptureArgs), as a software bitmap. */
    private fun surfaceControlBitmap(displayId: Int): Bitmap? = runCatching {
        val physId = resolvePhysicalDisplayId(displayId)
        val sc = SurfaceControl::class.java
        val token = if (physId != null) {
            scGetPhysicalDisplayToken.require(sc).invoke(null, physId) as? IBinder
        } else {
            scGetInternalDisplayToken.require(sc).invoke(null) as? IBinder
        } ?: return null
        val builderCtor = displayCaptureArgsBuilderCtor ?: return null
        val builder = builderCtor.newInstance(token)
        val args = displayCaptureArgsBuilderBuild.require(builder.javaClass).invoke(builder)
        val buffer = scCaptureDisplay?.require(sc)?.invoke(null, args) ?: return null
        val bmp = screenshotBufferAsBitmap.require(buffer.javaClass).invoke(buffer) as? Bitmap ?: return null
        try {
            bmp.copy(Bitmap.Config.ARGB_8888, false)
        } finally {
            bmp.recycle()
        }
    }.getOrNull()

    /** Our own recording, or another app that takes the screen through Android: its recorder, a recorder app, a cast. */
    private fun screenRecorded(): Int = runCatching {
        if (recorder.isRecording) return WorkerProtocol.RECORDING_YES
        val mp = getServiceInterface("media_projection", "android.media.projection.IMediaProjectionManager")
            ?: return WorkerProtocol.RECORDING_UNKNOWN
        val info = mpGetActiveProjectionInfo.require(mp.javaClass).invoke(mp)
        if (info != null) WorkerProtocol.RECORDING_YES else WorkerProtocol.RECORDING_NO
    }.getOrDefault(WorkerProtocol.RECORDING_UNKNOWN)

    // ---- Screen Cast state & disconnect ----

    private fun getScreenCastState(): Triple<Boolean, Boolean, String?> {
        // 1. Wi-Fi Display
        runCatching {
            val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager")
            val status = dm?.let { dmGetWifiDisplayStatus.resolve(it.javaClass)?.invoke(it) }
            if (status != null) {
                val statusClass = status.javaClass
                val activeState = wifiDisplayGetActiveState.require(statusClass).invoke(status) as Int
                if (activeState == 1 || activeState == 2) { // CONNECTING=1, CONNECTED=2
                    val activeDisp = wifiDisplayGetActiveDisplay.resolve(statusClass)?.invoke(status)
                    val name = activeDisp?.let {
                        wifiDisplayGetFriendlyName.resolve(it.javaClass)?.invoke(it) as? String
                    }
                    return Triple(activeState == 2, activeState == 1, name)
                }
            }
        }
        // 2. Active MediaProjection
        runCatching {
            val mp = getServiceInterface("media_projection", "android.media.projection.IMediaProjectionManager")
            val info = mp?.let { mpGetActiveProjectionInfo.resolve(it.javaClass)?.invoke(it) }
            if (info != null) {
                val pkg = mpInfoGetPackageName.resolve(info.javaClass)?.invoke(info) as? String
                return Triple(true, false, pkg)
            }
        }
        // 3. MediaRouter2Manager remote sessions (@SystemApi, via reflection)
        runCatching {
            val ctx = getOrCreateSystemContext()
            val mrmClass = mediaRouter2ManagerClass
            if (ctx != null && mrmClass != null) {
                val mrm = mrmGetInstance.require(mrmClass).invoke(null, ctx)
                val sessions = mrmGetRemoteSessions.require(mrmClass).invoke(mrm) as? List<*>
                val remote = sessions?.firstOrNull()
                if (remote != null) {
                    val name = routingSessionGetName.resolve(remote.javaClass)?.invoke(remote)?.toString()
                    return Triple(true, false, name)
                }
            }
        }
        return Triple(false, false, null)
    }

    private fun spotifyDevice(token: MediaSession.Token): String? = runCatching {
        val service = getServiceInterface("notification", "android.app.INotificationManager") ?: return null
        val slice = service.javaClass.getMethod("getAppActiveNotifications", String::class.java, Int::class.javaPrimitiveType)
            .invoke(service, SPOTIFY, 0)
        val notices = slice.javaClass.getMethod("getList").invoke(slice) as List<*>
        notices.filterIsInstance<StatusBarNotification>().firstNotNullOfOrNull {
            if (it.packageName == SPOTIFY) it.notification.spotifyDevice(token) else null
        }
    }.onFailure { Log.w(TAG, "Spotify destination unavailable", it) }.getOrNull()

    // MediaRouter validates the calling package against its UID. Drop to shell in a short-lived process,
    // leaving the panel worker and its other Binder clients alone.
    private fun queryRoutes(player: String, target: String?): RemoteRoutes? = runCatching {
        val args = listOfNotNull("/system/bin/app_process", "-Xms2m", "-Xmx48m", "/system/bin",
            PanelWorkerMain::class.java.name, "--media-routes", player, target)
        val child = ProcessBuilder(args).start()
        try {
            if (!child.waitFor(3, TimeUnit.SECONDS) || child.exitValue() != 0) return null
            DataInputStream(child.inputStream).use { input ->
                RemoteRoutes(input.readUTF().ifEmpty { null }, buildMap {
                    repeat(input.readInt()) { put(input.readUTF(), input.readUTF()) }
                })
            }
        } finally {
            child.destroy()
        }
    }.getOrNull()

    // Android 13 has MediaRoute2Info.getType too, but hidden, and this process may call hidden methods.
    @SuppressLint("NewApi")
    private fun remoteRoutes(player: String, target: String?): RemoteRoutes? = runCatching {
        val context = getOrCreateSystemContext() ?: return null
        val type = mediaRouter2ManagerClass ?: return null
        val sessionType = routingSessionInfoClass ?: return null
        // app_process lacks the media services normally initialized by Zygote.
        val init = Class.forName("android.media.MediaFrameworkPlatformInitializer")
        if (init.getMethod("getMediaServiceManager").invoke(null) == null) {
            val service = Class.forName("android.media.MediaServiceManager")
            init.getMethod("setMediaServiceManager", service).invoke(null, service.getConstructor().newInstance())
        }
        val shell = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName() = "com.android.shell"
        }
        val manager = mrmGetInstance.require(type).invoke(null, shell)
        // Every player has a local system session, even while Connect is playing elsewhere.
        val sessions = mrmGetRemoteSessions.require(type).invoke(manager) as List<*>
        val client = sessionType.getMethod("getClientPackageName")
        val session = sessions.singleOrNull { client.invoke(it) == player } ?: return RemoteRoutes()
        fun routes(method: String) = (type.getMethod(method, sessionType).invoke(manager, session) as List<*>)
            .filterIsInstance<MediaRoute2Info>()
        val name = routes("getSelectedRoutes").singleOrNull()?.name ?: routingSessionGetName.require(sessionType).invoke(session)
        val local = routes("getTransferableRoutes").filter { it.isSystemRoute }
        if (target != null) {
            val route = local.singleOrNull { it.id == target } ?: return null
            type.getMethod("transfer", sessionType, MediaRoute2Info::class.java).invoke(manager, session, route)
        }
        RemoteRoutes(name?.toString()?.takeIf { it.isNotBlank() }, local.associate {
            it.id to if (it.type == MediaRoute2Info.TYPE_BUILTIN_SPEAKER) "" else it.name.toString()
        })
    }.onFailure { Log.w(TAG, "Remote routes unavailable", it) }.getOrNull()

    private fun disconnectScreenCast(): Boolean {
        var didAny = false
        runCatching {
            val dm = getServiceInterface("display", "android.hardware.display.IDisplayManager")
            if (dm != null) {
                dmDisconnectWifiDisplay.require(dm.javaClass).invoke(dm)
                didAny = true
            }
        }
        runCatching {
            val mp = getServiceInterface("media_projection", "android.media.projection.IMediaProjectionManager")
            if (mp != null) {
                mpStopActiveProjection.require(mp.javaClass).invoke(mp)
                didAny = true
            }
        }
        runCatching {
            val ctx = getOrCreateSystemContext()
            val mrmClass = mediaRouter2ManagerClass
            if (ctx != null && mrmClass != null) {
                val mrm = mrmGetInstance.require(mrmClass).invoke(null, ctx)
                val sessions = mrmGetRemoteSessions.require(mrmClass).invoke(mrm) as? List<*> ?: emptyList<Any>()
                val releaseMethod = mrmReleaseSession?.require(mrmClass) ?: return@runCatching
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

    // ---- Sensor Privacy (Android 12+ system-wide microphone mute) ----

    private const val SENSOR_MICROPHONE = 1
    private const val TOGGLE_TYPE_SOFTWARE = 1
    private const val SENSOR_PRIVACY_SOURCE_OTHER = 5

    private fun getMicrophoneMuted(): Boolean? {
        val spm = getServiceInterface("sensor_privacy", "android.hardware.ISensorPrivacyManager") ?: return null
        val spmClass = spm.javaClass
        val combined = spmIsCombinedToggleEnabled.resolve(spmClass)
        if (combined != null) {
            runCatching {
                return combined.invoke(spm, SENSOR_MICROPHONE) as? Boolean
            }
        }
        val legacy = spmIsToggleEnabled.resolve(spmClass)
        if (legacy != null) {
            runCatching {
                return legacy.invoke(spm, TOGGLE_TYPE_SOFTWARE, SENSOR_MICROPHONE) as? Boolean
            }
        }
        return null
    }

    /**
     * Sets SurfaceFlinger's skip-screenshot flag on [surface]: the layer and its children stay out of screen captures
     * and virtual displays (the replay mirror) and are composed only on the built-in screen they are on.
     */
    private fun skipScreenshot(surface: SurfaceControl): Boolean = runCatching {
        SurfaceControl.Transaction().use { tx ->
            tx.javaClass.getMethod("setSkipScreenshot", SurfaceControl::class.java, Boolean::class.javaPrimitiveType)
                .invoke(tx, surface, true)
            tx.apply()
        }
        true
    }.onFailure { Log.w(TAG, "Skip-screenshot flag not set", it) }.getOrDefault(false).also { surface.release() }

    private fun setMicrophoneMuted(muted: Boolean): Boolean {
        val spm = getServiceInterface("sensor_privacy", "android.hardware.ISensorPrivacyManager") ?: return false
        val spmClass = spm.javaClass
        val primaryMethod = spmSetTogglePrivacy.resolve(spmClass)
        val primary = primaryMethod != null && runCatching {
            primaryMethod.invoke(spm, 0, SENSOR_PRIVACY_SOURCE_OTHER, SENSOR_MICROPHONE, muted)
            true
        }.getOrDefault(false)
        if (primary) return true
        val fallbackMethod = spmSetTogglePrivacyForProfileGroup.resolve(spmClass) ?: return false
        return runCatching {
            fallbackMethod.invoke(spm, 0, SENSOR_PRIVACY_SOURCE_OTHER, SENSOR_MICROPHONE, muted)
            true
        }.getOrDefault(false)
    }

    private fun setDisplayWakeCallback(callback: IBinder?) {
        if (callback == null) {
            stopDisplayWakeWatcher()
            return
        }
        displayWakeCallback.set(callback)
        displayWakeWatcher.start()
    }

    private fun stopDisplayWakeWatcher() {
        displayWakeCallback.set(null)
        displayWakeWatcher.stop()
    }

    private fun notifyDisplayWakeKey() {
        val cb = displayWakeCallback.get() ?: return
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(WorkerProtocol.DISPLAY_WAKE_CALLBACK_DESCRIPTOR)
            if (!cb.transact(WorkerProtocol.TX_ON_DISPLAY_WAKE_KEY, data, null, IBinder.FLAG_ONEWAY)) {
                stopDisplayWakeWatcher()
            }
        } catch (_: Throwable) {
            stopDisplayWakeWatcher()
        } finally {
            data.recycle()
        }
    }

    /**
     * Sets or clears the app's brightness callback and registers the display listener only while one is set.
     * The app can't receive brightness events itself: the listener overload that asks for them is hidden.
     */
    private fun setBrightnessCallback(callback: IBinder?): Boolean {
        brightnessCallback.set(callback)
        var registered = false
        runOnMainSync { registered = syncBrightnessListenerOnMain() }
        return callback == null || registered
    }

    private fun syncBrightnessListenerOnMain(): Boolean {
        val wanted = brightnessCallback.get() != null
        val current = brightnessListener
        if (wanted == (current != null)) return true
        val dm = getOrCreateSystemContext()?.getSystemService(DisplayManager::class.java) ?: return false
        if (current != null) {
            runCatching { dm.unregisterDisplayListener(current) }
            brightnessListener = null
            return true
        }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Thor.TOP_DISPLAY || displayId == Thor.BOTTOM_DISPLAY) notifyBrightnessChanged(displayId)
            }
        }
        return runCatching {
            DisplayManager::class.java.getMethod(
                "registerDisplayListener",
                DisplayManager.DisplayListener::class.java,
                Handler::class.java,
                Long::class.javaPrimitiveType,
            ).invoke(dm, listener, mainHandler, EVENT_FLAG_DISPLAY_BRIGHTNESS)
            brightnessListener = listener
            true
        }.onFailure {
            Log.e(TAG, "Brightness listener registration failed", it)
        }.getOrDefault(false)
    }

    private fun notifyBrightnessChanged(displayId: Int) {
        val cb = brightnessCallback.get() ?: return
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(WorkerProtocol.BRIGHTNESS_CALLBACK_DESCRIPTOR)
            data.writeInt(displayId)
            cb.transact(WorkerProtocol.TX_ON_BRIGHTNESS_CHANGED, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Throwable) {
            if (brightnessCallback.compareAndSet(cb, null)) syncBrightnessListenerOnMain()
        } finally {
            data.recycle()
        }
    }

    // android.app.WindowConfiguration
    private const val ACTIVITY_TYPE_STANDARD = 1
    private const val WINDOWING_MODE_PINNED = 2

    // android.os.UserHandle and android.media.AudioPlaybackConfiguration
    private const val USER_ALL = -1
    private const val PLAYER_STATE_STARTED = 2

    private val EXCLUDED_TASK_PACKAGES = setOf(
        APP_PACKAGE,
        Thor.STOCK_ASSISTANT,
        "com.android.systemui",
    )
}
