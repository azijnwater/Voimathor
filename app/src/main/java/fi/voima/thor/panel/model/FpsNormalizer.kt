package fi.voima.thor.panel.model

import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Normalizes raw frame rates measured on the AYN Thor top AMOLED panel.
 *
 * The Thor panel's DDIC TE oscillator runs at ~118.412 Hz in 120 Hz mode and ~59.206 Hz in 60 Hz
 * mode (ratio `118.412 / 120`). Smooth linear ramps near 60 and 120 FPS ensure 0 missed VSYNCs
 * report as `60` or `120` without introducing dead numbers.
 */
object FpsNormalizer {
    const val ACTUAL_120_HZ: Double = 118.412
    const val NOMINAL_120_HZ: Double = 120.0
    const val TE_RATIO: Double = ACTUAL_120_HZ / NOMINAL_120_HZ

    const val PEAK_RAMP_START_RATIO: Double = 110.0 / 120.0
    const val HALF_RATE_LOW_FPS: Double = 55.0
    const val HALF_RATE_NOMINAL_FPS: Double = 60.0
    const val HALF_RATE_ACTUAL_FPS: Double = HALF_RATE_NOMINAL_FPS * TE_RATIO
    const val HIGH_REFRESH_THRESHOLD_HZ: Float = 115f

    /**
     * Normalizes [rawFps] for a panel running at [nominalPeakHz] (typically `60f` or `120f`).
     */
    fun normalize(rawFps: Float, nominalPeakHz: Float): Float {
        if (!rawFps.isFinite() || rawFps <= 0f) return 0f
        if (!nominalPeakHz.isFinite() || nominalPeakHz <= 0f) return rawFps

        val raw = rawFps.toDouble()
        val peak = nominalPeakHz.toDouble()

        val peakLow = peak * PEAK_RAMP_START_RATIO
        val peakHigh = peak * TE_RATIO
        if (raw > peakLow) {
            if (raw <= peakHigh) {
                val mapped = peakLow + ((raw - peakLow) / (peakHigh - peakLow)) * (peak - peakLow)
                return mapped.toFloat()
            }
            if (raw <= peak) {
                return peak.toFloat()
            }
            return peak.toFloat()
        }

        if (nominalPeakHz >= HIGH_REFRESH_THRESHOLD_HZ) {
            if (raw > HALF_RATE_LOW_FPS && raw <= HALF_RATE_ACTUAL_FPS) {
                val mapped = HALF_RATE_LOW_FPS +
                    ((raw - HALF_RATE_LOW_FPS) / (HALF_RATE_ACTUAL_FPS - HALF_RATE_LOW_FPS)) *
                    (HALF_RATE_NOMINAL_FPS - HALF_RATE_LOW_FPS)
                return mapped.toFloat()
            }
            if (raw > HALF_RATE_ACTUAL_FPS && raw <= HALF_RATE_NOMINAL_FPS) {
                return HALF_RATE_NOMINAL_FPS.toFloat()
            }
        }

        return rawFps
    }

    /** Convenience helper returning the display-ready integer FPS clamped to `0..nominalPeakHz`. */
    fun normalizeToInt(rawFps: Float, nominalPeakHz: Float): Int {
        if (!nominalPeakHz.isFinite() || nominalPeakHz <= 0f) return 0
        val maxFps = nominalPeakHz.roundToInt().coerceAtLeast(0)
        return normalize(rawFps, nominalPeakHz).roundToInt().coerceIn(0, maxFps)
    }

    /**
     * Legacy SurfaceFlinger page-flip FPS estimate:
     * `min(ceil(deltaFlips * 1000 / deltaMs), peakRefreshRate)`.
     */
    fun legacyFlipFps(deltaFlips: Int, deltaMs: Long, peakRefreshRate: Int): Int {
        if (deltaFlips <= 0 || deltaMs <= 0L || peakRefreshRate <= 0) return 0
        val computed = ceil(deltaFlips * 1000.0 / deltaMs).toInt()
        return min(computed, peakRefreshRate)
    }
}
