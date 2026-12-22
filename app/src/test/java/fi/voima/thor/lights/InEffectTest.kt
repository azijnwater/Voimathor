package fi.voima.thor.lights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class InEffectTest {
    private val beatLook = Look(whileCharging = ChargingRule.BEAT)

    private fun of(
        sticksOn: Boolean = true,
        manage: Boolean = true,
        charging: Boolean = false,
        look: Look = beatLook,
    ) = InEffect.of(sticksOn, manage, charging, look)

    @Test fun sticksOffWinsOverEverything() {
        assertEquals(InEffect.SticksOff, of(sticksOn = false, manage = false, charging = true))
        assertNull(InEffect.SticksOff.line)
    }

    @Test fun manageOffIsTheThorsOwnColours() {
        assertEquals(InEffect.ThorsOwn, of(manage = false, charging = true))
        assertEquals("Off: the Thor's own colours apply", InEffect.ThorsOwn.line)
    }

    @Test fun chargingBeatsOnlyWithTheBeatRule() {
        val beat = of(charging = true)
        assertEquals(InEffect.Playing(beatLook, beat = true), beat)
        assertEquals("Battery colour while charging", beat.line)
        val keep = Look()
        assertEquals(InEffect.Playing(keep, beat = false), of(charging = true, look = keep))
    }

    @Test fun otherwiseTheGlobalLook() {
        val playing = of()
        assertEquals(InEffect.Playing(beatLook, beat = false), playing)
        assertNull(playing.line)
    }
}
