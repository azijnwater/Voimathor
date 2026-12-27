package fi.voima.thor.panel.service

import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.replay.Record
import fi.voima.thor.replay.Replay
import fi.voima.thor.replay.ReplayAudio
import fi.voima.thor.replay.ReplayMode
import fi.voima.thor.replay.ReplayProblem
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.replay.ReplayState
import fi.voima.thor.replay.SegmentRing
import fi.voima.thor.replay.SessionHandle
import fi.voima.thor.replay.Track
import fi.voima.thor.replay.TrackFormat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** With only the bottom screen on, a black window covers the top one, and that is all replay could record. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReplayOneScreenTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(ctx)
    private val sec = 1_000_000L
    private val rings = LinkedBlockingQueue<SegmentRing>()
    private lateinit var replay: Replay
    private var service: ServiceController<ThorPanelService>? = null

    @Before fun start() {
        ctx.getSharedPreferences("voima_replay", Context.MODE_PRIVATE).edit().clear().commit()
        ReplaySettings.resetForTest()
        service = Robolectric.buildService(ThorPanelService::class.java).create()
        settle()
        replay = Replay.get(ctx)
        replay.sessionFactory = { _, ring, _ ->
            rings += ring
            object : SessionHandle {
                override fun start(): ReplayProblem? = null
                override fun stop() = Unit
            }
        }
        replay.start()
    }

    @After fun stop() {
        show(ThorSystemControls.DISPLAY_MODE_DUAL)
        endService()
        replay.setEnabled(false)
        waitFor(ReplayState.Off)
        ReplaySettings.resetForTest()
    }

    private fun endService() {
        service?.destroy()
        service = null
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        val written = CountDownLatch(1)
        runtime.prefs.writeAsync { written.countDown() }
        assertTrue(written.await(20, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun show(mode: Int) {
        Settings.System.putInt(ctx.contentResolver, ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE, mode)
        runtime.controls.refreshDisplayAndBrightness()
        settle()
        assertEquals(mode, runtime.controls.state.value.displayMode)
    }

    private fun waitFor(state: ReplayState) = runBlocking<Unit> {
        withTimeout(5_000) { replay.status.first { it.state == state } }
    }

    private fun record(audio: ReplayAudio = ReplayAudio.GAME): SegmentRing {
        replay.settings.update { it.copy(enabled = true, mode = ReplayMode.ALWAYS, audio = audio) }
        waitFor(ReplayState.Recording)
        return rings.poll(5, TimeUnit.SECONDS)!!.apply {
            setFormat(Track.VIDEO, TrackFormat("video/avc", 1280, 720))
            for (s in 0L..20L) append(Record.Sample(Track.VIDEO, s * sec, true, ByteArray(100)))
        }
    }

    @Test fun replayRestsWhileOnlyTheBottomScreenIsOnAndKeepsWhatItHas() {
        val ring = record()
        show(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
        waitFor(ReplayState.Paused)

        show(ThorSystemControls.DISPLAY_MODE_DUAL)
        waitFor(ReplayState.Recording)
        assertSame(ring, rings.poll(5, TimeUnit.SECONDS))
        assertEquals(20 * sec, ring.bufferedUs)
    }

    @Test fun theMicTurnedOffMeanwhileIsNotInTheNextClip() {
        val withMic = record(ReplayAudio.GAME_AND_MIC)
        show(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
        waitFor(ReplayState.Paused)
        replay.settings.update { it.copy(audio = ReplayAudio.GAME) }

        show(ThorSystemControls.DISPLAY_MODE_DUAL)
        waitFor(ReplayState.Recording)
        assertNotSame(withMic, rings.poll(5, TimeUnit.SECONDS))
        assertEquals(0L, withMic.bufferedUs)
    }

    /** The cover goes with the panel's service. */
    @Test fun replayGoesOnWhenThePanelServiceEnds() {
        record()
        show(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
        waitFor(ReplayState.Paused)
        endService()
        waitFor(ReplayState.Recording)
    }
}
