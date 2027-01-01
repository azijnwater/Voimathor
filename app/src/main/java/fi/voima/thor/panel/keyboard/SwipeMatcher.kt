package fi.voima.thor.panel.keyboard

import java.text.Normalizer
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min

/**
 * Finds the words a path over the letters can mean. [words] come most common first. [keys] are the drawn keys, at any size
 * and place. Keeps nothing of a path once [match] is done. For one thread.
 */
class SwipeMatcher(words: List<String>, keys: List<Key>) {
    private val letters = keys.filter { it.isLetter }
    private val count = letters.size
    private val unit = letters[1].centerX - letters[0].centerX
    private val keyX = FloatArray(count) { letters[it].centerX / unit }
    private val keyY = FloatArray(count) { (letters[it].y + letters[it].h / 2) / unit }

    /** The words that begin and end on the same two keys, for each pair, most common first. */
    private val byEnds = arrayOfNulls<IntArray>(count * count)
    private val words: Array<String>
    private val paths: Array<ByteArray>
    private val lengths: FloatArray

    private val x = FloatArray(POINTS)
    private val y = FloatArray(POINTS)
    private val wordX = FloatArray(POINTS)
    private val wordY = FloatArray(POINTS)
    private val cornerX = FloatArray(LONGEST)
    private val cornerY = FloatArray(LONGEST)
    private var row = FloatArray(POINTS + 1)
    private var above = FloatArray(POINTS + 1)

    init {
        val index = letters.withIndex().associate { (i, key) -> key.label[0] to i.toByte() }
        val drawn = words.map { it to path(it, index) }.filter { it.second.size in 2..LONGEST }
        this.words = Array(drawn.size) { drawn[it].first }
        paths = Array(drawn.size) { drawn[it].second }
        lengths = FloatArray(drawn.size) { w ->
            val p = paths[w]
            var sum = 0f
            for (i in 1 until p.size) sum += hypot(keyX[p[i].toInt()] - keyX[p[i - 1].toInt()], keyY[p[i].toInt()] - keyY[p[i - 1].toInt()])
            sum
        }
        paths.indices.groupBy { paths[it].first() * count + paths[it].last() }.forEach { (pair, all) -> byEnds[pair] = all.toIntArray() }
    }

    /** A double letter is one place on the path. é goes by e. An apostrophe has no key and is passed over. */
    private fun path(word: String, index: Map<Char, Byte>): ByteArray {
        val all = Normalizer.normalize(word, Normalizer.Form.NFD).mapNotNull { index[it.lowercaseChar()] }
        return all.filterIndexed { i, key -> i == 0 || key != all[i - 1] }.toByteArray()
    }

    /** The [limit] likeliest words for the first [n] points, best first. Empty for a path that is hardly longer than a tap. */
    fun match(px: FloatArray, py: FloatArray, n: Int = px.size, limit: Int = 4): List<String> {
        val length = resample(n, { px[it] / unit }, { py[it] / unit }, x, y)
        if (length < SHORTEST) return emptyList()
        val best = IntArray(limit) { -1 }
        val scores = FloatArray(limit) { Float.MAX_VALUE }
        for (first in 0 until count) {
            if (far(first, 0, START_REACH)) continue
            for (last in 0 until count) {
                if (far(last, POINTS - 1, END_REACH)) continue
                for (w in byEnds[first * count + last] ?: continue) {
                    if (length < lengths[w] * 0.5f - 0.5f || length > lengths[w] * 1.5f + 2f) continue
                    val score = score(w, scores[limit - 1])
                    if (score >= scores[limit - 1]) continue
                    var at = limit - 1
                    while (at > 0 && scores[at - 1] > score) { scores[at] = scores[at - 1]; best[at] = best[at - 1]; at-- }
                    scores[at] = score
                    best[at] = w
                }
            }
        }
        return best.filter { it >= 0 }.map { words[it] }
    }

    private fun far(key: Int, point: Int, reach: Float) = squared(keyX[key] - x[point], keyY[key] - y[point]) > reach * reach

    /**
     * How badly word [w] fits: how far the path as a whole lies off it, what remains with that taken away,
     * its ends and its rank. Only a score under [most] is exact.
     */
    private fun score(w: Int, most: Float): Float {
        val p = paths[w]
        for (i in p.indices) { cornerX[i] = keyX[p[i].toInt()]; cornerY[i] = keyY[p[i].toInt()] }
        resample(p.size, { cornerX[it] }, { cornerY[it] }, wordX, wordY)
        var offX = 0f
        var offY = 0f
        for (i in 0 until POINTS) { offX += x[i] - wordX[i]; offY += y[i] - wordY[i] }
        offX /= POINTS
        offY /= POINTS
        val e = POINTS - 1
        val ends = squared(x[0] - wordX[0], y[0] - wordY[0]) + squared(x[e] - wordX[e], y[e] - wordY[e])
        val rest = WHOLE * squared(offX, offY) + ENDS * ends + RANK * ln(w + RANK_START)
        return rest + shape(offX, offY, most - rest)
    }

    /**
     * The mean squared distance between the path, moved back by the offset, and the word. Points may pair up a few places
     * apart, as a thumb that cuts a corner is ahead of the word from there on. Gives up as soon as it can't stay under [most].
     */
    private fun shape(offX: Float, offY: Float, most: Float): Float {
        above.fill(Float.MAX_VALUE)
        above[0] = 0f
        for (i in 1..POINTS) {
            row.fill(Float.MAX_VALUE)
            var least = Float.MAX_VALUE
            for (j in maxOf(1, i - BAND)..minOf(POINTS, i + BAND)) {
                val from = min(above[j - 1], min(above[j], row[j - 1]))
                row[j] = from + squared(x[i - 1] - offX - wordX[j - 1], y[i - 1] - offY - wordY[j - 1])
                least = min(least, row[j])
            }
            if (least / POINTS >= most) return Float.MAX_VALUE
            val swap = above; above = row; row = swap
        }
        return above[POINTS] / POINTS
    }

    private fun squared(dx: Float, dy: Float) = dx * dx + dy * dy

    /** Puts [POINTS] points at equal distances along the [n] given ones and returns the length. */
    private inline fun resample(n: Int, fromX: (Int) -> Float, fromY: (Int) -> Float, toX: FloatArray, toY: FloatArray): Float {
        var length = 0f
        for (i in 1 until n) length += hypot(fromX(i) - fromX(i - 1), fromY(i) - fromY(i - 1))
        var i = 1
        var before = 0f
        for (k in 0 until POINTS) {
            val target = length * k / (POINTS - 1)
            while (i < n) {
                val step = hypot(fromX(i) - fromX(i - 1), fromY(i) - fromY(i - 1))
                if (before + step >= target || i == n - 1) {
                    val part = if (step > 0f) min(1f, (target - before) / step) else 0f
                    toX[k] = fromX(i - 1) + (fromX(i) - fromX(i - 1)) * part
                    toY[k] = fromY(i - 1) + (fromY(i) - fromY(i - 1)) * part
                    break
                }
                before += step
                i++
            }
        }
        return length
    }

    private companion object {
        const val POINTS = 32
        const val LONGEST = 24
        const val SHORTEST = 0.5f
        const val START_REACH = 1.6f
        const val END_REACH = 2.2f
        const val RANK_START = 10f

        /** What counts against a word beside its shape, in squared key widths: chosen with SwipeMatcherTest's made-up paths. */
        const val WHOLE = 0.1f
        const val ENDS = 0.05f
        const val RANK = 0.03f
        const val BAND = 4
    }
}
