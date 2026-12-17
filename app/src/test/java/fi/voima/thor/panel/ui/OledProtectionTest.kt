package fi.voima.thor.panel.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OledProtectionTest {

    @Test
    fun pixelShiftOrbitHasEightBoundedDeterministicPoints() {
        assertEquals(8, OledPixelShift.ORBIT.size)
        assertEquals(OledShiftOffset(0f, 0f), OledPixelShift.offsetForStep(0))

        for (step in 0 until OledPixelShift.ORBIT.size) {
            val offset = OledPixelShift.offsetForStep(step)
            assertTrue("xDp out of bounds at step $step: ${offset.xDp}", abs(offset.xDp) <= OledPixelShift.MAX_OFFSET_X_DP)
            assertTrue("yDp out of bounds at step $step: ${offset.yDp}", abs(offset.yDp) <= OledPixelShift.MAX_OFFSET_Y_DP)
        }

        // Wraps cleanly for positive and negative step indices.
        assertEquals(OledPixelShift.offsetForStep(0), OledPixelShift.offsetForStep(8))
        assertEquals(OledPixelShift.offsetForStep(3), OledPixelShift.offsetForStep(11))
        assertEquals(OledPixelShift.offsetForStep(7), OledPixelShift.offsetForStep(-1))

        // Exercises both positive and negative X and Y shifts across the cycle.
        assertTrue(OledPixelShift.ORBIT.any { it.xDp > 0f })
        assertTrue(OledPixelShift.ORBIT.any { it.xDp < 0f })
        assertTrue(OledPixelShift.ORBIT.any { it.yDp > 0f })
        assertTrue(OledPixelShift.ORBIT.any { it.yDp < 0f })
    }

    @Test
    fun pixelShiftIsActiveOnlyWhenEnabledAndNotEditingOrInSetupCompanion() {
        assertTrue(OledPixelShift.isActive(enabled = true, tileEditActive = false, setupCompanionActive = false))
        assertFalse(OledPixelShift.isActive(enabled = false, tileEditActive = false, setupCompanionActive = false))
        assertFalse(OledPixelShift.isActive(enabled = true, tileEditActive = true, setupCompanionActive = false))
        assertFalse(OledPixelShift.isActive(enabled = true, tileEditActive = false, setupCompanionActive = true))
    }

    @Test
    fun idleAutoDimTimingAndBounds() {
        assertEquals(60_000L, OledIdleAutoDim.IDLE_TIMEOUT_MS)
        assertEquals(0.70f, OledIdleAutoDim.DIM_SCRIM_ALPHA, 0.001f)

        assertFalse(OledIdleAutoDim.shouldDim(lastInteractionMs = 1_000L, nowMs = 60_999L))
        assertTrue(OledIdleAutoDim.shouldDim(lastInteractionMs = 1_000L, nowMs = 61_000L))
        assertTrue(OledIdleAutoDim.shouldDim(lastInteractionMs = 1_000L, nowMs = 90_000L))

        assertEquals(15_000L, OledIdleAutoDim.remainingMs(lastInteractionMs = 10_000L, nowMs = 55_000L))
        assertEquals(0L, OledIdleAutoDim.remainingMs(lastInteractionMs = 10_000L, nowMs = 70_000L))
        assertEquals(0L, OledIdleAutoDim.remainingMs(lastInteractionMs = 10_000L, nowMs = 100_000L))
    }

    @Test
    fun idleAutoDimIsActiveOnlyWhenEnabledAndNotInEditOrSetup() {
        assertTrue(
            OledIdleAutoDim.isActive(
                enabled = true,
                tileEditActive = false,
                setupPreviewActive = false,
                setupCompanionActive = false,
            ),
        )
        assertFalse(
            OledIdleAutoDim.isActive(
                enabled = false,
                tileEditActive = false,
                setupPreviewActive = false,
                setupCompanionActive = false,
            ),
        )
        assertFalse(
            OledIdleAutoDim.isActive(
                enabled = true,
                tileEditActive = true,
                setupPreviewActive = false,
                setupCompanionActive = false,
            ),
        )
        assertFalse(
            OledIdleAutoDim.isActive(
                enabled = true,
                tileEditActive = false,
                setupPreviewActive = true,
                setupCompanionActive = false,
            ),
        )
        assertFalse(
            OledIdleAutoDim.isActive(
                enabled = true,
                tileEditActive = false,
                setupPreviewActive = false,
                setupCompanionActive = true,
            ),
        )
    }
}
