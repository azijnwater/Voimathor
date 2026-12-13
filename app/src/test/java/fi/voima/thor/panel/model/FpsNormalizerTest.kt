package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Test

class FpsNormalizerTest {
    @Test
    fun teRatioMatchesThorDdicOscillator() {
        assertEquals(118.412 / 120.0, FpsNormalizer.TE_RATIO, 1e-9)
        assertEquals(59.206, FpsNormalizer.HALF_RATE_ACTUAL_FPS, 1e-6)
    }

    @Test
    fun normalizes120HzPeakRampLinearly() {
        // Below ramp: untouched
        assertEquals(100f, FpsNormalizer.normalize(100f, 120f), 1e-4f)
        assertEquals(110f, FpsNormalizer.normalize(110f, 120f), 1e-4f)

        // Midpoint of 110..118.412 -> midpoint of 110..120 (115)
        val midRaw = ((110.0 + 118.412) / 2.0).toFloat()
        assertEquals(115f, FpsNormalizer.normalize(midRaw, 120f), 1e-3f)

        // Top of TE oscillator -> exact 120
        assertEquals(120f, FpsNormalizer.normalize(118.412f, 120f), 1e-3f)
        assertEquals(120, FpsNormalizer.normalizeToInt(118.412f, 120f))

        // Above TE up to nominal -> clamped to 120
        assertEquals(120f, FpsNormalizer.normalize(119.5f, 120f), 1e-3f)
        assertEquals(120f, FpsNormalizer.normalize(122f, 120f), 1e-3f)
    }

    @Test
    fun normalizes60HzHalfRateRampIn120HzMode() {
        assertEquals(50f, FpsNormalizer.normalize(50f, 120f), 1e-4f)
        assertEquals(55f, FpsNormalizer.normalize(55f, 120f), 1e-4f)

        val midRaw = ((55.0 + 59.206) / 2.0).toFloat()
        assertEquals(57.5f, FpsNormalizer.normalize(midRaw, 120f), 1e-3f)

        assertEquals(60f, FpsNormalizer.normalize(59.206f, 120f), 1e-3f)
        // Clamps (59.206 .. 60.0] to 60
        assertEquals(60f, FpsNormalizer.normalize(59.7f, 120f), 1e-3f)
        assertEquals(60f, FpsNormalizer.normalize(60.0f, 120f), 1e-3f)

        // Above 60 in 120 Hz mode passes through untouched
        assertEquals(65f, FpsNormalizer.normalize(65f, 120f), 1e-4f)
    }

    @Test
    fun normalizes60HzModePeakRamp() {
        assertEquals(55f, FpsNormalizer.normalize(55f, 60f), 1e-4f)
        val midRaw = ((55.0 + 59.206) / 2.0).toFloat()
        assertEquals(57.5f, FpsNormalizer.normalize(midRaw, 60f), 1e-3f)
        assertEquals(60f, FpsNormalizer.normalize(59.206f, 60f), 1e-3f)
        assertEquals(60f, FpsNormalizer.normalize(59.9f, 60f), 1e-3f)
        assertEquals(60, FpsNormalizer.normalizeToInt(59.206f, 60f))
    }

    @Test
    fun handlesInvalidAndZeroInputs() {
        assertEquals(0f, FpsNormalizer.normalize(0f, 120f), 1e-5f)
        assertEquals(0f, FpsNormalizer.normalize(-5f, 120f), 1e-5f)
        assertEquals(0f, FpsNormalizer.normalize(Float.NaN, 120f), 1e-5f)
        assertEquals(0f, FpsNormalizer.normalize(Float.POSITIVE_INFINITY, 120f), 1e-5f)
        assertEquals(0, FpsNormalizer.normalizeToInt(60f, 0f))
    }

    @Test
    fun legacyFlipFpsComputesCeilClampedToPeak() {
        assertEquals(0, FpsNormalizer.legacyFlipFps(0, 1500L, 120))
        assertEquals(0, FpsNormalizer.legacyFlipFps(30, 0L, 120))
        assertEquals(60, FpsNormalizer.legacyFlipFps(90, 1500L, 120))
        assertEquals(61, FpsNormalizer.legacyFlipFps(91, 1500L, 120))
        assertEquals(60, FpsNormalizer.legacyFlipFps(120, 1500L, 60))
    }
}
