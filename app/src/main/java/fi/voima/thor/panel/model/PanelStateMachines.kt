package fi.voima.thor.panel.model

/** Constants for `Settings.System["dual_screen_display_mode"]` and related Thor settings. */
object DisplayMode {
    const val DUAL: Int = 0
    const val TOP_ONLY: Int = 1
    const val BOTTOM_ONLY: Int = 2

    const val FOCUS_AUTO: Int = 0
    const val FOCUS_TOP: Int = 1
    const val FOCUS_BOTTOM: Int = 2

    const val TOUCH_BOTH_ENABLED: String = "0,0"
    const val TOUCH_BOTTOM_DISABLED: String = "0,1"
    const val TOUCH_TOP_DISABLED: String = "1,0"

    fun isSingleScreen(mode: Int): Boolean = mode == TOP_ONLY || mode == BOTTOM_ONLY
}

/**
 * Combined state for Thor display mode, focus lock, touch lock, and vendor IME pin mode.
 */
data class DisplayModeState(
    val displayMode: Int = DisplayMode.DUAL,
    val focusLock: Int = DisplayMode.FOCUS_AUTO,
    val enableSystemKeyFocusLock: Int = 0,
    val touchLock: Boolean = false,
    val imePinMode: Int = 0,
    val savedDualFocusLock: Int = DisplayMode.FOCUS_AUTO,
    val savedDualKeyFocusLock: Int = 0,
    val singleScreenFocusOverrideActive: Boolean = false,
    val savedDualImePinMode: Int = -1,
    val pendingImePinRestoreOnUnlock: Boolean = false,
) {
    /** Expected `sys.temp.disabled.touch` value for this state. */
    val touchDisabledProp: String
        get() = when (displayMode) {
            DisplayMode.TOP_ONLY -> DisplayMode.TOUCH_BOTTOM_DISABLED
            DisplayMode.BOTTOM_ONLY -> DisplayMode.TOUCH_TOP_DISABLED
            else -> if (touchLock) DisplayMode.TOUCH_BOTTOM_DISABLED else DisplayMode.TOUCH_BOTH_ENABLED
        }
}

/** System writes emitted by a [DisplayModeMachine] transition. */
data class DisplayModeEffects(
    val displayMode: Int? = null,
    val focusLock: Int? = null,
    val enableSystemKeyFocusLock: Int? = null,
    val touchDisabledProp: String? = null,
    val imePinMode: Int? = null,
)

/** Result of a [DisplayModeMachine] transition. */
data class DisplayModeTransition(
    val nextState: DisplayModeState,
    val effects: DisplayModeEffects,
)

/**
 * Pure state machine managing Dual / Top-only / Bottom-only display-mode transitions, focus-lock
 * save/restore, touch-lock clearing, and vendor IME pin save/restore (with Keyguard deferral).
 */
object DisplayModeMachine {
    fun setDisplayMode(
        state: DisplayModeState,
        targetMode: Int,
        isKeyguardLocked: Boolean = false,
    ): DisplayModeTransition {
        if (targetMode == state.displayMode) {
            return DisplayModeTransition(state, DisplayModeEffects())
        }

        return when (targetMode) {
            DisplayMode.TOP_ONLY, DisplayMode.BOTTOM_ONLY -> {
                val enteringFromDual = state.displayMode == DisplayMode.DUAL
                val savedFocus = if (enteringFromDual) state.focusLock else state.savedDualFocusLock
                val savedKeyFocus = if (enteringFromDual) state.enableSystemKeyFocusLock else state.savedDualKeyFocusLock
                val savedIme = if (enteringFromDual && state.imePinMode >= 0) {
                    state.imePinMode
                } else {
                    state.savedDualImePinMode
                }
                val newIme = if (state.imePinMode >= 0) 0 else state.imePinMode
                val next = state.copy(
                    displayMode = targetMode,
                    focusLock = targetMode,
                    enableSystemKeyFocusLock = 1,
                    touchLock = false,
                    imePinMode = newIme,
                    savedDualFocusLock = savedFocus,
                    savedDualKeyFocusLock = savedKeyFocus,
                    singleScreenFocusOverrideActive = true,
                    savedDualImePinMode = savedIme,
                    pendingImePinRestoreOnUnlock = false,
                )
                DisplayModeTransition(
                    nextState = next,
                    effects = DisplayModeEffects(
                        displayMode = targetMode,
                        focusLock = targetMode,
                        enableSystemKeyFocusLock = 1,
                        touchDisabledProp = next.touchDisabledProp,
                        imePinMode = if (state.imePinMode >= 0) 0 else null,
                    ),
                )
            }
            DisplayMode.DUAL -> {
                val restoreFocus = if (state.singleScreenFocusOverrideActive) state.savedDualFocusLock else state.focusLock
                val restoreKeyFocus = if (state.singleScreenFocusOverrideActive) {
                    state.savedDualKeyFocusLock
                } else {
                    state.enableSystemKeyFocusLock
                }
                val hasSavedIme = state.savedDualImePinMode >= 0
                val deferIme = hasSavedIme && isKeyguardLocked
                val restoredIme = if (hasSavedIme && !isKeyguardLocked) state.savedDualImePinMode else null
                val next = state.copy(
                    displayMode = DisplayMode.DUAL,
                    focusLock = restoreFocus,
                    enableSystemKeyFocusLock = restoreKeyFocus,
                    imePinMode = restoredIme ?: state.imePinMode,
                    singleScreenFocusOverrideActive = false,
                    savedDualImePinMode = if (deferIme) state.savedDualImePinMode else -1,
                    pendingImePinRestoreOnUnlock = deferIme,
                )
                DisplayModeTransition(
                    nextState = next,
                    effects = DisplayModeEffects(
                        displayMode = DisplayMode.DUAL,
                        focusLock = restoreFocus,
                        enableSystemKeyFocusLock = restoreKeyFocus,
                        touchDisabledProp = next.touchDisabledProp,
                        imePinMode = restoredIme,
                    ),
                )
            }
            else -> DisplayModeTransition(state, DisplayModeEffects())
        }
    }

    /** Flushes any IME pin mode restore that was deferred while Keyguard was locked. */
    fun onUserUnlocked(state: DisplayModeState): DisplayModeTransition {
        if (!state.pendingImePinRestoreOnUnlock ||
            state.displayMode != DisplayMode.DUAL ||
            state.savedDualImePinMode < 0
        ) {
            return DisplayModeTransition(state, DisplayModeEffects())
        }
        val restored = state.savedDualImePinMode
        val next = state.copy(
            imePinMode = restored,
            savedDualImePinMode = -1,
            pendingImePinRestoreOnUnlock = false,
        )
        return DisplayModeTransition(
            nextState = next,
            effects = DisplayModeEffects(imePinMode = restored),
        )
    }

    /** Updates focus lock in Dual Screen mode and persists it as the saved dual-screen choice. */
    fun setFocusLockInDual(
        state: DisplayModeState,
        focusLock: Int,
        enableSystemKeyFocusLock: Int = if (focusLock == DisplayMode.FOCUS_AUTO) 0 else 1,
    ): DisplayModeTransition {
        if (state.displayMode != DisplayMode.DUAL) {
            return DisplayModeTransition(state, DisplayModeEffects())
        }
        val next = state.copy(
            focusLock = focusLock,
            enableSystemKeyFocusLock = enableSystemKeyFocusLock,
            savedDualFocusLock = focusLock,
            savedDualKeyFocusLock = enableSystemKeyFocusLock,
        )
        return DisplayModeTransition(
            nextState = next,
            effects = DisplayModeEffects(
                focusLock = focusLock,
                enableSystemKeyFocusLock = enableSystemKeyFocusLock,
            ),
        )
    }

    /** Toggles bottom-screen touch lock (only effective in Dual Screen mode). */
    fun setTouchLock(
        state: DisplayModeState,
        enabled: Boolean,
    ): DisplayModeTransition {
        if (state.displayMode != DisplayMode.DUAL) {
            return DisplayModeTransition(state, DisplayModeEffects())
        }
        val next = state.copy(touchLock = enabled)
        return DisplayModeTransition(
            nextState = next,
            effects = DisplayModeEffects(touchDisabledProp = next.touchDisabledProp),
        )
    }
}

/**
 * State for Charging Separation (`is_charging_separation`) and its temporary 9V power-limit
 * override (`charging_limit_power_limit`: `0` = 9V, `1` = 5V).
 */
data class ChargingSeparationState(
    val isSeparationActive: Boolean = false,
    val override9vActive: Boolean = false,
    val savedPowerLimit: Int = ChargingSeparationMachine.POWER_LIMIT_9V,
)

/** Result of advancing [ChargingSeparationMachine]. */
data class ChargingSeparationTransition(
    val nextState: ChargingSeparationState,
    /** Non-null when `Settings.System["charging_limit_power_limit"]` should be written. */
    val writePowerLimit: Int? = null,
)

/**
 * Pure state machine for Charging Separation's 9V power-limit save/restore rule:
 * - Turning Charging Separation on when `charging_limit_power_limit != 0` saves the prior value
 *   and temporarily forces `0` (9V).
 * - Turning Charging Separation off restores the saved value if the override is still active.
 * - If the user manually changes `charging_limit_power_limit` while separation is active, the
 *   pending restore is cancelled.
 */
object ChargingSeparationMachine {
    const val POWER_LIMIT_9V: Int = 0
    const val POWER_LIMIT_5V: Int = 1

    fun onSeparationChanged(
        state: ChargingSeparationState,
        enabled: Boolean,
        currentPowerLimit: Int,
    ): ChargingSeparationTransition {
        if (enabled == state.isSeparationActive) {
            return ChargingSeparationTransition(state, writePowerLimit = null)
        }

        return if (enabled) {
            if (currentPowerLimit != POWER_LIMIT_9V) {
                ChargingSeparationTransition(
                    nextState = ChargingSeparationState(
                        isSeparationActive = true,
                        override9vActive = true,
                        savedPowerLimit = currentPowerLimit,
                    ),
                    writePowerLimit = POWER_LIMIT_9V,
                )
            } else {
                ChargingSeparationTransition(
                    nextState = state.copy(
                        isSeparationActive = true,
                        override9vActive = false,
                    ),
                    writePowerLimit = null,
                )
            }
        } else {
            val restoreValue = if (state.override9vActive) state.savedPowerLimit else null
            ChargingSeparationTransition(
                nextState = state.copy(
                    isSeparationActive = false,
                    override9vActive = false,
                ),
                writePowerLimit = restoreValue,
            )
        }
    }

    /** Cancels pending 9V restore when the user manually changes `charging_limit_power_limit`. */
    fun onExternalPowerLimitChanged(
        state: ChargingSeparationState,
        newPowerLimit: Int,
    ): ChargingSeparationState {
        if (state.isSeparationActive && state.override9vActive && newPowerLimit != POWER_LIMIT_9V) {
            return state.copy(override9vActive = false)
        }
        return state
    }
}

/**
 * Stock-restore safety predicate.
 */
object StockRestorePolicy {
    /**
     * Returns `true` ONLY when the pre-restore `Settings.System["dual_screen_display_mode"]` read
     * returned exactly a single-screen mode (`"1"` or `"2"`). `null` stands for a failed read.
     *
     * Dual-Screen (`"0"`), an empty or `"null"` value, error text and anything else leave
     * `screen_focus_lock` and `enable_system_key_focus_lock` alone, so the owner's Dual-mode focus
     * choice survives crashes, force-stops, updates, and a failing `settings` command.
     */
    fun shouldResetFocusLock(dualScreenDisplayModeRaw: String?): Boolean {
        val trimmed = dualScreenDisplayModeRaw?.trim() ?: return false
        return trimmed == "1" || trimmed == "2"
    }

    /** Integer overload returning `true` only for single-screen modes (`1` or `2`). */
    fun shouldResetFocusLock(displayMode: Int): Boolean =
        DisplayMode.isSingleScreen(displayMode)
}
