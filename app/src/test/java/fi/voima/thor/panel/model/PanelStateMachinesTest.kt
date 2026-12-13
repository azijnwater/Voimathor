package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelStateMachinesTest {
    @Test
    fun enteringSingleScreenSavesDualFocusImeClearsTouchLockAndRestoresOnDual() {
        val dualInitial = DisplayModeState(
            displayMode = DisplayMode.DUAL,
            focusLock = DisplayMode.FOCUS_BOTTOM,
            enableSystemKeyFocusLock = 1,
            touchLock = true,
            imePinMode = 2,
        )

        // Dual -> Top Only
        val toTop = DisplayModeMachine.setDisplayMode(dualInitial, DisplayMode.TOP_ONLY)
        assertEquals(DisplayMode.TOP_ONLY, toTop.nextState.displayMode)
        assertEquals(DisplayMode.FOCUS_TOP, toTop.nextState.focusLock)
        assertEquals(1, toTop.nextState.enableSystemKeyFocusLock)
        assertFalse(toTop.nextState.touchLock)
        assertEquals(0, toTop.nextState.imePinMode)
        assertEquals(DisplayMode.FOCUS_BOTTOM, toTop.nextState.savedDualFocusLock)
        assertEquals(1, toTop.nextState.savedDualKeyFocusLock)
        assertEquals(2, toTop.nextState.savedDualImePinMode)
        assertTrue(toTop.nextState.singleScreenFocusOverrideActive)
        assertEquals(DisplayMode.TOUCH_BOTTOM_DISABLED, toTop.effects.touchDisabledProp)
        assertEquals(0, toTop.effects.imePinMode)

        // Top Only -> Bottom Only preserves original saved dual focus & IME
        val toBottom = DisplayModeMachine.setDisplayMode(toTop.nextState, DisplayMode.BOTTOM_ONLY)
        assertEquals(DisplayMode.BOTTOM_ONLY, toBottom.nextState.displayMode)
        assertEquals(DisplayMode.FOCUS_BOTTOM, toBottom.nextState.focusLock)
        assertEquals(DisplayMode.FOCUS_BOTTOM, toBottom.nextState.savedDualFocusLock)
        assertEquals(2, toBottom.nextState.savedDualImePinMode)
        assertEquals(DisplayMode.TOUCH_TOP_DISABLED, toBottom.effects.touchDisabledProp)

        // Bottom Only -> Dual (unlocked) restores saved focus lock & IME pin mode
        val backToDual = DisplayModeMachine.setDisplayMode(toBottom.nextState, DisplayMode.DUAL, isKeyguardLocked = false)
        assertEquals(DisplayMode.DUAL, backToDual.nextState.displayMode)
        assertEquals(DisplayMode.FOCUS_BOTTOM, backToDual.nextState.focusLock)
        assertEquals(1, backToDual.nextState.enableSystemKeyFocusLock)
        assertEquals(2, backToDual.nextState.imePinMode)
        assertFalse(backToDual.nextState.singleScreenFocusOverrideActive)
        assertFalse(backToDual.nextState.pendingImePinRestoreOnUnlock)
        assertEquals(DisplayMode.TOUCH_BOTH_ENABLED, backToDual.effects.touchDisabledProp)
        assertEquals(2, backToDual.effects.imePinMode)
    }

    @Test
    fun returningToDualWhileKeyguardLockedDefersImePinRestoreUntilUnlock() {
        val dualInitial = DisplayModeState(
            displayMode = DisplayMode.DUAL,
            focusLock = DisplayMode.FOCUS_AUTO,
            enableSystemKeyFocusLock = 0,
            imePinMode = 1,
        )
        val topOnly = DisplayModeMachine.setDisplayMode(dualInitial, DisplayMode.TOP_ONLY).nextState

        val backLocked = DisplayModeMachine.setDisplayMode(topOnly, DisplayMode.DUAL, isKeyguardLocked = true)
        assertEquals(0, backLocked.nextState.imePinMode)
        assertNull(backLocked.effects.imePinMode)
        assertTrue(backLocked.nextState.pendingImePinRestoreOnUnlock)

        val unlocked = DisplayModeMachine.onUserUnlocked(backLocked.nextState)
        assertEquals(1, unlocked.nextState.imePinMode)
        assertEquals(1, unlocked.effects.imePinMode)
        assertFalse(unlocked.nextState.pendingImePinRestoreOnUnlock)
    }

    @Test
    fun dualFocusLockAndTouchLockHelpersUpdateStateCorrectly() {
        val initial = DisplayModeState()
        val lockedFocus = DisplayModeMachine.setFocusLockInDual(initial, DisplayMode.FOCUS_TOP)
        assertEquals(DisplayMode.FOCUS_TOP, lockedFocus.nextState.focusLock)
        assertEquals(1, lockedFocus.nextState.enableSystemKeyFocusLock)
        assertEquals(DisplayMode.FOCUS_TOP, lockedFocus.nextState.savedDualFocusLock)

        val touchLocked = DisplayModeMachine.setTouchLock(lockedFocus.nextState, enabled = true)
        assertTrue(touchLocked.nextState.touchLock)
        assertEquals(DisplayMode.TOUCH_BOTTOM_DISABLED, touchLocked.effects.touchDisabledProp)
    }

    @Test
    fun chargingSeparationSavesAndRestores9VOverrideUnlessUserChangesLimit() {
        val initial = ChargingSeparationState()

        // Enable while limit is 5V -> saves 5V and forces 9V
        val enabled = ChargingSeparationMachine.onSeparationChanged(
            initial,
            enabled = true,
            currentPowerLimit = ChargingSeparationMachine.POWER_LIMIT_5V,
        )
        assertTrue(enabled.nextState.isSeparationActive)
        assertTrue(enabled.nextState.override9vActive)
        assertEquals(ChargingSeparationMachine.POWER_LIMIT_5V, enabled.nextState.savedPowerLimit)
        assertEquals(ChargingSeparationMachine.POWER_LIMIT_9V, enabled.writePowerLimit)

        // Disable -> restores saved 5V
        val disabled = ChargingSeparationMachine.onSeparationChanged(
            enabled.nextState,
            enabled = false,
            currentPowerLimit = ChargingSeparationMachine.POWER_LIMIT_9V,
        )
        assertFalse(disabled.nextState.isSeparationActive)
        assertFalse(disabled.nextState.override9vActive)
        assertEquals(ChargingSeparationMachine.POWER_LIMIT_5V, disabled.writePowerLimit)

        // If user manually changes power limit while separation is active -> cancel restore
        val manualChange = ChargingSeparationMachine.onExternalPowerLimitChanged(
            enabled.nextState,
            newPowerLimit = ChargingSeparationMachine.POWER_LIMIT_5V,
        )
        assertFalse(manualChange.override9vActive)

        val disabledAfterManual = ChargingSeparationMachine.onSeparationChanged(
            manualChange,
            enabled = false,
            currentPowerLimit = ChargingSeparationMachine.POWER_LIMIT_5V,
        )
        assertNull(disabledAfterManual.writePowerLimit)
    }

    @Test
    fun chargingSeparationAlreadyAt9VDoesNotOverrideOrRestore() {
        val enabled = ChargingSeparationMachine.onSeparationChanged(
            ChargingSeparationState(),
            enabled = true,
            currentPowerLimit = ChargingSeparationMachine.POWER_LIMIT_9V,
        )
        assertTrue(enabled.nextState.isSeparationActive)
        assertFalse(enabled.nextState.override9vActive)
        assertNull(enabled.writePowerLimit)

        val disabled = ChargingSeparationMachine.onSeparationChanged(
            enabled.nextState,
            enabled = false,
            currentPowerLimit = ChargingSeparationMachine.POWER_LIMIT_9V,
        )
        assertNull(disabled.writePowerLimit)
    }

    @Test
    fun stockRestoreFocusLockPredicateOnlyResetsSingleScreenModes() {
        // Dual mode or missing/null -> DO NOT reset focus lock (Voimathor fix)
        assertFalse(StockRestorePolicy.shouldResetFocusLock("0"))
        assertFalse(StockRestorePolicy.shouldResetFocusLock(" 0 "))
        assertFalse(StockRestorePolicy.shouldResetFocusLock(""))
        assertFalse(StockRestorePolicy.shouldResetFocusLock("   "))
        assertFalse(StockRestorePolicy.shouldResetFocusLock("null"))
        assertFalse(StockRestorePolicy.shouldResetFocusLock("NULL"))
        assertFalse(StockRestorePolicy.shouldResetFocusLock(null))
        assertFalse(StockRestorePolicy.shouldResetFocusLock(DisplayMode.DUAL))

        // Single-screen modes -> MUST reset focus lock
        assertTrue(StockRestorePolicy.shouldResetFocusLock("1"))
        assertTrue(StockRestorePolicy.shouldResetFocusLock("2"))
        assertTrue(StockRestorePolicy.shouldResetFocusLock(DisplayMode.TOP_ONLY))
        assertTrue(StockRestorePolicy.shouldResetFocusLock(DisplayMode.BOTTOM_ONLY))
    }

    @Test
    fun stockRestoreFocusLockPredicatePreservesFocusOnUnknownOrErrorOutput() {
        assertTrue(StockRestorePolicy.shouldResetFocusLock(" 1\n"))
        assertFalse(StockRestorePolicy.shouldResetFocusLock("3"))
        assertFalse(StockRestorePolicy.shouldResetFocusLock("-1"))
        assertFalse(StockRestorePolicy.shouldResetFocusLock("Error: java.lang.SecurityException: denied"))
        assertFalse(StockRestorePolicy.shouldResetFocusLock("cmd: Can't find service: settings"))
        assertFalse(StockRestorePolicy.shouldResetFocusLock("1\nWARNING: linker: unused DT entry"))
    }
}
