package fi.voima.thor.core.helper

import android.net.LocalServerSocket
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.util.Log
import fi.voima.thor.lights.LightsPlayer
import fi.voima.thor.lights.ProviderSettings
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.helper.DumpsysProcess
import fi.voima.thor.power.helper.FanKeeper
import fi.voima.thor.power.helper.FirstOf
import fi.voima.thor.power.helper.SurfaceDump
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * The root helper, run as root through PServer:
 * `CLASSPATH=<apk> app_process /system/bin fi.voima.thor.core.helper.HelperMain <socket> <app uid>`.
 * It serves one connection from the app's uid and lives exactly as long as it (power.md section 4). Runs without an
 * Application, like every root entry point.
 */
object HelperMain {
    private const val TAG = "VoimaHelper"
    private const val CONNECT_TIMEOUT_MS = 10_000L

    @JvmStatic
    fun main(argv: Array<String>) {
        val name = argv.getOrNull(0)
        val uid = argv.getOrNull(1)?.toIntOrNull()
        if (name == null || uid == null) {
            Log.e(TAG, "usage: <socket> <uid>")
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

        val io = RealDeviceIo({ path, mode -> Os.chmod(path, mode) })
        val settings = ProviderSettings()
        val zones by lazy { ThorLayout.zones(io) }
        val helper = Helper(
            io = io,
            surface = FirstOf(BinderDump, DumpsysProcess(io::shellText)),
            now = { System.nanoTime() / 1_000_000 },
            openInput = { FileInputStream(it) },
            lights = LightsPlayer(
                settings = settings,
                now = SystemClock::elapsedRealtime,
                temperatureC = { listOfNotNull(zones.cpuC(io), zones.gpuC(io)).maxOrNull()?.toDouble() },
            ),
        )
        val ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "helper-tick").apply { isDaemon = true } }
        var ticking: ScheduledFuture<*>? = null
        helper.onPowerHeld = { on ->
            ticking?.cancel(false)
            ticking = if (on) {
                ticker.scheduleWithFixedDelay({ runCatching { helper.tick() } }, FanKeeper.TICK_MS, FanKeeper.TICK_MS, TimeUnit.MILLISECONDS)
            } else null
        }

        val outcomes = helper.serve(socket.inputStream, socket.outputStream)
        ticker.shutdownNow()
        runCatching { socket.close() }
        settings.close()
        Log.i(TAG, "handed back: ${outcomes.count { !it.ok }} of ${outcomes.size} steps failed; fan rewrites ${helper.fanRewrites}; dump timeouts ${helper.dumpTimeouts}")
        exitProcess(0)
    }

    /** Background priority in the background cpuset (cores 0 to 2), away from the game. */
    private fun background() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val pid = Process.myPid().toString()
        val joined = runCatching { File("/dev/cpuset/background/cgroup.procs").writeText(pid) }.isSuccess ||
            runCatching { File("/dev/cpuset/background/tasks").writeText(pid) }.isSuccess
        if (!joined) Log.w(TAG, "could not join the background cpuset")
    }
}

/** SurfaceFlinger's binder `dump` into a pipe, so no `dumpsys` process starts. */
object BinderDump : SurfaceDump {
    private const val SERVICE = "SurfaceFlinger"
    private const val READ_TIMEOUT_MS = 3_000L

    private val binder: IBinder? by lazy {
        runCatching {
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, SERVICE) as IBinder?
        }.getOrNull()
    }

    override fun dump(args: List<String>): String? = runCatching {
        val b = binder ?: return null
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        var text: String? = null
        // The service writes while the call is in flight; read at the same time so a full pipe can't stall it.
        val reader = Thread({
            text = runCatching { ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
        }, "helper-sf-dump").apply { isDaemon = true; start() }
        try {
            b.dump(writeEnd.fileDescriptor, args.toTypedArray())
        } finally {
            writeEnd.close()
        }
        reader.join(READ_TIMEOUT_MS)
        text
    }.getOrNull()
}
