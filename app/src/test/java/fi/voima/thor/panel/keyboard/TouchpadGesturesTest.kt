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

    @Test fun inAGameUpIsUpAsOnAMouseWheel() {
        pad.likeAWheel = true
        pad.down(0, 1150f, 300f, 0, scroll = true); pad.move(0, 1150f, 100f); pad.up(0, 100)
        assertEquals(listOf("v4"), log)
    }
}
