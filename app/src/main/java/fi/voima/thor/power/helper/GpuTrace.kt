package fi.voima.thor.power.helper

import fi.voima.thor.core.HardwareGate
import fi.voima.thor.power.device.FrameGenMath
import fi.voima.thor.power.device.GpuPeriodicity
import fi.voima.thor.power.device.Latency
import java.io.File

/** One KGSL context header parsed from `/sys/kernel/debug/kgsl/kgsl-3d0/ctx/<id>`. */
data class KgslCtx(val id: Int, val type: String, val pid: Int)

/** One `adreno_cmdbatch_retired` ftrace event: `CLOCK_MONOTONIC` timestamp (ns) and GPU active ticks (19.2 MHz). */
data class CmdBatchEvent(val tsNs: Long, val activeTicks: Long)

/** Pure parsers and periodicity analysis for Tier 2 (`adreno_cmdbatch_retired`) GPU work confirmation. */
object GpuTraceMath {
    /** Adreno QTimer frequency: 19.2 MHz = 19,200 ticks per ms. */
    const val TICKS_PER_MS = 19_200.0

    /** Minimum binned frames required for a conclusive GPU trace (fewer returns null = inconclusive). */
    const val MIN_BINNED_FRAMES = 8

    /** Minimum lag-M autocorrelation on GPU active ms or submit count. */
    const val MIN_CORR = 0.45

    /** For pairs whose order slips during the trace: each frame opposes the one before this strongly, and still repeats a little. */
    const val DRIFT_MAX_LAG1 = -0.6
    const val DRIFT_MIN_CORR = 0.2

    /** Share of long-short-long frames in the trace from which finding no periodic GPU work counts as an answer. */
    const val CONCLUSIVE_ALTERNATION = 0.8

    /** Minimum heavy-phase to light-phase mean ratio (filters alternating-load native games). */
    const val MIN_RATIO = 1.5

    /** Minimum heavy-phase mean (ms) for active-time checks (ignores near-zero idle noise). */
    const val MIN_HEAVY_MS = 1.0

    /** Minimum heavy-minus-light difference in submits/frame for submit-count checks. */
    const val MIN_SUBMIT_DIFF = 1.0

    /**
     * Small upper-bound slack (0.25 ms) when binning `adreno_cmdbatch_retired` against `frameReady`.
     * On Thor, retirement tracepoints fire 0.04–0.3 ms before `frameReady`; rare 10–100 µs jitter past `frameReady`
     * still belongs to the same frame rather than the next frame (which is >= 4–8 ms later).
     */
    const val BIN_SLACK_NS = 250_000L

    private const val EVENT_MARKER = ": adreno_cmdbatch_retired:"
    private const val ACTIVE_KEY = "active="

    /**
     * Parses the first line of `/sys/kernel/debug/kgsl/kgsl-3d0/ctx/<id>`:
     * `id: 26 type: ANY priority: 4 process: id.peanuts:game (522) tid: 594`
     */
    fun parseCtxLine(line: String): KgslCtx? {
        val id = intAfter(line, "id: ") ?: return null
        val typeStart = line.indexOf("type: ").takeIf { it >= 0 }?.plus(6) ?: return null
        var typeEnd = typeStart
        while (typeEnd < line.length && line[typeEnd] > ' ') typeEnd++
        if (typeEnd == typeStart) return null
        val type = line.substring(typeStart, typeEnd)
        val procIdx = line.indexOf("process: ")
        if (procIdx < 0) return null
        val openParen = line.indexOf('(', procIdx)
        val closeParen = if (openParen >= 0) line.indexOf(')', openParen + 1) else -1
        if (openParen < 0 || closeParen < 0) return null
        val pid = line.substring(openParen + 1, closeParen).trim().toIntOrNull() ?: return null
        return KgslCtx(id, type, pid)
    }

    /** Prefers Vulkan/compute contexts (`ANY`, `VK`) over `GL` so UI GL contexts don't dilute Vulkan game traces. */
    fun selectContexts(contexts: List<KgslCtx>): List<Int> {
        val vk = contexts.filter { it.type == "ANY" || it.type == "VK" }.map { it.id }.distinct().sorted()
        if (vk.isNotEmpty()) return vk
        return contexts.filter { it.type == "GL" }.map { it.id }.distinct().sorted()
    }

    /** Parses `adreno_cmdbatch_retired` events from ftrace text without per-line regex allocations. */
    fun parseTrace(text: String): List<CmdBatchEvent> {
        val out = ArrayList<CmdBatchEvent>(128)
        val len = text.length
        var pos = 0
        while (pos < len) {
            val nl = text.indexOf('\n', pos)
            val end = if (nl < 0) len else nl
            val lineStart = pos
            pos = end + 1
            if (lineStart >= end || text[lineStart] == '#') continue
            val marker = indexOf(text, EVENT_MARKER, lineStart, end)
            if (marker < 0) continue
            val tsNs = parseTimestampNs(text, lineStart, marker) ?: continue
            val activeIdx = indexOf(text, ACTIVE_KEY, marker + EVENT_MARKER.length, end)
            if (activeIdx < 0) continue
            val active = parseUnsignedLong(text, activeIdx + ACTIVE_KEY.length, end)
            if (active < 0L) continue
            out.add(CmdBatchEvent(tsNs, active))
        }
        return out
    }

    /**
     * Bins [events] into consecutive `frameReady` intervals within `[windowStartNs, windowEndNs]` and tests for
     * period-2, 3 or 4 GPU work alternation.
     *
     * Returns:
     * - `GpuPeriodicity(M, corr, ratio)` with `M in 2..4` when GPU work clearly alternates at period `M`
     * - `GpuPeriodicity(0, maxCorr, maxRatio)` when enough frames were binned (`>= MIN_BINNED_FRAMES`) with GPU
     *   activity and NO periodicity was found (explicitly refuting Tier 1), with
     *   [GpuPeriodicity.UNSURE] for 0 when the frames didn't come in pairs during the trace
     * - `null` when too few frames overlapped or zero GPU events were captured (inconclusive)
     */
    fun analyze(
        events: List<CmdBatchEvent>,
        readyNs: LongArray,
        windowStartNs: Long,
        windowEndNs: Long,
    ): GpuPeriodicity? {
        if (events.isEmpty() || readyNs.size < 2) return null
        val sorted = if (isSorted(events)) events else events.sortedBy { it.tsNs }
        val activeList = ArrayList<Double>(64)
        val submitList = ArrayList<Double>(64)
        val gapList = ArrayList<Double>(64)
        var evIdx = 0
        var totalBinned = 0
        for (i in 1 until readyNs.size) {
            val r0 = readyNs[i - 1]
            val r1 = readyNs[i]
            if (r1 <= r0 || r0 < windowStartNs || r1 > windowEndNs) continue
            val lo = r0 + BIN_SLACK_NS
            val hi = r1 + BIN_SLACK_NS
            while (evIdx < sorted.size && sorted[evIdx].tsNs <= lo) evIdx++
            var ticks = 0L
            var count = 0
            while (evIdx < sorted.size && sorted[evIdx].tsNs <= hi) {
                ticks += sorted[evIdx].activeTicks
                count++
                evIdx++
            }
            activeList.add(ticks / TICKS_PER_MS)
            submitList.add(count.toDouble())
            gapList.add((r1 - r0) / 1_000_000.0)
            totalBinned += count
        }
        val n = activeList.size
        if (n < MIN_BINNED_FRAMES || totalBinned == 0) return null
        val activeMs = DoubleArray(n) { activeList[it] }
        val submits = DoubleArray(n) { submitList[it] }

        var maxSeenCorr = 0.0
        var maxSeenRatio = 1.0
        for (m in FrameGenMath.MIN_MULTIPLIER..FrameGenMath.MAX_MULTIPLIER) {
            if (n < 4 * m) continue
            val a = checkSeries(activeMs, m, MIN_HEAVY_MS, 0.0)
            val s = checkSeries(submits, m, 1.0, MIN_SUBMIT_DIFF)
            if (a != null || s != null) {
                val best = when {
                    a != null && s != null -> if (a.first >= s.first) a else s
                    a != null -> a
                    else -> s!!
                }
                return GpuPeriodicity(m, best.first, best.second)
            }
            val ac = Latency.autocorr(activeMs, m)
            val sc = Latency.autocorr(submits, m)
            if (ac > maxSeenCorr) maxSeenCorr = ac
            if (sc > maxSeenCorr) maxSeenCorr = sc
            val ar = phaseRatio(activeMs, m, MIN_HEAVY_MS).ratio
            val sr = phaseRatio(submits, m, 1.0).ratio
            if (ar > maxSeenRatio) maxSeenRatio = ar
            if (sr > maxSeenRatio) maxSeenRatio = sr
        }
        val paired = Latency.alternation(gapList.toDoubleArray(), Latency.ALTERNATION_STEP_MS) >= CONCLUSIVE_ALTERNATION
        return GpuPeriodicity(if (paired) 0 else GpuPeriodicity.UNSURE, maxSeenCorr, maxSeenRatio)
    }

    /** Returns `(lagCorr, ratio)` when [xs] has strong period-[m] alternation, else null. */
    private fun checkSeries(xs: DoubleArray, m: Int, minHeavy: Double, minDiff: Double): Pair<Double, Double>? {
        val rM = Latency.autocorr(xs, m)
        val r1 = Latency.autocorr(xs, 1)
        val drifting = m == 2 && r1 <= DRIFT_MAX_LAG1 && rM >= DRIFT_MIN_CORR
        if (rM < MIN_CORR && !drifting) return null
        val shapeOk = when (m) {
            2 -> r1 <= -0.35
            3 -> r1 <= -0.15 && Latency.autocorr(xs, 2) <= -0.15
            else -> r1 <= -0.10 && Latency.autocorr(xs, 2) < 0.15 && Latency.autocorr(xs, 3) <= -0.10
        }
        if (!shapeOk) return null
        val (ratio, heavy, otherMean) = phaseRatio(xs, m, minHeavy)
        if (heavy < minHeavy || heavy - otherMean < minDiff || ratio < MIN_RATIO) return null
        return rM to ratio
    }

    private data class PhaseStats(val ratio: Double, val heavy: Double, val otherMean: Double)

    private fun phaseRatio(xs: DoubleArray, m: Int, minHeavy: Double): PhaseStats {
        val sums = DoubleArray(m)
        val counts = IntArray(m)
        for (i in xs.indices) {
            val p = i % m
            sums[p] += xs[i]
            counts[p]++
        }
        var heavy = 0.0
        var totalMean = 0.0
        for (p in 0 until m) {
            if (counts[p] == 0) return PhaseStats(1.0, 0.0, 0.0)
            val mean = sums[p] / counts[p]
            totalMean += mean
            if (mean > heavy) heavy = mean
        }
        val otherMean = (totalMean - heavy) / (m - 1)
        val ratio = if (otherMean <= 0.05) {
            if (heavy >= minHeavy) 99.0 else 1.0
        } else {
            heavy / otherMean
        }
        return PhaseStats(ratio, heavy, otherMean)
    }

    private fun isSorted(events: List<CmdBatchEvent>): Boolean {
        for (i in 1 until events.size) if (events[i].tsNs < events[i - 1].tsNs) return false
        return true
    }

    private fun intAfter(line: String, key: String): Int? {
        val idx = line.indexOf(key)
        if (idx < 0) return null
        var i = idx + key.length
        var v = 0
        val start = i
        while (i < line.length && line[i] in '0'..'9') {
            v = v * 10 + (line[i] - '0')
            i++
        }
        return if (i == start) null else v
    }

    private fun indexOf(s: String, needle: String, start: Int, end: Int): Int {
        val limit = end - needle.length
        var i = start
        while (i <= limit) {
            if (s.regionMatches(i, needle, 0, needle.length)) return i
            i++
        }
        return -1
    }

    /** Parses `<sec>.<frac>` ending immediately before [colonPos] into nanoseconds. */
    private fun parseTimestampNs(s: String, lineStart: Int, colonPos: Int): Long? {
        var i = colonPos - 1
        while (i >= lineStart && (s[i] in '0'..'9' || s[i] == '.')) i--
        val start = i + 1
        if (start >= colonPos) return null
        val dot = s.indexOf('.', start)
        if (dot <= start || dot >= colonPos - 1) return null
        val sec = parseUnsignedLong(s, start, dot)
        if (sec < 0L) return null
        var fracNs = 0L
        var scale = 100_000_000L
        var j = dot + 1
        while (j < colonPos && scale > 0L) {
            val c = s[j]
            if (c !in '0'..'9') return null
            fracNs += (c - '0') * scale
            scale /= 10L
            j++
        }
        return sec * 1_000_000_000L + fracNs
    }

    private fun parseUnsignedLong(s: String, start: Int, end: Int): Long {
        var i = start
        var v = 0L
        while (i < end) {
            val c = s[i]
            if (c !in '0'..'9') break
            val d = c - '0'
            if (v > (Long.MAX_VALUE - d) / 10) return -1L
            v = v * 10 + d
            i++
        }
        return if (i == start) -1L else v
    }
}

/** Tier 2 hardware GPU work periodicity probe. */
interface GpuPeriodicityProbe {
    /**
     * Captures a short filtered GPU retirement trace for [pkg], fetches fresh `--latency` rows via [latencyFetch],
     * and returns the binned periodicity result, or null when tracing isn't available or inconclusive.
     */
    fun probe(pkg: String, refreshHz: Int, latencyFetch: () -> String?): GpuPeriodicity?

    /** Cleans up any tracing resources. */
    fun close() {}
}

/** No-op Tier 2 probe used in unit tests and non-Adreno environments. */
object NoopGpuProbe : GpuPeriodicityProbe {
    override fun probe(pkg: String, refreshHz: Int, latencyFetch: () -> String?): GpuPeriodicity? = null
}

/**
 * In-process root Tier 2 probe using a private tracefs instance (`/sys/kernel/tracing/instances/voima_fg`) filtered
 * to the game's KGSL context(s). Spawns zero processes and always removes the tracefs instance in `finally` as well
 * as on startup (recovering from a prior helper crash) and [close].
 */
class TracefsGpuProbe(
    private val traceRoot: File = File("/sys/kernel/tracing"),
    private val kgslCtxDir: File = File("/sys/kernel/debug/kgsl/kgsl-3d0/ctx"),
    private val procDir: File = File("/proc"),
    private val instanceName: String = "voima_fg",
    private val nanoTime: () -> Long = System::nanoTime,
    private val sleep: (Long) -> Unit = Thread::sleep,
) : GpuPeriodicityProbe {
    private val instanceDir = File(File(traceRoot, "instances"), instanceName)
    private var cachedPkg: String? = null
    private var cachedCtxIds: List<Int> = emptyList()

    init {
        // Clean up any leftover instance from a previous crashed helper process.
        cleanup()
    }

    @Synchronized
    override fun probe(pkg: String, refreshHz: Int, latencyFetch: () -> String?): GpuPeriodicity? {
        if (!traceRoot.isDirectory || !kgslCtxDir.isDirectory) return null
        val ctxIds = resolveContexts(pkg)
        if (ctxIds.isEmpty()) return null

        val windowMs = if (refreshHz in 1..49) SLOW_WINDOW_MS else FAST_WINDOW_MS
        val traceText: String
        val tStart: Long
        val tEnd: Long
        try {
            cleanup()
            if (!instanceDir.mkdir()) return null
            writeText(File(instanceDir, "trace_clock"), "mono")
            writeText(File(instanceDir, "buffer_size_kb"), "$BUFFER_KB")
            val eventDir = File(instanceDir, "events/kgsl/adreno_cmdbatch_retired")
            val filter = ctxIds.joinToString(" || ") { "id == $it" }
            if (!writeText(File(eventDir, "filter"), filter)) return null
            if (!writeText(File(eventDir, "enable"), "1")) return null
            writeText(File(instanceDir, "trace"), "")
            if (!writeText(File(instanceDir, "tracing_on"), "1")) return null
            tStart = nanoTime()
            sleep(windowMs)
            tEnd = nanoTime()
            writeText(File(instanceDir, "tracing_on"), "0")
            writeText(File(eventDir, "enable"), "0")
            traceText = runCatching { File(instanceDir, "trace").readText() }.getOrNull() ?: return null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } catch (_: Exception) {
            return null
        } finally {
            cleanup()
        }

        val events = GpuTraceMath.parseTrace(traceText)
        if (events.isEmpty()) {
            // Game may have recreated its Vulkan/GL context; force a re-scan next time.
            cachedPkg = null
            cachedCtxIds = emptyList()
            return null
        }
        val latency = latencyFetch() ?: return null
        val readyNs = Latency.readyTimesNs(latency)
        return GpuTraceMath.analyze(events, readyNs, tStart, tEnd)
    }

    @Synchronized
    override fun close() {
        cachedPkg = null
        cachedCtxIds = emptyList()
        cleanup()
    }

    private fun resolveContexts(pkg: String): List<Int> {
        if (pkg == cachedPkg && cachedCtxIds.isNotEmpty()) return cachedCtxIds
        val files = kgslCtxDir.listFiles() ?: return emptyList()
        val parsed = ArrayList<KgslCtx>(files.size)
        for (f in files) {
            if (!f.isFile) continue
            val firstLine = readFirstLine(f) ?: continue
            GpuTraceMath.parseCtxLine(firstLine)?.let(parsed::add)
        }
        val matchingPids = HashSet<Int>()
        val checkedPids = HashSet<Int>()
        for (c in parsed) {
            if (!checkedPids.add(c.pid)) continue
            val cmd = readCmdline(c.pid) ?: continue
            if (cmd == pkg || cmd.startsWith("$pkg:")) matchingPids.add(c.pid)
        }
        val ids = GpuTraceMath.selectContexts(parsed.filter { it.pid in matchingPids })
        cachedPkg = pkg
        cachedCtxIds = ids
        return ids
    }

    private fun readCmdline(pid: Int): String? = runCatching {
        val bytes = File(File(procDir, "$pid"), "cmdline").readBytes()
        val nul = bytes.indexOf(0.toByte()).let { if (it < 0) bytes.size else it }
        if (nul <= 0) null else String(bytes, 0, nul)
    }.getOrNull()

    private fun readFirstLine(file: File): String? = runCatching {
        file.bufferedReader().use { it.readLine() }
    }.getOrNull()

    private fun writeText(file: File, value: String): Boolean {
        if (!HardwareGate.mayWrite(file.path) || !file.exists()) return false
        return runCatching {
            // Linux tracefs parsers (trace_clock, filter, enable, tracing_on) require a trailing newline;
            // empty string truncates the trace buffer.
            file.writeText(if (value.isEmpty()) "" else "$value\n")
            true
        }.getOrDefault(false)
    }

    private fun cleanup() {
        if (!instanceDir.exists()) return
        writeText(File(instanceDir, "tracing_on"), "0")
        writeText(File(instanceDir, "events/kgsl/adreno_cmdbatch_retired/enable"), "0")
        writeText(File(instanceDir, "events/kgsl/adreno_cmdbatch_retired/filter"), "0")
        runCatching { instanceDir.delete() }
    }

    companion object {
        private const val BUFFER_KB = 128
        private const val FAST_WINDOW_MS = 450L
        private const val SLOW_WINDOW_MS = 600L
    }
}
