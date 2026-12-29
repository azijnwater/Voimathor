package fi.voima.thor.core.helper

import android.net.LocalServerSocket
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import fi.voima.thor.BuildConfig
import fi.voima.thor.lights.LightsPlayer
import fi.voima.thor.lights.ProviderSettings
import fi.voima.thor.lights.ScreenReader
import fi.voima.thor.lights.SurfaceFlingerReader
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.root.HelperWindowRelay
import fi.voima.thor.panel.root.TopFinger
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.helper.ScreenHold
import fi.voima.thor.power.helper.SurfaceFlingerModes
import fi.voima.thor.power.helper.TwoWayPresses
import fi.voima.thor.power.helper.DumpsysProcess
import fi.voima.thor.power.helper.FirstOf
import fi.voima.thor.power.helper.KeyMask
import fi.voima.thor.power.helper.PadFiles
import fi.voima.thor.power.helper.SurfaceDump
import fi.voima.thor.power.helper.TracefsGpuProbe
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * The root helper, run as root through PServer:
 * `CLASSPATH=<apk> app_process /system/bin fi.voima.thor.core.helper.HelperMain <socket> <app uid> <library folder>`.
 * It serves one connection from the app's uid and lives exactly as long as it. Runs without an
 * Application, like every root entry point.
 */
object HelperMain {
    private const val TAG = "VoimaHelper"
    private const val INJECT_ASYNC = 0
    private const val CONNECT_TIMEOUT_MS = 10_000L

    @JvmStatic
    fun main(argv: Array<String>) {
        val name = argv.getOrNull(0)
        val uid = argv.getOrNull(1)?.toIntOrNull()
        if (name == null || uid == null) {
            Log.e(TAG, "usage: <socket> <uid> <library folder>")
            exitProcess(2)
        }
        background()
        // app_process leaves CloseGuard on, so every file the sampler opens (about 40 a second) records a stack trace.
        runCatching {
            Class.forName("dalvik.system.CloseGuard").getMethod("setEnabled", Boolean::class.javaPrimitiveType).invoke(null, false)
        }

        val server = LocalServerSocket(name)
        val watchdog = Thread({
            try {
                Thread.sleep(CONNECT_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            Log.w(TAG, "nobody connected; exiting")
            exitProcess(1)
        }, "helper-connect-timeout").apply { isDaemon = true; start() }
        val socket = server.accept()
        watchdog.interrupt()
        server.close()
        if (socket.peerCredentials.uid != uid) {
            Log.w(TAG, "refused uid ${socket.peerCredentials.uid}")
            socket.close()
            exitProcess(1)
        }
        // What the app asks meanwhile waits in the socket.
        if (!EarlierHelpers(uid, Process.myPid()).awaitGone()) Log.w(TAG, "an earlier helper is still handing back")
        TopFinger.libraries = argv[2]
        HelperWindowRelay.offer(uid)

        val io = RealDeviceIo({ path, mode -> Os.chmod(path, mode) })
        val settings = ProviderSettings()
        val zones by lazy { ThorLayout.zones(io) }
        val pads = PadFiles(load = { KeyMask.load(argv[2]) }, mask = KeyMask::set, warn = { Log.w(TAG, it) })
        val helper = Helper(
            io = io,
            surface = FirstOf(BinderDump, DumpsysProcess(io::shellText)),
            clock = { System.nanoTime() / 1_000_000 },
            openInput = pads::open,
            lights = LightsPlayer(
                settings = settings,
                now = SystemClock::elapsedRealtime,
                temperatureC = {
                    val c = zones.cpuC(io)
                    val g = zones.gpuC(io)
                    when {
                        c != null && g != null -> maxOf(c, g).toDouble()
                        c != null -> c.toDouble()
                        g != null -> g.toDouble()
                        else -> null
                    }
                },
                // Made when the effect first runs: nobody else needs any of it.
                screen = lazy { runCatching { SurfaceFlingerReader().also { KeyMask.load(argv[2]) } }.onFailure { Log.w(TAG, "screen colours", it) }.getOrNull() }.let { r -> ScreenReader { r.value?.read(it) } },
            ),
            gpuProbe = TracefsGpuProbe(),
            pressKey = ::pressKey,
            writeHomeLock = { settings.put(ThorSystemControls.KEY_PREVENT_PRESS_HOME_ACCIDENTALLY, if (it) "1" else "0") },
            focusedDisplay = ::focusedDisplay,
            screen = runCatching { ScreenHold(SurfaceFlingerModes(BinderDump::binder)) { refreshSetting(io) } }.onFailure { Log.w(TAG, "screen rate", it) }.getOrNull(),
            gyroPad = fi.voima.thor.power.gyro.GyroPad({ io.read(fi.voima.thor.power.device.InputDeviceList.PATH).orEmpty() }) {
                KeyMask.load(argv[2])
                fi.voima.thor.power.gyro.GyroPad.openNode(it)
            },
            backSeen = { if (BuildConfig.DEBUG) Log.d(TwoWayPresses.TAG, it) },
            writeInput = { node, bytes -> runCatching { java.io.FileOutputStream(node).use { it.write(bytes) } }.isSuccess },
        )
        val ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "helper-tick").apply { isDaemon = true } }
        val tickLock = Any()
        var ticking: ScheduledFuture<*>? = null
        var scheduleNext: (() -> Unit)? = null
        scheduleNext = {
            synchronized(tickLock) {
                ticking?.cancel(false)
                ticking = null
                val delayMs = helper.tickIntervalMs
                if (delayMs > 0L) {
                    ticking = ticker.schedule({
                        runCatching { helper.tick() }
                        scheduleNext?.invoke()
                    }, delayMs, TimeUnit.MILLISECONDS)
                }
            }
        }
        helper.onTickNeeded = { on ->
            synchronized(tickLock) {
                if (on) {
                    scheduleNext()
                } else if (ticking != null) {
                    ticking?.cancel(false)
                    ticking = null
                }
            }
        }

        val outcomes = helper.serve(socket.inputStream, socket.outputStream)
        ticker.shutdownNow()
        io.close()
        runCatching { socket.close() }
        settings.close()
        Log.i(TAG, "handed back: ${outcomes.count { !it.ok }} of ${outcomes.size} steps failed; fan rewrites ${helper.fanRewrites}; dump timeouts ${helper.dumpTimeouts}")
        exitProcess(0)
    }

    /** Down and up as from the Thor's own keys, without starting an `input` process. */
    private fun pressKey(keyCode: Int): Boolean = runCatching {
        val type = Class.forName("android.hardware.input.InputManager")
        val manager = type.getMethod("getInstance").invoke(null)
        val inject = type.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        val at = SystemClock.uptimeMillis()
        listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).all { action ->
            val event = KeyEvent(at, SystemClock.uptimeMillis(), action, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)
            inject.invoke(manager, event, INJECT_ASYNC) as Boolean
        }
    }.onFailure { Log.w(TAG, "key $keyCode", it) }.getOrDefault(false)

    /** `min_refresh_rate` and `peak_refresh_rate`. */
    private fun refreshSetting(io: RealDeviceIo): Pair<Float?, Float?> {
        fun read(key: String) = io.shell("settings get system $key")?.firstLine?.trim()?.toFloatOrNull()
        return read(PowerPlans.REFRESH_MIN) to read(PowerPlans.REFRESH_PEAK)
    }

    /** Where Android's focus is, in one call: `dumpsys input` says the same but prints everything else too. */
    private fun focusedDisplay(): Int? = runCatching {
        val manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        val task = Class.forName("android.app.IActivityTaskManager").getMethod("getFocusedRootTaskInfo").invoke(manager)
        task?.let { it.javaClass.getField("displayId").getInt(it) }
    }.onFailure { Log.w(TAG, "display in use", it) }.getOrNull()

    /** Background priority in the background cpuset (cores 0 to 2), away from the game. */
    private fun background() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val pid = Process.myPid().toString()
        val joined = runCatching { File("/dev/cpuset/background/cgroup.procs").writeText(pid) }.isSuccess ||
            runCatching { File("/dev/cpuset/background/tasks").writeText(pid) }.isSuccess
        if (!joined) Log.w(TAG, "could not join the background cpuset")
    }
}

/** Caches a service binder while it stays alive; retries after an early-boot null and re-acquires after death. */
internal class LiveBinderCache<T : Any>(
    private val isAlive: (T) -> Boolean,
    private val lookup: () -> T?,
) {
    @Volatile private var cached: T? = null

    fun get(): T? {
        val current = cached
        if (current != null && isAlive(current)) return current
        cached = null
        return lookup()?.also { cached = it }
    }

    fun invalidate(failed: T) {
        if (cached === failed) cached = null
    }
}

/** SurfaceFlinger's binder `dump` into a pipe, so no `dumpsys` process starts. */
object BinderDump : SurfaceDump {
    private const val SERVICE = "SurfaceFlinger"
    private const val READ_TIMEOUT_MS = 3_000L

    private val readerPool = Executors.newSingleThreadExecutor { r -> Thread(r, "helper-sf-reader").apply { isDaemon = true } }

    /** Reused exclusively on [readerPool]'s single thread to avoid allocating ByteArrayOutputStream + buffers per dump. */
    private var readBuf = ByteArray(16 * 1024)

    private val devNull: ParcelFileDescriptor? by lazy {
        runCatching { ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_WRITE_ONLY) }.getOrNull()
    }

    private val binderCache = LiveBinderCache<IBinder>(
        isAlive = { runCatching { it.isBinderAlive }.getOrDefault(false) },
        lookup = {
            runCatching {
                Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, SERVICE) as IBinder?
            }.getOrNull()
        },
    )

    fun binder(): IBinder? = binderCache.get()

    override fun dump(args: List<String>): String? = runCatching {
        val b = binderCache.get() ?: return null
        // Control commands (-clear, -enable, -disable) produce no needed output; skip pipe + reader thread overhead.
        if (args.isNotEmpty() && args[0] == "--timestats" && "-dump" !in args) {
            try {
                val sink = devNull
                if (sink != null) {
                    b.dump(sink.fileDescriptor, args.toTypedArray())
                } else {
                    ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_WRITE_ONLY).use { dn ->
                        b.dump(dn.fileDescriptor, args.toTypedArray())
                    }
                }
            } catch (t: Throwable) {
                binderCache.invalidate(b)
                throw t
            }
            return ""
        }
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        // The service writes while the call is in flight; read at the same time so a full pipe can't stall it.
        val future = readerPool.submit<String?> {
            runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
                    var n = 0
                    while (true) {
                        if (n == readBuf.size) readBuf = readBuf.copyOf(readBuf.size * 2)
                        val got = input.read(readBuf, n, readBuf.size - n)
                        if (got < 0) break
                        n += got
                    }
                    String(readBuf, 0, n, Charsets.UTF_8)
                }
            }.getOrNull()
        }
        try {
            b.dump(writeEnd.fileDescriptor, args.toTypedArray())
        } catch (t: Throwable) {
            binderCache.invalidate(b)
            throw t
        } finally {
            writeEnd.close()
        }
        try {
            future.get(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            future.cancel(true)
            runCatching { readEnd.close() }
            binderCache.invalidate(b)
            throw t
        }
    }.getOrNull()
}
