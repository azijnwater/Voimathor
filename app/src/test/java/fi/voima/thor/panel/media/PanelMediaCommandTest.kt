package fi.voima.thor.panel.media

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.media.session.PlaybackState.ACTION_PAUSE
import android.media.session.PlaybackState.ACTION_PLAY
import android.media.session.PlaybackState.ACTION_PLAY_PAUSE
import android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT
import android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS
import android.media.session.PlaybackState.STATE_PAUSED
import android.media.session.PlaybackState.STATE_PLAYING
import android.os.Looper
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.PanelEvents
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowMediaController

private val sent = mutableListOf<String>()
private val keys = mapOf(
    KeyEvent.KEYCODE_MEDIA_PLAY to "PLAY", KeyEvent.KEYCODE_MEDIA_PAUSE to "PAUSE",
    KeyEvent.KEYCODE_MEDIA_NEXT to "NEXT", KeyEvent.KEYCODE_MEDIA_PREVIOUS to "PREVIOUS",
)

@Implements(MediaController::class)
class KeyRecordingController : ShadowMediaController() {
    @Implementation fun dispatchMediaButtonEvent(event: KeyEvent): Boolean {
        assertTrue("players can tell two taps apart by their time", event.eventTime > 0)
        val way = if (event.action == KeyEvent.ACTION_DOWN) "down" else "up"
        return sent.add("$way ${keys[event.keyCode]}")
    }
}

@Implements(MediaController.TransportControls::class)
class RecordingControls {
    @Implementation fun play() { sent += "play" }
    @Implementation fun pause() { sent += "pause" }
    @Implementation fun skipToNext() { sent += "next" }
    @Implementation fun skipToPrevious() { sent += "previous" }
}

/** Each tap goes out by one path only, so a slow player can't act on it twice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [KeyRecordingController::class, RecordingControls::class])
class PanelMediaCommandTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val media = PanelMedia(context)
    private val sessions = List(2) { MediaSession(context, "Player $it") }
    private val everything = ACTION_PLAY or ACTION_PAUSE or ACTION_SKIP_TO_NEXT or ACTION_SKIP_TO_PREVIOUS

    private fun state(state: Int, actions: Long) = PlaybackState.Builder().setState(state, 0, 1f).setActions(actions).build()

    private fun player(index: Int, app: String, state: Int, actions: Long): MediaController {
        val controller = sessions[index].controller
        shadowOf(controller).apply {
            setPackageName(app)
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Afterglow").build())
            setPlaybackState(state(state, actions))
        }
        return controller
    }

    private fun tap(command: MediaCommand): List<String> {
        sent.clear()
        media.command(command)
        return sent.toList()
    }

    private fun events() = PanelEvents.all().filter { it.kind == "Music" }.map { it.detail }

    @Before fun clear() = sent.clear()

    @After fun close() {
        media.stop()
        sessions.forEach { it.release() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun appleMusicGetsOneMediaKeyPerTap() {
        val controller = player(0, "com.apple.android.music", STATE_PLAYING, everything)
        media.onActiveSessionsChanged(listOf(controller))
        assertEquals(listOf("down PAUSE", "up PAUSE"), tap(MediaCommand.PLAY_PAUSE))
        assertEquals(listOf("down NEXT", "up NEXT"), tap(MediaCommand.NEXT))
        assertEquals(listOf("down PREVIOUS", "up PREVIOUS"), tap(MediaCommand.PREVIOUS))
        shadowOf(controller).executeOnPlaybackStateChanged(state(STATE_PAUSED, everything))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("down PLAY", "up PLAY"), tap(MediaCommand.PLAY_PAUSE))
    }

    /** Android drops a media key for an action the player doesn't name. */
    @Test fun appleMusicGetsTheControlForAnActionItDoesNotName() {
        media.onActiveSessionsChanged(listOf(player(0, "com.apple.android.music", STATE_PLAYING, ACTION_PLAY_PAUSE or ACTION_SKIP_TO_NEXT)))
        assertEquals(listOf("pause"), tap(MediaCommand.PLAY_PAUSE))
        assertEquals(listOf("down NEXT", "up NEXT"), tap(MediaCommand.NEXT))
    }

    @Test fun otherPlayersKeepTheirControls() {
        media.onActiveSessionsChanged(listOf(player(0, "com.example.player", STATE_PLAYING, everything)))
        assertEquals(listOf("pause"), tap(MediaCommand.PLAY_PAUSE))
        assertEquals(listOf("next"), tap(MediaCommand.NEXT))
        assertEquals(listOf("previous"), tap(MediaCommand.PREVIOUS))
    }

    @Test fun theEventsTellWhereATapWentAndNothingAboutTheMusic() {
        val app = "com.apple.android.music"
        val playing = player(1, app, STATE_PLAYING, everything)
        media.onActiveSessionsChanged(listOf(player(0, app, STATE_PAUSED, 0), playing))
        val before = events().size
        tap(MediaCommand.PLAY_PAUSE)
        repeat(2) { shadowOf(playing).executeOnPlaybackStateChanged(state(STATE_PAUSED, everything)) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            listOf("pause sent as media key to session 2 of 2 of this player, state 3, actions 0x36", "first state after the tap: 2"),
            events().drop(before),
        )
    }

    @Test fun aTapWithoutASessionIsInTheEvents() {
        val before = events().size
        assertEquals(emptyList<String>(), tap(MediaCommand.NEXT))
        assertEquals(listOf("next not sent, no session"), events().drop(before))
    }
}
