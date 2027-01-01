package fi.voima.thor.panel.keyboard

import kotlin.math.abs
import kotlin.math.hypot

/** Where the touchpad's movement, clicks and scrolling go. */
interface PointerSink {
    fun move(dx: Int, dy: Int)
    fun button(button: Int, down: Boolean)
    fun wheel(horizontal: Boolean, steps: Int)

    /** Scrolling in touch mode: a finger that starts at the pointer. */
    fun swipe(dx: Float, dy: Float) = Unit
    fun swipeEnd() = Unit
}

/**
 * One finger moves, a tap clicks, two fingers scroll, a two-finger tap right-clicks, and a tap followed at once by a
 * drag drags. Positions are in the 1240-wide units of the layout, times in milliseconds.
 */
class TouchpadGestures(private val sink: PointerSink) {
    private class Finger(var x: Float, var y: Float, val scroll: Boolean)

    private val shared = Pad()
    private val apart = Pad()
    private val strip = Pad()
    private val pads = listOf(shared, apart, strip)

    /** Up is up, as on a mouse wheel, where games zoom in. Otherwise the page follows the fingers. */
    var likeAWheel = false

    /** Scrolling swipes instead of turning a wheel. */
    var touchMode = false

    /** [apart]: the left one of two touchpads, or the strip between them. What fingers do on one never counts on the others. */
    fun down(id: Int, x: Float, y: Float, time: Long, scroll: Boolean = false, apart: Boolean = false) =
        (if (!apart) shared else if (scroll) strip else this.apart).down(id, x, y, time, scroll)

    /** A finger stays with the pad it came down on, wherever it slides. */
    fun move(id: Int, x: Float, y: Float) {
        for (pad in pads) pad.move(id, x, y)
    }

    /** [cancelled]: Android took this finger away and left the others, so it is no tap. */
    fun up(id: Int, time: Long, cancelled: Boolean = false) {
        for (pad in pads) pad.up(id, time, cancelled)
    }

    /** Android took the touch away: let go without clicking. */
    fun cancel() {
        for (pad in pads) pad.cancel()
    }

    private inner class Pad {
        private val fingers = LinkedHashMap<Int, Finger>()
        private var downAt = 0L
        private var travelled = 0f
        private var most = 0
        private var dragging = false
        private var lastTapAt = Long.MIN_VALUE / 2
        private var restX = 0f
        private var restY = 0f
        private var scrollX = 0f
        private var scrollY = 0f
        private var swiping = false

        fun down(id: Int, x: Float, y: Float, time: Long, scroll: Boolean) {
            if (fingers.isEmpty()) {
                downAt = time
                travelled = 0f
                most = 0
                restX = 0f; restY = 0f; scrollX = 0f; scrollY = 0f
                // The tap already clicked. Holding the button for this touch makes it a drag, or a double click when it is short.
                if (!scroll && time - lastTapAt <= DRAG_AFTER_TAP_MS) {
                    dragging = true
                    sink.button(LEFT, true)
                }
            }
            fingers[id] = Finger(x, y, scroll)
            most = maxOf(most, fingers.size)
        }

        fun move(id: Int, x: Float, y: Float) {
            val f = fingers[id] ?: return
            val dx = x - f.x
            val dy = y - f.y
            f.x = x
            f.y = y
            travelled += hypot(dx, dy)
            // Until the finger clearly moves, a tap that rolls a little must not nudge the pointer off its target.
            if (travelled < TAP_SLOP) return
            when {
                f.scroll || (fingers.size == 2 && !dragging) -> {
                    val share = 1f / fingers.size
                    if (touchMode) {
                        swiping = true
                        sink.swipe(dx * share, dy * share)
                        return
                    }
                    scrollX += dx * share
                    scrollY += dy * share
                    if (abs(scrollY) >= abs(scrollX)) scrollX = 0f else scrollY = 0f
                    val v = (scrollY / WHEEL_STEP).toInt()
                    val h = (scrollX / WHEEL_STEP).toInt()
                    if (v != 0) { scrollY -= v * WHEEL_STEP; sink.wheel(false, if (likeAWheel) -v else v) }
                    if (h != 0) { scrollX -= h * WHEEL_STEP; sink.wheel(true, -h) }
                }
                fingers.size == 1 || (dragging && id == fingers.keys.first()) -> {
                    restX += dx * GAIN
                    restY += dy * GAIN
                    val mx = restX.toInt()
                    val my = restY.toInt()
                    if (mx != 0 || my != 0) {
                        restX -= mx
                        restY -= my
                        sink.move(mx, my)
                    }
                }
            }
        }

        fun up(id: Int, time: Long, cancelled: Boolean) {
            val f = fingers.remove(id) ?: return
            if (cancelled) travelled = TAP_SLOP
            endSwipe()
            if (fingers.isNotEmpty()) return
            val tap = time - downAt <= TAP_MS && travelled < TAP_SLOP && !f.scroll
            when {
                dragging -> {
                    dragging = false
                    sink.button(LEFT, false)
                    lastTapAt = Long.MIN_VALUE / 2
                }
                tap && most == 1 -> { click(LEFT); lastTapAt = time }
                tap && most == 2 -> click(RIGHT)
            }
        }

        fun cancel() {
            fingers.clear()
            endSwipe()
            if (dragging) sink.button(LEFT, false)
            dragging = false
            lastTapAt = Long.MIN_VALUE / 2
        }

        private fun endSwipe() {
            if (!swiping) return
            swiping = false
            sink.swipeEnd()
        }
    }

    private fun click(button: Int) {
        sink.button(button, true)
        sink.button(button, false)
    }

    companion object {
        const val LEFT = 0
        const val RIGHT = 1
        const val TAP_MS = 220L
        const val DRAG_AFTER_TAP_MS = 220L
        const val TAP_SLOP = 14f
        const val WHEEL_STEP = 46f
        const val GAIN = 1.15f
    }
}
