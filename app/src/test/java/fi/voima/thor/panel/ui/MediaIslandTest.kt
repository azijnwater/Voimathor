package fi.voima.thor.panel.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.app.Notification
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaController.PlaybackInfo
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.media.MediaCommand
import fi.voima.thor.panel.media.MediaOutput
import fi.voima.thor.panel.media.MediaOutputs
import fi.voima.thor.panel.media.MediaTrack
import fi.voima.thor.panel.media.MediaAccess
import fi.voima.thor.panel.media.PanelMedia
import fi.voima.thor.panel.media.RemotePlayback
import fi.voima.thor.panel.media.RemoteRoutes
import fi.voima.thor.panel.media.spotifyDevice
import fi.voima.thor.panel.model.PanelTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.PlaybackInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class MediaIslandTest {
    @get:Rule val rule = createComposeRule()
    private val track = MediaTrack("Afterglow", "Mira Vale", null, 216_000, 84_000, 1_000, 1f, true)
    private val commands = mutableListOf<MediaCommand>()
    private var transfer: String? = null
    private var opened: String? = null
    private var routes = RemoteRoutes()
    private var routeQueries = 0
    private var failedQueries = 0
    private var selected = 1
    private var reject = false
    private var manual = false
    private var slowAutomatic = false
    private var outputQueries = 0
    private var headset = true

    private fun show(media: MediaTrack? = track) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 1,
                    quickTiles = listOf(QuickToggleTileUi(PanelTile.WIFI, label = "Test tile")),
                ),
                media = media,
                callbacks = ThorPanelCallbacks(remoteRoutes = { _, _, id ->
                    if (id == null) routeQueries++
                    transfer = id
                    if (id == null && routeQueries <= failedQueries) null else routes
                }, onOpenPlayer = { opened = it }, mediaOutputs = { target ->
                    outputQueries++
                    if (target != null && !reject) {
                        manual = target != MediaOutputs.AUTOMATIC
                        if (manual) selected = target else if (!slowAutomatic) selected = 1
                    }
                    MediaOutputs(listOfNotNull(
                        MediaOutput(1, "Thor speakers", MediaOutput.Kind.SPEAKER, selected == 1),
                        MediaOutput(2, "Headset", MediaOutput.Kind.BLUETOOTH, selected == 2, 65).takeIf { headset },
                    ), manual = manual, available = !reject || target == null)
                }),
                onMediaCommand = { commands.add(it) },
            )
        }
        rule.mainClock.advanceTimeBy(500)
    }

    private fun settle() {
        // With no waveform running, flush the input frame before advancing the transition.
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
    }

    @Test fun compactPillStaysOnTheDisplayCentreThroughShiftAndDimming() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(oledPixelShift = true, oledIdleAutoDim = true),
                media = track.copy(playing = false),
                callbacks = ThorPanelCallbacks(),
            )
        }
        rule.mainClock.advanceTimeBy(500)
        val pill = rule.onNodeWithTag("media_island")
        val initial = pill.fetchSemanticsNode().boundsInRoot
        assertEquals(620f, initial.center.x, 0f)
        assertEquals(9f, initial.top, 0f)
        rule.mainClock.advanceTimeBy(61_000)
        rule.onNodeWithTag(OLED_DIM_SCRIM_TAG).assertIsDisplayed()
        assertEquals(initial, pill.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun noSessionHasNoIsland() {
        show(null)
        rule.onNodeWithTag("media_island").assertDoesNotExist()
    }

    @Test fun tapControlsResetTimeoutAndOutsideCloses() {
        show()
        val pill = rule.onNodeWithTag("media_island")
        pill.performClick()
        rule.mainClock.advanceTimeBy(3_000)
        rule.onNodeWithContentDescription("Previous").performClick()
        assertEquals(listOf(MediaCommand.PREVIOUS), commands)
        rule.mainClock.advanceTimeBy(2_000)
        rule.onNodeWithContentDescription("Audio output").performClick()
        settle()
        rule.onNodeWithText("65%").assertIsDisplayed()
        rule.onNodeWithText("Headset").performClick()
        rule.mainClock.advanceTimeBy(500)
        assertEquals(2, selected)
        rule.onNodeWithText("Headset").assert(hasContentDescription("Active output"))
        rule.onNodeWithText("Automatic").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Thor speakers").assert(hasContentDescription("Active output"))
        rule.onNodeWithText("Automatic").assertDoesNotExist()
        rule.onNodeWithContentDescription("Back to controls").performClick()
        settle()
        rule.mainClock.advanceTimeBy(6_600)
        rule.onNodeWithText("Afterglow").assertDoesNotExist()
        pill.performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onRoot().performTouchInput { click(Offset(20f, 600f)) }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Afterglow").assertDoesNotExist()
    }

    @Test fun holdingNextAcrossTheTimeoutSendsOneSkipOnRelease() {
        show()
        rule.onNodeWithTag("media_island").performTouchInput { click() }
        settle()
        val next = rule.onNodeWithContentDescription("Next")
        next.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(7_000)
        next.performTouchInput { up() }
        settle()
        assertEquals(listOf(MediaCommand.NEXT), commands)
        next.assertIsDisplayed()
    }

    private fun openOutputs() {
        show(track.copy(playing = false))
        rule.onNodeWithTag("media_island").performClick()
        settle()
        rule.onNodeWithContentDescription("Audio output").performClick()
        settle()
    }

    /** Each question goes to the root worker. */
    @Test fun anOpenOutputListAsksSeldomWhileNothingChanges() {
        openOutputs()
        outputQueries = 0
        rule.mainClock.advanceTimeBy(60_000)
        assertTrue("asked $outputQueries times in a minute", outputQueries in 1..6)
    }

    @Test fun aHeadsetThatConnectsShowsAtOnce() {
        headset = false
        openOutputs()
        rule.onNodeWithText("Headset").assertDoesNotExist()
        headset = true
        val audio = shadowOf(ApplicationProvider.getApplicationContext<Context>().getSystemService(AudioManager::class.java))
        val device = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        rule.runOnUiThread { audio.addOutputDevice(device, true) }
        settle()
        rule.onNodeWithText("Headset").assertIsDisplayed()
    }

    @Test fun aSwitchThatLandsLateStillMovesTheCheckmark() {
        reject = true
        openOutputs()
        rule.onNodeWithText("Headset").performClick()
        rule.mainClock.advanceTimeBy(5_000)
        rule.onNodeWithText("Thor speakers").assert(hasContentDescription("Active output"))
        selected = 2
        rule.mainClock.advanceTimeBy(2_100)
        rule.onNodeWithText("Headset").assert(hasContentDescription("Active output"))
    }

    @Test fun soundThatMovesAfterAutomaticMovesTheCheckmark() {
        slowAutomatic = true
        openOutputs()
        rule.onNodeWithText("Headset").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Automatic").performClick()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("Headset").assert(hasContentDescription("Active output"))
        selected = 1
        rule.mainClock.advanceTimeBy(2_000)
        rule.onNodeWithText("Thor speakers").assert(hasContentDescription("Active output"))
    }

    @Test fun remoteSessionOwnsVolumeAndTheCheckmarkUntilThePlayerTransfers() {
        routes = RemoteRoutes("Kitchen", mapOf("local" to ""))
        show(track.copy(remote = RemotePlayback(null, 45)))
        rule.onNodeWithTag("media_island").performClick()
        settle()
        rule.onNodeWithText("Playing on Kitchen").assertIsDisplayed()
        rule.onNodeWithContentDescription("Pause").performClick()
        assertEquals(listOf(MediaCommand.PLAY_PAUSE), commands)
        rule.onNodeWithContentDescription("Audio output").performClick()
        settle()
        rule.onNodeWithText("Kitchen").assert(hasContentDescription("Active output"))
        rule.onNodeWithText("45%").assertIsDisplayed()
        rule.onNodeWithContentDescription("Increase remote volume").performClick()
        assertEquals(MediaCommand.VOLUME_UP, commands.last())
        rule.onNodeWithText("Headset").assertDoesNotExist()
        rule.onNodeWithText("Thor speakers").performClick()
        settle()
        assertEquals("local", transfer)
        rule.onNodeWithText("Switching to Thor speakers…").assertIsDisplayed()
        assertEquals(1, selected)
        rule.onNodeWithText("Kitchen").assert(hasContentDescription("Active output"))
    }

    @Test fun remoteRoutesQueryRunsOncePerExpandAcrossOutputToggle() {
        routes = RemoteRoutes("Kitchen", mapOf("local" to ""))
        show(track.copy(remote = RemotePlayback(null, 45)))
        assertEquals(0, routeQueries)

        val pill = rule.onNodeWithTag("media_island")
        pill.performClick()
        settle()
        rule.onNodeWithText("Playing on Kitchen").assertIsDisplayed()
        assertEquals(1, routeQueries)

        rule.onNodeWithContentDescription("Audio output").performClick()
        settle()
        rule.onNodeWithText("Kitchen").assert(hasContentDescription("Active output"))
        rule.onNodeWithText("Thor speakers").assertIsDisplayed()

        rule.onNodeWithContentDescription("Back to controls").performClick()
        settle()
        rule.onNodeWithText("Playing on Kitchen").assertIsDisplayed()
        assertEquals(1, routeQueries)

        rule.onRoot().performTouchInput { click(Offset(20f, 600f)) }
        settle()
        rule.onNodeWithText("Afterglow").assertDoesNotExist()

        routes = RemoteRoutes("Living room", mapOf("local" to "", "bt" to "Headset"))
        pill.performClick()
        settle()
        rule.onNodeWithText("Playing on Living room").assertIsDisplayed()
        assertEquals(2, routeQueries)

        rule.onNodeWithContentDescription("Audio output").performClick()
        settle()
        rule.onNodeWithText("Living room").assert(hasContentDescription("Active output"))
        rule.onNodeWithText("Headset").assertIsDisplayed()
        assertEquals(2, routeQueries)
    }

    @Test fun aFailedRouteQueryIsTriedAgainWhenTheOutputListOpens() {
        failedQueries = 1
        routes = RemoteRoutes("Kitchen", mapOf("local" to ""))
        show(track.copy(remote = RemotePlayback(null, 45)))
        rule.onNodeWithTag("media_island").performClick()
        settle()
        assertEquals(1, routeQueries)

        rule.onNodeWithContentDescription("Audio output").performClick()
        settle()
        rule.onNodeWithText("Thor speakers").assertIsDisplayed()
        assertEquals(2, routeQueries)
    }

    @Test fun unlistedSpotifySessionDoesNotOfferLocalPortsOrVolumeWhenFixed() {
        show(track.copy(remote = RemotePlayback(null, null), playerPackage = "com.spotify.music"))
        rule.onNodeWithTag("media_island").performClick()
        settle()
        rule.onNodeWithText("Playing on another device").assertIsDisplayed()
        rule.onNodeWithContentDescription("Audio output").performClick()
        settle()
        rule.onNodeWithContentDescription("Decrease remote volume").assertDoesNotExist()
        rule.onNodeWithText("Thor speakers").assertDoesNotExist()
        rule.onNodeWithText("Spotify can't move playback from here. Switch it in Spotify.").assertIsDisplayed()
        rule.onNodeWithContentDescription("Increase remote volume").assertDoesNotExist()
        rule.onNodeWithText("Open Spotify").performClick()
        settle()
        assertEquals("com.spotify.music", opened)
        rule.onNodeWithText("Open Spotify").assertDoesNotExist()
    }

    @Test fun chargingHidesAnOldBatteryEstimate() {
        rule.setContent {
            PanelStatusBar(PanelStatusBarState(batteryMinutes = 425, batteryCharging = true), {})
        }
        rule.onNodeWithText("7 h 5 min left").assertDoesNotExist()
    }

    @Test fun directPowerShowsAPlugAndKeepsThePercentage() {
        var state by mutableStateOf(PanelStatusBarState(clockText = "22:51", wifiConnected = true, batteryPercent = 82, batteryMinutes = 425, directPower = true))
        rule.setContent { PanelStatusBar(state, {}) }
        rule.onNodeWithContentDescription("Battery 82%, Direct Power Supply on").assertIsDisplayed()
        rule.onNodeWithText("82%").assertIsDisplayed()
        rule.onNodeWithText("7 h 5 min left").assertDoesNotExist()
        state = state.copy(directPower = false, batteryCharging = true)
        rule.onNodeWithContentDescription("Battery 82% charging").assertIsDisplayed()
    }

    @Test fun rejectedSwitchKeepsSpeakerAndExplainsFailureInPlace() {
        reject = true
        show()
        rule.onNodeWithTag("media_island").performClick()
        settle()
        rule.onNodeWithContentDescription("Audio output").performClick()
        settle()
        rule.onNodeWithText("Headset").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Thor speakers").assert(hasContentDescription("Active output"))
        rule.onNodeWithText("Couldn't switch audio. Check the connection and try again.").assertIsDisplayed()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelMediaControllerTest {
    // PanelMedia.track is a Compose snapshot state; drain the main looper so AndroidUiDispatcher
    // never drops a pending snapshot-apply dispatch before the next Compose test in this fork.
    @org.junit.After fun drainMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun listensForResumesAndReleasesControllersWhenClosed() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val manager = shadowOf(context.getSystemService(MediaSessionManager::class.java))
        val media = PanelMedia(context)
        val player = MediaSession(context, "Test player")
        val controller = player.controller
        val session = shadowOf(controller)
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Afterglow").build())
        val paused = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0, 0f).build()
        val playing = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).build()
        session.setPlaybackState(paused)
        media.start()
        manager.addController(controller)
        assertEquals(false, media.track?.playing)
        session.executeOnPlaybackStateChanged(playing)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Afterglow", media.track?.title)
        session.executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_SKIPPING_TO_NEXT, 0, 0f).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Afterglow", media.track?.title)
        session.executeOnPlaybackStateChanged(playing)
        session.executeOnPlaybackStateChanged(paused)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        assertEquals(false, media.track?.playing)
        session.executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Afterglow", media.track?.title)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertEquals(null, media.track)
        media.stop()
        assertEquals(0, session.callbacks.size)
        manager.clearControllers()
        manager.addController(controller)
        assertEquals(0, session.callbacks.size)
        player.release()
    }

    /** Access can be taken away and given back in Android's settings while the panel stays open below them. */
    @Test fun anOpenPanelFollowsAccessThatIsTakenAwayAndGivenBack() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = MediaSession(context, "Test player")
        shadowOf(player.controller).apply {
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Afterglow").build())
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
        }
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(player.controller)
        var allowed = true
        val media = PanelMedia(context) { listener, access ->
            if (!allowed) throw SecurityException("no notification access")
            addOnActiveSessionsChangedListener(listener, access)
        }
        val listener = org.robolectric.Robolectric.buildService(MediaAccess::class.java).get()
        fun settle() = shadowOf(Looper.getMainLooper()).idle()

        media.start(); settle()
        assertEquals("Afterglow", media.track?.title)
        listener.onListenerDisconnected(); settle()
        assertEquals("Android started the listener again, access is still there", "Afterglow", media.track?.title)

        allowed = false
        listener.onListenerDisconnected(); settle()
        assertEquals(null, media.track)
        allowed = true
        listener.onListenerConnected(); settle()
        assertEquals("Afterglow", media.track?.title)
        media.stop()
        player.release()
    }

    /** "Show music controls" is stored before Android asks for access, with the panel open on the other screen. */
    @Test fun anOpenPanelStartsListeningOnceAccessIsAllowed() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = MediaSession(context, "Test player")
        shadowOf(player.controller).apply {
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Afterglow").build())
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
        }
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(player.controller)
        var allowed = false
        var tries = 0
        val media = PanelMedia(context) { listener, access ->
            tries++
            if (!allowed) throw SecurityException("no notification access")
            addOnActiveSessionsChangedListener(listener, access)
        }
        fun connect() { MediaAccess.connected(); shadowOf(Looper.getMainLooper()).idle() }

        media.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(null, media.track)
        allowed = true
        connect()
        assertEquals("Afterglow", media.track?.title)
        connect()
        assertEquals("already listening", 2, tries)

        media.stop()
        allowed = false
        media.start()
        media.stop()
        connect()
        assertEquals("a closed panel stops waiting", 3, tries)
        player.release()
    }

    @Test fun spotifyDeviceComesOnlyFromTheMatchingPlaybackNotification() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = MediaSession(context, "Spotify")
        val other = MediaSession(context, "Other")
        try {
            val notice = Notification().apply {
                extras.putParcelable(Notification.EXTRA_MEDIA_SESSION, player.sessionToken)
                extras.putCharSequence(Notification.EXTRA_SUB_TEXT, "Listening on Kitchen")
            }
            assertEquals("Kitchen", notice.spotifyDevice(player.sessionToken))
            assertEquals(null, notice.spotifyDevice(other.sessionToken))
            notice.extras.putCharSequence(Notification.EXTRA_SUB_TEXT, "Unrelated text")
            assertEquals(null, notice.spotifyDevice(player.sessionToken))
        } finally {
            player.release()
            other.release()
        }
    }

    @Test fun followsRemotePlaybackInfoEvenWhenTheTrackDoesNotChange() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val media = PanelMedia(context)
        val player = MediaSession(context, "Remote player")
        val controller = player.controller
        val session = shadowOf(controller)
        session.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
        session.setExtras(android.os.Bundle().apply { putString("android.mediaRemoteDevice", "Kitchen") })
        val info = PlaybackInfoBuilder.newBuilder().setVolumeType(PlaybackInfo.PLAYBACK_TYPE_REMOTE)
            .setVolumeControl(VolumeProvider.VOLUME_CONTROL_ABSOLUTE).setCurrentVolume(29).setMaxVolume(64)
        session.setPlaybackInfo(info.build())
        media.onActiveSessionsChanged(listOf(controller))
        assertEquals(RemotePlayback("Kitchen", 45), media.track?.remote)
        val local = info.setVolumeType(PlaybackInfo.PLAYBACK_TYPE_LOCAL).build()
        session.setPlaybackInfo(local)
        session.callbacks.single().onAudioInfoChanged(local)
        assertEquals(null, media.track?.remote)
        media.stop()
        player.release()
    }
}

class MediaTrackPositionTest {
    @Test fun elapsedTimeAccountsForRateAndStopsAtDuration() {
        val track = MediaTrack("Afterglow", "Mira Vale", null, 216_000, 84_000, 1_000, 1f, true)
        assertEquals(85_000, track.positionAt(2_000))
        assertEquals(86_000, track.copy(speed = 2f).positionAt(2_000))
        assertEquals(84_000, track.copy(playing = false).positionAt(2_000))
        assertEquals(216_000, track.positionAt(999_999))
    }
}
