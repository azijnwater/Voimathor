package fi.voima.thor.panel.model

/** Action produced by [AynButtonMachine] for an `action.tcc.button.key.event` broadcast. */
enum class AynButtonAction {
    /** Stock takeover is disabled and the stock assistant is active: ignore completely. */
    IGNORE,

    /** Valid event that requires no UI or display-mode change (down without long-press, consumed up, debounced, disabled). */
    NO_OP,

    /** Hide the bottom panel (if open) and blank the bottom screen (`dual_screen_display_mode = 1`). */
    BLANK_BOTTOM_SCREEN,

    /** Wake the blanked bottom screen back to Dual Screen (`dual_screen_display_mode = 0`). */
    WAKE_BOTTOM_SCREEN,

    /** Toggle the bottom-screen panel visibility and sync unlocked IME pin mode. */
    TOGGLE_PANEL,
}

/** Result of advancing [AynButtonMachine] by one hardware key event. */
data class AynButtonResult(
    val nextState: AynButtonState,
    val action: AynButtonAction,
)

/** In-memory state of the physical AYN button handler. */
data class AynButtonState(
    val longPressConsumed: Boolean = false,
    val lastShortPressAtMs: Long? = null,
)

/**
 * Pure state machine for the AYN Thor physical bottom-housing button (`action.tcc.button.key.event`).
 *
 * Rules:
 * 1. If stock takeover is disabled and the stock assistant is active, ignore the event completely.
 * 2. `keyActionDown && !isLongPress` -> no-op.
 * 3. `keyActionDown && isLongPress` -> always latches `longPressConsumed = true` so the subsequent
 *    key-up never leaks into short-press handling (even when long-press is disabled in settings).
 *    If long-press is enabled and the bottom screen is not already blanked, blanks the bottom screen.
 * 4. `!keyActionDown` (release):
 *    - If `longPressConsumed`, clears it and returns no-op.
 *    - If `bottomScreenBlanked`, wakes the bottom screen back to Dual Screen, even when short press is disabled.
 *    - If `!shortPressEnabled`, returns no-op.
 *    - Otherwise toggles the panel with a `200 ms` debounce.
 */
object AynButtonMachine {
    const val SHORT_PRESS_DEBOUNCE_MS: Long = 200L

    fun onKeyEvent(
        state: AynButtonState,
        keyActionDown: Boolean,
        isLongPress: Boolean,
        nowElapsedMs: Long,
        shortPressEnabled: Boolean = true,
        longPressEnabled: Boolean = true,
        bottomScreenBlanked: Boolean = false,
        stockTakeoverDisabledAndStockActive: Boolean = false,
    ): AynButtonResult {
        if (stockTakeoverDisabledAndStockActive) {
            return AynButtonResult(state, AynButtonAction.IGNORE)
        }

        if (keyActionDown) {
            if (!isLongPress) {
                return AynButtonResult(state, AynButtonAction.NO_OP)
            }
            if (state.longPressConsumed) {
                return AynButtonResult(state, AynButtonAction.NO_OP)
            }
            val nextState = state.copy(longPressConsumed = true)
            val action = if (longPressEnabled && !bottomScreenBlanked) {
                AynButtonAction.BLANK_BOTTOM_SCREEN
            } else {
                AynButtonAction.NO_OP
            }
            return AynButtonResult(nextState, action)
        }

        // Release (keyActionDown == false)
        if (state.longPressConsumed) {
            return AynButtonResult(state.copy(longPressConsumed = false), AynButtonAction.NO_OP)
        }
        if (bottomScreenBlanked) {
            return AynButtonResult(state, AynButtonAction.WAKE_BOTTOM_SCREEN)
        }
        if (!shortPressEnabled) {
            return AynButtonResult(state, AynButtonAction.NO_OP)
        }

        val lastMs = state.lastShortPressAtMs
        if (lastMs != null && (nowElapsedMs - lastMs) < SHORT_PRESS_DEBOUNCE_MS) {
            return AynButtonResult(state, AynButtonAction.NO_OP)
        }
        return AynButtonResult(
            nextState = state.copy(lastShortPressAtMs = nowElapsedMs),
            action = AynButtonAction.TOGGLE_PANEL,
        )
    }
}

/**
 * The AYN press that ends "Turn off displays" does nothing else. Two reports of it arrive, in either order: the worker's
 * key watcher, which turns the displays on, and the firmware's broadcast, which would open the panel.
 */
class WakePress {
    private var wokenAtMs: Long? = null
    private var held = false

    /** The key watcher turned the displays on. */
    fun wokenByKey(nowMs: Long) {
        wokenAtMs = nowMs
    }

    /** True while a broadcast belongs to that press, up to and including its release. */
    fun owns(keyActionDown: Boolean, displaysOff: Boolean, nowMs: Long): Boolean {
        if (keyActionDown) {
            val woken = wokenAtMs
            if (displaysOff || (woken != null && nowMs - woken < SAME_PRESS_MS)) held = true
            wokenAtMs = null
        }
        val owned = held || displaysOff
        if (!keyActionDown) held = false
        return owned
    }

    companion object {
        /** How far the broadcast can trail the key itself. */
        const val SAME_PRESS_MS: Long = 500L
    }
}
