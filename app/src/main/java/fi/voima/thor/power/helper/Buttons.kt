package fi.voima.thor.power.helper

import fi.voima.thor.core.helper.DeviceIo
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import java.io.BufferedInputStream
import java.io.InputStream

/**
 * Follows gamepad key records for the button shortcut and for capturing a new one. Only the shortcut's
 * own codes are tracked, and capture takes only gamepad buttons, so other keys are never reported.
 */
class ChordTracker(private val now: () -> Long) {
    private var shortcut: Set<Int> = emptySet()
    private val held = mutableSetOf<Int>()
    private var fired = false

    private var capturing = false
    private var captureEndsAt = 0L
    private val captured = LinkedHashSet<Int>()
    private val captureHeld = mutableSetOf<Int>()

    @get:Synchronized val active: Boolean get() = shortcut.isNotEmpty() || capturing

    @get:Synchronized val isCapturing: Boolean get() = capturing

    @Synchronized fun shortcut(codes: Set<Int>) {
        shortcut = codes
        held.retainAll(codes)
        fired = false
    }

    @Synchronized fun capture(on: Boolean) {
        capturing = on
        captured.clear()
        captureHeld.clear()
        captureEndsAt = now() + CAPTURE_MS
    }

    /** The push this record causes, if any. */
    @Synchronized fun onRecord(r: InputRecord): HelperPush? {
        if (!r.isKey) return null
        if (capturing) return captureRecord(r)
        if (r.code !in shortcut) return null
        if (r.held) held += r.code else held -= r.code
        if (held.size < shortcut.size) {
            fired = false
            return null
        }
        if (fired) return null
        fired = true
        return HelperPush.Combo
    }

    private fun captureRecord(r: InputRecord): HelperPush? {
        if (r.code !in BUTTONS) return null
        if (r.held) {
            captureHeld += r.code
            if (now() <= captureEndsAt && captured.size < MAX_CHORD) captured += r.code
            return null
        }
        captureHeld -= r.code
        return if (captureHeld.isEmpty() && captured.isNotEmpty()) endCapture() else null
    }

    /** Ends a capture nobody answered: an empty chord when nothing was pressed in time, else what was pressed. */
    @Synchronized fun tick(): HelperPush? {
        if (!capturing) return null
        val t = now()
        return when {
            captured.isEmpty() && t > captureEndsAt -> endCapture()
            t > captureEndsAt + STUCK_MS -> endCapture()
            else -> null
        }
    }

    private fun endCapture(): HelperPush {
        val chord = HelperPush.Chord(captured.toList())
        capturing = false
        captured.clear()
        captureHeld.clear()
        held.clear()
        fired = false
        return chord
    }

    companion object {
        const val CAPTURE_MS = 3_000L
        const val STUCK_MS = 10_000L
        const val MAX_CHORD = 3
        const val KEY_BACK = 158

        /** A B X Y, L1 R1 L2 R2, Select Start, Home, L3 R3, and Back. */
        val BUTTONS: Set<Int> = setOf(304, 305, 307, 308, 310, 311, 312, 313, 314, 315, 316, 317, 318, KEY_BACK)
    }
}

/** A button combination the helper times: [codes] held together, and nothing else, for [holdMs] fires [id]. */
data class HoldCombo(val id: Int, val codes: Set<Int>, val holdMs: Long)

/**
 * Times the controller shortcuts' button combinations, and reports the held buttons live while a binding is recorded.
 *
 * A combo starts timing when a key going down makes the held set exactly its codes, and fires once, as
 * [HelperPush.Held], when that set has stayed held for its hold time: while the buttons are still down, never on
 * release. Any change to the held set stops the timing; a release never starts one, so letting go of part of a larger
 * chord fires nothing. Timing comes from [tick], which the helper runs only while [pending].
 */
class ComboHolds(private val now: () -> Long) {
    private var combos: List<HoldCombo> = emptyList()
    private var live = false
    private val held = mutableSetOf<Int>()
    private var timing: HoldCombo? = null
    private var since = 0L

    /** The button reader is needed: a combo is set, or a binding is being recorded. */
    @get:Synchronized val active: Boolean get() = combos.isNotEmpty() || live

    /** A combo is timing; [dueInMs] says when it fires. */
    @get:Synchronized val pending: Boolean get() = timing != null

    @Synchronized fun dueInMs(): Long = timing?.let { (since + it.holdMs - now()).coerceAtLeast(0) } ?: 0L

    /** Replaces the combos. Keys already down are forgotten, so a stale one can't keep a combo from matching. */
    @Synchronized fun watch(next: List<HoldCombo>) {
        combos = next
        held.clear()
        timing = null
    }

    /** Starts or stops live reporting. Starting forgets keys already down, so a recording sees only new presses. */
    @Synchronized fun live(on: Boolean) {
        live = on
        if (on) {
            held.clear()
            timing = null
        }
    }

    /** The push this record causes: the held buttons while live, else nothing. */
    @Synchronized fun onRecord(r: InputRecord): HelperPush? {
        if (!r.isKey || r.value == 2) return null
        val changed = if (r.held) held.add(r.code) else held.remove(r.code)
        if (!changed) return null
        timing = if (r.held) combos.firstOrNull { it.codes == held } else null
        if (timing != null) since = now()
        return if (live) HelperPush.Pressed(held.sorted()) else null
    }

    @Synchronized fun tick(): HelperPush? {
        val t = timing ?: return null
        if (now() - since < t.holdMs) return null
        timing = null
        return HelperPush.Held(t.id)
    }
}

/**
 * Reads every gamepad's event node on its own daemon thread while [active] says so, and closes them when it doesn't.
 * Call [update] after anything that changes [active].
 */
class ButtonWatcher(
    private val io: DeviceIo,
    private val open: (String) -> InputStream,
    private val active: () -> Boolean,
    private val onRecord: (InputRecord) -> HelperPush?,
    private val push: (HelperPush) -> Unit,
) {
    private val streams = mutableListOf<InputStream>()

    @Synchronized fun update() {
        val want = active()
        if (want && streams.isEmpty()) start() else if (!want && streams.isNotEmpty()) close()
    }

    @Synchronized fun close() {
        streams.forEach { runCatching { it.close() } }
        streams.clear()
    }

    private fun start() {
        val nodes = InputDeviceList.gamepads(io.read(InputDeviceList.PATH).orEmpty())
        for (node in nodes) {
            val stream = runCatching { open(node) }.getOrNull() ?: continue
            streams += stream
            Thread({ read(stream) }, "helper-buttons").apply { isDaemon = true; start() }
        }
    }

    private fun read(stream: InputStream) {
        runCatching {
            InputRecord.readAll(BufferedInputStream(stream, InputRecord.SIZE * 64), keysOnly = true) { r ->
                onRecord(r)?.let { emit(it) }
            }
        }
        synchronized(this) { streams.remove(stream) }
    }

    fun emit(p: HelperPush) {
        push(p)
        if (p is HelperPush.Chord) update()
    }
}
