package fi.voima.thor.panel.keyboard

import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Makes up the path a thumb draws for a word. Lengths are mm on the Thor's 78 mm wide bottom screen, where a letter is
 * 7.6 mm wide and 10.1 mm high with its gaps; one number for x and y each. Nobody has measured them on a Thor: how far a
 * thumb misses (1 to 2 mm) and that it lands low are remembered from studies of phones, the rest is a guess. They were
 * set before the matcher saw a path, and are not to be changed to suit it.
 */
class SwipeHand(
    val name: String,
    private val ends: Float,
    private val endsMost: Float,
    private val between: Float,
    private val whole: Float,
    private val low: Float,
    private val cut: Float,
    private val drift: Float,
    private val overshoot: Float,
    private val msPerLetter: Float,
) {
    class Path(val x: FloatArray, val y: FloatArray)

    fun draw(word: String, keys: List<Key>, random: Random): Path {
        fun off(sd: Float) = random.nextGaussian().toFloat() * sd * MM
        val letters = keysOf(word, keys)
        val allX = off(whole)
        val allY = off(whole) + low * MM
        val x = FloatArray(letters.size)
        val y = FloatArray(letters.size)
        for ((i, key) in letters.withIndex()) {
            val end = i == 0 || i == letters.lastIndex
            fun miss() = if (end) off(ends).coerceIn(-endsMost * MM, endsMost * MM) else off(between)
            x[i] = key.centerX + allX + miss()
            y[i] = key.y + key.h / 2 + allY + miss()
        }
        val n = letters.lastIndex
        val lastStep = max(1f, hypot(x[n] - x[n - 1], y[n] - y[n - 1]))
        val past = abs(off(overshoot))
        val dx = (x[n] - x[n - 1]) / lastStep
        val dy = (y[n] - y[n - 1]) / lastStep
        x[n] += dx * past
        y[n] += dy * past

        val at = FloatArray(letters.size)
        for (i in 1..n) at[i] = at[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1])
        val driftX = off(drift)
        val driftY = off(drift)
        val pace = msPerLetter * exp(random.nextGaussian() * 0.2).toFloat()
        val ends = FloatArray(letters.size)
        for (i in 1..n) ends[i] = ends[i - 1] + pace * (0.6f + 0.4f * (at[i] - at[i - 1]) / (3 * KEY * MM)) * exp(random.nextGaussian() * 0.25).toFloat()

        val outX = ArrayList<Float>()
        val outY = ArrayList<Float>()
        fun sample(along: Float) {
            // Round corners: each point is the middle of the stretch of path around it.
            val reach = min(cut * MM, min(along, at[n] - along))
            var sumX = 0f
            var sumY = 0f
            for (step in -8..8) {
                val a = along + reach * step / 8f
                val i = (1..n).first { a <= at[it] || it == n }
                val part = if (at[i] > at[i - 1]) ((a - at[i - 1]) / (at[i] - at[i - 1])).coerceIn(0f, 1f) else 0f
                sumX += x[i - 1] + (x[i] - x[i - 1]) * part
                sumY += y[i - 1] + (y[i] - y[i - 1]) * part
            }
            val done = if (at[n] > 0) along / at[n] else 0f
            outX += (sumX / 17 + driftX * done + random.nextGaussian().toFloat() * SHAKE_PX).roundToInt().toFloat()
            outY += (sumY / 17 + driftY * done + random.nextGaussian().toFloat() * SHAKE_PX).roundToInt().toFloat()
        }
        var t = 0f
        while (t < ends[n]) {
            val i = (1..n).first { t < ends[it] }
            val part = (t - ends[i - 1]) / (ends[i] - ends[i - 1])
            // Slower at the letters than between them, without stopping there.
            val eased = 0.5f * part + 0.5f * part * part * part * (10 + part * (6 * part - 15))
            sample(at[i - 1] + (at[i] - at[i - 1]) * eased)
            t += FRAME_MS
        }
        sample(at[n])
        return Path(outX.toFloatArray(), outY.toFloatArray())
    }

    companion object {
        const val MM = KeyboardLayouts.WIDTH / 78f
        private const val KEY = 7.6f
        private const val FRAME_MS = 1000f / 60
        private const val SHAKE_PX = 1.5f

        val NEAT = SwipeHand("neat", ends = 0.9f, endsMost = 3.8f, between = 1.1f, whole = 0.4f, low = 0.5f, cut = 1f, drift = 0.5f, overshoot = 0.5f, msPerLetter = 260f)
        val NORMAL = SwipeHand("normal", ends = 1.7f, endsMost = 3.8f, between = 2.1f, whole = 0.8f, low = 1.5f, cut = 3f, drift = 1.2f, overshoot = 1.5f, msPerLetter = 170f)
        val SLOPPY = SwipeHand("very sloppy", ends = 2.6f, endsMost = 5f, between = 3.2f, whole = 1.3f, low = 2.5f, cut = 5f, drift = 2.2f, overshoot = 3f, msPerLetter = 110f)

        /** The keys of [word] in order, a double letter once: that is all a path can show. */
        fun keysOf(word: String, keys: List<Key>): List<Key> {
            val all = word.mapNotNull { c -> keys.firstOrNull { it.isLetter && it.label[0] == c } }
            return all.filterIndexed { i, key -> i == 0 || key != all[i - 1] }
        }
    }
}
