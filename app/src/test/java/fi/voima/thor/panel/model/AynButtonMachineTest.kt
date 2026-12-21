package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AynButtonMachineTest {
    @Test
    fun shortPressTogglesPanelWith200MsDebounce() {
        var state = AynButtonState()

        // Press down (not long press) -> no-op
        val down = AynButtonMachine.onKeyEvent(state, keyActionDown = true, isLongPress = false, nowElapsedMs = 1000L)
        assertEquals(AynButtonAction.NO_OP, down.action)
        state = down.nextState

        // Release -> toggle panel
        val up1 = AynButtonMachine.onKeyEvent(state, keyActionDown = false, isLongPress = false, nowElapsedMs = 1050L)
        assertEquals(AynButtonAction.TOGGLE_PANEL, up1.action)
        state = up1.nextState

        // Second release 199 ms later -> debounced
        val upBounce = AynButtonMachine.onKeyEvent(state, keyActionDown = false, isLongPress = false, nowElapsedMs = 1249L)
        assertEquals(AynButtonAction.NO_OP, upBounce.action)
        state = upBounce.nextState

        // Release at exact 200 ms boundary -> toggles again
        val up2 = AynButtonMachine.onKeyEvent(state, keyActionDown = false, isLongPress = false, nowElapsedMs = 1250L)
        assertEquals(AynButtonAction.TOGGLE_PANEL, up2.action)
    }

    @Test
    fun longPressLatchesConsumedSoReleaseNeverLeaksIntoShortPress() {
        var state = AynButtonState()

        // Long press blanks bottom screen and sets longPressConsumed
        val longDown = AynButtonMachine.onKeyEvent(state, keyActionDown = true, isLongPress = true, nowElapsedMs = 2000L)
        assertEquals(AynButtonAction.BLANK_BOTTOM_SCREEN, longDown.action)
        assertTrue(longDown.nextState.longPressConsumed)
        state = longDown.nextState

        // Subsequent key-up is swallowed (does NOT wake or toggle)
        val upAfterLong = AynButtonMachine.onKeyEvent(
            state,
            keyActionDown = false,
            isLongPress = false,
            nowElapsedMs = 2100L,
            bottomScreenBlanked = true,
        )
        assertEquals(AynButtonAction.NO_OP, upAfterLong.action)
        assertFalse(upAfterLong.nextState.longPressConsumed)
        state = upAfterLong.nextState

        // Next short press wakes blanked bottom screen
        val wake = AynButtonMachine.onKeyEvent(
            state,
            keyActionDown = false,
            isLongPress = false,
            nowElapsedMs = 2500L,
            bottomScreenBlanked = true,
        )
        assertEquals(AynButtonAction.WAKE_BOTTOM_SCREEN, wake.action)
    }

    @Test
    fun longPressDisabledStillConsumesRelease() {
        val longDown = AynButtonMachine.onKeyEvent(
            AynButtonState(),
            keyActionDown = true,
            isLongPress = true,
            nowElapsedMs = 3000L,
            longPressEnabled = false,
        )
        assertEquals(AynButtonAction.NO_OP, longDown.action)
        assertTrue(longDown.nextState.longPressConsumed)

        val release = AynButtonMachine.onKeyEvent(
            longDown.nextState,
            keyActionDown = false,
            isLongPress = false,
            nowElapsedMs = 3100L,
            shortPressEnabled = true,
            longPressEnabled = false,
        )
        assertEquals(AynButtonAction.NO_OP, release.action)
        assertFalse(release.nextState.longPressConsumed)
    }

    @Test
    fun longPressWhenAlreadyBlankedIsNoOpAndDoesNotWake() {
        val res = AynButtonMachine.onKeyEvent(
            AynButtonState(),
            keyActionDown = true,
            isLongPress = true,
            nowElapsedMs = 4000L,
            bottomScreenBlanked = true,
        )
        assertEquals(AynButtonAction.NO_OP, res.action)
        assertTrue(res.nextState.longPressConsumed)
    }

    @Test
    fun ignoresCompletelyWhenStockTakeoverDisabledAndStockActive() {
        val initial = AynButtonState()
        val res = AynButtonMachine.onKeyEvent(
            initial,
            keyActionDown = false,
            isLongPress = false,
            nowElapsedMs = 5000L,
            stockTakeoverDisabledAndStockActive = true,
        )
        assertEquals(AynButtonAction.IGNORE, res.action)
        assertEquals(initial, res.nextState)
    }

    @Test
    fun wakeBottomScreenStillWorksWhenShortPressDisabled() {
        val wake = AynButtonMachine.onKeyEvent(
            AynButtonState(),
            keyActionDown = false,
            isLongPress = false,
            nowElapsedMs = 6000L,
            shortPressEnabled = false,
            bottomScreenBlanked = true,
        )
        assertEquals(AynButtonAction.WAKE_BOTTOM_SCREEN, wake.action)
    }

    @Test
    fun repeatedLongPressDownIgnoredUntilRelease() {
        val first = AynButtonMachine.onKeyEvent(
            AynButtonState(),
            keyActionDown = true,
            isLongPress = true,
            nowElapsedMs = 7000L,
        )
        assertEquals(AynButtonAction.BLANK_BOTTOM_SCREEN, first.action)
        assertTrue(first.nextState.longPressConsumed)

        val repeat = AynButtonMachine.onKeyEvent(
            first.nextState,
            keyActionDown = true,
            isLongPress = true,
            nowElapsedMs = 7500L,
            bottomScreenBlanked = false,
        )
        assertEquals(AynButtonAction.NO_OP, repeat.action)
        assertTrue(repeat.nextState.longPressConsumed)
    }
}
