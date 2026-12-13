package fi.voima.thor.power.helper

import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.TimeStats
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** SurfaceFlinger's dump with [args]; null when it couldn't be read. */
fun interface SurfaceDump {
    fun dump(args: List<String>): String?
}

/** Tries each source in turn: the binder call first, then `dumpsys` as a process. */
class FirstOf(private vararg val sources: SurfaceDump) : SurfaceDump {
    override fun dump(args: List<String>): String? = sources.firstNotNullOfOrNull { it.dump(args) }
}

/** `dumpsys SurfaceFlinger <args>` as a process; [run] returns the command's whole stdout. */
class DumpsysProcess(private val run: (String) -> String?) : SurfaceDump {
    override fun dump(args: List<String>): String? = run("dumpsys SurfaceFlinger " + args.joinToString(" "))
}

/**
 * [source] on a thread of its own, given at most [timeoutMs]. SurfaceFlinger can hold a dump call indefinitely, and the
 * thread asking must stay free to see the app go away. While an abandoned call still runs, later calls get null at once.
 */
class BoundedDump(private val source: SurfaceDump, private val timeoutMs: Long) : SurfaceDump {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "helper-sf-call").apply { isDaemon = true } }
    private var abandoned: Future<String?>? = null

    /** Calls given up on, for the helper's exit log. */
    @Volatile var timeouts = 0
        private set

    @Synchronized override fun dump(args: List<String>): String? {
        if (abandoned?.isDone == false) return null
        abandoned = null
        val call = worker.submit<String?> { source.dump(args) }
        return try {
            call.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            abandoned = call
            timeouts++
            null
        } catch (_: ExecutionException) {
            null
        }
    }
}

/**
 * Frame windows from TimeStats. Turns it on at the first read, clears it after every read so each read covers the
 * time since the last one, and turns it off with [stop].
 */
class FrameReader(private val surface: SurfaceDump) {
    private var enabled = false

    @Synchronized fun read(pkg: String, targetFps: Int, refreshHz: Int): FrameWindow? {
        if (!enabled) {
            surface.dump(ENABLE)
            enabled = true
        }
        val text = surface.dump(TimeStats.DUMP_ARGS)
        surface.dump(CLEAR)
        val layer = text?.let { TimeStats.gameLayer(TimeStats.parse(it, pkg), pkg) } ?: return null
        return TimeStats.window(layer.presents, TimeStats.lateLimitMs(targetFps, refreshHz))
    }

    @Synchronized fun stop() {
        if (!enabled) return
        surface.dump(DISABLE)
        enabled = false
    }

    companion object {
        private const val PREFIX = "dumpsys SurfaceFlinger "
        private val ENABLE = args(TimeStats.ENABLE)
        private val CLEAR = args(TimeStats.CLEAR)
        private val DISABLE = args(TimeStats.DISABLE)
        private fun args(command: String): List<String> = command.removePrefix(PREFIX).split(' ').filter { it.isNotEmpty() }
    }
}
