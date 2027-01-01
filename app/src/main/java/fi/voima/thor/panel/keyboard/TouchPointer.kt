package fi.voima.thor.panel.keyboard

import android.view.Surface
import fi.voima.thor.panel.root.KeyboardRecord
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The touchpad's touch mode, for games that take no mouse: a pointer on the top screen, and one finger that every click,
 * drag and scroll puts down there. Main thread only.
 */
internal class TouchPointer(
    private val screen: () -> Screen,
    private val timer: KeyTimer,
    private val send: (type: Int, a: Int, b: Int) -> Unit,
    /** Where the pointer is now, in shares of the screen. */
    private val onMoved: (x: Float, y: Float) -> Unit,
) {
    /** The top screen as it is turned now; [rotation] is one of [Surface]'s. */
    class Screen(val width: Int, val height: Int, val rotation: Int)

    // Shares of the screen, so that the pointer stays on it when a game turns it.
    private var x = 0.5f
    private var y = 0.5f
    private var swipeX = 0f
    private var swipeY = 0f
    private var swiping = false

    // How far a swipe on one of two touchpads got since the finger was last lifted.
    private var awayX = 0f
    private var awayY = 0f
    private val held = HashSet<Int>()
    private var fingerDown = false

    /** Runs until the finger was down long enough for a game to see. */
    private var tooSoon: KeyTimer.Cancel? = null

    fun move(dx: Float, dy: Float) {
        val s = screen()
        x = (x + dx * SPEED / s.width).coerceIn(0f, 1f)
        y = (y + dy * SPEED / s.height).coerceIn(0f, 1f)
        onMoved(x, y)
        if (held.isNotEmpty()) touch(x, y)
    }

    /** Either button is the finger: touch has no right click. */
    fun button(button: Int, down: Boolean) {
        if (down) {
            if (held.add(button) && held.size == 1) {
                swiping = false
                press()
            }
        } else if (held.remove(button)) {
            liftWhenDone()
        }
    }

    /**
     * The finger goes from the pointer, which stays where it is. While a button has the finger there is none to swipe with. It is dragged
     * along then, but not with two touchpads ([apart]): there a swipe waits until the other thumb's tap or drag is over,
     * and then has to move clearly, or fingers that only rest there would tap once more. It starts with the whole way it came, because
     * an app takes a shorter one for a tap.
     */
    fun swipe(dx: Float, dy: Float, apart: Boolean = false) {
        if (apart && !swiping) {
            if (fingerDown) return
            awayX += dx
            awayY += dy
            if (hypot(awayX, awayY) >= TouchpadGestures.TAP_SLOP) swipe(awayX, awayY)
            return
        }
        if (held.isNotEmpty()) return move(dx, dy)
        if (!swiping) {
            swiping = true
            swipeX = x
            swipeY = y
            press()
        }
        val s = screen()
        swipeX = (swipeX + dx * SPEED / s.width).coerceIn(0f, 1f)
        swipeY = (swipeY + dy * SPEED / s.height).coerceIn(0f, 1f)
        touch(swipeX, swipeY)
    }

    fun swipeEnd() {
        swiping = false
        liftWhenDone()
    }

    /** Lets go at once, however short the touch was. */
    fun release() {
        held.clear()
        swiping = false
        lift()
    }

    private fun press() {
        lift()
        touch(x, y)
        tooSoon = timer.after(TAP_MS) {
            tooSoon = null
            liftWhenDone()
        }
    }

    private fun liftWhenDone() {
        if (held.isEmpty() && !swiping && tooSoon == null) lift()
    }

    private fun lift() {
        tooSoon?.cancel()
        tooSoon = null
        awayX = 0f
        awayY = 0f
        if (!fingerDown) return
        fingerDown = false
        send(KeyboardRecord.TOUCH_UP, 0, 0)
    }

    /** Android turns a touchscreen's positions along with the screen, so they have to be those of the upright one. */
    private fun touch(atX: Float, atY: Float) {
        val s = screen()
        // The far edge itself is just off the screen, where no app gets the touch.
        val toX = atX.coerceAtMost(1f - 1f / s.width)
        val toY = atY.coerceAtMost(1f - 1f / s.height)
        val (u, v) = when (s.rotation) {
            Surface.ROTATION_90 -> 1f - toY to toX
            Surface.ROTATION_180 -> 1f - toX to 1f - toY
            Surface.ROTATION_270 -> toY to 1f - toX
            else -> toX to toY
        }
        fingerDown = true
        send(KeyboardRecord.TOUCH, (u * KeyboardRecord.TOUCH_MAX).roundToInt(), (v * KeyboardRecord.TOUCH_MAX).roundToInt())
    }

    companion object {
        /** A tap on the touchpad sends down and up at once, and many games look at touches once per frame. */
        const val TAP_MS = 50L

        /** Android speeds up a mouse by itself, but not this pointer. */
        const val SPEED = 1.5f
    }
}
