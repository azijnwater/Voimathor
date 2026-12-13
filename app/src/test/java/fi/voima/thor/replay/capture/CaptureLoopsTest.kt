package fi.voima.thor.replay.capture

import fi.voima.thor.replay.CaptureArgs
import fi.voima.thor.replay.CaptureFailure
import fi.voima.thor.replay.ReplayAudio
import fi.voima.thor.replay.Track
import fi.voima.thor.replay.TrackFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The capture loops and start/stop with fake codecs, sources, displays and a fake clock. */
class CaptureLoopsTest {
    private val avc = TrackFormat("video/avc", 1280, 720, csd = listOf(byteArrayOf(1), byteArrayOf(2)))
    private val args = CaptureArgs("s", 1, 1280, 720, 60, 7_000_000, ReplayAudio.GAME)

    // Video loop

    @Test fun formatThenConfigThenSamplesReachTheSinkAndEveryIndexIsReleased() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val sink = RecordingSink()
        encoder.outputs += listOf(
            EncoderOutput.Format(avc),
            buffer(0, 0, config = true),
            buffer(1, 1_000, key = true),
            buffer(2, 17_000),
            buffer(3, 17_000),
            buffer(4, 34_000, size = 0),
        )
        val loop = DrainLoop(Track.VIDEO, encoder, sink, clock.now, KeyframePacer())
        repeat(6) { loop.step() }

        assertEquals(listOf(Track.VIDEO to avc), sink.formats)
        assertEquals(listOf(1_000L, 17_000L), sink.samples.map { it.ptsUs })
        assertEquals(listOf(true, false), sink.samples.map { it.key })
        assertEquals(listOf<Byte>(1, 1, 1, 1), sink.samples[0].bytes)
        assertEquals(listOf(0, 1, 2, 3, 4), encoder.released)
    }

    @Test fun aStillStreamGetsAKeyframeRequestEachSecond() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val loop = DrainLoop(Track.VIDEO, encoder, RecordingSink(), clock.now, KeyframePacer())
        repeat(31) { loop.step() } // 100 ms per empty wait: 3 s
        assertEquals(3, encoder.keyframeRequests)
    }

    @Test fun anErrorWhileRunningSendsEncoderAndCallsTheStopHook() {
        val encoder = FakeEncoder()
        val sink = RecordingSink()
        val stopped = CountDownLatch(1)
        val capture = VideoCapture(FakeVideoPlatform(encoder), args, sink, onStop = { stopped.countDown() })
        assertNull(capture.start())
        encoder.throwOnDequeue = IllegalStateException("codec died")
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(CaptureFailure.ENCODER), sink.failures)
        capture.stop()
    }

    @Test fun anEncoderThatStopsGivingOutputSendsEncoderAndCallsTheStopHook() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock) // Accepts keyframe requests and never answers; each wait is 100 ms.
        val sink = RecordingSink()
        val stopped = CountDownLatch(1)
        val capture = VideoCapture(FakeVideoPlatform(encoder), args, sink, onStop = { stopped.countDown() }, nowNs = clock.now)
        assertNull(capture.start())
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(CaptureFailure.ENCODER), sink.failures)
        assertTrue(encoder.keyframeRequests > 0)
        capture.stop()
    }

    @Test fun aStillScreenRepeatingFramesEvery100MsKeepsRunning() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val sink = RecordingSink()
        val loop = DrainLoop(Track.VIDEO, encoder, sink, clock.now, KeyframePacer(), StallWatch(3_000_000_000L))
        for (i in 1..100) { // 10 s
            encoder.outputs += buffer(i, i * 100_000L)
            loop.step()
            loop.step() // an empty wait: 100 ms
        }
        assertEquals(100, sink.samples.size)
    }

    @Test fun aStopEndsTheLoopWithinOneTimeout() {
        val loop = DrainLoop(Track.VIDEO, FakeEncoder(), RecordingSink(), System::nanoTime)
        var result: Throwable? = IllegalStateException("not finished")
        val thread = Thread { result = loop.run() }.apply { start() }
        Thread.sleep(150)
        val stoppedAt = System.nanoTime()
        loop.stop()
        thread.join(1_000)
        assertFalse(thread.isAlive)
        assertTrue((System.nanoTime() - stoppedAt) / 1_000_000 < 300)
        assertNull(result)
    }

    // Video start and stop

    @Test fun encoderFailureGivesEncoderAndCreatesNoDisplay() {
        val platform = FakeVideoPlatform(null)
        assertEquals(CaptureFailure.ENCODER, VideoCapture(platform, args, RecordingSink(), {}).start())
        assertEquals(0, platform.mirrors)
    }

    @Test fun displayFailureGivesMirrorAndReleasesTheEncoder() {
        val encoder = FakeEncoder()
        val platform = FakeVideoPlatform(encoder, mirrorWorks = false)
        assertEquals(CaptureFailure.MIRROR, VideoCapture(platform, args, RecordingSink(), {}).start())
        assertEquals(1, encoder.closed)
    }

    @Test fun stopDestroysTheDisplayBeforeTheEncoderAndTwiceIsHarmless() {
        val events = mutableListOf<String>()
        val encoder = FakeEncoder(events = events)
        val capture = VideoCapture(FakeVideoPlatform(encoder, events = events), args, RecordingSink(), {})
        assertNull(capture.start())
        capture.stop()
        capture.stop()
        assertEquals(listOf("display destroyed", "encoder closed"), events)
    }

    @Test fun stopAfterAFailedStartIsHarmless() {
        val capture = VideoCapture(FakeVideoPlatform(null), args, RecordingSink(), {})
        capture.start()
        capture.stop()
    }

    // Audio feed

    @Test fun gameOnlyWithNothingPlayingSendsSilenceAtTheTickRate() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val feed = AudioFeed(FakeSource(), null, encoder, clock.now, clock.sleep)
        repeat(5) { feed.step() }
        assertEquals(5, encoder.queued.size)
        assertTrue(encoder.queued.all { (_, pcm) -> pcm.size == TICK_SAMPLES && pcm.all { it == 0.toShort() } })
        assertEquals(List(4) { 100_000L }, encoder.queued.map { it.first }.zipWithNext { a, b -> b - a })
    }

    @Test fun gameOnlyTakesWhatTheLoopbackHas() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val game = FakeSource().apply { chunks += ShortArray(TICK_SAMPLES) { 7 } }
        val feed = AudioFeed(game, null, encoder, clock.now, clock.sleep)
        feed.step()
        assertEquals(TICK_SAMPLES, encoder.queued[0].second.size)
        assertTrue(encoder.queued[0].second.all { it == 7.toShort() })
    }

    @Test fun gamePlusMicMixesAndTheMicReadPacesTheLoop() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val game = FakeSource().apply { chunks += ShortArray(TICK_SAMPLES / 2) { 3 } }
        val mic = FakeSource(clock = clock).apply { fill = 10 }
        val feed = AudioFeed(game, mic, encoder, clock.now, { error("the mic paces this loop, not a sleep") })
        val start = clock.ns
        feed.step()
        feed.step()
        assertEquals(2 * TICK_NS, clock.ns - start)
        val first = encoder.queued[0].second
        assertEquals(TICK_SAMPLES, first.size)
        assertEquals(13.toShort(), first[0])
        assertEquals(10.toShort(), first[TICK_SAMPLES - 1])
        assertTrue(encoder.queued[1].second.all { it == 10.toShort() })
    }

    @Test fun aMonoMicIsCopiedToBothChannels() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val mic = FakeSource(channels = 1, clock = clock).apply { chunks += ShortArray(TICK_FRAMES) { it.toShort() } }
        AudioFeed(null, mic, encoder, clock.now, clock.sleep).step()
        val pcm = encoder.queued[0].second
        assertEquals(TICK_SAMPLES, pcm.size)
        assertEquals(listOf<Short>(0, 0, 1, 1, 2, 2), pcm.take(6))
    }

    @Test fun noInputBufferDropsTheChunkAndTheNextStampFollowsTheCount() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val feed = AudioFeed(FakeSource(), null, encoder, clock.now, clock.sleep)
        feed.step()
        encoder.inputAvailable = false
        feed.step()
        encoder.inputAvailable = true
        feed.step()
        assertEquals(2, encoder.queued.size)
        assertEquals(2 * 100_000L, encoder.queued[1].first - encoder.queued[0].first)
    }

    @Test fun soundBufferedThroughAStallKeepsItsCaptureTimes() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val game = LiveSource(clock)
        val feed = AudioFeed(game, null, encoder, clock.now, clock.sleep)
        feed.step() // 100 ms in
        clock.ns += 400_000_000 // The feed thread stalls until 500 ms; the loopback keeps recording.
        repeat(4) { feed.step() }
        assertEquals(game.readStartsUs, encoder.queued.map { it.first })
        assertEquals(listOf(0L, 100_000, 300_000, 500_000, 600_000), encoder.queued.map { it.first - game.startUs })
    }

    @Test fun soundLostToAnOverrunIsSkippedOnceTheBacklogDrains() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val game = LiveSource(clock) // 500 ms of buffer
        val feed = AudioFeed(game, null, encoder, clock.now, clock.sleep)
        feed.step()
        clock.ns += 1_100_000_000 // 600 ms of sound is lost.
        repeat(10) { feed.step() }
        val stamps = encoder.queued.map { it.first }
        stamps.zipWithNext { a, b -> assertTrue("$a then $b", b > a) }
        assertEquals(game.readStartsUs.takeLast(5), stamps.takeLast(5))
    }

    @Test fun aMicBacklogAfterAStallKeepsItsCaptureTimes() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val mic = LiveSource(clock, capacityFrames = SAMPLE_RATE * 4 / 10L)
        val feed = AudioFeed(null, mic, encoder, clock.now, { error("the mic paces this loop") })
        feed.step()
        clock.ns += 300_000_000
        repeat(4) { feed.step() }
        assertEquals(mic.readStartsUs, encoder.queued.map { it.first })
        assertEquals(listOf(0L, 100_000, 200_000, 300_000, 400_000), encoder.queued.map { it.first - mic.startUs })
    }

    // Audio start and stop

    @Test fun noSourcesGivesFalse() {
        val platform = FakeAudioPlatform(loopback = null, mic = null)
        assertFalse(AudioCapture(platform, withMic = true, RecordingSink()).start())
        assertEquals(0, platform.encodersOpened)
    }

    @Test fun encoderFailureReleasesTheSourcesAndUnregistersThePolicy() {
        val events = mutableListOf<String>()
        val loopback = FakeSource(events = events, name = "loopback and policy")
        val mic = FakeSource(events = events, name = "mic")
        val platform = FakeAudioPlatform(loopback, mic, encoder = null)
        assertFalse(AudioCapture(platform, withMic = true, RecordingSink()).start())
        assertEquals(listOf("loopback and policy closed", "mic closed"), events)
    }

    @Test fun aMicAloneIsEnoughForAudio() {
        val clock = FakeClock()
        val capture = AudioCapture(FakeAudioPlatform(null, FakeSource(clock = clock), FakeEncoder(clock)), withMic = true, RecordingSink(), clock.now, clock.sleep)
        assertTrue(capture.start())
        capture.stop()
    }

    @Test fun withoutTheMicOptionTheMicIsNeverOpened() {
        val platform = FakeAudioPlatform(FakeSource(), FakeSource())
        val capture = AudioCapture(platform, withMic = false, RecordingSink(), sleepNs = { Thread.sleep(1) })
        assertTrue(capture.start())
        capture.stop()
        assertEquals(0, platform.micsOpened)
    }

    @Test fun aRunningSourceErrorStopsAudioAndLeavesTheSinkUntouched() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val loopback = FakeSource(events = events, name = "loopback and policy")
        val encoder = FakeEncoder(events = events)
        val sink = RecordingSink()
        val capture = AudioCapture(FakeAudioPlatform(loopback, null, encoder), withMic = false, sink, sleepNs = { Thread.sleep(1) })
        assertTrue(capture.start())
        loopback.error = IllegalStateException("record died")
        val deadline = System.currentTimeMillis() + 2_000
        while (events.size < 2 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(listOf("loopback and policy closed", "encoder closed"), events)
        assertTrue(sink.failures.isEmpty())
        capture.stop()
        assertEquals(1, encoder.closed)
    }

    @Test fun audioStopTwiceAndAfterAFailedStartIsHarmless() {
        val failed = AudioCapture(FakeAudioPlatform(null, null), withMic = false, RecordingSink())
        failed.start()
        failed.stop()
        failed.stop()
        val loopback = FakeSource()
        val encoder = FakeEncoder()
        val running = AudioCapture(FakeAudioPlatform(loopback, null, encoder), withMic = false, RecordingSink(), sleepNs = { Thread.sleep(1) })
        assertTrue(running.start())
        running.stop()
        running.stop()
        assertEquals(1, loopback.closed)
        assertEquals(1, encoder.closed)
    }

    private class FakeVideoPlatform(
        private val encoder: FakeEncoder?,
        private val mirrorWorks: Boolean = true,
        private val events: MutableList<String>? = null,
    ) : VideoPlatform<Unit> {
        var mirrors = 0

        override fun openEncoder(width: Int, height: Int, fps: Int, bitRate: Int): VideoEncoder<Unit>? =
            encoder?.let { e -> object : VideoEncoder<Unit>, Encoder by e { override val surface = Unit } }

        override fun mirror(surface: Unit, width: Int, height: Int): Mirror? {
            mirrors++
            return if (mirrorWorks) Mirror { events?.add("display destroyed") } else null
        }
    }

    private class FakeAudioPlatform(
        private val loopback: PcmSource?,
        private val mic: PcmSource?,
        private val encoder: Encoder? = FakeEncoder(),
    ) : AudioPlatform {
        var encodersOpened = 0
        var micsOpened = 0

        override fun openLoopback() = loopback

        override fun openMic() = mic.also { micsOpened++ }

        override fun openEncoder() = encoder.also { encodersOpened++ }
    }
}
