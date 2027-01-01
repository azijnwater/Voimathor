package fi.voima.thor.panel.keyboard

import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.ui.components.FaceButtons
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max

/** What a button of the controller does in Type. */
internal enum class PadAct { LEFT, RIGHT, UP, DOWN, TYPE, DELETE, SPACE, SHIFT, SYMBOLS, CONFIRM }

/** What the keys show while the controller types: the key it is on, and which button presses which other key. */
class PadMark(val key: Key?, val buttons: Map<KeyAct, String>, val onTouch: () -> Unit)

/**
 * Types with the controller. Android offers the buttons and sticks to the selected input method before the app, and what
 * isn't used here goes on to the app. So nothing is taken from the game that would have to be given back, also after a crash.
 *
 * [typing] is asked at every push. A button that was used stays used until it is let go, also when typing ended meanwhile:
 * the app would otherwise see a release without its press. What the app had already stays the app's.
 */
internal class ControllerTyping(
    private val typist: Typist,
    private val touches: KeyTouches,
    private val timer: KeyTimer,
    private val names: () -> FaceButtons,
    private val keys: () -> List<Key>?,
    private val typing: () -> Boolean,
    private val onMark: (PadMark?) -> Unit,
) {
    /** A button by its Android key code, on one of the controllers. */
    private data class Button(val device: Int, val code: Int)

    /** Where the d-pad, the left stick and L2 of one controller stand. */
    private class Pad {
        /** Where the d-pad's keys and the axes point. The Thor's d-pad may come as either. */
        var keyWay: PadAct? = null
        var axisWay: PadAct? = null
        var again: KeyTimer.Cancel? = null

        /** An event of the axes came since typing began. */
        var seen = false

        /** They were at rest since, or were pushed after it. */
        var stickCounts = false
        var triggerCounts = false
        var trigger = false

        /** The last event of the axes was used, so the app doesn't know that they are pushed. */
        var used = false

        fun stop() {
            again?.cancel()
            again = null
        }

        /** But for [used]. */
        fun letGo() {
            stop()
            keyWay = null
            axisWay = null
            seen = false
            stickCounts = false
            triggerCounts = false
            trigger = false
        }
    }

    /** What was used and is still down, with what it does. Shortcuts ask from another thread. */
    private val taken = ConcurrentHashMap<Button, PadAct>()
    private val pads = HashMap<Int, Pad>()
    private var shown = false
    private var key: Key? = null

    /** Where the highlight came from, so that going down over Space and up again ends at the same letter. */
    private var column = 0f

    /** Start went down and nothing else did since. */
    private var confirms = false

    /** Something that was used is still down. */
    val holding: Boolean get() = taken.isNotEmpty() || pads.values.any { it.used }

    /** For [HELD_MS] after typing ended. Not for longer: with a release that never comes, a shortcut would stay off. */
    @Volatile private var ending = false

    /** Whether one of [codes] is still down from typing that just ended. */
    fun holds(codes: Collection<Int>): Boolean = ending && taken.keys.any { has(codes, it.code) }

    /** True when the app must not get it. */
    fun key(device: Int, code: Int, down: Boolean, repeat: Boolean, canceled: Boolean, now: Long): Boolean {
        val button = Button(device, code)
        if (!down) {
            up(device, taken.remove(button) ?: return false, now, canceled)
            return true
        }
        if (repeat) {
            val act = taken[button] ?: return false
            if (typing()) repeated(act, now)
            return true
        }
        // Its release never came.
        taken.remove(button)
        confirms = false
        if (!typing()) return false
        val act = actOf(code) ?: return false
        taken[button] = act
        press(padOf(device), act, now)
        return true
    }

    private fun padOf(device: Int) = pads.getOrPut(device, ::Pad)

    /**
     * True when the app must not get it. One event has both sticks and the triggers, so one with ours at rest always goes on: the
     * app then never goes on seeing a stick that was let go.
     */
    fun axes(device: Int, x: Float, y: Float, hatX: Float, hatY: Float, l2: Float, now: Long): Boolean {
        val tilt = max(abs(x), abs(y))
        if (!typing()) {
            val pad = pads[device] ?: return false
            pad.letGo()
            // What was pushed for typing is no push in the game.
            if (tilt < REST && abs(hatX) < REST && abs(hatY) < REST && l2 < REST) pad.used = false
            return pad.used
        }
        val pad = padOf(device)
        // Pushed all the way in the first event: it was pushed before typing began, and the app has it.
        if (tilt < REST || !pad.seen && tilt < HELD) pad.stickCounts = true
        // L2 comes as a key, as an axis or as both, whichever the trigger mode says.
        val l2Key = taken.containsKey(Button(device, KeyEvent.KEYCODE_BUTTON_L2))
        if (l2 < REST || !pad.seen && l2 < PUSHED || l2Key) pad.triggerCounts = true
        pad.seen = true
        val stick = pad.stickCounts && tilt >= REST
        val hat = abs(hatX) > PUSHED || abs(hatY) > PUSHED
        val pulled = pad.triggerCounts && l2 > if (pad.trigger) REST else PUSHED
        if (pulled && !pad.trigger && !l2Key) press(pad, PadAct.SYMBOLS, now)
        pad.trigger = pulled
        val way = when {
            hat -> wayOf(pad.axisWay, hatX, hatY)
            stick && tilt >= (if (pad.axisWay == null) PUSHED else LET_GO) -> wayOf(pad.axisWay, x, y)
            else -> null
        }
        if (way != pad.axisWay) {
            pad.axisWay = way
            pad.stop()
            if (way != null && way != pad.keyWay) go(pad, way, REPEAT_AFTER_MS, now)
        }
        pad.used = stick || hat || pad.triggerCounts && l2 >= REST
        return pad.used
    }

    /** Near a diagonal it stays with the way it went [before], or a stick that trembles there would go both ways in turns. */
    private fun wayOf(before: PadAct?, x: Float, y: Float): PadAct {
        val lean = when {
            before == null -> 1f
            before == PadAct.LEFT || before == PadAct.RIGHT -> DIAGONAL
            else -> 1 / DIAGONAL
        }
        return if (abs(x) * lean >= abs(y)) if (x < 0) PadAct.LEFT else PadAct.RIGHT else if (y < 0) PadAct.UP else PadAct.DOWN
    }

    /** One step, and more while it stays pushed. At the edge of the keys it ends, so a stick that is held there costs nothing. */
    private fun go(pad: Pad, way: PadAct, next: Long, now: Long) {
        if (!step(way, now)) return
        pad.again = timer.after(next) {
            pad.again = null
            if (typing()) go(pad, way, REPEAT_EVERY_MS, now + next)
        }
    }

    private fun press(pad: Pad, act: PadAct, now: Long) {
        val first = !shown
        shown = true
        follow()
        when (act) {
            PadAct.LEFT, PadAct.RIGHT, PadAct.UP, PadAct.DOWN -> {
                pad.keyWay = act
                // The same push as an axis: it moved already, and from here the key repeats.
                if (act == pad.axisWay) pad.stop() else if (!first) step(act, now)
            }
            // The first push only shows where it types.
            PadAct.TYPE -> if (!first) down(TYPING, key, now)
            PadAct.DELETE -> tap(KeyAct.Backspace, now)
            PadAct.SPACE -> tap(KeyAct.Space, now)
            PadAct.SHIFT -> down(SHIFTING, keyOf(KeyAct.Shift), now)
            PadAct.SYMBOLS -> if (!pad.trigger) tap(pageKey(), now)
            PadAct.CONFIRM -> confirms = true
        }
    }

    private fun repeated(act: PadAct, now: Long) {
        when (act) {
            PadAct.LEFT, PadAct.RIGHT, PadAct.UP, PadAct.DOWN -> step(act, now)
            PadAct.DELETE -> tap(KeyAct.Backspace, now)
            else -> Unit
        }
    }

    private fun up(device: Int, act: PadAct, now: Long, canceled: Boolean) {
        val counts = !canceled && typing()
        when (act) {
            PadAct.LEFT, PadAct.RIGHT, PadAct.UP, PadAct.DOWN -> padOf(device).let { if (it.keyWay == act) it.keyWay = null }
            PadAct.TYPE -> if (counts) lift(TYPING, now) else touches.cancelPointer(TYPING)
            PadAct.SHIFT -> lift(SHIFTING, now)
            // Not before: the field may close at once, with the button still down.
            PadAct.CONFIRM -> if (counts && confirms) tap(KeyAct.Enter, now)
            else -> Unit
        }
    }

    private fun down(id: Int, k: Key?, now: Long) {
        touches.cancelPointer(id)
        if (k == null) return
        touches.lastTime = now
        touches.down(id, k, k.centerX, now)
    }

    private fun lift(id: Int, now: Long) {
        touches.lastTime = now
        touches.up(id, now)
    }

    private fun tap(act: KeyAct, now: Long) {
        down(TAPPING, keyOf(act) ?: return, now)
        lift(TAPPING, now)
    }

    private fun keyOf(act: KeyAct) = keys()?.firstOrNull { it.act == act }

    private fun pageKey() = KeyAct.Page(if (typist.page == TypePage.LETTERS) TypePage.SYMBOLS else TypePage.LETTERS)

    /** False when there is nothing further that way. */
    private fun step(way: PadAct, now: Long): Boolean {
        if (!shown) {
            shown = true
            follow()
            return true
        }
        val sideways = way == PadAct.LEFT || way == PadAct.RIGHT
        val forward = if (way == PadAct.RIGHT || way == PadAct.DOWN) 1 else -1
        val typingNow = touches.pressOf(TYPING)
        if (typingNow != null && typingNow.alternate >= 0) return sideways && touches.pick(TYPING, forward)
        // As with a second thumb: the letter comes first, then the highlight goes on.
        if (typingNow != null) lift(TYPING, now)
        val from = key ?: return false
        val keys = keys().orEmpty().filter(::canStandOn)
        val next = if (sideways) {
            keys.filter { it.middle > from.y && it.middle < from.bottom && (it.centerX - from.centerX) * forward > 0 }
                .minByOrNull { abs(it.centerX - from.centerX) }
        } else {
            val ahead = keys.filter { (it.middle - from.middle) * forward > SAME_ROW }
            val row = ahead.minOfOrNull { abs(it.middle - from.middle) } ?: return false
            ahead.filter { abs(it.middle - from.middle) < row + SAME_ROW }
                .minWithOrNull(compareBy({ max(max(it.x - column, column - it.right), 0f) }, { abs(it.centerX - column) }))
        } ?: return false
        if (sideways) column = next.centerX
        key = next
        mark()
        return true
    }

    private fun canStandOn(k: Key) = (k.act as? KeyAct.Suggestion)?.let { typist.suggestions.getOrNull(it.index) != null } ?: true

    /** Keeps the highlight at its place when the keys under it changed. */
    fun follow() {
        if (!shown) return
        val keys = keys() ?: return
        val old = key
        if (old == null || old !in keys || !canStandOn(old)) {
            val x = old?.centerX ?: KeyboardLayouts.WIDTH / 2
            val letters = keys.filter { it.act is KeyAct.Text && it.role != KeyRole.BAR }.ifEmpty { keys }
            val y = old?.middle ?: letters.let { all -> (all.minOf { it.y } + all.maxOf { it.bottom }) / 2 }
            key = keys.filter { canStandOn(it) && it.act !is KeyAct.Suggestion }.minByOrNull { it.distance2(x, y) }
            if (old == null) column = key?.centerX ?: x
        }
        mark()
    }

    private fun mark() {
        val face = names()
        fun name(act: PadAct) = CODES.first { actOf(it.value) == act }.let { face.name(it.key) }
        onMark(
            PadMark(
                key,
                mapOf(
                    KeyAct.Backspace to name(PadAct.DELETE), KeyAct.Space to name(PadAct.SPACE), KeyAct.Shift to name(PadAct.SHIFT),
                    pageKey() to name(PadAct.SYMBOLS), KeyAct.Enter to name(PadAct.CONFIRM),
                ),
                ::hide,
            ),
        )
    }

    /** A finger types: the highlight goes, and its place stays for the next push. */
    fun hide() {
        if (!shown) return
        shown = false
        pads.values.forEach(Pad::stop)
        onMark(null)
    }

    /** Typing ended. What is still down stays used until it is let go, and types nothing. */
    fun rest() {
        hide()
        pads.values.forEach(Pad::letGo)
        confirms = false
        touches.cancelPointer(TYPING)
        touches.cancelPointer(SHIFTING)
        if (!holding) return
        ending = true
        timer.after(HELD_MS) {
            ending = false
            pads.values.forEach { it.used = false }
        }
    }

    private val Key.middle get() = y + h / 2

    companion object {
        /** Pointers no finger has. */
        private const val TYPING = -101
        private const val SHIFTING = -102
        private const val TAPPING = -103

        private const val REST = 0.2f
        private const val LET_GO = 0.35f
        private const val PUSHED = 0.5f
        private const val HELD = 0.8f
        private const val DIAGONAL = 1.4f
        private const val SAME_ROW = 20f

        /** How long the end of typing waits for a button that is still down. A thumb that types lets go sooner. */
        const val HELD_MS = 1_000L
        const val REPEAT_AFTER_MS = 400L
        const val REPEAT_EVERY_MS = 90L

        /** The buttons that type, by the codes shortcuts have for them, with Android's. */
        private val KEY_CODES = mapOf(
            FaceButtons.A to KeyEvent.KEYCODE_BUTTON_A, FaceButtons.B to KeyEvent.KEYCODE_BUTTON_B, FaceButtons.X to KeyEvent.KEYCODE_BUTTON_X,
            FaceButtons.Y to KeyEvent.KEYCODE_BUTTON_Y, 310 to KeyEvent.KEYCODE_BUTTON_L1, 312 to KeyEvent.KEYCODE_BUTTON_L2,
            315 to KeyEvent.KEYCODE_BUTTON_START, 544 to KeyEvent.KEYCODE_DPAD_UP, 545 to KeyEvent.KEYCODE_DPAD_DOWN,
            546 to KeyEvent.KEYCODE_DPAD_LEFT, 547 to KeyEvent.KEYCODE_DPAD_RIGHT,
        )
        private val CODES = KEY_CODES.entries

        /** By what the button sends, as in games and the rest of the app, whatever is printed on it. Null for one that doesn't type. */
        private fun actOf(keyCode: Int): PadAct? = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> PadAct.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> PadAct.RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> PadAct.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> PadAct.DOWN
            KeyEvent.KEYCODE_BUTTON_L1 -> PadAct.SHIFT
            KeyEvent.KEYCODE_BUTTON_L2 -> PadAct.SYMBOLS
            KeyEvent.KEYCODE_BUTTON_START -> PadAct.CONFIRM
            KeyEvent.KEYCODE_BUTTON_A -> PadAct.TYPE
            KeyEvent.KEYCODE_BUTTON_B -> PadAct.DELETE
            KeyEvent.KEYCODE_BUTTON_Y -> PadAct.SPACE
            else -> null
        }

        /** Whether every one of [codes] types, so a press of them is no shortcut. */
        fun types(codes: Collection<Int>): Boolean =
            codes.isNotEmpty() && codes.all { code -> KEY_CODES[code]?.let(::actOf) != null }

        /** Whether the button Android calls [keyCode] is one of [codes]. */
        fun has(codes: Collection<Int>, keyCode: Int): Boolean = codes.any { KEY_CODES[it] == keyCode }

        /** Not the arrows of a keyboard, and not what the keys here send themselves. */
        fun isController(event: InputEvent): Boolean = when (event) {
            is KeyEvent -> event.isFromSource(InputDevice.SOURCE_GAMEPAD)
            is MotionEvent -> event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.actionMasked == MotionEvent.ACTION_MOVE
            else -> false
        }
    }
}

/** True when the app must not get [event]. */
internal fun ControllerTyping.takes(event: InputEvent): Boolean = when (event) {
    is KeyEvent -> key(event.deviceId, event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount > 0, event.isCanceled, event.eventTime)
    is MotionEvent -> axes(
        event.deviceId, event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y),
        event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y),
        max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)), event.eventTime,
    )
    else -> false
}
