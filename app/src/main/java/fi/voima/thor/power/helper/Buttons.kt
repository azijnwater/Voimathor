package fi.voima.thor.power.helper

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.helper.DeviceIo
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.power.device.HatKeys
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import java.io.BufferedInputStream
import java.io.InputStream

/**
 * A button combination the helper watches: [codes] down together, and nothing else. [ms] is how long a hold takes, or
 * how soon the second of two presses must follow. A click has none.
 */
data class HoldCombo(
    val id: Int,
    val codes: Set<Int>,
    val ms: Long,
    val press: ButtonPress = ButtonPress.HOLD,
    val eager: Boolean = false,
)

/**
 * Times the controller shortcuts' button combinations, and reports the held buttons live while a binding is recorded.
 * A combination that fires comes back as [HelperPush.Held].
 *
 * - While Back is down, buttons that no combination uses don't count. With a combination of Back and a d-pad direction down,
 *   a second direction doesn't either, because a thumb that holds one easily touches the next. When the first is let go before
 *   its hold ran, the thumb was on its way to the second, and that one is timed from then.
 * - A hold starts timing when a key going down makes the held set exactly its codes, and fires while the buttons are
 *   still down. Any change to the held set stops it, and letting go of part of a larger combination starts nothing.
 * - Two presses fire as the second one goes down. Any other button in between starts over.
 * - A click fires as the buttons go down when they can mean nothing else. When they can also be held, pressed twice or
 *   grow into a larger combination, it waits until that is ruled out.
 *
 * What is due later comes from [tick], which the helper runs only while [pending]. A record says when it happened, so one that
 * arrives late still ends a hold that had lasted long enough.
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

    /** The second direction that didn't count, while it is down. */
    private var rolled: Int? = null

    /** The button reader is needed: a combo is set, or a binding is being recorded. */
    @get:Synchronized val active: Boolean get() = combos.isNotEmpty() || live

    /** Something is due by itself; [dueInMs] says when. */
    @get:Synchronized val pending: Boolean get() = timing != null || clicked != null

    @Synchronized fun dueInMs(): Long =
        listOfNotNull(timing?.let { downAt + it.ms }, clicked?.let { clickDueAt }).minOrNull()?.let { (it - now()).coerceAtLeast(0) } ?: 0L

    /**
     * Replaces the combos. Keys already down are forgotten, so a stale one can't keep a combo from matching. The same combos again
     * change nothing: the app sends them whenever an input device comes, also in the middle of a press.
     */
    @Synchronized fun watch(next: List<HoldCombo>) {
        if (next == combos) return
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
        rolled = null
    }

    /**
     * The pushes this record causes: the held buttons while live, combos that fire, or [HelperPush.Began] when several
     * buttons now make up a combo, with the AYN button among them, or Back with L2 or R2.
     */
    @Synchronized fun onRecord(r: InputRecord, atMs: Long = now()): List<HelperPush> {
        if (!r.isKey || r.value == 2 || r.code in VOLUME) return emptyList()
        // The gamepad tells of every direction, also in a game while no shortcut has one.
        if (!live && r.code in InputDeviceList.DPAD && combos.none { r.code in it.codes }) return emptyList()
        val due = if (live) null else due(atMs)
        return listOfNotNull(due) + changed(r, atMs)
    }

    private fun changed(r: InputRecord, atMs: Long): List<HelperPush> {
        if (r.held && !live && rolls(r.code)) {
            rolled = r.code
            return emptyList()
        }
        if (r.code == rolled) rolled = null
        val before = if (BACK in held) counted else null
        val changed = if (r.held) held.add(r.code) else held.remove(r.code)
        if (!changed) return emptyList()
        if (live) return listOf(HelperPush.Pressed(held.sorted()))
        if (before != null && BACK in held && counted == before) return emptyList()
        val ran = timing == null
        timing = null
        if (!r.held && !ran && r.code in InputDeviceList.DPAD && rollsOn(atMs)) return emptyList()
        return listOfNotNull(*(if (r.held) down(atMs) else arrayOf(up(atMs))))
    }

    /** The first direction went up before its hold ran, with the second still down: that is the one the thumb wanted. */
    private fun rollsOn(atMs: Long): Boolean {
        val next = rolled ?: return false
        if (BACK !in held || clicking != null) return false
        held += next
        val hold = match(ButtonPress.HOLD)
        if (hold == null) {
            held -= next
            return false
        }
        rolled = null
        tapped = null
        downAt = atMs
        timing = hold
        return true
    }

    /** What the combinations are compared with. */
    private val counted: Set<Int> get() = if (BACK in held) held.filterTo(mutableSetOf()) { c -> combos.any { c in it.codes } } else held

    private fun rolls(code: Int) = code in InputDeviceList.DPAD && BACK in held && held.any { it in InputDeviceList.DPAD } && combos.any { it.codes == counted } &&
        combos.none { code in it.codes && it.codes.containsAll(counted) }

    private fun match(press: ButtonPress) = combos.firstOrNull { it.press == press && it.codes == counted }

    private fun down(at: Long): Array<HelperPush?> {
        val held = counted
        val first = clicked?.takeIf { it.codes != held }?.let { HelperPush.Held(it.id) }
        clicked = null
        clicking = null
        val twice = tapped?.takeIf { it.codes == held && tappedAt?.let { since -> at - since <= it.ms } == true }
        tapped = if (twice == null) match(ButtonPress.TWICE) else null
        tappedAt = null
        downAt = at
        if (twice != null) return arrayOf(first, HelperPush.Held(twice.id))
        timing = match(ButtonPress.HOLD)
        val click = match(ButtonPress.CLICK)
        val canBeMore = timing != null || tapped != null || combos.any { it.codes.size > held.size && it.codes.containsAll(held) }
        if (canBeMore) clicking = click
        // The app decides about Back, and doesn't hear of L2 and R2.
        val unheard = InputDeviceList.KEY_F24 in held || BACK in held && held.any { it in TRIGGERS }
        val began = if (held.size > 1 && unheard) combos.firstOrNull { it.codes == held } else null
        return arrayOf(first, began?.let { HelperPush.Began(it.id) }, click?.takeIf { !canBeMore }?.let { HelperPush.Held(it.id) })
    }

    private fun up(at: Long): HelperPush? {
        // Held longer than a press: not the first of two.
        if (tapped != null && at - downAt > TAP_MS) tapped = null
        if (held.isEmpty()) tappedAt = at
        val click = clicking ?: return null
        clicking = null
        val second = tapped ?: return HelperPush.Held(click.id)
        // Eager clicks (recent apps) open immediately on release; tapped/tappedAt stay armed for a second press.
        if (click.eager) return HelperPush.Held(click.id)
        clicked = click
        clickDueAt = at + second.ms
        return null
    }

    @Synchronized fun tick(): HelperPush? = due(now())

    /** What had to happen by [at]. */
    private fun due(at: Long): HelperPush? {
        val hold = timing
        if (hold != null && at - downAt >= hold.ms) {
            timing = null
            tapped = null
            clicking = null
            return HelperPush.Held(hold.id)
        }
        val click = clicked ?: return null
        if (at < clickDueAt) return null
        clicked = null
        tapped = null
        return HelperPush.Held(click.id)
    }

    companion object {
        /** The longest the first of two presses may last. */
        const val TAP_MS = 300L

        /** Volume sits on the same input devices, and turning it down is no part of a combination. */
        private val VOLUME = setOf(114, 115)
        private val TRIGGERS = setOf(312, 313)
        private const val BACK = InputDeviceList.KEY_BACK
    }
}

/**
 * Tells one press of a button from the same press seen twice. The app reports it when AYN's mapping service asks about it, and
 * the gamepad has it too when the app lets it through or gives it back. Whichever comes first counts. A service that doesn't ask
 * about the button leaves only the gamepad's, which then all count.
 */
class TwoWayPresses(private val now: () -> Long) {
    /** The gamepad may still show a press that counted, or that the helper writes itself. */
    private var echoFrom: Long? = null
    /** The gamepad's press counted, and the app may still report it. */
    private var countedFrom: Long? = null
    private var skipsApp = false
    private var skipsPad = false

    /** Whether this press or release from the app counts. */
    @Synchronized fun fromApp(down: Boolean): Boolean {
        if (down) {
            skipsApp = recent(countedFrom)
            countedFrom = null
            if (!skipsApp) echoFrom = now()
        }
        return !skipsApp
    }

    /** The helper is about to press Back on the gamepad. */
    @Synchronized fun written() {
        echoFrom = now()
    }

    /** Whether this press or release from the gamepad counts. */
    @Synchronized fun fromPad(down: Boolean): Boolean {
        if (down) {
            skipsPad = recent(echoFrom)
            echoFrom = null
            if (!skipsPad) countedFrom = now()
        }
        return !skipsPad
    }

    private fun recent(at: Long?) = at != null && now() - at <= SAME_PRESS_MS

    companion object {
        /** Debug builds log under this name which way each press of Back came. */
        const val TAG = "VoimaBack"

        /** The two are milliseconds apart, more when the helper is busy with another request. */
        private const val SAME_PRESS_MS = 1_000L
    }
}

/**
 * Reads the event nodes of every gamepad and of the AYN button, each on its own daemon thread, while [active] says so,
 * and closes them when it doesn't. [onRecord] also hears whether the record is from another gamepad than the Thor's own. Call [update] after anything that changes [active], and when there may be a new gamepad.
 * [onEnd] is told of a node that ended by itself: the buttons held on it send no release.
 */
class ButtonWatcher(
    private val io: DeviceIo,
    private val open: (String) -> InputStream,
    private val active: () -> Boolean,
    private val onRecord: (InputRecord, otherPad: Boolean) -> List<HelperPush>,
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
        val devices = io.read(InputDeviceList.PATH).orEmpty()
        val nodes = InputDeviceList.shortcutNodes(devices)
        val others = InputDeviceList.otherPads(devices)
        for (node in nodes) {
            if (node in streams) continue
            val stream = runCatching { open(node) }.getOrNull() ?: continue
            streams[node] = stream
            Thread({ read(node, stream, otherPad = node in others) }, "helper-buttons").apply { isDaemon = true; start() }
        }
    }

    private fun read(node: String, stream: InputStream, otherPad: Boolean) {
        runCatching {
            val hat = HatKeys()
            InputRecord.readAll(BufferedInputStream(stream, InputRecord.SIZE * 64), keysOnly = true) { r ->
                hat.of(r).forEach { onRecord(it, otherPad).forEach(push) }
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
