package fi.voima.thor.panel.media

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaButtonsTest {
    @Test fun aPlayerThatNamesNoneOfTheButtonsGetsAllOfThem() {
        assertEquals(MediaButtons(previous = true, next = true), MediaButtons.of(0))
        assertEquals(MediaButtons(previous = true, next = true), MediaButtons.of(PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP))
    }

    @Test fun aPlayerThatNamesSomeIsBelievedAboutTheSkips() {
        assertEquals(MediaButtons(previous = false, next = false), MediaButtons.of(PlaybackState.ACTION_PLAY_PAUSE))
        assertEquals(MediaButtons(previous = false, next = true), MediaButtons.of(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT))
        assertEquals(MediaButtons(previous = true, next = false), MediaButtons.of(PlaybackState.ACTION_SKIP_TO_PREVIOUS))
    }
}
