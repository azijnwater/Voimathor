package fi.voima.thor.power.helper

import fi.voima.thor.power.device.FrameGenMath
import fi.voima.thor.power.device.FrameProbe
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.HwcLayers
import fi.voima.thor.power.device.LayerList
import fi.voima.thor.power.device.Latency
import fi.voima.thor.power.device.Overlays
import fi.voima.thor.power.device.TimeStats
import fi.voima.thor.power.device.TimeStatsDump
import fi.voima.thor.power.device.Timeline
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
 * Frame windows of the game layer. TimeStats first: turned on at the first read, cleared after every read so each read
 * covers the time since the last one, and turned off with [stop]. TimeStats leaves out a layer whose buffers get
 * dropped (as when frame generation hands over two buffers for one refresh), so then the window comes from the
 * layer's `--latency` rows instead, the layer found once through `--list`.
 *
 * A read with `probe` also looks for frame generation (see [FrameProbe]); one with `overlay` also returns that layer's
 * window from the same TimeStats dump.
 */
class FrameReader(
    private val surface: SurfaceDump,
    private val gpuProbe: GpuPeriodicityProbe,
) {
    constructor(surface: SurfaceDump) : this(surface, NoopGpuProbe)
    private var enabled = false
    private var pkg: String? = null
    private var layer: String? = null
    private var sinceNs = 0L
    private var listAfter = 0
    private var staleLatency = 0

    @Synchronized fun read(
        pkg: String,
        targetFps: Int,
        refreshHz: Int,
        probe: Boolean = false,
        overlay: String? = null,
        gpuSweep: Boolean = false,
    ): FrameRead? {
        if (!enabled) {
            if (surface.dump(ENABLE) == null) return null
            enabled = true
        }
        if (pkg != this.pkg) {
            this.pkg = pkg
            layer = null
            sinceNs = 0
            listAfter = 0
            staleLatency = 0
        }
        val limit = TimeStats.lateLimitMs(targetFps, refreshHz)
        val dump = surface.dump(TimeStats.DUMP_AND_CLEAR_ARGS)?.let { TimeStats.parse(it, pkg.takeUnless { probe }, overlay) }
        val stats = dump?.let { TimeStats.gameLayer(it, pkg) }?.takeIf { it.totalFrames > 0 }
        var latency: String? = null
        val window = if (stats != null) {
            layer = stats.layerName
            sinceNs = 0
            staleLatency = 0
            TimeStats.window(stats.presents, limit, refreshHz)
        } else {
            val found = if (layer == null) findLayer(pkg) else null
            val name = layer ?: found?.first ?: return null
            latency = found?.second ?: surface.dump(Latency.args(name))
            val (w, newest) = latency?.let { Latency.window(it, sinceNs, limit, refreshHz) } ?: run {
                layer = null
                sinceNs = 0
                staleLatency = 0
                return null
            }
            sinceNs = newest
            if (w.frames == 0L) {
                if (++staleLatency >= STALE_READS) {
                    // [sinceNs] stays: a game that stands still is found again, with the frames already counted.
                    layer = null
                    staleLatency = 0
                }
            } else {
                staleLatency = 0
            }
            w
        }
        return FrameRead(
            window = window,
            probe = if (probe) probe(pkg, targetFps, refreshHz, window, dump, latency, gpuSweep) else null,
            overlay = overlay?.let { name -> dump?.let { TimeStats.layer(it, name) } }?.let { TimeStats.window(it.presents, Double.MAX_VALUE, refreshHz) },
        )
    }

    /** The candidate from `--list` whose newest present is the latest, with its `--latency` text; asks again only every [LIST_EVERY] reads. */
    private fun findLayer(pkg: String): Pair<String, String>? {
        if (listAfter-- > 0) return null
        listAfter = LIST_EVERY
        val names = surface.dump(LayerList.ARGS)?.let { LayerList.gameLayers(it, pkg) }.orEmpty().take(MAX_CANDIDATES)
        val best = names
            .mapNotNull { n ->
                val text = surface.dump(Latency.args(n)) ?: return@mapNotNull null
                val (_, newest) = Latency.window(text, 0, Double.MAX_VALUE, null) ?: return@mapNotNull null
                Triple(n, text, newest)
            }
            .maxByOrNull { it.third } ?: return null
        layer = best.first
        listAfter = 0
        return best.first to best.second
    }

    private fun probe(
        pkg: String,
        targetFps: Int,
        refreshHz: Int,
        window: FrameWindow,
        dump: TimeStatsDump?,
        latency: String?,
        gpuSweep: Boolean,
    ): FrameProbe {
        val name = layer
        val lat = latency ?: name?.let { surface.dump(Latency.args(it)) }
        val readyNs = lat?.let(Latency::readyTimesNs)
        val bursts = readyNs?.let(Latency::bursts)
        val periodicity = readyNs?.let(Latency::periodicity)
        // At full refresh with no sub-refresh cap and no bursts, FrameGenMath ignores drops; skip the 110 KB timeline dump.
        val skipTimeline = refreshHz > 0 && targetFps >= refreshHz &&
            window.fps >= refreshHz * FrameGenMath.UNDER_LIMIT &&
            (bursts?.average ?: 1.0) < FrameGenMath.BURSTY
        val fates = if (skipTimeline) null else name?.let { n -> surface.dump(Timeline.ARGS)?.let { Timeline.fates(it, n) } }
        val candidates = dump?.let { Overlays.candidates(it, pkg, window) }.orEmpty()
        val overlay = if (candidates.isEmpty()) null else surface.dump(HwcLayers.ARGS)?.let { Overlays.pick(candidates, it, pkg, name) }
        val needsGpu = name != null && overlay == null && (bursts?.average ?: 1.0) < FrameGenMath.BURSTY && (periodicity != null || gpuSweep)
        val gpuPeriodicity = if (needsGpu) gpuProbe.probe(pkg, refreshHz) { surface.dump(Latency.args(name!!)) } else null
        return FrameProbe(fates, bursts, overlay, periodicity, gpuPeriodicity)
    }

    @Synchronized fun stop() {
        pkg = null
        layer = null
        sinceNs = 0
        staleLatency = 0
        gpuProbe.close()
        if (!enabled) return
        surface.dump(DISABLE)
        enabled = false
    }

    companion object {
        private const val PREFIX = "dumpsys SurfaceFlinger "
        private val ENABLE = args(TimeStats.ENABLE)
        private val DISABLE = args(TimeStats.DISABLE)
        private const val LIST_EVERY = 5
        private const val MAX_CANDIDATES = 3
        private const val STALE_READS = 2
        private fun args(command: String): List<String> = command.removePrefix(PREFIX).split(' ').filter { it.isNotEmpty() }
    }
}
