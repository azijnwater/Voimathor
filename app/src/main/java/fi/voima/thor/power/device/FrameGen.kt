package fi.voima.thor.power.device

import kotlin.math.abs
import kotlin.math.roundToInt

/** Where generated frames come from. */
enum class FrameGenSource {
    /** The game's own layer: frame generation inside the game, an emulator or a Vulkan layer. */
    GAME_LAYER,

    /** A full-screen layer of another app that draws generated frames over the game. */
    OVERLAY,
}

/**
 * Presented frames of a layer grouped into bursts: frames that finished rendering within [Latency.BURST_GAP_MS] of
 * the one before. Frame generation finishes the real frame and its generated ones together, so they come in pairs
 * (2x) or triples (3x); a game without it finishes one frame per period.
 */
data class Bursts(val frames: Int, val bursts: Int) {
    /** Presented frames per burst; 1.0 when no frames finish together. */
    val average: Double get() = if (bursts > 0) frames.toDouble() / bursts else 1.0
}

/** Buffers of one layer in the frame timeline: shown, or replaced by a newer one before they could be. */
data class BufferFates(val presented: Int, val dropped: Int)

/** A full-screen layer of another app that presented clearly faster than the game in the same read. */
data class OverlayLayer(val name: String, val fps: Double)

/** What a frame generation probe saw besides the frame window. Each part is null when it couldn't be read. */
data class FrameProbe(val fates: BufferFates?, val bursts: Bursts?, val overlay: OverlayLayer?)

/** SurfaceFlinger's `--latency <layer>`: a refresh period line, then `desiredPresent actualPresent frameReady` rows. */
object Latency {
    /** Gaps shorter than this join a burst; 120 fps without frame generation is 8.3 ms apart. */
    const val BURST_GAP_MS = 4.0

    /** Bursts need this many presented rows to say anything. */
    const val MIN_FRAMES = 20

    private const val PENDING = Long.MAX_VALUE
    private const val NS_PER_MS = 1_000_000.0

    fun args(layer: String): List<String> = listOf("--latency", layer)

    /** Bursts over the rows' frameReady times, in row order; null with fewer than [MIN_FRAMES] finished rows. */
    fun bursts(text: String): Bursts? {
        val ready = rows(text).map { it.second }
        if (ready.size < MIN_FRAMES) return null
        val gapNs = (BURST_GAP_MS * NS_PER_MS).toLong()
        var bursts = 1
        for (i in 1 until ready.size) if (abs(ready[i] - ready[i - 1]) >= gapNs) bursts++
        return Bursts(ready.size, bursts)
    }

    /**
     * The frames presented after [sinceNs] as a window, and the newest present time to pass next. The first read
     * ([sinceNs] 0) covers the last second of rows. Gaps are present to present, measured from the present before the
     * first new one. Null when the dump has no finished rows.
     */
    fun window(text: String, sinceNs: Long, lateLimitMs: Double, refreshHz: Int?): Pair<FrameWindow, Long>? {
        val presents = rows(text).map { it.first }.sorted()
        val newest = presents.lastOrNull() ?: return null
        val from = if (sinceNs > 0) sinceNs else newest - 1_000_000_000L
        val start = presents.indexOfFirst { it > from }
        if (start < 0) return FrameWindow(0, 0.0, 0) to newest
        val base = if (start > 0) start - 1 else 0
        val gaps = (base + 1..presents.lastIndex).map { (presents[it] - presents[it - 1]) / NS_PER_MS }
        val span = gaps.sum()
        val repeatUnder = TimeStats.repeatUnderMs(lateLimitMs, refreshHz)
        return FrameWindow(
            frames = (presents.size - start).toLong(),
            fps = if (span > 0) gaps.size * 1000.0 / span else 0.0,
            late = gaps.count { it >= lateLimitMs }.toLong(),
            repeats = gaps.count { it >= lateLimitMs && it < repeatUnder }.toLong(),
        ) to newest
    }

    /** (actualPresent, frameReady) of every finished row, in row order; pending rows (0 or INT64_MAX) are left out. */
    private fun rows(text: String): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>(128)
        val len = text.length
        var pos = text.indexOf('\n')
        if (pos < 0) return out
        pos++
        while (pos < len) {
            val nl = text.indexOf('\n', pos)
            val end = if (nl < 0) len else nl
            var i = pos
            pos = end + 1
            while (i < end && text[i] <= ' ') i++
            if (i >= end) continue
            // Column 0: desiredPresent (validate digits, discard value)
            val c0 = parseNonNegLong(text, i, end)
            if (c0 < 0L) continue
            i = skipDigits(text, i, end)
            i = skipSep(text, i, end)
            if (i >= end) continue
            // Column 1: actualPresent
            val present = parseNonNegLong(text, i, end)
            if (present <= 0L || present == PENDING) continue
            i = skipDigits(text, i, end)
            i = skipSep(text, i, end)
            if (i >= end) continue
            // Column 2: frameReady
            val ready = parseNonNegLong(text, i, end)
            if (ready <= 0L || ready == PENDING) continue
            i = skipDigits(text, i, end)
            while (i < end && text[i] <= ' ') i++
            if (i != end) continue
            out += present to ready
        }
        return out
    }

    private fun parseNonNegLong(s: String, start: Int, end: Int): Long {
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
        return if (i == start || (i < end && s[i] > ' ')) -1L else v
    }

    private fun skipDigits(s: String, start: Int, end: Int): Int {
        var i = start
        while (i < end && s[i] in '0'..'9') i++
        return i
    }

    private fun skipSep(s: String, start: Int, end: Int): Int {
        var i = start
        while (i < end && (s[i] == ' ' || s[i] == '\t')) i++
        return i
    }
}

/** SurfaceFlinger's `--list`: one layer name per line. */
object LayerList {
    val ARGS = listOf("--list")

    private val NOT_BUFFERS = listOf("ActivityRecord", "Background for", "Bounds for", "InputSink", "Task=", "WindowToken")

    /**
     * Names that could be [pkg]'s buffer layer, most likely first: a SurfaceView's BLAST layer, then other
     * SurfaceViews, then the rest that name the package. Containers that never hold a buffer are left out.
     */
    fun gameLayers(text: String, pkg: String): List<String> = text.lineSequence()
        .map { it.trim() }
        .filter { pkg in it && NOT_BUFFERS.none { n -> n in it } }
        .distinct()
        .sortedBy { n ->
            when {
                n.startsWith("SurfaceView") && "(BLAST)" in n -> 0
                n.startsWith("SurfaceView") -> 1
                else -> 2
            }
        }
        .toList()
}

/** SurfaceFlinger's `--frametimeline -all`: the last display frames and, per layer buffer, whether it was shown. */
object Timeline {
    val ARGS = listOf("--frametimeline", "-all")

    private const val LAYER = "Layer - TX - "
    private const val DISPLAY_FRAME = "Display Frame"
    private const val STATE = "Present State : "
    private const val BUFFER = "Is Buffer?: "
    private const val FOCUS_SUFFIX = " [*]"
    private const val PRESENTED = "Presented"
    private const val DROPPED = "Dropped"

    /** Fates of [layer]'s buffers; null when the layer has none in the dump. Scans by index to avoid per-line allocations. */
    fun fates(text: String, layer: String): BufferFates? {
        var presented = 0
        var dropped = 0
        var inLayer = false
        var buffer = true
        val len = text.length
        var pos = 0
        while (pos < len) {
            val nl = text.indexOf('\n', pos)
            val lineEnd = if (nl < 0) len else nl
            var s = pos
            var e = lineEnd
            pos = lineEnd + 1
            while (s < e && text[s] <= ' ') s++
            while (e > s && text[e - 1] <= ' ') e--
            if (s == e) continue
            when {
                startsAt(text, s, e, LAYER) -> {
                    val ns = s + LAYER.length
                    val ne = if (endsAt(text, ns, e, FOCUS_SUFFIX)) e - FOCUS_SUFFIX.length else e
                    inLayer = ne - ns == layer.length && text.regionMatches(ns, layer, 0, layer.length)
                    buffer = true
                }
                startsAt(text, s, e, DISPLAY_FRAME) -> inLayer = false
                !inLayer -> Unit
                startsAt(text, s, e, BUFFER) -> {
                    var vs = s + BUFFER.length
                    while (vs < e && text[vs] <= ' ') vs++
                    buffer = e - vs == 1 && text[vs] == '1'
                }
                buffer && startsAt(text, s, e, STATE) -> {
                    var vs = s + STATE.length
                    while (vs < e && text[vs] <= ' ') vs++
                    when {
                        equalsAt(text, vs, e, PRESENTED) -> presented++
                        equalsAt(text, vs, e, DROPPED) -> dropped++
                    }
                }
            }
        }
        return if (presented + dropped == 0) null else BufferFates(presented, dropped)
    }

    private fun startsAt(text: String, s: Int, e: Int, prefix: String) =
        e - s >= prefix.length && text.regionMatches(s, prefix, 0, prefix.length)

    private fun endsAt(text: String, s: Int, e: Int, suffix: String) =
        e - s >= suffix.length && text.regionMatches(e - suffix.length, suffix, 0, suffix.length)

    private fun equalsAt(text: String, s: Int, e: Int, word: String) =
        e - s == word.length && text.regionMatches(s, word, 0, word.length)
}

/** One layer of an HWC layers table: its name (long names cut to `head[...]tail`) and where it draws. */
data class HwcLayer(val name: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val area: Long get() = (right - left).coerceAtLeast(0).toLong() * (bottom - top).coerceAtLeast(0)

    /** Whether this cut name stands for [full]: equal, or the same head and tail around `[...]`. */
    fun names(full: String): Boolean {
        val cut = name.indexOf(CUT)
        if (cut < 0) return name == full
        val head = name.substring(0, cut)
        val tail = name.substring(cut + CUT.length)
        return full.length >= head.length + tail.length && full.startsWith(head) && full.endsWith(tail)
    }

    companion object {
        const val CUT = "[...]"
    }
}

/**
 * The `Display <id> HWC layers:` tables in SurfaceFlinger's `--mini` dump: per display, the layers sent to the hardware
 * composer. A layer is a name line, then a row of `|` fields; the display frame is the first field of four integers.
 */
object HwcLayers {
    val ARGS = listOf("--mini")

    /** The layers of each display, in dump order. */
    fun parse(text: String): List<List<HwcLayer>> {
        val displays = ArrayList<MutableList<HwcLayer>>()
        var inTable = false
        var name: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("Display ") && line.endsWith("HWC layers:") -> {
                    displays.add(ArrayList())
                    inTable = true
                    name = null
                }
                !inTable -> Unit
                line.isEmpty() -> {
                    inTable = false
                    name = null
                }
                line.startsWith("---") || line.startsWith("- -") || line == "Layer name" -> name = null
                '|' !in line -> name = line
                else -> {
                    val layerName = name ?: continue
                    name = null
                    val frame = line.split('|').asSequence()
                        .map { f -> f.trim().split(' ').filter { it.isNotEmpty() } }
                        .firstOrNull { f -> f.size == 4 && f.all { it.toIntOrNull() != null } }
                        ?.map { it.toInt() } ?: continue
                    displays.last().add(HwcLayer(layerName, frame[0], frame[1], frame[2], frame[3]))
                }
            }
        }
        return displays
    }

    /** Layers of the display that shows the game (matching [gameLayer] or naming [pkg]); empty when no display does. */
    fun gameDisplay(displays: List<List<HwcLayer>>, pkg: String, gameLayer: String? = null): List<HwcLayer> =
        displays.firstOrNull { d -> d.any { (gameLayer != null && it.names(gameLayer)) || pkg in it.name } }.orEmpty()

    /** Layers on [display] that cover nearly all of it: the furthest right and bottom edges there give its size. */
    fun fullScreen(display: List<HwcLayer>): List<HwcLayer> {
        val screen = (display.maxOfOrNull { it.right } ?: 0).toLong() * (display.maxOfOrNull { it.bottom } ?: 0)
        if (screen <= 0) return emptyList()
        return display.filter { it.area >= screen * FULL_SCREEN_SHARE }
    }

    const val FULL_SCREEN_SHARE = 0.9
}

/** Overlays that can stand for generated frames: another app's full-screen layer presenting clearly faster. */
object Overlays {
    const val FASTER = 1.4
    const val MIN_FRAMES = 15L

    /** System and vendor layers, full-screen and fast for reasons of their own. */
    private val SYSTEM = listOf("com.android.", "com.ayn.", "Letterbox", "Dim Layer", "ScreenDecor", "Background for")

    /** TimeStats layers of other apps fast enough to be an overlay, fastest first; where they draw needs [pick]. */
    fun candidates(dump: TimeStatsDump, pkg: String, game: FrameWindow): List<Pair<String, FrameWindow>> = dump.layers
        .asSequence()
        .filter { it.packageName != pkg && pkg !in it.layerName && !TimeStats.isSkipped(it.layerName) }
        .filterNot { l -> l.packageName == "android" || SYSTEM.any { l.layerName.contains(it) || l.packageName.startsWith(it) } }
        .map { it.layerName to TimeStats.window(it.presents, Double.MAX_VALUE) }
        .filter { (_, w) -> w.frames >= MIN_FRAMES && w.fps >= game.fps * FASTER }
        .sortedByDescending { it.second.fps }
        .toList()

    /** The fastest of [candidates] that draws full-screen on [pkg]'s display in [mini], or null. */
    fun pick(candidates: List<Pair<String, FrameWindow>>, mini: String, pkg: String, gameLayer: String? = null): OverlayLayer? {
        val full = HwcLayers.fullScreen(HwcLayers.gameDisplay(HwcLayers.parse(mini), pkg, gameLayer))
        return candidates.firstOrNull { (name, _) -> full.any { it.names(name) } }?.let { (name, w) -> OverlayLayer(name, w.fps) }
    }
}

/** What a probe says about frame generation. */
sealed interface FrameGenEvidence {
    /**
     * Frame generation at [multiplier]. [shownFps] is the game layer's present rate it was judged on, [outputFps] the
     * frames handed to the screen: the game layer's buffers, or the overlay's frames.
     */
    data class Seen(
        val multiplier: Int,
        val shownFps: Double,
        val outputFps: Double,
        val source: FrameGenSource,
        val overlay: String? = null,
    ) : FrameGenEvidence {
        /** Frames the game rendered itself: the game layer's rate under an overlay, else the output over the multiplier. */
        val realFps: Double get() = if (source == FrameGenSource.OVERLAY) shownFps else outputFps / multiplier
    }

    /** Many of the game's buffers dropped, but Voimathor's own cap could be why: only a read without it can tell. */
    data object CapCouldExplain : FrameGenEvidence

    /**
     * Signs of frame generation (frames finishing together or many buffers dropped) that don't add up to a whole
     * multiplier: typical while it struggles and most generated frames are thrown away. Neither turns it on nor off.
     */
    data object Unclear : FrameGenEvidence

    data object None : FrameGenEvidence
}

/**
 * Judges a probe. In the game layer, every real frame is handed over together with its generated ones: either the
 * screen shows them all (bursts of presented frames that finished together) or some land in the same refresh and all
 * but the newest are dropped. Buffers handed over per real frame are then (presented + dropped) / presented times
 * presented frames per burst. Drops alone also come from a game rendering faster than the screen or from a cap
 * holding it back, so they count only while the shown rate sits clearly under both the screen's rate and the cap.
 */
object FrameGenMath {
    const val MIN_MULTIPLIER = 2
    const val MAX_MULTIPLIER = 4

    /** The estimate must land this close to a whole multiplier. */
    const val WHOLE = 0.35

    /** Presented frames per burst from which bursts are evidence on their own. */
    const val BURSTY = 1.25

    /** Drops count only while the shown rate is under this share of the screen's rate, or of the cap. */
    const val UNDER_LIMIT = 0.9

    /** Buffers handed over per frame shown from which a reading that isn't a whole multiplier is [FrameGenEvidence.Unclear]. */
    const val UNCLEAR = 1.25

    /** Frame timeline buffers needed for its drop share to say anything. */
    const val MIN_BUFFERS = 20

    /** [shownFps] is the game layer's present rate; [capFps] is Voimathor's cap on the game now, null when none. */
    fun judge(shownFps: Double, probe: FrameProbe, screenHz: Int, capFps: Int?): FrameGenEvidence {
        if (shownFps <= 0) return FrameGenEvidence.None
        probe.overlay?.let { o ->
            whole(o.fps / shownFps)?.let { return FrameGenEvidence.Seen(it, shownFps, o.fps, FrameGenSource.OVERLAY, o.name) }
        }
        val fates = probe.fates?.takeIf { it.presented > 0 && it.presented + it.dropped >= MIN_BUFFERS }
        val perShown = fates?.let { (it.presented + it.dropped).toDouble() / it.presented } ?: 1.0
        val perBurst = probe.bursts?.average ?: 1.0
        val estimate = perShown * perBurst
        val capped = capFps != null && capFps < screenHz
        // Held at Voimathor's own cap with signs of frame generation: the app drops some buffers before SurfaceFlinger
        // sees them, so the estimate rarely lands on a whole multiplier. Only a read without the cap can tell.
        if (capped && perBurst < BURSTY && estimate >= UNCLEAR && shownFps >= capFps!! * UNDER_LIMIT) {
            return FrameGenEvidence.CapCouldExplain
        }
        val m = whole(estimate) ?: return if (estimate >= UNCLEAR) FrameGenEvidence.Unclear else FrameGenEvidence.None
        val seen = FrameGenEvidence.Seen(m, shownFps, shownFps * perShown, FrameGenSource.GAME_LAYER)
        if (perBurst >= BURSTY) return seen
        val limit = if (capped) capFps!! else screenHz
        return when {
            shownFps < limit * UNDER_LIMIT -> seen
            capped -> FrameGenEvidence.CapCouldExplain
            else -> FrameGenEvidence.None
        }
    }

    /** [estimate] as a whole multiplier from 2 to 4 when it's close to one, else null. */
    internal fun whole(estimate: Double): Int? {
        val m = estimate.roundToInt()
        if (m < MIN_MULTIPLIER || m > MAX_MULTIPLIER || abs(estimate - m) > WHOLE) return null
        return m
    }
}

/** One frame read: the game layer's window, a frame generation probe when asked, and an overlay's window when asked. */
data class FrameRead(val window: FrameWindow, val probe: FrameProbe? = null, val overlay: FrameWindow? = null)
