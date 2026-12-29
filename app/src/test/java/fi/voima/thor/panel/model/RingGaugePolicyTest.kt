package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RingGaugePolicyTest {
    @Test
    fun skipsSmallNonZeroDeltasBelowHalfPercent() {
        assertEquals(
            RingGaugeUpdate.Skip,
            RingGaugePolicy.decide(currentFraction = 0.500f, targetFraction = 0.504f, isInitial = false),
        )
        // Zero target is NOT skipped when current != 0
        assertEquals(
            RingGaugeUpdate.Snap(0f),
            RingGaugePolicy.decide(currentFraction = 0.002f, targetFraction = 0f, isInitial = false),
        )
        // Already at zero -> skip
        assertEquals(
            RingGaugeUpdate.Skip,
            RingGaugePolicy.decide(currentFraction = 0f, targetFraction = 0f, isInitial = false),
        )
    }

    @Test
    fun snapsBetweenHalfPercentAndFivePercent() {
        assertEquals(
            RingGaugeUpdate.Snap(0.505f),
            RingGaugePolicy.decide(currentFraction = 0.500f, targetFraction = 0.505f, isInitial = false),
        )
        assertEquals(
            RingGaugeUpdate.Snap(0.549f),
            RingGaugePolicy.decide(currentFraction = 0.500f, targetFraction = 0.549f, isInitial = false),
        )
    }

    @Test
    fun animatesInitialOrLargeDeltaFor300Ms() {
        val large = RingGaugePolicy.decide(currentFraction = 0.20f, targetFraction = 0.25f, isInitial = false)
        assertEquals(RingGaugeUpdate.Animate(0.20f, 0.25f, 300), large)

        val initialSmall = RingGaugePolicy.decide(currentFraction = 0f, targetFraction = 0.01f, isInitial = true)
        assertEquals(RingGaugeUpdate.Animate(0f, 0.01f, 300), initialSmall)

        // Bidirectional negative power sweep
        val negative = RingGaugePolicy.decide(currentFraction = 0f, targetFraction = -0.30f, isInitial = false)
        assertEquals(RingGaugeUpdate.Animate(0f, -0.30f, 300), negative)
    }

    @Test
    fun snapsNonInitialLargeDeltaWhenAnimationsDisabledInGame() {
        assertEquals(
            RingGaugeUpdate.Snap(0.80f),
            RingGaugePolicy.decide(currentFraction = 0.20f, targetFraction = 0.80f, isInitial = false, animateUpdates = false),
        )
        assertEquals(
            RingGaugeUpdate.Animate(0f, 0.50f, 300),
            RingGaugePolicy.decide(currentFraction = 0f, targetFraction = 0.50f, isInitial = true, animateUpdates = false),
        )
    }

    @Test
    fun quadraticEaseOutMatchesCurve() {
        assertEquals(0f, RingGaugePolicy.easeOutQuad(0f), 1e-6f)
        assertEquals(0.75f, RingGaugePolicy.easeOutQuad(0.5f), 1e-6f)
        assertEquals(1f, RingGaugePolicy.easeOutQuad(1f), 1e-6f)
        assertEquals(0f, RingGaugePolicy.easeOutQuad(-0.5f), 1e-6f)
        assertEquals(1f, RingGaugePolicy.easeOutQuad(2f), 1e-6f)
    }

    @Test
    fun formatValueRespectsPrecisionTiersAndFiveCharLimit() {
        assertEquals("0", RingGaugePolicy.formatValue(0f))
        assertEquals("0", RingGaugePolicy.formatValue(-0f))
        assertEquals("0", RingGaugePolicy.formatValue(Float.NaN))
        assertEquals("2.45", RingGaugePolicy.formatValue(2.454f))
        assertEquals("-3.25", RingGaugePolicy.formatValue(-3.25f))
        assertEquals("12.4", RingGaugePolicy.formatValue(12.44f))
        assertEquals("-12.4", RingGaugePolicy.formatValue(-12.44f))
        assertEquals("680", RingGaugePolicy.formatValue(680.2f))
        assertEquals("12345", RingGaugePolicy.formatValue(12345f))
        assertTrue(RingGaugePolicy.formatValue(123456f).length <= 5)
    }
}
