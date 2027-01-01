package fi.voima.thor.panel.root

import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

class GestureMonitorTest {
    private val header = File("src/main/cpp/voima_panel_keyboard.h").readText()

    private fun number(name: String) = Regex("$name = 0x([0-9a-fA-F]+);").find(header)!!.groupValues[1].toInt(16)

    @Test fun onlyTheDaemonsVirtualTouchscreenIsLeftOut() {
        val vendor = number("kVendor")
        assertTrue(GestureMonitor.isTouchMode(vendor, number("kTouchProduct")))
        assertFalse("its mouse", GestureMonitor.isTouchMode(vendor, number("kMouseProduct")))
        assertFalse("the Thor's touchscreen", GestureMonitor.isTouchMode(0, 0))
    }

    /** A daemon that still gives the touchscreen another name knows it as 9, and must not make one for this app. */
    @Test fun anOlderDaemonMakesNoTouchscreen() {
        assertTrue("kRecordTouchScreen = ${KeyboardRecord.TOUCH_SCREEN};" in header)
        assertTrue(KeyboardRecord.TOUCH_SCREEN > 9)
    }
}

/** What the monitor does with each event Android hands it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GestureMonitorEventTest {
    private val steps = mutableListOf<String>()

    private fun touch(action: Int, at: Long, y: Float, source: Int = InputDevice.SOURCE_TOUCHSCREEN): MotionEvent =
        MotionEvent.obtain(0, at, action, 500f, y, 0).apply { this.source = source }

    /** As Android does: a finished event is its own again. */
    private fun hand(event: InputEvent, see: (MotionEvent) -> Unit) = GestureMonitor.finishThenSee(
        event,
        { steps += "finished"; (event as? MotionEvent)?.recycle() },
        see,
    )

    @Test fun aTouchIsFinishedBeforeAnyWorkAndKeepsItsPath() {
        val move = touch(MotionEvent.ACTION_MOVE, 10, 1000f).apply { addBatch(18, 510f, 950f, 1f, 1f, 0) }
        hand(touch(MotionEvent.ACTION_DOWN, 0, 1070f)) { steps += "down ${it.y}" }
        hand(move) { steps += "move ${it.getHistoricalEventTime(0)} ${it.getHistoricalY(0)}, ${it.eventTime} ${it.y}" }
        hand(touch(MotionEvent.ACTION_UP, 20, 900f)) { steps += "up ${it.y}" }
        assertEquals(listOf("finished", "down 1070.0", "finished", "move 10 1000.0, 18 950.0", "finished", "up 900.0"), steps)
    }

    @Test fun theCopyIsGivenBackOnceAlsoWhenTheWorkFails() {
        val seen = mutableListOf<MotionEvent>()
        hand(touch(MotionEvent.ACTION_DOWN, 0, 1070f)) { seen += it }
        hand(touch(MotionEvent.ACTION_UP, 9, 1070f)) { seen += it; error("no screen") }
        assertEquals(listOf("finished", "finished"), steps)
        assertEquals(2, seen.size)
        // A second time is refused, so the first was ours.
        seen.forEach { assertThrows(RuntimeException::class.java) { it.recycle() } }
    }

    @Test fun whatIsNoTouchIsOnlyFinished() {
        hand(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A)) { steps += "seen" }
        hand(touch(MotionEvent.ACTION_MOVE, 0, 0f, InputDevice.SOURCE_JOYSTICK)) { steps += "seen" }
        assertEquals(listOf("finished", "finished"), steps)
    }
}
