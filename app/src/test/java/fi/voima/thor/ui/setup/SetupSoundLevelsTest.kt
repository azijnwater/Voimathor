package fi.voima.thor.ui.setup

import fi.voima.thor.ui.components.ControlSounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupSoundLevelsTest {
    @Test fun controlAndSetupEffectsShareBalancedSixDbBoostWithoutClipping() {
        assertEquals(0.4f, ControlSounds.Effect.MOVE.level, 0.001f)
        assertEquals(0.6f, ControlSounds.Effect.SELECT.level, 0.001f)
        assertEquals(0.6f, ControlSounds.Effect.BACK.level, 0.001f)
        assertEquals(0.6f, ControlSounds.Effect.ON.level, 0.001f)
        assertEquals(0.6f, ControlSounds.Effect.OFF.level, 0.001f)

        assertEquals(ControlSounds.Effect.MOVE.level, SetupSound.Effect.MOVE.level, 0.001f)
        assertEquals(ControlSounds.Effect.SELECT.level, SetupSound.Effect.SELECT.level, 0.001f)
        assertEquals(ControlSounds.Effect.BACK.level, SetupSound.Effect.BACK.level, 0.001f)
        assertEquals(ControlSounds.Effect.ON.level, SetupSound.Effect.ON.level, 0.001f)
        assertEquals(ControlSounds.Effect.OFF.level, SetupSound.Effect.OFF.level, 0.001f)
        assertEquals(0.8f, SetupSound.Effect.LAND.level, 0.001f)
        assertEquals(0.7f, SetupSound.Effect.HELLO.level, 0.001f)
        assertEquals(0.7f, SetupSound.Effect.CALL.level, 0.001f)
        assertTrue(SetupSound.Effect.entries.all { it.level in 0.0f..1.0f })
    }
}
