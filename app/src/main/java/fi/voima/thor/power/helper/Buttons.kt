package fi.voima.thor.power.helper

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.helper.DeviceIo
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import java.io.BufferedInputStream
import java.io.InputStream

/**
 * A button combination the helper watches: [codes] down together, and nothing else. [ms] is how long a hold takes, or
 * how soon the second of two presses must follow. A click has none.
 */
data class HoldCombo(val id: Int, val codes: Set<Int>, val ms: Long, val press: ButtonPress = ButtonPress.HOLD)

/**
 * Times the controller shortcuts' button combinations, and reports the held buttons live while a binding is recorded.
 * A combination that fires comes back as [HelperPush.Held].
 *
 * - A hold starts timing when a key going down makes the held set exactly its codes, and fires while the buttons are
 *   still down. Any change to the held set stops it, and letting go of part of a larger combination starts nothing.
 * - Two presses fire as the second one goes down. Any other button in between starts over.
 * - A click fires as the buttons go down when they can mean nothing else. When they can also be held, pressed twice or
 *   grow into a larger combination, it waits until that is ruled out.
 *
 * What is due later comes from [tick], which the helper runs only while [pending].
 */
class ComboHolds(private val now: () -> Long) {
    private var combos: List<HoldCombo> = emptyList()
    private var live = false
    private val held = mutableSetOf<Int>()
    private var downAt = 0L
    private var timing: HoldCombo? = null

    /** The combo to press twice that was just let go, or is down for the first time while [tappedAt] is null. */
    private var tapped: HoldCombo? = null
    private var tappedAt: Long? = null

    /** The click whose buttons are down, and the one that waits for a second press until [clickDueAt]. */
    private var clicking: HoldCombo? = null
    private var clicked: HoldCombo? = null
    private var clickDueAt = 0L

    /** The button reader is needed: a combo is set, or a binding is being recorded. */
    @get:Synchronized val active: Boolean get() = combos.isNotEmpty() || live

    /** Something is due by itself; [dueInMs] says when. */
    @get:Synchronized val pending: Boolean get() = timing != null || clicked != null

    @Synchronized fun dueInMs(): Long =
        listOfNotNull(timing?.let { downAt + it.ms }, clicked?.let { clickDueAt }).minOrNull()?.let { (it - now()).coerceAtLeast(0) } ?: 0L

    /** Replaces the combos. Keys already down are forgotten, so a stale one can't keep a combo from matching. */
    @Synchronized fun watch(next: List<HoldCombo>) {
        combos = next
        forget()
    }

    /** Starts or stops live reporting. Starting forgets keys already down, so a recording sees only new presses. */
    @Synchronized fun live(on: Boolean) {
        live = on
        if (on) forget()
    }

    /** Forgets the keys that are down, and what was still to come of them. */
    @Synchronized fun forget() {
        held.clear()
        timing = null
        tapped = null
        tappedAt = null
        clicking = null
        clicked = null
    }

    /**
     * The pushes this record causes: the held buttons while live, combos that fire, or [HelperPush.Began] when several
     * buttons with the AYN button among them now make up a combo.
     */
    @Synchronized fun onRecord(r: InputRecord): List<HelperPush> {
        if (!r.isKey || r.value == 2 || r.code in VOLUME) return emptyList()
        val changed = if (r.held) held.add(r.code) else held.remove(r.code)
        if (!changed) return emptyList()
        if (live) return listOf(HelperPush.Pressed(held.sorted()))
        timing = null
        return listOfNotNull(*(if (r.held) down() else arrayOf(up())))
    }

    private fun match(press: ButtonPress) = combos.firstOrNull { it.press == press && it.codes == held }

    private fun down(): Array<HelperPush?> {
        val first = clicked?.takeIf { it.codes != held }?.let { HelperPush.Held(it.id) }
        clicked = null
        clicking = null
        val twice = tapped?.takeIf { it.codes == held && tappedAt?.let { at -> now() - at <= it.ms } == true }
        tapped = if (twice == null) match(ButtonPress.TWICE) else null
        tappedAt = null
        downAt = now()
        if (twice != null) return arrayOf(first, HelperPush.Held(twice.id))
        timing = match(ButtonPress.HOLD)
        val click = match(ButtonPress.CLICK)
        val canBeMore = timing != null || tapped != null || combos.any { it.codes.size > held.size && it.codes.containsAll(held) }
        if (canBeMore) clicking = click
        val began = if (held.size > 1 && InputDeviceList.KEY_F24 in held) combos.firstOrNull { it.codes == held } else null
        return arrayOf(first, began?.let { HelperPush.Began(it.id) }, click?.takeIf { !canBeMore }?.let { HelperPush.Held(it.id) })
    }

    private fun up(): HelperPush? {
        // Held longer than a press: not the first of two.
        if (tapped != null && now() - downAt > TAP_MS) tapped = null
        if (held.isEmpty()) tappedAt = now()
        val click = clicking ?: return null
        clicking = null
        val second = tapped ?: return HelperPush.Held(click.id)
        clicked = click
        clickDueAt = now() + second.ms
        return null
    }

    @Synchronized fun tick(): HelperPush? {
        val hold = timing
        if (hold != null && now() - downAt >= hold.ms) {
            timing = null
            tapped = null
            clicking = null
            return HelperPush.Held(hold.id)
        }
        val click = clicked ?: return null
        if (now() < clickDueAt) return null
        clicked = null
        tapped = null
        return HelperPush.Held(click.id)
    }

    companion object {
        /** The longest the first of two presses may last. */
        const val TAP_MS = 300L

        /** Volume sits on the same input devices, and turning it down is no part of a combination. */
        private val VOLUME = setOf(114, 115)
    }
}

/**
 * Reads the event nodes of every gamepad and of the AYN button, each on its own daemon thread, while [active] says so,
 * and closes them when it doesn't. Call [update] after anything that changes [active], and when there may be a new gamepad.
 * [onEnd] is told of a node that ended by itself: the buttons held on it send no release.
 */
class ButtonWatcher(
    private val io: DeviceIo,
    private val open: (String) -> InputStream,
    private val active: () -> Boolean,
    private val onRecord: (InputRecord) -> List<HelperPush>,
    private val onEnd: (node: String) -> Unit = {},
    private val push: (HelperPush) -> Unit,
) {
    private val streams = mutableMapOf<String, InputStream>()

    /**
     * Nodes that were already open at the last [update]. A new gamepad can take the number of one that just went, before
     * its reader has seen the end, so each of these is looked for once more when it ends. Only once: a node that keeps
     * ending would go on forever.
     */
    private val lookAgain = mutableSetOf<String>()

    @Synchronized fun update() {
        if (!active()) return close()
        lookAgain += streams.keys
        openNew()
    }

    @Synchronized fun close() {
        streams.values.forEach { runCatching { it.close() } }
        streams.clear()
        lookAgain.clear()
    }

    private fun openNew() {
        val nodes = InputDeviceList.shortcutNodes(io.read(InputDeviceList.PATH).orEmpty())
        for (node in nodes) {
            if (node in streams) continue
            val stream = runCatching { open(node) }.getOrNull() ?: continue
            streams[node] = stream
            Thread({ read(node, stream) }, "helper-buttons").apply { isDaemon = true; start() }
        }
    }

    private fun read(node: String, stream: InputStream) {
        runCatching {
            InputRecord.readAll(BufferedInputStream(stream, InputRecord.SIZE * 64), keysOnly = true) { r ->
                onRecord(r).forEach(push)
            }
        }
        runCatching { stream.close() }
        synchronized(this) {
            // Closed on purpose, and perhaps open again by now.
            if (streams[node] !== stream) return
            onEnd(node)
            streams.remove(node)
            if (lookAgain.remove(node) && active()) openNew()
        }
    }
}
