package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SliderMathTest {
    @Test
    fun linearToPercentAndBackWithMinMaxClamping() {
        assertEquals(0, SliderMath.linearToPercent(0f))
        assertEquals(50, SliderMath.linearToPercent(0.5f))
        assertEquals(100, SliderMath.linearToPercent(1f))
        assertEquals(0, SliderMath.linearToPercent(-0.2f))
        assertEquals(100, SliderMath.linearToPercent(1.5f))

        // Custom brightness range [0.1, 0.9]
        assertEquals(0, SliderMath.linearToPercent(0.1f, min = 0.1f, max = 0.9f))
        assertEquals(50, SliderMath.linearToPercent(0.5f, min = 0.1f, max = 0.9f))
        assertEquals(100, SliderMath.linearToPercent(0.9f, min = 0.1f, max = 0.9f))

        assertEquals(0.1f, SliderMath.percentToLinear(0, min = 0.1f, max = 0.9f), 1e-5f)
        assertEquals(0.5f, SliderMath.percentToLinear(50, min = 0.1f, max = 0.9f), 1e-5f)
        assertEquals(0.9f, SliderMath.percentToLinear(100, min = 0.1f, max = 0.9f), 1e-5f)
        assertEquals(0.1f, SliderMath.percentToLinear(-10, min = 0.1f, max = 0.9f), 1e-5f)
        assertEquals(0.9f, SliderMath.percentToLinear(120, min = 0.1f, max = 0.9f), 1e-5f)
    }

    @Test
    fun adjustedBrightnessThresholdMatchesSpec() {
        assertFalse(SliderMath.shouldDisplayAdjustedBrightness(0.500f, 0.505f))
        assertTrue(SliderMath.shouldDisplayAdjustedBrightness(0.500f, 0.506f))
        assertTrue(SliderMath.shouldDisplayAdjustedBrightness(0.500f, 0.494f))
    }

    @Test
    fun volumeStepHysteresisPreventsSliderJitter() {
        // Step 7 of 15 maps to 47%, while cached 48% also rounds to step 7 -> keep cached 48%
        assertEquals(7, SliderMath.percentToStep(48, 0, 15))
        assertEquals(47, SliderMath.stepToPercent(7, 0, 15))
        assertEquals(48, SliderMath.reconcileStepPercent(cachedPercent = 48, hardwareStep = 7, minStep = 0, maxStep = 15))

        // Hardware moved to step 8 -> update to stepToPercent(8) = 53%
        assertEquals(53, SliderMath.reconcileStepPercent(cachedPercent = 48, hardwareStep = 8, minStep = 0, maxStep = 15))
    }

    @Test
    fun percentHysteresisSuppressesOnePercentJitter() {
        assertEquals(50, SliderMath.reconcileWithHysteresis(cachedPercent = 50, measuredPercent = 51, tolerancePercent = 1))
        assertEquals(50, SliderMath.reconcileWithHysteresis(cachedPercent = 50, measuredPercent = 49, tolerancePercent = 1))
        assertEquals(52, SliderMath.reconcileWithHysteresis(cachedPercent = 50, measuredPercent = 52, tolerancePercent = 1))
    }

    @Test
    fun dualSliderLinkageBreaksOnDivergenceAndRelinksOnDualSet() {
        val synced = DualSliderState().setDual(70)
        assertEquals(70, synced.primaryPercent)
        assertEquals(70, synced.secondaryPercent)
        assertEquals(70, synced.dualPercent)
        assertTrue(synced.isDualActive)

        val brokenPrimary = synced.setPrimary(40)
        assertEquals(40, brokenPrimary.primaryPercent)
        assertEquals(70, brokenPrimary.secondaryPercent)
        assertFalse(brokenPrimary.isDualActive)

        val relinked = brokenPrimary.setDual(60)
        assertTrue(relinked.isDualActive)
        assertEquals(60, relinked.primaryPercent)
        assertEquals(60, relinked.secondaryPercent)

        val externalDiverged = relinked.onExternalUpdate(primaryPercent = 65)
        assertFalse(externalDiverged.isDualActive)
        assertEquals(65, externalDiverged.primaryPercent)
    }

    @Test
    fun oledBlankedDeferralStashesWritesAndFlushesOnUnblank() {
        var state = BrightnessDeferralState()
        assertFalse(state.shouldUseCachedRead(displayId = 4, interactive = true))
        assertTrue(state.shouldUseCachedRead(displayId = 4, interactive = false))

        // Active display writes immediately
        val activeWrite = state.onWrite(displayId = 4, linearValue = 0.6f, temporary = true)
        assertTrue(activeWrite is BrightnessWriteDecision.ApplyNow)
        assertEquals(0.6f, (activeWrite as BrightnessWriteDecision.ApplyNow).linearValue, 1e-5f)

        // Blank Display 4: writes defer instead of hitting DisplayManager
        state = state.onDisplayBlanked(4)
        assertTrue(state.shouldUseCachedRead(displayId = 4, interactive = true))

        val dragDeferred = state.onWrite(displayId = 4, linearValue = 0.3f, temporary = true)
        assertTrue(dragDeferred is BrightnessWriteDecision.Defer)
        assertFalse((dragDeferred as BrightnessWriteDecision.Defer).updateSavedBrightness)
        state = dragDeferred.nextState

        val commitDeferred = state.onWrite(displayId = 4, linearValue = 0.8f, temporary = false)
        assertTrue(commitDeferred is BrightnessWriteDecision.Defer)
        assertTrue((commitDeferred as BrightnessWriteDecision.Defer).updateSavedBrightness)
        state = commitDeferred.nextState

        // Unblanking pops the latest deferred value
        val (unblanked, flushed) = state.onDisplayUnblanked(4)
        assertEquals(0.8f, flushed!!, 1e-5f)
        assertFalse(unblanked.shouldUseCachedRead(displayId = 4, interactive = true))
        assertNull(unblanked.onDisplayUnblanked(4).second)
    }
}
