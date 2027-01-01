package fi.voima.thor.panel.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadGesturesTest {
    private val log = mutableListOf<String>()
    private val pad = TouchpadGestures(object : PointerSink {
        override fun move(dx: Int, dy: Int) { log += "m$dx,$dy" }
        override fun button(button: Int, down: Boolean) { log += "b$button${if (down) "+" else "-"}" }
        override fun wheel(horizontal: Boolean, steps: Int) { log += "${if (horizontal) "h" else "v"}$steps" }
        override fun swipe(dx: Float, dy: Float) { log += "s$dx,$dy" }
        override fun swipeEnd() { log += "end" }
    })

    @Test fun aTapClicksAndARollingTapDoesNotMove() {
        pad.down(0, 100f, 100f, 0); pad.move(0, 104f, 103f); pad.up(0, 80)
        assertEquals(listOf("b0+", "b0-"), log)
    }

    @Test fun oneFingerMovesAndALongTouchDoesNotClick() {
        pad.down(0, 100f, 100f, 0); pad.move(0, 200f, 100f); pad.up(0, 90)
        assertTrue(log.single().startsWith("m"))
        log.clear()
        pad.down(0, 100f, 100f, 1_000); pad.up(0, 2_000)
        assertTrue(log.isEmpty())
    }

    @Test fun twoFingersScrollAndTheirTapRightClicks() {
        pad.down(0, 100f, 100f, 0); pad.down(1, 200f, 100f, 10)
        for (i in 1..10) { pad.move(0, 100f, 100f + 20f * i); pad.move(1, 200f, 100f + 20f * i) }
        pad.up(0, 300); pad.up(1, 310)
        assertTrue(log.isNotEmpty() && log.all { it == "v1" })
        log.clear()
        pad.down(0, 100f, 100f, 1_000); pad.down(1, 200f, 100f, 1_010); pad.up(1, 1_060); pad.up(0, 1_070)
        assertEquals(listOf("b1+", "b1-"), log)
    }

    @Test fun aTapThenADragHoldsTheButtonUntilTheFingerLifts() {
        pad.down(0, 100f, 100f, 0); pad.up(0, 50)
        pad.down(0, 100f, 100f, 150); pad.move(0, 160f, 100f); pad.up(0, 900)
        assertEquals("b0+ b0- b0+", log.take(3).joinToString(" "))
        assertEquals("b0-", log.last())
        assertTrue(log[3].startsWith("m"))
    }

    @Test fun cancelLetsGoOfADragAndClicksNothing() {
        pad.down(0, 100f, 100f, 0); pad.up(0, 50); pad.down(0, 100f, 100f, 150); log.clear()
        pad.cancel()
        assertEquals(listOf("b0-"), log)
        log.clear(); pad.down(0, 1f, 1f, 1_000); pad.cancel(); pad.up(0, 1_010)
        assertTrue(log.isEmpty())
    }

    @Test fun theScrollStripScrollsWithOneFingerAndNeverClicks() {
        pad.down(0, 1150f, 100f, 0, scroll = true); pad.move(0, 1150f, 300f); pad.up(0, 100)
        assertEquals(listOf("v4"), log)
        log.clear(); pad.down(0, 1150f, 100f, 1_000, scroll = true); pad.up(0, 1_020)
        assertTrue(log.isEmpty())
    }

    @Test fun inTouchModeScrollingSwipes() {
        pad.touchMode = true
        pad.down(0, 1150f, 100f, 0, scroll = true); pad.move(0, 1150f, 300f); pad.up(0, 100)
        assertEquals(listOf("s0.0,200.0", "end"), log)
        log.clear()
        pad.down(0, 100f, 100f, 1_000); pad.down(1, 200f, 100f, 1_010); pad.move(0, 100f, 300f)
        pad.up(1, 1_100); pad.move(0, 200f, 300f); pad.cancel()
        assertEquals("s0.0,100.0 end", log.take(2).joinToString(" "))
        assertTrue(log[2].startsWith("m") && log.size == 3)
        log.clear()
        pad.down(0, 1150f, 100f, 2_000, scroll = true); pad.move(0, 1150f, 300f); pad.cancel()
        assertEquals("end", log.last())
    }

    @Test fun twoTouchpadsWorkAtOnceAndNeverMixTheirFingers() {
        pad.down(0, 100f, 100f, 0, scroll = true, apart = true)
        pad.down(1, 900f, 100f, 500)
        // Each goes over the other's side, and still does what it began with.
        pad.move(1, 300f, 100f)
        pad.move(0, 900f, 330f)
        pad.move(1, 400f, 100f)
        assertEquals(listOf("m-690,0", "h-17", "m115,0"), log)
        log.clear()
        pad.up(1, 900)
        pad.down(1, 900f, 100f, 1_000); pad.up(1, 1_050)
        assertEquals("a tap clicks while the other scrolls", listOf("b0+", "b0-"), log)
        pad.down(1, 900f, 100f, 1_150); log.clear()
        pad.cancel()
        assertEquals("the drag ends, and nothing else", listOf("b0-"), log)
        pad.move(0, 900f, 900f); pad.up(0, 1_300)
        assertEquals(1, log.size)
    }

    @Test fun aThumbOnTheStripBetweenTwoTouchpadsCountsWithNeither() {
        pad.down(0, 620f, 100f, 0, scroll = true, apart = true)
        pad.down(1, 200f, 100f, 0, apart = true)
        pad.down(2, 900f, 100f, 0)
        pad.move(1, 300f, 100f)
        pad.move(2, 1000f, 100f)
        assertTrue("both still move the arrow: $log", log.size == 2 && log.all { it.startsWith("m") })
        log.clear()
        pad.move(0, 620f, 300f)
        assertTrue("and the strip scrolls: $log", log.isNotEmpty() && log.all { it.startsWith("v") })
    }

    @Test fun inAGameUpIsUpAsOnAMouseWheel() {
        pad.likeAWheel = true
        pad.down(0, 1150f, 300f, 0, scroll = true); pad.move(0, 1150f, 100f); pad.up(0, 100)
        assertEquals(listOf("v4"), log)
    }
}
