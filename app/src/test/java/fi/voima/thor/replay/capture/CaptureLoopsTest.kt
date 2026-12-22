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

    @Test fun aStaticStreamMakesZeroKeyframeRequestsWhileActiveNonKeyframesRequestEveryTwoSeconds() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val loop = DrainLoop(Track.VIDEO, encoder, RecordingSink(), clock.now, KeyframePacer())
        // Initial keyframe, then 4 s of complete silence -> 0 keyframe requests.
        encoder.outputs += buffer(0, 1_000L, key = true)
        loop.step()
        repeat(20) { loop.step() } // 200 ms per empty wait: 4 s
        assertEquals(0, encoder.keyframeRequests)

        // Now P-frames flow without a keyframe for 4 s -> 1 immediate request on resume after the 4 s pause + 2 more at 2 s and 4 s.
        for (i in 1..20) {
            encoder.outputs += buffer(i, (i + 1) * 200_000L, key = false)
            loop.step()
            loop.step() // 200 ms empty wait advances clock
        }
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

    @Test fun aStillOrOffScreenWithNoFramesForOverTenSecondsKeepsRunningAndResumes() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock) // No output during idle/screen-off; each wait advances fake clock by 100 ms.
        val sink = RecordingSink()
        val stopped = CountDownLatch(1)
        val capture = VideoCapture(FakeVideoPlatform(encoder), args, sink, onStop = { stopped.countDown() }, nowNs = clock.now)
        assertNull(capture.start())
        val deadline = System.currentTimeMillis() + 2_000
        while (clock.ns < 12_000_000_000L && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue("fake clock should have advanced past 12 s", clock.ns >= 12_000_000_000L)
        assertFalse(stopped.await(50, TimeUnit.MILLISECONDS))
        assertTrue(sink.failures.isEmpty())
        assertEquals("static/off screen must not wake codec with keyframe IPCs", 0, encoder.keyframeRequests)
        // Screen moves / wakes up again: a new keyframe flows to the sink.
        synchronized(encoder.outputs) { encoder.outputs += buffer(1, 13_000_000L, key = true) }
        val resumeDeadline = System.currentTimeMillis() + 2_000
        while (synchronized(sink) { sink.samples.isEmpty() } && System.currentTimeMillis() < resumeDeadline) Thread.sleep(5)
        assertEquals(listOf(13_000_000L), synchronized(sink) { sink.samples.map { it.ptsUs } })
        assertTrue(synchronized(sink) { sink.failures.isEmpty() })
        capture.stop()
    }

    @Test fun aKeyframeRequestErrorDuringActiveStreamStillStopsCapture() {
        val clock = FakeClock()
        val encoder = FakeEncoder(clock)
        val sink = RecordingSink()
        val stopped = CountDownLatch(1)
        val capture = VideoCapture(FakeVideoPlatform(encoder), args, sink, onStop = { stopped.countDown() }, nowNs = clock.now)
        encoder.throwOnKeyframe = IllegalStateException("codec died on setParameters")
        encoder.outputs += buffer(1, 100_000L, key = false)
        assertNull(capture.start())
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(CaptureFailure.ENCODER), synchronized(sink) { sink.failures.toList() })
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

    // Raw PCM audio feed & capture (deferred AAC encoding)

    @Test fun rawAudioFeedEmitsFormatOncePacksLittleEndianAndSkipsSilentTicks() {
        val clock = FakeClock()
        val sink = RecordingSink()
        val game = FakeSource().apply {
            chunks += shortArrayOf(0x0102, -2, 0x1234, Short.MAX_VALUE)
        }
        val feed = RawAudioFeed(game, null, sink, clock.now, clock.sleep)
        feed.step()
        // Empty reads AND all-zero digital silence chunks from REMOTE_SUBMIX emit 0 samples and 0 bytes.
        game.chunks += ShortArray(TICK_SAMPLES) // all zeros
        repeat(5) { feed.step() }
        assertEquals(1, sink.samples.size)

        // When audio resumes after 500 ms of silence, AudioClock re-anchors forward cleanly.
        game.chunks += shortArrayOf(42, -42)
        feed.step()

        assertEquals(
            listOf(Track.AUDIO to TrackFormat(TrackFormat.MIME_AUDIO_RAW, sampleRate = SAMPLE_RATE, channels = CHANNELS)),
            sink.formats,
        )
        assertEquals(2, sink.samples.size)
        val first = sink.samples[0]
        assertEquals(Track.AUDIO, first.track)
        assertTrue(first.key)
        assertEquals(
            listOf<Byte>(0x02, 0x01, 0xFE.toByte(), 0xFF.toByte(), 0x34, 0x12, 0xFF.toByte(), 0x7F),
            first.bytes,
        )
        val second = sink.samples[1]
        assertEquals(4, second.bytes.size)
        assertTrue("resumed audio PTS must jump past the 500 ms silent gap", second.ptsUs - first.ptsUs >= 500_000L)
    }

    @Test fun rawAudioFeedMixesGameAndMonoMic() {
        val clock = FakeClock()
        val sink = RecordingSink()
        val game = FakeSource().apply { chunks += ShortArray(TICK_SAMPLES) { 5 } }
        val mic = FakeSource(channels = 1, clock = clock).apply { chunks += ShortArray(TICK_FRAMES) { 10 } }
        val feed = RawAudioFeed(game, mic, sink, clock.now, { error("mic paces the loop") })
        feed.step()

        assertEquals(1, sink.formats.size)
        assertEquals(1, sink.samples.size)
        val bytes = sink.samples[0].bytes
        assertEquals(TICK_SAMPLES * 2, bytes.size)
        // Each stereo sample = 10 + 5 = 15 (0x0F, 0x00 in LE).
        for (i in 0 until TICK_SAMPLES) {
            assertEquals(15.toByte(), bytes[2 * i])
            assertEquals(0.toByte(), bytes[2 * i + 1])
        }
    }

    @Test fun rawPcmAudioCaptureNeverOpensEncoderAndStopsCleanlyOnSourceError() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val loopback = FakeSource(events = events, name = "loopback").apply { fill = 1 }
        val platform = FakeAudioPlatform(loopback, mic = null, encoder = null)
        val sink = RecordingSink()
        val capture = AudioCapture(platform, withMic = false, sink, sleepNs = { Thread.sleep(1) }, rawPcm = true)

        assertTrue(capture.start())
        assertEquals("rawPcm mode must never open an AAC encoder", 0, platform.encodersOpened)

        val sampleDeadline = System.currentTimeMillis() + 2_000
        while (synchronized(sink) { sink.samples.isEmpty() } && System.currentTimeMillis() < sampleDeadline) {
            Thread.sleep(5)
        }
        assertTrue(synchronized(sink) { sink.formats.singleOrNull()?.second?.isRawPcm == true })
        assertTrue(synchronized(sink) { sink.samples.isNotEmpty() })

        loopback.error = IllegalStateException("loopback died")
        val closeDeadline = System.currentTimeMillis() + 2_000
        while (events.isEmpty() && System.currentTimeMillis() < closeDeadline) Thread.sleep(5)
        assertEquals(listOf("loopback closed"), events)
        assertTrue(sink.failures.isEmpty())
        capture.stop()
        assertEquals(1, loopback.closed)
        assertEquals(0, platform.encodersOpened)
    }

    @Test fun rawAudioFeedBurstAfterSilenceDoesNotStampInThePast() {
        val loopback = FakeSource(channels = 2)
        val sink = RecordingSink()
        var nowNs = 0L
        val feed = RawAudioFeed(loopback, mic = null, sink = sink, nowNs = { nowNs }, sleepNs = { nowNs += it })

        // First tick at t=100ms: 100ms of real audio (drained).
        loopback.chunks.addLast(ShortArray(TICK_SAMPLES) { 1000 })
        feed.step()
        assertEquals(1, sink.samples.size)
        assertEquals(0L, sink.samples[0].ptsUs)

        // 10 seconds of empty loopback reads (silence).
        repeat(100) { feed.step() }
        assertEquals("silent ticks must not emit samples", 1, sink.samples.size)

        // Sound resumes with a full 2-tick burst (fills chunk.size, so readDrained == false).
        loopback.chunks.addLast(ShortArray(TickPacer.MAX_TAKE * TICK_SAMPLES) { 2000 })
        feed.step()
        assertEquals(2, sink.samples.size)
        assertTrue(
            "post-silence burst must stamp near 10s, not 0.1s (was ${sink.samples[1].ptsUs})",
            sink.samples[1].ptsUs >= 9_900_000L,
        )
    }

    @Test fun stopBeforeStartOpensNoVideoOrAudioResources() {
        val videoEnc = FakeEncoder()
        val videoPlatform = FakeVideoPlatform(videoEnc)
        val video = VideoCapture(videoPlatform, CaptureArgs("s", 1, 1280, 720, 60, 4_000_000, ReplayAudio.OFF), RecordingSink(), onStop = {})
        video.stop()
        assertEquals(fi.voima.thor.replay.CaptureFailure.ENCODER, video.start())
        assertEquals(0, videoPlatform.mirrors)
        assertEquals(0, videoEnc.closed)

        val loopback = FakeSource(channels = 2)
        val audioPlatform = FakeAudioPlatform(loopback, mic = null)
        val audio = AudioCapture(audioPlatform, withMic = false, sink = RecordingSink(), rawPcm = false)
        audio.stop()
        assertFalse(audio.start())
        assertEquals(0, audioPlatform.encodersOpened)
        assertEquals(0, audioPlatform.micsOpened)
    }

    @Test fun drainLoopPreservesPrimarySinkFailureWhenReleaseAlsoThrows() {
        val enc = object : FakeEncoder() {
            override fun release(index: Int) {
                super.release(index)
                throw IllegalStateException("secondary release failure")
            }
        }
        enc.outputs += buffer(index = 7, ptsUs = 1_000L, key = true)
        val sink = object : CaptureSink {
            override fun format(track: Track, format: TrackFormat) = Unit
            override fun sample(track: Track, key: Boolean, ptsUs: Long, bytes: ByteArray, length: Int) {
                throw java.io.IOException("primary sink failure")
            }
            override fun fail(reason: fi.voima.thor.replay.CaptureFailure) = Unit
        }
        val loop = DrainLoop(Track.VIDEO, enc, sink, FakeClock().now)
        val thrown = try {
            loop.step()
            null
        } catch (t: Throwable) {
            t
        }
        assertTrue("primary IOException must not be masked by release failure", thrown is java.io.IOException)
        assertEquals("primary sink failure", thrown?.message)
        assertEquals(1, thrown?.suppressed?.size)
        assertEquals("secondary release failure", thrown?.suppressed?.single()?.message)
        assertEquals(listOf(7), enc.released)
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
