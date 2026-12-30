package fi.voima.thor.power.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapCheckTest {
    private val check = CapCheck(60)

    private fun run(ticks: Int, capped: Double, free: Double) = repeat(ticks) { check.step(if (check.lifted) free else capped, canBeCap = true) }

    @Test fun aGameThatWasOnlySlowInAMenuGetsItsCapBack() {
        run(CapCheck.LOW_TICKS, capped = 30.0, free = 0.0)
        assertTrue(check.lifted)
        // The menu closed just then: the game now makes 120 without a cap and 60 with one.
        run(CapCheck.LOOK_TICKS, capped = 60.0, free = 120.0)
        assertTrue(check.halves)
        run(CapCheck.OVER_TICKS, capped = 60.0, free = 120.0)
        assertFalse(check.lifted)
        run(600, capped = 60.0, free = 120.0)
        assertFalse(check.lifted)
    }

    @Test fun halfTheSpeedIsWorseThanTooFast() {
        run(60, capped = 30.0, free = 120.0)
        assertTrue(check.halves)
        run(600, capped = 30.0, free = 120.0)
        assertTrue("it doesn't go on and off", check.lifted)
    }

    @Test fun aShortDipOrALoadingScreenIsNoReason() {
        repeat(20) {
            run(CapCheck.LOW_TICKS - 1, capped = 30.0, free = 30.0)
            check.interrupt()
        }
        assertFalse(check.lifted)
    }

    @Test fun loadingEndsALook() {
        run(CapCheck.LOW_TICKS, capped = 30.0, free = 30.0)
        assertTrue(check.lifted)
        check.interrupt()
        assertFalse(check.lifted)
    }

    @Test fun aGameKnownFromBeforeStartsWithoutTheCapAndLosesThatWhenItIsTooFast() {
        val known = CapCheck(60, knownToHalve = true)
        assertTrue(known.lifted)
        repeat(100) { known.step(60.0, canBeCap = true) }
        assertTrue(known.halves)
        repeat(CapCheck.OVER_TICKS) { known.step(119.0, canBeCap = true) }
        assertEquals(false, known.halves)
    }
}
