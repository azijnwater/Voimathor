package fi.voima.thor.replay

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
class ReplayStartCancelTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Before fun fresh() {
        ctx.getSharedPreferences("voima_replay", Context.MODE_PRIVATE).edit().clear().commit()
        ReplaySettings.resetForTest()
    }

    @After fun clean() = fresh()

    @Test fun turningOffOrScreenOffMidStartStopsSessionAndNeverFlashesRecording() = runBlocking<Unit> {
        val replay = Replay.get(ctx)
        replay.start()

        val startEntered = CountDownLatch(1)
        val allowStartReturn = CountDownLatch(1)
        val stoppedDuringStart = AtomicBoolean(false)
        val sawRecording = AtomicBoolean(false)

        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            replay.status.collect {
                if (it.state is ReplayState.Recording) sawRecording.set(true)
            }
        }

        try {
            replay.sessionFactory = { _, _, _ ->
                object : SessionHandle {
                    override fun start(): ReplayProblem? {
                        startEntered.countDown()
                        allowStartReturn.await(5, TimeUnit.SECONDS)
                        // Simulate start() succeeding right as disable arrived.
                        return null
                    }

                    override fun stop() {
                        stoppedDuringStart.set(true)
                        allowStartReturn.countDown()
                    }
                }
            }

            // Enable Replay in ALWAYS mode; wait until start() is blocked in flight.
            replay.settings.update { it.copy(enabled = true, mode = ReplayMode.ALWAYS) }
            assertTrue("session.start() should begin", startEntered.await(5, TimeUnit.SECONDS))

            // Disable Replay while start() is still blocked: stop() must interrupt it and state must never flash Recording.
            replay.setEnabled(false)
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Off } }
            assertTrue("in-flight starting session should be stopped immediately", stoppedDuringStart.get())
            assertFalse("disabled replay must never flash Recording", sawRecording.get())

            // Next, verify screen-off mid-start also stops immediately and ends in Paused without flashing Recording.
            val start2Entered = CountDownLatch(1)
            val allowStart2Return = CountDownLatch(1)
            val stopped2 = AtomicBoolean(false)
            replay.sessionFactory = { _, _, _ ->
                object : SessionHandle {
                    override fun start(): ReplayProblem? {
                        start2Entered.countDown()
                        allowStart2Return.await(5, TimeUnit.SECONDS)
                        return null
                    }

                    override fun stop() {
                        stopped2.set(true)
                        allowStart2Return.countDown()
                    }
                }
            }

            replay.setEnabled(true)
            assertTrue("second session.start() should begin", start2Entered.await(5, TimeUnit.SECONDS))
            replay.setTopScreenOn(false)
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Paused } }
            assertTrue("screen-off mid-start must stop in-flight session", stopped2.get())
            assertFalse("screen-off mid-start must never flash Recording", sawRecording.get())

            // Turning top screen back on starts cleanly and reaches Recording.
            replay.sessionFactory = { _, _, _ ->
                object : SessionHandle {
                    override fun start(): ReplayProblem? = null
                    override fun stop() = Unit
                }
            }
            replay.setTopScreenOn(true)
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Recording } }
            assertEquals(ReplayState.Recording, replay.status.value.state)

            // Clean up
            replay.setEnabled(false)
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Off } }
        } finally {
            observer.cancel()
        }
    }

    @Test fun gamesOnlyRapidExitAndReenterMidStartRecoversInsteadOfFailingOrPromotingStaleSession() = runBlocking<Unit> {
        val replay = Replay.get(ctx)
        replay.start()

        val start1Entered = CountDownLatch(1)
        val allowStart1Return = CountDownLatch(1)
        val start1Stopped = AtomicBoolean(false)
        val startCount = java.util.concurrent.atomic.AtomicInteger(0)
        val sawFailed = AtomicBoolean(false)
        val sawRecordingBeforeSecondStart = AtomicBoolean(false)

        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            replay.status.collect {
                if (it.state is ReplayState.Failed) sawFailed.set(true)
                if (it.state is ReplayState.Recording && startCount.get() < 2) {
                    sawRecordingBeforeSecondStart.set(true)
                }
            }
        }

        try {
            replay.sessionFactory = { _, _, _ ->
                val id = startCount.incrementAndGet()
                if (id == 1) {
                    object : SessionHandle {
                        override fun start(): ReplayProblem? {
                            start1Entered.countDown()
                            allowStart1Return.await(5, TimeUnit.SECONDS)
                            // Simulate ReplaySession returning Stopped after stop() interrupted connect().
                            return ReplayProblem.Stopped
                        }

                        override fun stop() {
                            start1Stopped.set(true)
                        }
                    }
                } else {
                    object : SessionHandle {
                        override fun start(): ReplayProblem? = null
                        override fun stop() = Unit
                    }
                }
            }

            // Register Game A and Game B in "Your games" (the sole GAMES_ONLY list) and enter Game A.
            val power = VoimaPower.of(ctx)
            power.saveGame(GameSettings("com.example.gameA", mode = GameMode.Of(PowerMode.MAX)))
            power.saveGame(GameSettings("com.example.gameB", mode = GameMode.Of(PowerMode.MAX)))
            replay.settings.update { it.copy(enabled = true, mode = ReplayMode.GAMES_ONLY) }
            replay.setForegroundApp("com.example.gameA")
            assertTrue("first session.start() should begin", start1Entered.await(5, TimeUnit.SECONDS))

            // Rapidly exit Game A and immediately enter Game B BEFORE first session.start() unwinds.
            replay.setForegroundApp(null)
            assertTrue("games-only exit must cancel in-flight start immediately", start1Stopped.get())
            replay.setForegroundApp("com.example.gameB")

            // Now let the cancelled first session return ReplayProblem.Stopped.
            allowStart1Return.countDown()

            // Replay must NOT enter Failed(Stopped); it must launch a fresh second session and reach Recording.
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Recording } }
            assertEquals("a fresh second session must have started for Game B", 2, startCount.get())
            assertFalse("cancelled start returning Stopped must not fail Replay", sawFailed.get())
            assertFalse("stale first session must never promote to Recording", sawRecordingBeforeSecondStart.get())

            // Clean up
            replay.setForegroundApp(null)
            replay.setEnabled(false)
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Off } }
        } finally {
            observer.cancel()
        }
    }

    @Test fun switchingTheMicOffDropsWhatItRecorded() = runBlocking<Unit> {
        val replay = Replay.get(ctx)
        replay.start()
        val rings = java.util.concurrent.LinkedBlockingQueue<SegmentRing>()
        replay.sessionFactory = { _, ring, _ ->
            rings += ring
            object : SessionHandle {
                override fun start(): ReplayProblem? = null
                override fun stop() = Unit
            }
        }
        replay.settings.update { it.copy(enabled = true, mode = ReplayMode.ALWAYS, audio = ReplayAudio.GAME) }
        val game = rings.poll(5, TimeUnit.SECONDS)
        replay.settings.update { it.copy(audio = ReplayAudio.GAME_AND_MIC) }
        val withMic = rings.poll(5, TimeUnit.SECONDS)
        replay.settings.update { it.copy(audio = ReplayAudio.GAME) }
        val without = rings.poll(5, TimeUnit.SECONDS)
        assertTrue("adding the mic keeps the footage", game != null && game === withMic)
        assertTrue("removing it starts over", without != null && without !== withMic)
        replay.setEnabled(false)
        withTimeout(5_000) { replay.status.first { it.state == ReplayState.Off } }
    }

    /** 5 min at 720p60 is on storage, and 1 min would start in memory. */
    @Test fun aShorterLengthKeepsWhatWasRecorded() = runBlocking<Unit> {
        val sec = 1_000_000L
        val replay = Replay.get(ctx)
        replay.start()
        val rings = java.util.concurrent.LinkedBlockingQueue<SegmentRing>()
        replay.sessionFactory = { _, ring, _ ->
            rings += ring
            object : SessionHandle {
                override fun start(): ReplayProblem? = null
                override fun stop() = Unit
            }
        }
        try {
            replay.settings.update {
                it.copy(enabled = true, mode = ReplayMode.ALWAYS, length = ClipLength.M5, quality = ReplayQuality.P720_60)
            }
            val ring = rings.poll(5, TimeUnit.SECONDS)!!
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Recording } }
            assertFalse(ring.inMemory)
            ring.setFormat(Track.VIDEO, TrackFormat("video/avc", 1280, 720))
            for (s in 0L..100L) ring.append(Record.Sample(Track.VIDEO, s * sec, true, ByteArray(100)))

            replay.settings.update { it.copy(length = ClipLength.M1) }
            // The shorter window drops the oldest part. A buffer that was closed has nothing left.
            withTimeout(5_000) { while (ring.bufferedUs == 100 * sec) kotlinx.coroutines.delay(10) }
            assertTrue("kept ${ring.bufferedUs / sec} s", ring.bufferedUs >= 60 * sec)

            replay.settings.update { it.copy(quality = ReplayQuality.P720_30) }
            assertTrue("a new quality goes on in the same buffer", ring === rings.poll(5, TimeUnit.SECONDS))
            val said = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { replay.messages.first() } }
            replay.save(ClipLength.M1)
            assertEquals("Saving last 1 min…", said.await())
            withTimeout(30_000) { replay.status.first { !it.saving } }
        } finally {
            replay.setEnabled(false)
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Off } }
        }
    }

    @Test fun removingTheOpenGameFromYourGamesMidStartCancelsIt() = runBlocking<Unit> {
        val replay = Replay.get(ctx)
        replay.start()
        val entered = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val sawRecording = AtomicBoolean(false)
        val power = VoimaPower.of(ctx)
        power.saveGame(GameSettings("com.example.gameC", mode = GameMode.Of(PowerMode.MAX)))
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            replay.status.collect { if (it.state is ReplayState.Recording) sawRecording.set(true) }
        }
        try {
            replay.sessionFactory = { _, _, _ ->
                object : SessionHandle {
                    override fun start(): ReplayProblem? {
                        entered.countDown()
                        stopped.await(10, TimeUnit.SECONDS)
                        return ReplayProblem.Stopped
                    }
                    override fun stop() = stopped.countDown()
                }
            }
            replay.settings.update { it.copy(enabled = true, mode = ReplayMode.GAMES_ONLY) }
            replay.setForegroundApp("com.example.gameC")
            assertTrue("session.start() should begin", entered.await(5, TimeUnit.SECONDS))

            power.removeGame("com.example.gameC")
            assertTrue("the start still under way must stop", stopped.await(3, TimeUnit.SECONDS))
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.WaitingForGame } }
            assertFalse(sawRecording.get())
        } finally {
            stopped.countDown()
            observer.cancel()
            replay.setForegroundApp(null)
            replay.setEnabled(false)
            withTimeout(5_000) { replay.status.first { it.state == ReplayState.Off } }
        }
    }
}
