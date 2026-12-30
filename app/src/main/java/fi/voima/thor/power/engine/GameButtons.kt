package fi.voima.thor.power.engine

import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.store.LayoutChange
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The controller layout an app has for itself, while that app is in front. */
data class ButtonsWant(val pkg: String, val style: ControllerStyle)

/**
 * Gives the app in front its own controller layout and puts the player's back after it. The player's is in the ledger
 * before anything is written, so the root helper gives it back when Voimathor goes away, and the next start does after the
 * Thor restarted. A layout that isn't the one written here was picked by the player: it stays, and becomes the usual one.
 */
internal class GameButtons(
    private val port: PowerPort,
    private val ledger: LedgerBook,
    /** The layout the Thor has now; null when unknown. */
    private val live: () -> ControllerStyle?,
    private val boot: () -> Int,
) {
    /** The player picked another layout in this app, or it couldn't be set: left alone until the app comes back. */
    private var left: ButtonsWant? = null

    private val _own = MutableStateFlow<ControllerStyle?>(null)

    /** The player's own layout while an app's is on, else null. */
    val own: StateFlow<ControllerStyle?> = _own.asStateFlow()

    fun sync(want: ButtonsWant?) {
        if (want != left) left = null
        if (want == null && ledger.value.layout == null) return publish()
        val now = live() ?: return
        if (keepPick(now)) left = want
        val change = ledger.value.layout
        val own = change?.before ?: now
        // Off means no gamepad at all, which an app's own layout must not bring back.
        val next = want?.takeIf { it != left && own != ControllerStyle.DISABLED }?.style ?: own
        if (next != now) {
            if (change == null) ledger.edit { it.copy(layout = LayoutChange(now, next, boot())) }
            val done = write(next)
            if (change == null && !done) {
                left = want
                write(now)
            }
            if ((change != null) == done) ledger.edit { it.copy(layout = null) }
        }
        publish()
    }

    /** Before a hand-back: a layout the player picked meanwhile must not be put back over. */
    fun keepPick() {
        live()?.let(::keepPick)
    }

    private fun keepPick(now: ControllerStyle): Boolean {
        val change = ledger.value.layout ?: return false
        if (now == change.set) return false
        ledger.edit { it.copy(layout = null) }
        return true
    }

    /**
     * A helper connected. When the last one went, it gave the layout back by itself, so the app may have its own again.
     * With a new process ([first]) that is certain, unless the Thor restarted: then only what the record says does it.
     */
    fun connected(first: Boolean) {
        val change = ledger.value.layout ?: return
        val now = live() ?: return
        if (now != change.set || (first && change.boot == boot())) ledger.edit { it.copy(layout = null) }
        publish()
    }

    /** What the last process left, without the rest of a hand-back. */
    fun giveBack() {
        val change = ledger.value.layout ?: return
        if (write(change.before)) ledger.edit { it.copy(layout = null) }
        publish()
    }

    /** After a hand-back changed the ledger. */
    fun publish() {
        _own.value = ledger.value.layout?.before
    }

    private fun write(style: ControllerStyle): Boolean =
        port.apply(PowerPlans.layout(style)).getOrNull()?.all { it.ok } == true
}
