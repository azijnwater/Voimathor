package fi.voima.thor.panel.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turn off displays, then one press of the AYN button: the screens come on and the panel stays closed. */
class WakePressTest {
    private val press = WakePress()

    @Test fun theBroadcastComesFirst() {
        assertTrue(press.owns(keyActionDown = true, displaysOff = true, nowMs = 1_000))
        assertTrue("its release", press.owns(keyActionDown = false, displaysOff = false, nowMs = 1_120))
        assertFalse("the next press", press.owns(keyActionDown = true, displaysOff = false, nowMs = 2_000))
        assertFalse(press.owns(keyActionDown = false, displaysOff = false, nowMs = 2_100))
    }

    @Test fun theKeyWatcherComesFirst() {
        press.wokenByKey(1_000)
        assertTrue(press.owns(keyActionDown = true, displaysOff = false, nowMs = 1_030))
        assertTrue("held on: no hold action either", press.owns(keyActionDown = true, displaysOff = false, nowMs = 1_900))
        assertTrue("its release", press.owns(keyActionDown = false, displaysOff = false, nowMs = 2_000))
        assertFalse("the next press", press.owns(keyActionDown = true, displaysOff = false, nowMs = 2_300))
    }

    @Test fun aPressLongAfterAnotherButtonWokeTheDisplaysIsItsOwn() {
        press.wokenByKey(1_000)
        assertFalse(press.owns(keyActionDown = true, displaysOff = false, nowMs = 1_000 + WakePress.SAME_PRESS_MS))
        assertFalse(press.owns(keyActionDown = false, displaysOff = false, nowMs = 1_600))
    }

    @Test fun aReleaseWhileTheDisplaysAreOffWakesNothing() {
        assertTrue(press.owns(keyActionDown = false, displaysOff = true, nowMs = 1_000))
        assertFalse(press.owns(keyActionDown = true, displaysOff = false, nowMs = 5_000))
    }
}
