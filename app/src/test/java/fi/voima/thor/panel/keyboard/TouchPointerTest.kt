package fi.voima.thor.panel.keyboard

import android.view.Surface
import fi.voima.thor.panel.root.KeyboardRecord
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchPointerTest {
    private val log = mutableListOf<String>()
    private var later: (() -> Unit)? = null
    private var screen = TouchPointer.Screen(1920, 1080, Surface.ROTATION_0)
    private var at = 0.5f to 0.5f
    private val pointer = TouchPointer(
        { screen },
        object : KeyTimer {
            override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel {
                later = block
                return KeyTimer.Cancel { later = null }
            }
        },
        { type, a, b -> log += if (type == KeyboardRecord.TOUCH) "$a,$b" else if (type == KeyboardRecord.TOUCH_UP) "up" else "?" },
        { x, y -> at = x to y },
    )

    private fun timePasses() { later?.also { later = null }?.invoke() }

    private fun tap() { pointer.button(0, true); pointer.button(0, false) }

    @Test fun movingTouchesNothingAndStaysOnTheScreen() {
        pointer.move(100f, 0f)
        assertEquals(0.5f + 100f * TouchPointer.SPEED / 1920, at.first, 0.0001f)
        pointer.move(9_000f, -9_000f)
        assertEquals(1f to 0f, at)
        assertTrue(log.isEmpty())
    }

    @Test fun aTapStaysDownForAFrame() {
        tap()
        assertEquals(listOf("16384,16384"), log)
        timePasses()
        assertEquals(listOf("16384,16384", "up"), log)
        timePasses()
        assertEquals(2, log.size)
    }

    @Test fun aQuickSecondTapIsATapOfItsOwn() {
        tap(); tap(); timePasses()
        assertEquals(listOf("16384,16384", "up", "16384,16384", "up"), log)
    }

    @Test fun aHeldButtonDragsAndLiftsAtOnce() {
        pointer.button(0, true); timePasses()
        pointer.move(-9_000f, 0f); pointer.button(0, false)
        assertEquals(listOf("16384,16384", "0,16384", "up"), log)
    }

    @Test fun oneFingerForBothButtons() {
        pointer.button(0, true); pointer.button(1, true); timePasses(); pointer.button(0, false)
        assertEquals(listOf("16384,16384"), log)
        pointer.button(1, false)
        assertEquals("up", log.last())
    }

    @Test fun aSwipeStartsAtThePointerWhichStays() {
        pointer.swipe(0f, 9_000f); timePasses(); pointer.swipeEnd()
        assertEquals(listOf("16384,16384", "16384,32737", "up"), log)
        assertEquals(0.5f to 0.5f, at)
        log.clear(); pointer.swipe(0f, -9_000f); pointer.release()
        assertEquals(listOf("16384,16384", "16384,0", "up"), log)
    }

    @Test fun aButtonDuringASwipeTakesTheFinger() {
        pointer.swipe(0f, 9_000f); pointer.button(0, true); pointer.swipeEnd(); timePasses()
        assertEquals(listOf("16384,16384", "16384,32737", "up", "16384,16384"), log)
        pointer.button(0, false)
        assertEquals("up", log.last())
    }

    /** There is one finger, and two thumbs on two touchpads. */
    @Test fun theTouchpadThatSwipesWaitsForTheOnesTapOrDrag() {
        fun scroll() = pointer.swipe(0f, 9_000f, apart = true)
        pointer.button(0, true); timePasses()
        scroll()
        assertEquals("a drag isn't pulled along", listOf("16384,16384"), log)
        assertEquals(0.5f to 0.5f, at)
        pointer.button(0, false); log.clear()

        scroll(); tap(); scroll()
        assertEquals("a tap takes the finger and keeps it long enough", listOf("16384,16384", "16384,32737", "up", "16384,16384"), log)
        timePasses(); log.clear()
        scroll(); pointer.swipeEnd(); timePasses()
        assertEquals("and then it scrolls on", listOf("16384,16384", "16384,32737", "up"), log)
    }

    @Test fun letGoAtOnceWhenItCloses() {
        tap(); pointer.release()
        assertEquals("up", log.last())
        timePasses(); pointer.button(0, false); pointer.release()
        assertEquals(2, log.size)
    }

    @Test fun theArrowIsAlwaysOnTheScreenAndNeverOverItsTip() {
        for (tip in 0..1920) {
            val arrow = PointerWindow.beside(tip, 31, 1920) until PointerWindow.beside(tip, 31, 1920) + 31
            assertTrue("$tip: $arrow", arrow.first >= 0 && arrow.last < 1920)
            assertTrue("$tip: $arrow", tip !in arrow)
        }
        assertEquals(962, PointerWindow.beside(960, 31, 1920))
    }

    /** Puts the arrow at these pixels of the screen, taps, and gives what was sent for it. */
    private fun tapAt(x: Int, y: Int): Pair<Int, Int> {
        pointer.move(-9_000f, -9_000f)
        pointer.move(x / TouchPointer.SPEED, y / TouchPointer.SPEED)
        log.clear()
        tap(); timePasses()
        assertEquals("up", log.last())
        return log.first().split(',').let { (u, v) -> u.toInt() to v.toInt() }
    }

    private val turns = listOf(
        TouchPointer.Screen(1920, 1080, Surface.ROTATION_90), TouchPointer.Screen(1080, 1920, Surface.ROTATION_0),
        TouchPointer.Screen(1920, 1080, Surface.ROTATION_270), TouchPointer.Screen(1080, 1920, Surface.ROTATION_180),
    )

    /** The place that was measured off the middle, near the bottom left: 165,750 on its side and 165,1590 upright. */
    @Test fun aTouchIsSentAsTheUprightScreensPlace() {
        val sent = turns.map { screen = it; tapAt(165, if (it.width > it.height) 750 else 1590) }
        assertEquals(listOf(10012 to 2816, 5006 to 27135, 22755 to 29951, 27761 to 5632), sent)
    }

    /**
     * What a Thor did with a touchscreen of the right name: 1080 x 1920 whatever its own size, turned along with the screen, and nothing
     * for a touch off the screen. The places are those tried on it: corners, edges, the middle and two others.
     */
    @Test fun everyPlaceIsHitHoweverTheScreenIsTurned() {
        for (turned in turns) {
            screen = turned
            val w = turned.width
            val h = turned.height
            val places = listOf(0, w / 2, w).flatMap { x -> listOf(0, h / 2, h).map { x to it } } + (w * 3 / 4 to h / 4) + (165 to h - 330)
            for ((x, y) in places) {
                val (u, v) = tapAt(x, y).let { it.first * 1080f / 32768 to it.second * 1920f / 32768 }
                val (gotX, gotY) = when (turned.rotation) {
                    Surface.ROTATION_90 -> v to 1080 - u
                    Surface.ROTATION_180 -> 1080 - u to 1920 - v
                    Surface.ROTATION_270 -> 1920 - v to u
                    else -> u to v
                }
                val case = "rotation ${turned.rotation}, arrow at $x,$y, touch at $gotX,$gotY"
                assertTrue(case, gotX >= 0 && gotX < w && gotY >= 0 && gotY < h)
                assertTrue(case, abs(gotX - x) <= 2 && abs(gotY - y) <= 2)
            }
        }
    }
}
