package fi.voima.thor.sound

import fi.voima.thor.sound.SpeakersState.FAILED
import fi.voima.thor.sound.SpeakersState.OFF
import fi.voima.thor.sound.SpeakersState.ON
import fi.voima.thor.sound.SpeakersState.OTHER_APP
import fi.voima.thor.sound.SpeakersState.OTHER_OUTPUT
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BetterSpeakersTest {
    private class FakeSound : SpeakerSound {
        var speakers = true
        var otherApp = false
        var taken = false
        var refuses = false
        var opened = 0
        var effect: FakeEffect? = null
        var changed: (() -> Unit)? = null
        var died: (() -> Unit)? = null
        var back: (() -> Unit)? = null

        override fun otherAppInstalled() = otherApp
        override fun onSpeakers() = speakers
        override fun watch(changed: () -> Unit, died: () -> Unit, back: () -> Unit) {
            this.changed = changed
            this.died = died
            this.back = back
        }
        override fun unwatch() {
            changed = null
            died = null
            back = null
        }
        override fun open(control: (Boolean) -> Unit): SpeakerEffect {
            check(effect == null) { "two effects at once" }
            check(!refuses) { "refused" }
            opened++
            return FakeEffect(!taken, control).also { effect = it }
        }

        inner class FakeEffect(override val ours: Boolean, val control: (Boolean) -> Unit) : SpeakerEffect {
            override fun close() {
                effect = null
            }
        }

        fun output(speakers: Boolean) {
            this.speakers = speakers
            changed!!()
        }
    }

    private val sound = FakeSound()
    private val state = MutableStateFlow(OFF)
    private val speakers = BetterSpeakers(sound, state)

    private fun assertOn() {
        assertEquals(ON, state.value)
        assertTrue(sound.effect!!.ours)
    }

    private fun assertNoEffect(expected: SpeakersState) {
        assertEquals(expected, state.value)
        assertNull(sound.effect)
    }

    @Test fun offMeansNoEffectAndNothingWatched() {
        speakers.turnOn()
        assertOn()
        speakers.turnOff()
        assertNoEffect(OFF)
        assertNull(sound.changed)
        // A callback that was already on its way.
        speakers.check()
        assertNoEffect(OFF)
    }

    @Test fun goneOnAnotherOutputAndBackOnTheSpeakers() {
        speakers.turnOn()
        sound.output(speakers = false)
        assertNoEffect(OTHER_OUTPUT)
        sound.output(speakers = true)
        assertOn()
    }

    @Test fun turnedOnWithHeadphonesInItWaits() {
        sound.speakers = false
        speakers.turnOn()
        assertNoEffect(OTHER_OUTPUT)
        assertEquals(0, sound.opened)
    }

    @Test fun aChangeThatKeepsTheSpeakersKeepsTheEffect() {
        speakers.turnOn()
        sound.output(speakers = true)
        assertOn()
        assertEquals(1, sound.opened)
    }

    @Test fun anotherAppTakesTheEffectAndGivesItBack() {
        speakers.turnOn()
        sound.effect!!.control(false)
        assertEquals(OTHER_APP, state.value)
        sound.effect!!.control(true)
        assertOn()
        assertEquals("the other app's settings stayed", 2, sound.opened)
    }

    @Test fun waitsWhileAnotherAppAlreadyHasTheEffect() {
        sound.taken = true
        speakers.turnOn()
        assertEquals(OTHER_APP, state.value)
        assertFalse(sound.effect!!.ours)
        sound.taken = false
        sound.effect!!.control(true)
        assertOn()
    }

    @Test fun headphonesWhileAnotherAppHasTheEffect() {
        speakers.turnOn()
        sound.effect!!.control(false)
        sound.output(speakers = false)
        assertNoEffect(OTHER_OUTPUT)
    }

    @Test fun offWhileAnotherSoundAppIsInstalled() {
        speakers.turnOn()
        sound.otherApp = true
        sound.changed!!()
        assertNoEffect(OTHER_APP)
        sound.otherApp = false
        sound.changed!!()
        assertOn()
    }

    @Test fun comesBackOnceAfterTheSoundServiceCrashes() {
        speakers.turnOn()
        sound.died!!()
        assertNoEffect(OTHER_OUTPUT)
        sound.back!!()
        assertOn()
        assertEquals(2, sound.opened)
        sound.died!!()
        assertNoEffect(FAILED)
        assertNull(sound.changed)
        // The switch gives it another try.
        speakers.turnOff()
        speakers.turnOn()
        assertOn()
    }

    @Test fun aCrashOnHeadphonesDoesNotCount() {
        sound.speakers = false
        speakers.turnOn()
        sound.died!!()
        sound.back!!()
        sound.output(speakers = true)
        sound.died!!()
        sound.back!!()
        assertOn()
    }

    @Test fun aCrashCountsAlsoWhenTheOutputsGoAwayWithIt() {
        speakers.turnOn()
        sound.died!!()
        sound.output(speakers = false)
        sound.back!!()
        sound.output(speakers = true)
        assertOn()
        sound.died!!()
        assertNoEffect(FAILED)
        assertNull(sound.changed)
    }

    @Test fun aChangeWhileTheSoundServiceStartsWaitsForIt() {
        speakers.turnOn()
        sound.died!!()
        sound.refuses = true
        sound.output(speakers = true)
        assertNoEffect(OTHER_OUTPUT)
        assertEquals(1, sound.opened)
        sound.refuses = false
        sound.back!!()
        assertOn()
    }

    @Test fun refusedByAndroidItStaysOff() {
        sound.refuses = true
        speakers.turnOn()
        assertNoEffect(FAILED)
        assertNull(sound.changed)
    }
}
