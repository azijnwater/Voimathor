package fi.voima.thor.panel.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelWakeRestoreTest {
    @Test fun restoresPanelWhenItWasOpenBeforeBottomScreenWentOff() {
        val state = PanelWakeRestore()
        state.onScreenGoingOff(panelOpen = true)
        assertTrue(state.pending)
        assertTrue(state.consumeOnWake(bottomScreenOn = true, displaysOff = false, lockScreenOn = false, panelOpen = false))
        assertFalse(state.pending)
        // Second wake does not reopen again.
        assertFalse(state.consumeOnWake(bottomScreenOn = true, displaysOff = false, lockScreenOn = false, panelOpen = false))
    }

    @Test fun staysClosedWhenPlayerClosedPanelBeforeScreenOff() {
        val state = PanelWakeRestore()
        state.onManualChange()
        state.onScreenGoingOff(panelOpen = false)
        assertFalse(state.pending)
        assertFalse(state.consumeOnWake(bottomScreenOn = true, displaysOff = false, lockScreenOn = false, panelOpen = false))
    }

    @Test fun bottomOffThenSleepWaitsForUnlockAndBottomScreenOn() {
        val state = PanelWakeRestore()
        // Panel open -> hold AYN turns bottom screen off.
        state.onScreenGoingOff(panelOpen = true)
        // Whole device sleeps while bottom screen is already off (panelOpen is now false).
        state.onScreenGoingOff(panelOpen = false)
        assertTrue("sleep must not erase pending restore from bottom-screen-off", state.pending)
        // Screen wakes on lock screen while bottom screen is still off.
        assertFalse(state.consumeOnWake(bottomScreenOn = false, displaysOff = false, lockScreenOn = true, panelOpen = false))
        assertTrue(state.pending)
        // Unlocked, bottom screen still TOP_ONLY.
        assertFalse(state.consumeOnWake(bottomScreenOn = false, displaysOff = false, lockScreenOn = false, panelOpen = false))
        assertTrue(state.pending)
        // Bottom screen turns back on -> restores panel.
        assertTrue(state.consumeOnWake(bottomScreenOn = true, displaysOff = false, lockScreenOn = false, panelOpen = false))
        assertFalse(state.pending)
    }

    @Test fun bothScreensOffRestoresWhenDisplaysWake() {
        val state = PanelWakeRestore()
        state.onScreenGoingOff(panelOpen = true)
        assertFalse(state.consumeOnWake(bottomScreenOn = true, displaysOff = true, lockScreenOn = false, panelOpen = false))
        assertTrue(state.consumeOnWake(bottomScreenOn = true, displaysOff = false, lockScreenOn = false, panelOpen = false))
    }

    @Test fun manualOpenClearsPendingRestore() {
        val state = PanelWakeRestore()
        state.onScreenGoingOff(panelOpen = true)
        state.onManualChange()
        assertFalse(state.pending)
        assertFalse(state.consumeOnWake(bottomScreenOn = true, displaysOff = false, lockScreenOn = false, panelOpen = false))
    }
}
