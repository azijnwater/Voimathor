package fi.voima.thor.power.device

import kotlin.math.roundToLong

/** One layer's block in a TimeStats dump. [presents] is the present-to-present histogram, ms bin to count. */
data class LayerStats(
    val layerName: String,
    val packageName: String,
    val totalFrames: Long,
    val averageFps: Double?,
    val presents: Map<Int, Long>,
)

data class TimeStatsDump(val refreshHz: Double?, val globalPresents: Map<Int, Long>, val layers: List<LayerStats>)

/**
 * Frames in one read window: count, rate over the window's length, and how many were late. [repeats] are the late
 * frames that came exactly one screen refresh late: the frame before stayed up one refresh longer.
 *
 * TimeStats cuts each gap off to whole milliseconds, so [fps] reads too high: 62.5 at 60, 125 at 120. Auto's limits were
 * measured with it. [shownFps] is without that error, for the player.
 */
data class FrameWindow(val frames: Long, val fps: Double, val late: Long, val repeats: Long = 0, val shownFps: Double = fps)

/** SurfaceFlinger's `--timestats` dump. */
object TimeStats {
    val DUMP_ARGS = listOf("--timestats", "-dump", "-maxlayers", "16")
    val DUMP_AND_CLEAR_ARGS = listOf("--timestats", "-dump", "-maxlayers", "16", "-clear")
    const val ENABLE = "dumpsys SurfaceFlinger --timestats -enable"
    const val DISABLE = "dumpsys SurfaceFlinger --timestats -disable -clear"
    val DUMP = "dumpsys SurfaceFlinger " + DUMP_ARGS.joinToString(" ")
    val DUMP_AND_CLEAR = "dumpsys SurfaceFlinger " + DUMP_AND_CLEAR_ARGS.joinToString(" ")

    private val SKIPPED = listOf("StatusBar", "NavigationBar", "ScreenDecor", "Voimathor", "fi.voima.thor", "Wallpaper", "InputMethod")

    /**
     * Reads the dump in one pass. With [pkg], only that game's candidate layers and the layer named [alsoLayer] are
     * built (see [gameLayer]); the rest are skipped without allocating. A layer is judged at its first line after
     * `layerName` and `packageName`.
     */
    fun parse(text: String, pkg: String? = null, alsoLayer: String? = null): TimeStatsDump = Scanner(text, pkg, alsoLayer).run()

    /** The layer named exactly [name], or null. */
    fun layer(dump: TimeStatsDump, name: String): LayerStats? = dump.layers.firstOrNull { it.layerName == name }

    fun isSkipped(name: String) = SKIPPED.any { name.contains(it, ignoreCase = true) }

    /**
     * The game's own layer: the one whose package is [pkg] or whose layer name contains it, with the most frames,
     * skipping system bars and Voimathor's own windows. The global histogram is no use on the Thor: it counts both panels.
     */
    fun gameLayer(dump: TimeStatsDump, pkg: String): LayerStats? = dump.layers
        .filter { it.packageName == pkg || pkg in it.layerName }
        .filterNot { isSkipped(it.layerName) }
        .maxByOrNull { it.totalFrames }

    /** Rate is frames over the time they covered; late frames are those in bins at or above [lateLimitMs]. */
    fun window(presents: Map<Int, Long>, lateLimitMs: Double, refreshHz: Int? = null): FrameWindow {
        var frames = 0L
        var ms = 0L
        var late = 0L
        var repeats = 0L
        var refreshes = 0L
        val hz = refreshHz?.takeIf { it > 0 }
        val repeatUnder = repeatUnderMs(lateLimitMs, refreshHz)
        for ((bin, count) in presents) {
            frames += count
            ms += bin.toLong() * count
            // A frame stays up for whole refreshes, which gives back what was cut off.
            if (hz != null) refreshes += ((bin + 0.5) * hz / 1000.0).roundToLong().coerceAtLeast(1) * count
            if (bin >= lateLimitMs) {
                late += count
                if (bin < repeatUnder) repeats += count
            }
        }
        val fps = if (ms > 0) frames * 1000.0 / ms else 0.0
        // Less than 1 ms is cut off per frame. With another rate than the screen's real one the refreshes can say more.
        val shownMs = if (hz != null) (refreshes * 1000.0 / hz).coerceIn(ms.toDouble(), (ms + frames).toDouble()) else ms.toDouble()
        return FrameWindow(
            frames = frames,
            fps = fps,
            late = late,
            repeats = repeats,
            shownFps = if (ms > 0) frames * 1000.0 / shownMs else 0.0,
        )
    }

    /** Late gaps under this are one refresh late; 0 without a refresh rate, so nothing counts as a repeat. */
    fun repeatUnderMs(lateLimitMs: Double, refreshHz: Int?): Double =
        refreshHz?.takeIf { it > 0 }?.let { lateLimitMs + 1000.0 / it } ?: 0.0

    /** A present is late when it comes half a refresh interval or more after the target period: 20.8 ms at 60 on 120 Hz. */
    fun lateLimitMs(targetFps: Int, refreshHz: Int): Double =
        1000.0 / targetFps.coerceAtLeast(1) + 500.0 / refreshHz.coerceAtLeast(1)

    /** Line-by-line state over [text]; positions index into it so lines and skipped layers allocate nothing. */
    private class Scanner(private val text: String, private val pkg: String?, private val alsoLayer: String?) {
        private var refreshHz: Double? = null
        private val global = HashMap<Int, Long>()
        private val layers = ArrayList<LayerStats>()
        private var histogram = Histogram.NONE

        private var inLayer = false
        private var nameStart = 0
        private var nameEnd = 0
        private var pkgStart = -1
        private var pkgEnd = -1
        private var judged = false
        private var kept = false
        private var totalFrames: Long? = null
        private var averageFps: Double? = null
        private var presents: HashMap<Int, Long>? = null

        fun run(): TimeStatsDump {
            var pos = 0
            while (pos <= text.length) {
                val nl = text.indexOf('\n', pos)
                val end = if (nl < 0) text.length else nl
                line(pos, end)
                pos = end + 1
            }
            closeLayer()
            return TimeStatsDump(refreshHz, global, layers)
        }

        private fun line(from: Int, to: Int) {
            var s = from
            var e = to
            while (s < e && text[s].isWhitespace()) s++
            while (e > s && text[e - 1].isWhitespace()) e--
            if (s == e) return
            if (bins(s, e, null)) {
                val target = when {
                    !inLayer && histogram == Histogram.GLOBAL -> global
                    inLayer && histogram == Histogram.LAYER && keep() -> presents ?: HashMap<Int, Long>().also { presents = it }
                    else -> null
                }
                if (target != null) bins(s, e, target)
                return
            }
            if (find("histogram", s, e) >= 0) {
                val h = find(" histogram", s, e)
                var ne = if (h >= 0) h else e
                while (ne > s && text[ne - 1].isWhitespace()) ne--
                histogram = when {
                    equals("presentToPresent", s, ne) -> Histogram.GLOBAL
                    equals("present2present", s, ne) -> Histogram.LAYER
                    else -> Histogram.OTHER
                }
                return
            }
            histogram = Histogram.NONE
            keyValue(s, e)
        }

        /** `key = value` with a word key; anything else is ignored. */
        private fun keyValue(s: Int, e: Int) {
            var k = s
            while (k < e && text[k].isWord()) k++
            if (k == s) return
            var q = k
            while (q < e && text[q].isWhitespace()) q++
            if (q == e || text[q] != '=') return
            var v = q + 1
            while (v < e && text[v].isWhitespace()) v++
            when {
                equals("layerName", s, k) -> openLayer(v, e)
                inLayer -> when {
                    equals("packageName", s, k) -> { pkgStart = v; pkgEnd = e }
                    equals("totalFrames", s, k) -> if (keep()) totalFrames = text.substring(v, e).toLongOrNull()
                    equals("averageFPS", s, k) -> if (keep()) averageFps = text.substring(v, e).toDoubleOrNull()?.takeIf { it.isFinite() }
                }
                equals("displayRefreshRate", s, k) -> {
                    var t = v
                    while (t < e && !text[t].isWhitespace()) t++
                    refreshHz = text.substring(v, t).toDoubleOrNull()?.takeIf { it.isFinite() }
                }
            }
        }

        private fun openLayer(s: Int, e: Int) {
            closeLayer()
            inLayer = true
            nameStart = s
            nameEnd = e
            pkgStart = -1
            pkgEnd = -1
            judged = false
            kept = false
            totalFrames = null
            averageFps = null
            presents = null
        }

        /** Whether the open layer is built: always without a game, else only the game's non-system layers. */
        private fun keep(): Boolean {
            if (!judged) {
                judged = true
                kept = pkg == null || (
                    (pkgStart >= 0 && equals(pkg, pkgStart, pkgEnd) || find(pkg, nameStart, nameEnd) >= 0) &&
                        !isSkipped(text.substring(nameStart, nameEnd))
                    ) || (alsoLayer != null && equals(alsoLayer, nameStart, nameEnd))
            }
            return kept
        }

        private fun closeLayer() {
            if (!inLayer) return
            inLayer = false
            if (!keep()) return
            val p: Map<Int, Long> = presents ?: emptyMap()
            layers += LayerStats(
                layerName = text.substring(nameStart, nameEnd),
                packageName = if (pkgStart >= 0) text.substring(pkgStart, pkgEnd) else "",
                totalFrames = totalFrames ?: p.values.sum(),
                averageFps = averageFps,
                presents = p,
            )
        }

        /**
         * Whether [s, e) is all `<ms>ms=<count>` tokens. With [into], also adds each to it; only call that after a
         * check without, so a bad token never leaves half a line merged.
         */
        private fun bins(s: Int, e: Int, into: HashMap<Int, Long>?): Boolean {
            var i = s
            while (i < e) {
                val binStart = i
                var bin = 0
                while (i < e && text[i] in '0'..'9' && i - binStart < 9) bin = bin * 10 + (text[i++] - '0')
                if (i == binStart || i + 3 > e || text[i] != 'm' || text[i + 1] != 's' || text[i + 2] != '=') return false
                i += 3
                val countStart = i
                var count = 0L
                while (i < e && text[i] in '0'..'9' && i - countStart < 18) count = count * 10 + (text[i++] - '0')
                if (i == countStart || (i < e && !text[i].isWhitespace())) return false
                if (into != null) into[bin] = (into[bin] ?: 0L) + count
                while (i < e && text[i].isWhitespace()) i++
            }
            return true
        }

        /** Index of [needle] inside [s, e), or -1. Bounded so a miss never scans the rest of the dump. */
        private fun find(needle: String, s: Int, e: Int): Int {
            for (i in s..e - needle.length) if (text.regionMatches(i, needle, 0, needle.length)) return i
            return -1
        }

        private fun equals(word: String, s: Int, e: Int) = e - s == word.length && text.regionMatches(s, word, 0, word.length)

        private fun Char.isWord() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '_'
    }

    private enum class Histogram { NONE, GLOBAL, LAYER, OTHER }
}
