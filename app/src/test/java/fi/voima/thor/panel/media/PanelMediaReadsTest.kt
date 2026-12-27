package fi.voima.thor.panel.media

import android.content.Context
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaController
import android.media.session.MediaController.PlaybackInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.PlaybackInfoBuilder
import org.robolectric.shadows.ShadowMediaController

/** On a Thor each of these reads is a call to the system from the main thread, and the metadata brings the cover along. */
@Implements(MediaController::class)
class CountingMediaController : ShadowMediaController() {
    @Implementation override fun getPlaybackState(): PlaybackState? = super.getPlaybackState().also { asked += "state" }
    @Implementation override fun getMetadata(): MediaMetadata? = super.getMetadata().also { asked += "metadata" }
    @Implementation override fun getPlaybackInfo(): PlaybackInfo? = super.getPlaybackInfo().also { asked += "info" }
    @Implementation override fun getExtras(): Bundle? = super.getExtras().also { asked += "extras" }

    companion object {
        val asked = mutableListOf<String>()
    }
}

/** A change in playback brings its new value along, so nothing else is asked again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [CountingMediaController::class])
class PanelMediaReadsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val media = PanelMedia(context)
    private val sessions = List(3) { MediaSession(context, "Player $it") }
    private val asked get() = CountingMediaController.asked

    private fun shadow(player: Int) = shadowOf(sessions[player].controller)
    private fun state(state: Int, position: Long = 0) = PlaybackState.Builder().setState(state, position, 1f).build()
    private fun song(title: String) = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build()
    private fun list(vararg players: Int) = media.onActiveSessionsChanged(players.map { sessions[it].controller })

    private fun reads(change: () -> Unit): List<String> {
        asked.clear()
        change()
        shadowOf(Looper.getMainLooper()).idle()
        return asked.toList()
    }

    @Before fun open() {
        sessions.indices.forEach {
            shadow(it).setMetadata(song("Song $it"))
            shadow(it).setPlaybackState(state(if (it == 0) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED))
        }
        list(0, 1, 2)
        assertEquals("Song 0", media.track?.title)
    }

    @After fun close() {
        media.stop()
        sessions.forEach { it.release() }
        shadowOf(Looper.getMainLooper()).idle()
        asked.clear()
    }

    @Test fun aChangeAsksForNothingAgain() {
        val seek = reads { shadow(0).executeOnPlaybackStateChanged(state(PlaybackState.STATE_PLAYING, 9_000)) }
        assertEquals(9_000L, media.track?.positionMs)
        val song = reads { shadow(0).executeOnMetadataChanged(song("Next song")) }
        assertEquals("Next song", media.track?.title)
        val other = reads {
            shadow(1).executeOnPlaybackStateChanged(state(PlaybackState.STATE_PAUSED, 5_000))
        }
        assertEquals("Next song", media.track?.title)
        assertEquals(emptyList<String>(), seek + song + other)
    }

    @Test fun anotherPlayerIsAskedOnceForWhatItPlays() {
        reads {
            shadow(0).executeOnPlaybackStateChanged(state(PlaybackState.STATE_PAUSED))
            shadow(1).executeOnMetadataChanged(song("Newer song"))
        }
        val switch = reads { shadow(1).executeOnPlaybackStateChanged(state(PlaybackState.STATE_PLAYING)) }
        assertEquals("Newer song", media.track?.title)
        reads {
            shadow(1).executeOnPlaybackStateChanged(state(PlaybackState.STATE_PAUSED))
            shadow(0).executeOnPlaybackStateChanged(state(PlaybackState.STATE_PLAYING))
        }
        assertEquals("Song 0", media.track?.title)
        assertEquals(listOf("info", "metadata"), switch.sorted())
    }

    @Test fun aNewListAsksOnlyTheNewPlayer() {
        list(0, 1)
        val joins = reads { list(2, 0, 1) }
        assertEquals("Song 0", media.track?.title)
        val leaves = reads { list(0, 1) }
        assertEquals("a player that left is not followed", 0, shadow(2).callbacks.size)
        assertEquals(1, shadow(0).callbacks.size)
        assertEquals(listOf("state"), joins)
        assertEquals(emptyList<String>(), leaves)
    }

    @Test fun castingFollowsTheVolumeWithoutAskingAgain() {
        fun change(type: Int, volume: Int) {
            val info = PlaybackInfoBuilder.newBuilder().setVolumeType(type)
                .setVolumeControl(VolumeProvider.VOLUME_CONTROL_ABSOLUTE).setCurrentVolume(volume).setMaxVolume(100).build()
            shadow(0).setPlaybackInfo(info)
            shadow(0).callbacks.toList().forEach { it.onAudioInfoChanged(info) }
        }
        fun device(name: String) = Bundle().apply { putString("android.mediaRemoteDevice", name) }
        shadow(0).setExtras(device("Kitchen"))
        change(PlaybackInfo.PLAYBACK_TYPE_REMOTE, 30)
        assertEquals(RemotePlayback("Kitchen", 30), media.track?.remote)
        val volume = reads { change(PlaybackInfo.PLAYBACK_TYPE_REMOTE, 35) }
        assertEquals(RemotePlayback("Kitchen", 35), media.track?.remote)
        val moved = device("Bedroom")
        shadow(0).setExtras(moved)
        val room = reads { shadow(0).callbacks.toList().forEach { it.onExtrasChanged(moved) } }
        assertEquals(RemotePlayback("Bedroom", 35), media.track?.remote)
        change(PlaybackInfo.PLAYBACK_TYPE_LOCAL, 35)
        assertEquals(null, media.track?.remote)
        assertEquals(emptyList<String>(), volume + room)
    }
}
