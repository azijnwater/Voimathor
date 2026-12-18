package fi.voima.thor.power.charge

import org.junit.Assert.assertEquals
import org.junit.Test

class LimitRuleTest {
    private var s = LimitState()
    private var direct = false

    /** One battery broadcast; the device follows the action like the Thor's setting would. */
    private fun at(level: Int, plugged: Boolean = true, limit: Int? = 80): LimitAction {
        val (next, action) = LimitRule.step(limit, s, BatteryNow(plugged, level, direct))
        s = next
        when (action) {
            LimitAction.ENGAGE -> direct = true
            LimitAction.RELEASE -> direct = false
            LimitAction.NONE -> Unit
        }
        return action
    }

    @Test fun engagesAtTheLimitAndReleasesFivePointsBelow() {
        assertEquals(LimitAction.NONE, at(79))
        assertEquals(LimitAction.ENGAGE, at(80))
        assertEquals(LimitAction.NONE, at(80))
        assertEquals(LimitAction.NONE, at(76))
        assertEquals(LimitAction.RELEASE, at(75))
        assertEquals(LimitAction.NONE, at(79))
        assertEquals(LimitAction.ENGAGE, at(80))
    }

    @Test fun unplugReleasesAndTheNextPlugStartsOver() {
        at(85)
        assertEquals(true, direct)
        assertEquals(LimitAction.RELEASE, at(85, plugged = false))
        assertEquals(LimitAction.NONE, at(84, plugged = false))
        assertEquals(LimitAction.ENGAGE, at(84))
    }

    @Test fun turningTheLimitOffReleasesOnlyWhatItEngaged() {
        at(90)
        assertEquals(LimitAction.RELEASE, at(90, limit = null))
        direct = true // the owner turns Direct Power Supply on by hand
        assertEquals(LimitAction.NONE, at(90, limit = null))
        assertEquals(LimitAction.NONE, at(90, plugged = false, limit = 80))
        assertEquals(true, direct)
    }

    @Test fun somethingElseTurningItOffIsNotFoughtButStillReleasedOnUnplug() {
        at(80)
        direct = false // the panel tile or Sleep's lid charging turns it off
        assertEquals(LimitAction.NONE, at(82))
        assertEquals(LimitAction.NONE, at(90))
        direct = true // Sleep gives the earlier value back when the lid opens
        assertEquals(LimitAction.RELEASE, at(90, plugged = false))
        assertEquals(false, direct)
    }

    @Test fun aManualDirectPowerIsLeftAlone() {
        direct = true
        assertEquals(LimitAction.NONE, at(50))
        assertEquals(LimitAction.NONE, at(85))
        assertEquals(LimitAction.NONE, at(85, plugged = false))
        assertEquals(true, direct)
    }
}
