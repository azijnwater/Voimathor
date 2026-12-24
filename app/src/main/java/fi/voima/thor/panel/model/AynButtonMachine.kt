package fi.voima.thor.panel.model

/** What to do for one `action.tcc.button.key.event` broadcast, as [AynButtonMachine] decides. */
enum class AynButtonAction {
    /** The stock panel has the button: ignore the event completely. */
    IGNORE,

    NO_OP,

    /** Run what the player picked for a hold. */
    HOLD,

    /** Run what the player picked for two quick presses. */
    DOUBLE_PRESS,

    /** A press that a second one may follow: call [AynButtonMachine.onWaitOver] after [AynButtonMachine.DOUBLE_PRESS_MS]. */
    WAIT,

    /** Turn the bottom screen back on. */
    WAKE_BOTTOM_SCREEN,

    /** Run what a press does: open or close the panel, unless the player picked something else. */
    PRESS,
}

/** Result of advancing [AynButtonMachine] by one hardware key event. */
data class AynButtonResult(
    val nextState: AynButtonState,
    val action: AynButtonAction,
)

/** In-memory state of the physical AYN button handler. */
data class AynButtonState(
    /** The press now down has done its work, so its release does nothing. */
    val consumed: Boolean = false,
    val lastShortPressAtMs: Long? = null,
    /** When the press that waits for a second one was let go. */
    val waitingSinceMs: Long? = null,
)

/** What the player set for the button, and whether the bottom screen is off now. */
data class AynButtonSetup(
    val press: Boolean = true,
    val hold: Boolean = true,
    val doublePress: Boolean = false,
    val bottomScreenBlanked: Boolean = false,
    /** Taking over from the stock panel is off, and that panel runs. */
    val stockHasButton: Boolean = false,
)

/**
 * Pure state machine for the Thor's AYN button (`action.tcc.button.key.event`).
 *
 * - A hold runs its action once. Its release never counts as a press, also when a hold does nothing.
 * - A press turns a bottom screen that is off back on, whatever else is set. Otherwise it runs its action, at most once
 *   per [SHORT_PRESS_DEBOUNCE_MS].
 * - Only with a double press set does a press wait [DOUBLE_PRESS_MS] for a second one. The second one acts as it goes down.
 */
object AynButtonMachine {
    const val SHORT_PRESS_DEBOUNCE_MS: Long = 200L

    /** From letting go of the first press to the second. Longer is easier to hit, and the panel opens that much later. */
    const val DOUBLE_PRESS_MS: Long = 250L

    fun onKeyEvent(state: AynButtonState, down: Boolean, longPress: Boolean, nowMs: Long, setup: AynButtonSetup = AynButtonSetup()): AynButtonResult {
        if (setup.stockHasButton) return AynButtonResult(state, AynButtonAction.IGNORE)
        if (down && longPress) {
            if (state.consumed) return AynButtonResult(state, AynButtonAction.NO_OP)
            return AynButtonResult(state.copy(consumed = true, waitingSinceMs = null), if (setup.hold) AynButtonAction.HOLD else AynButtonAction.NO_OP)
        }
        if (down) {
            val since = state.waitingSinceMs
            if (since == null || nowMs - since > DOUBLE_PRESS_MS) return AynButtonResult(state, AynButtonAction.NO_OP)
            return AynButtonResult(state.copy(consumed = true, waitingSinceMs = null), AynButtonAction.DOUBLE_PRESS)
        }
        if (state.consumed) return AynButtonResult(state.copy(consumed = false), AynButtonAction.NO_OP)
        if (!setup.doublePress) return press(state, nowMs, setup)
        // A release without a new press before it is a repeated report.
        if (state.waitingSinceMs != null) return AynButtonResult(state, AynButtonAction.NO_OP)
        return AynButtonResult(state.copy(waitingSinceMs = nowMs), AynButtonAction.WAIT)
    }

    /** A controller shortcut uses the press that is down, or about to be reported as down. */
    fun claim(state: AynButtonState): AynButtonState = state.copy(consumed = true, waitingSinceMs = null)

    /** No second press came. */
    fun onWaitOver(state: AynButtonState, nowMs: Long, setup: AynButtonSetup): AynButtonResult {
        if (state.waitingSinceMs == null) return AynButtonResult(state, AynButtonAction.NO_OP)
        return press(state.copy(waitingSinceMs = null), nowMs, setup)
    }

    private fun press(state: AynButtonState, nowMs: Long, setup: AynButtonSetup): AynButtonResult {
        if (setup.bottomScreenBlanked) return AynButtonResult(state, AynButtonAction.WAKE_BOTTOM_SCREEN)
        val last = state.lastShortPressAtMs
        if (!setup.press || last != null && nowMs - last < SHORT_PRESS_DEBOUNCE_MS) return AynButtonResult(state, AynButtonAction.NO_OP)
        return AynButtonResult(state.copy(lastShortPressAtMs = nowMs), AynButtonAction.PRESS)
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
