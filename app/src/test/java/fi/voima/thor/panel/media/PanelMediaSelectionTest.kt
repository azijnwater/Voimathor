package fi.voima.thor.panel.media

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelMediaSelectionTest {

    private data class FakeSession(val id: String, val state: Int)

    @Test
    fun bufferingPlayerWinsOverPausedPlayerOnFreshPanel() {
        val paused = FakeSession("old-paused", PlaybackState.STATE_PAUSED)
        val buffering = FakeSession("new-buffering", PlaybackState.STATE_BUFFERING)

        val picked = PanelMedia.selectSession(
            items = listOf(paused, buffering),
            current = null,
            stateOf = { it.state },
            sameSession = { a, b -> a.id == b.id },
        )

        assertEquals(buffering, picked)
    }

    @Test
    fun currentTransitioningSessionBeatsOtherTransitioningSession() {
        val other = FakeSession("other", PlaybackState.STATE_BUFFERING)
        val current = FakeSession("cur", PlaybackState.STATE_SKIPPING_TO_NEXT)

        val picked = PanelMedia.selectSession(
            items = listOf(other, current),
            current = current,
            stateOf = { it.state },
            sameSession = { a, b -> a.id == b.id },
        )

        assertEquals(current, picked)
    }

    @Test
    fun playingStillBeatsBuffering() {
        val buffering = FakeSession("buf", PlaybackState.STATE_BUFFERING)
        val playing = FakeSession("play", PlaybackState.STATE_PLAYING)

        val picked = PanelMedia.selectSession(
            items = listOf(buffering, playing),
            current = buffering,
            stateOf = { it.state },
            sameSession = { a, b -> a.id == b.id },
        )

        assertEquals(playing, picked)
    }
}
