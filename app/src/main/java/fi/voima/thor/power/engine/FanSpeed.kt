package fi.voima.thor.power.engine

import fi.voima.thor.power.store.FanPoint
import kotlin.math.roundToInt

/** Section 8: the Custom fan speed in percent. */
object FanSpeed {
    const val MIN = 20
    const val MAX = 100
    const val HOT_C = 90
    const val SEVERE = 3
    const val CRITICAL = 4
    const val SEVERE_FLOOR = 45

    /** Straight lines between the points, flat outside them, then [shift], clamped to 20..100. */
    fun curve(points: List<FanPoint>, tempC: Double, shift: Int): Int {
        val p = points.sortedBy { it.tempC }
        val raw = when {
            tempC <= p.first().tempC -> p.first().percent.toDouble()
            tempC >= p.last().tempC -> p.last().percent.toDouble()
            else -> {
                val hi = p.indexOfFirst { it.tempC >= tempC }
                val a = p[hi - 1]
                val b = p[hi]
                a.percent + (b.percent - a.percent) * (tempC - a.tempC) / (b.tempC - a.tempC)
            }
        }
        return (raw + shift).roundToInt().coerceIn(MIN, MAX)
    }

    /** The floors that always win: 100 % at 90 °C or at CRITICAL and worse, at least 45 % at SEVERE, never under 20 %. */
    fun floors(percent: Int, tempC: Int?, thermalStatus: Int): Int = when {
        (tempC ?: 0) >= HOT_C || thermalStatus >= CRITICAL -> MAX
        thermalStatus == SEVERE -> maxOf(percent, SEVERE_FLOOR)
        else -> percent
    }.coerceIn(MIN, MAX)
}

/**
 * Hold a temperature: a base speed, plus 4 % per degree off the target, plus a slow correction that adds 0.15 % per
 * degree for every second off target (bounded to ±40 %). One [step] per second.
 */
class FanHold {
    private var correction = 0.0

    fun reset() {
        correction = 0.0
    }

    fun step(tempC: Int, targetC: Int): Int {
        val error = (tempC - targetC).toDouble()
        correction = (correction + SLOW * error).coerceIn(-BOUND, BOUND)
        return (BASE + GAIN * error + correction).roundToInt().coerceIn(FanSpeed.MIN, FanSpeed.MAX)
    }

    companion object {
        const val BASE = 50.0
        const val GAIN = 4.0
        const val SLOW = 0.15
        const val BOUND = 40.0
    }
}
