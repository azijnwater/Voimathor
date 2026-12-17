package fi.voima.thor.panel.overlay

import fi.voima.thor.panel.controls.ThorSystemControls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayBlankingStateTest {

    @Test
    fun displaysOffBlanksBothDisplaysAndRestoresPreviousDisplayMode() {
        // Dual mode -> displays off -> wake restores Dual mode (neither blanked).
        val dual = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_DUAL)
        assertFalse(dual.shouldBlankTop)
        assertFalse(dual.shouldBlankBottom)

        val dualOff = dual.withDisplaysOff(true, nowMs = 1_000L)
        assertTrue(dualOff.displaysOff)
        assertTrue(dualOff.shouldBlankTop)
        assertTrue(dualOff.shouldBlankBottom)

        val dualRestored = dualOff.withDisplaysOff(false, nowMs = 2_000L)
        assertFalse(dualRestored.displaysOff)
        assertEquals(ThorSystemControls.DISPLAY_MODE_DUAL, dualRestored.displayMode)
        assertFalse(dualRestored.shouldBlankTop)
        assertFalse(dualRestored.shouldBlankBottom)

        // Top-only mode -> displays off -> wake restores Top-only (bottom stays blanked, top wakes).
        val topOnly = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_TOP_ONLY)
        assertFalse(topOnly.shouldBlankTop)
        assertTrue(topOnly.shouldBlankBottom)

        val topOnlyOff = topOnly.withDisplaysOff(true, nowMs = 3_000L)
        assertTrue(topOnlyOff.shouldBlankTop)
        assertTrue(topOnlyOff.shouldBlankBottom)

        val topOnlyRestored = topOnlyOff.withDisplaysOff(false, nowMs = 4_000L)
        assertFalse(topOnlyRestored.displaysOff)
        assertEquals(ThorSystemControls.DISPLAY_MODE_TOP_ONLY, topOnlyRestored.displayMode)
        assertFalse(topOnlyRestored.shouldBlankTop)
        assertTrue(topOnlyRestored.shouldBlankBottom)

        // Bottom-only mode -> displays off -> wake restores Bottom-only (top stays blanked, bottom wakes).
        val bottomOnly = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
        val bottomOnlyOff = bottomOnly.withDisplaysOff(true, nowMs = 5_000L)
        assertTrue(bottomOnlyOff.shouldBlankTop)
        assertTrue(bottomOnlyOff.shouldBlankBottom)

        val bottomOnlyRestored = bottomOnlyOff.withDisplaysOff(false, nowMs = 6_000L)
        assertFalse(bottomOnlyRestored.displaysOff)
        assertEquals(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY, bottomOnlyRestored.displayMode)
        assertTrue(bottomOnlyRestored.shouldBlankTop)
        assertFalse(bottomOnlyRestored.shouldBlankBottom)
    }

    @Test
    fun coverTapWakesOnlyAfterGracePeriodAndOnlyInDisplaysOffMode() {
        val off = DisplayBlankingState().withDisplaysOff(true, nowMs = 1_000L)
        assertFalse(off.shouldWakeOnCoverTap(nowMs = 1_000L))
        assertFalse(off.shouldWakeOnCoverTap(nowMs = 1_399L))
        assertTrue(off.shouldWakeOnCoverTap(nowMs = 1_400L))
        assertTrue(off.shouldWakeOnCoverTap(nowMs = 5_000L))

        // Normal single-screen blanking must NOT wake on a cover tap or button input.
        val singleScreen = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_TOP_ONLY)
        assertFalse(singleScreen.shouldWakeOnCoverTap(nowMs = 10_000L))
        assertFalse(singleScreen.shouldWakeOnInput(nowMs = 10_000L))
    }

    @Test
    fun hardwareButtonInputRespectsGracePeriodAndOnlyWakesInDisplaysOffMode() {
        val off = DisplayBlankingState().withDisplaysOff(true, nowMs = 2_000L)
        assertFalse(off.shouldWakeOnInput(nowMs = 2_000L))
        assertFalse(off.shouldWakeOnInput(nowMs = 2_399L))
        assertTrue(off.shouldWakeOnInput(nowMs = 2_400L))
        assertTrue(off.shouldWakeOnInput(nowMs = 10_000L))

        val awake = off.withDisplaysOff(false, nowMs = 2_500L)
        assertFalse(awake.shouldWakeOnInput(nowMs = 10_000L))
    }

    @Test
    fun repeatedDisplaysOffKeepsOriginalTimestamp() {
        val first = DisplayBlankingState().withDisplaysOff(true, nowMs = 1_000L)
        val second = first.withDisplaysOff(true, nowMs = 1_350L)
        assertEquals(1_000L, second.displaysOffSinceMs)
        assertTrue(second.shouldWakeOnCoverTap(nowMs = 1_400L))
    }

    @Test
    fun systemScreenOffClearsDisplaysOffWhilePreservingDisplayMode() {
        val off = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_DUAL)
            .withDisplaysOff(true, nowMs = 1_000L)
        val afterSleep = off.onSystemScreenOff()
        assertFalse(afterSleep.displaysOff)
        assertEquals(ThorSystemControls.DISPLAY_MODE_DUAL, afterSleep.displayMode)
        assertFalse(afterSleep.shouldBlankTop)
        assertFalse(afterSleep.shouldBlankBottom)

        val topOnlyOff = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_TOP_ONLY)
            .withDisplaysOff(true, nowMs = 1_000L)
        val topOnlyAfterSleep = topOnlyOff.onSystemScreenOff()
        assertFalse(topOnlyAfterSleep.displaysOff)
        assertEquals(ThorSystemControls.DISPLAY_MODE_TOP_ONLY, topOnlyAfterSleep.displayMode)
        assertFalse(topOnlyAfterSleep.shouldBlankTop)
        assertTrue(topOnlyAfterSleep.shouldBlankBottom)
    }

    @Test
    fun displayModeChangeClearsDisplaysOff() {
        val off = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_DUAL)
            .withDisplaysOff(true, nowMs = 1_000L)
        val changed = off.withDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY)
        assertFalse(changed.displaysOff)
        assertEquals(ThorSystemControls.DISPLAY_MODE_TOP_ONLY, changed.displayMode)
        assertFalse(changed.shouldBlankTop)
        assertTrue(changed.shouldBlankBottom)
    }

    @Test
    fun displaysOffEnablesTouchOnBothDisplaysAndRestoresPreviousTouchPolicyOnWake() {
        // Dual mode, touch lock off -> displaysOff keeps both enabled -> wake keeps both enabled.
        val dual = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_DUAL)
        assertEquals(ThorSystemControls.TOUCH_ENABLE_BOTH, dual.expectedTouchProperty(touchLock = false))
        val dualOff = dual.withDisplaysOff(true, nowMs = 1_000L)
        assertEquals(ThorSystemControls.TOUCH_ENABLE_BOTH, dualOff.expectedTouchProperty(touchLock = false))
        assertEquals(ThorSystemControls.TOUCH_ENABLE_BOTH, dualOff.expectedTouchProperty(touchLock = true))
        val dualWake = dualOff.withDisplaysOff(false, nowMs = 2_000L)
        assertEquals(ThorSystemControls.TOUCH_ENABLE_BOTH, dualWake.expectedTouchProperty(touchLock = false))
        // Dual mode with bottom touch lock -> wake restores bottom touch lock.
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, dualWake.expectedTouchProperty(touchLock = true))

        // Top-only mode -> displaysOff enables both screens for tap-to-wake -> wake restores bottom disabled.
        val topOnly = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_TOP_ONLY)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, topOnly.expectedTouchProperty())
        val topOnlyOff = topOnly.withDisplaysOff(true, nowMs = 3_000L)
        assertEquals(ThorSystemControls.TOUCH_ENABLE_BOTH, topOnlyOff.expectedTouchProperty())
        val topOnlyWake = topOnlyOff.withDisplaysOff(false, nowMs = 4_000L)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, topOnlyWake.expectedTouchProperty())

        // Bottom-only mode -> displaysOff enables both screens for tap-to-wake -> wake restores top disabled.
        val bottomOnly = DisplayBlankingState(displayMode = ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_TOP, bottomOnly.expectedTouchProperty())
        val bottomOnlyOff = bottomOnly.withDisplaysOff(true, nowMs = 5_000L)
        assertEquals(ThorSystemControls.TOUCH_ENABLE_BOTH, bottomOnlyOff.expectedTouchProperty())
        val bottomOnlyWake = bottomOnlyOff.withDisplaysOff(false, nowMs = 6_000L)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_TOP, bottomOnlyWake.expectedTouchProperty())
    }
}
