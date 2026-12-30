package fi.voima.thor.sound

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** The sliders, in Hz: the bands of the Thor's own equalizer. */
internal val EQUALIZER_HZ = listOf(32, 62, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000)

/** How far a slider goes up and down, in dB. */
internal const val EQUALIZER_DB = 10

internal val FLAT = EQUALIZER_HZ.map { 0 }

/** Voimathor's own curves, in dB for each of [EQUALIZER_HZ]. Only the shape counts: see [EqualizerFit]. */
enum class EqualizerPreset(@StringRes private val labelRes: Int, val curve: List<Int>?) {
    BASS(R.string.eq_bass, listOf(6, 6, 5, 3, 1, 0, 0, 0, 0, 0)),
    VOICES(R.string.eq_voices, listOf(-6, -5, -3, 0, 2, 4, 4, 3, 0, -2)),
    TREBLE(R.string.eq_treble, listOf(0, 0, 0, 0, 0, 0, 1, 3, 5, 6)),
    SOFT(R.string.eq_soft, listOf(1, 1, 1, 0, 0, -1, -2, -4, -5, -6)),

    /** The player's own, in `Settings.equalizerCustom`. */
    CUSTOM(R.string.custom, null);

    val label: String get() = str(labelRes)

    companion object {
        fun parse(name: String?): EqualizerPreset? = entries.firstOrNull { it.name == name }
    }
}

/** A curve as settings and backups keep it. Null for anything that isn't ten values within reach. */
internal fun parseCurve(text: String?): List<Int>? =
    text?.split(',')?.map { it.trim().toIntOrNull() ?: return null }
        ?.takeIf { it.size == EQUALIZER_HZ.size && it.all { db -> db in -EQUALIZER_DB..EQUALIZER_DB } }

/**
 * Turns a curve into levels for an engine with bands at [centres], and back. The engine's filters are wide: with every band at
 * +10 dB the sound would go up by 28. So the levels are picked for what is heard at the sliders. They only turn down, with
 * the curve's highest point at full level, so no curve can make the sound clip and the bands under a boost get softer instead.
 */
internal class EqualizerFit(private val centres: List<Int>) {
    /** First the sliders, then all that is heard in sixths of an octave, to keep what lies between the sliders under full level. */
    private val points = EQUALIZER_HZ.map { it.toDouble() } + List(61) { 20 * 2.0.pow(it / 6.0) }

    /** What a band turned down by so many dB does at each of [points]. */
    private val cuts = centres.map { hz -> Array(DEEPEST + 1) { cut -> FloatArray(points.size) { response(hz, -cut, points[it]).toFloat() } } }

    /** One band by up to 3 dB, or one up and the next one down. */
    private val moves = centres.indices.flatMap { band -> listOf(-3, -2, -1, 1, 2, 3).map { listOf(band to it) } } +
        centres.indices.toList().dropLast(1).flatMap { band -> listOf(-1, 1).map { listOf(band to it, band + 1 to -it) } }

    /** The levels in whole dB, none above 0. Goes by the best step each time until none helps, which takes some 20. */
    fun levels(curve: List<Int>): List<Int> {
        val top = curve.max()
        val cut = IntArray(centres.size)
        var heard = FloatArray(points.size)
        var off = distance(heard, curve, top)
        while (true) {
            var best: List<Pair<Int, Int>>? = null
            var bestHeard = heard
            for (move in moves) {
                if (move.any { (band, by) -> cut[band] + by !in 0..DEEPEST }) continue
                val next = heard.copyOf()
                for ((band, by) in move) {
                    val from = cuts[band][cut[band]]
                    val to = cuts[band][cut[band] + by]
                    for (i in next.indices) next[i] += to[i] - from[i]
                }
                val d = distance(next, curve, top)
                if (d < off - 1e-3f) {
                    off = d
                    best = move
                    bestHeard = next
                }
            }
            for ((band, by) in best ?: return cut.map { -it }) cut[band] += by
            heard = bestHeard
        }
    }

    /** What is heard at the sliders with these [levels], as a curve that fits them. */
    fun curve(levels: List<Int>): List<Int> {
        val heard = heard(levels, EQUALIZER_HZ.map { it.toDouble() })
        val max = heard.max()
        val min = heard.min()
        val shift = if (max > EQUALIZER_DB) EQUALIZER_DB - max else if (min < -EQUALIZER_DB) minOf(-EQUALIZER_DB - min, EQUALIZER_DB - max) else 0.0
        return heard.map { Math.round(it + shift).toInt().coerceIn(-EQUALIZER_DB, EQUALIZER_DB) }
    }

    /** In dB at each of [hz]. The bands work one after the other, so theirs add up. */
    fun heard(levels: List<Int>, hz: List<Double>): List<Double> = hz.map { f -> centres.indices.sumOf { response(centres[it], levels[it], f) } }

    private fun distance(heard: FloatArray, curve: List<Int>, top: Int): Float {
        var sum = 0f
        for (i in curve.indices) (heard[i] - (curve[i] - top)).let { sum += it * it }
        for (db in heard) if (db > 0f) sum += 4 * db * db
        return sum
    }

    private companion object {
        /** The lowest the engine goes, in dB. */
        const val DEEPEST = 15
        const val Q = 0.96
        const val RATE = 48_000.0

        /** One of the engine's filters, a peak of [db] at [centre] Hz: how many dB it adds at [hz]. */
        fun response(centre: Int, db: Int, hz: Double): Double {
            if (db == 0) return 0.0
            val gain = 10.0.pow(db / 20.0) - 1
            val at = 2 * PI * centre / RATE
            val width = if (db > 0) at else at / (1 + gain)
            val b2 = -0.5 * (2 * Q - width) / (2 * Q + width)
            val b1 = (0.5 - b2) * cos(at)
            val a0 = 0.5 + b2
            val w = 2 * PI * hz / RATE
            // 1 + gain * a0 * (1 - z^-2) / (1 - 2 b1 z^-1 - 2 b2 z^-2), as (bottom + gain * top) / bottom.
            val topRe = a0 * (1 - cos(2 * w))
            val topIm = a0 * sin(2 * w)
            val bottomRe = 1 - 2 * b1 * cos(w) - 2 * b2 * cos(2 * w)
            val bottomIm = 2 * b1 * sin(w) + 2 * b2 * sin(2 * w)
            return 20 * log10(hypot(bottomRe + gain * topRe, bottomIm + gain * topIm) / hypot(bottomRe, bottomIm))
        }
    }
}
