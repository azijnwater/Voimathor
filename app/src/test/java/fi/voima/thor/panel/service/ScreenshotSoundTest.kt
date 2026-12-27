package fi.voima.thor.panel.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** The sound of a saved screenshot plays only when nothing speaks against it, and what isn't known does. */
class ScreenshotSoundTest {
    private var on = true
    private var gameOpen: Boolean? = false
    private var replayRuns: Boolean? = false
    private var recording: Boolean? = false
    private var played = 0
    private val sound = ScreenshotSound({ on }, { gameOpen }, { replayRuns }) { played++ }

    private fun plays(): Int {
        played = 0
        sound.saved(recording)
        return played
    }

    @Test fun itPlaysOnceWithNoGameAndNoRecording() = assertEquals(1, plays())

    @Test fun itFollowsTheSoundsSwitch() {
        on = false
        assertEquals(0, plays())
    }

    @Test fun itIsSilentOverAGame() {
        gameOpen = true
        assertEquals(0, plays())
    }

    @Test fun itIsSilentWhenAGameIsNotKnown() {
        gameOpen = null
        assertEquals(0, plays())
    }

    @Test fun itIsSilentWhileReplayRuns() {
        replayRuns = true
        assertEquals(0, plays())
    }

    @Test fun itIsSilentWhenReplayIsNotKnown() {
        replayRuns = null
        assertEquals(0, plays())
    }

    @Test fun itIsSilentInARecording() {
        recording = true
        assertEquals(0, plays())
    }

    @Test fun itIsSilentWhenARecordingIsNotKnown() {
        recording = null
        assertEquals(0, plays())
    }
}
