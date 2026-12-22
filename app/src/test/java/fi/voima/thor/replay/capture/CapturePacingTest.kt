package fi.voima.thor.replay.capture

import fi.voima.thor.replay.TrackFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure pieces of the capture: audio stamps, PCM mixing, tick and keyframe pacing, and which output is sent. */
class CapturePacingTest {
    private val tickUs = 100_000L

    @Test fun audioStampsFollowASteadyCountEvenWhenTheClockJitters() {
        val clock = AudioClock(SAMPLE_RATE)
        val jitter = longArrayOf(0, 3_000, -2_000, 7_000, 1_000)
        val stamps = (1..5).map { i -> clock.stamp(TICK_FRAMES, i * tickUs + jitter[i - 1], drained = true) }
        assertEquals(List(4) { tickUs }, stamps.zipWithNext { a, b -> b - a })
    }

    @Test fun lostSoundReAnchorsToTheClockOnADrainedRead() {
        val clock = AudioClock(SAMPLE_RATE)
        clock.stamp(TICK_FRAMES, tickUs, drained = true)
        clock.stamp(TICK_FRAMES, 2 * tickUs, drained = true)
        val afterLoss = clock.stamp(TICK_FRAMES, 5 * tickUs, drained = true) // 200 ms later than the count expects
        assertEquals(4 * tickUs, afterLoss)
    }

    @Test fun aReadWithSoundLeftBehindItKeepsTheCount() {
        val clock = AudioClock(SAMPLE_RATE)
        clock.stamp(TICK_FRAMES, tickUs, drained = true)
        assertEquals(tickUs, clock.stamp(TICK_FRAMES, 5 * tickUs, drained = false))
    }

    @Test fun fullBufferBurstAfterIdleSilenceReAnchorsForward() {
        val clock = AudioClock(SAMPLE_RATE)
        assertEquals(0L, clock.stamp(TICK_FRAMES, tickUs, drained = true))
        clock.noteIdle()
        // 10 s later, a full 2-tick burst arrives (drained = false). Must stamp near 10 s, not 0.1 s.
        val afterSilence = clock.stamp(2 * TICK_FRAMES, 10_200_000L, drained = false)
        assertEquals(10_000_000L, afterSilence)
    }

    @Test fun briefIdlePollDoesNotJitterOrMoveBackwards() {
        val clock = AudioClock(SAMPLE_RATE)
        assertEquals(0L, clock.stamp(TICK_FRAMES, tickUs, drained = true))
        clock.noteIdle()
        // Brief 50 ms empty poll (< maxDriftUs): keeps steady frame count without jumping.
        assertEquals(tickUs, clock.stamp(TICK_FRAMES, 2 * tickUs + 50_000L, drained = false))
    }

    @Test fun aSmallWobbleDoesNotReAnchor() {
        val clock = AudioClock(SAMPLE_RATE)
        clock.stamp(TICK_FRAMES, tickUs, drained = true)
        assertEquals(tickUs, clock.stamp(TICK_FRAMES, 2 * tickUs + 50_000, drained = true))
    }

    @Test fun stampsNeverGoBackwards() {
        val clock = AudioClock(SAMPLE_RATE)
        // Far more sound than time, so the count runs ahead of the clock and must not be pulled back.
        val stamps = (1..6).map { clock.stamp(2 * TICK_FRAMES, tickUs, drained = true) }
        stamps.zipWithNext { a, b -> assertTrue("$a then $b", b > a) }
    }

    @Test fun mixingSumsAndClampsAtBothEnds() {
        val dst = shortArrayOf(100, 30_000, -30_000, 0)
        val n = Pcm.mixInto(dst, 4, shortArrayOf(23, 10_000, -10_000, -5), 4)
        assertEquals(4, n)
        assertArrayEquals(shortArrayOf(123, Short.MAX_VALUE, Short.MIN_VALUE, -5), dst)
    }

    @Test fun aShortLoopbackReadLeavesTheMicTailAlone() {
        val mic = ShortArray(6) { 10 }
        val n = Pcm.mixInto(mic, 6, shortArrayOf(1, 2), 2)
        assertEquals(6, n)
        assertArrayEquals(shortArrayOf(11, 12, 10, 10, 10, 10), mic)
    }

    @Test fun aLongerLoopbackReadIsKeptPastTheMic() {
        val dst = ShortArray(4)
        dst[0] = 5
        dst[1] = 5
        assertEquals(4, Pcm.mixInto(dst, 2, shortArrayOf(1, 1, 7, 8), 4))
        assertArrayEquals(shortArrayOf(6, 6, 7, 8), dst)
    }

    @Test fun widenDuplicatesEachMonoSample() {
        val stereo = ShortArray(6)
        Pcm.widen(shortArrayOf(1, -2, 3), 3, stereo)
        assertArrayEquals(shortArrayOf(1, 1, -2, -2, 3, 3), stereo)
    }

    @Test fun packLittleEndianWritesLowByteFirst() {
        val src = shortArrayOf(0x0102, -1, Short.MIN_VALUE, Short.MAX_VALUE)
        val dst = ByteArray(8)
        val len = Pcm.packLittleEndian(src, src.size, dst)
        assertEquals(8, len)
        assertArrayEquals(
            byteArrayOf(
                0x02, 0x01, // 0x0102
                0xFF.toByte(), 0xFF.toByte(), // -1
                0x00, 0x80.toByte(), // -32768
                0xFF.toByte(), 0x7F, // 32767
            ),
            dst,
        )
    }

    @Test fun onTimeTicksWakeEachTick() {
        val pacer = TickPacer(TICK_NS)
        var now = 0L
        repeat(5) {
            val delay = pacer.delayNs(now)
            assertEquals(TICK_NS, delay)
            now += delay
            pacer.wake(now)
        }
    }

    @Test fun oneLateTickMovesTheScheduleOnTwoTicks() {
        val pacer = TickPacer(TICK_NS)
        val first = pacer.delayNs(0)
        pacer.wake(first + TICK_NS)
        assertEquals(TICK_NS, pacer.delayNs(first + TICK_NS))
    }

    @Test fun fiveTicksBehindRestartsFromNow() {
        val pacer = TickPacer(TICK_NS)
        val first = pacer.delayNs(0)
        val now = first + 5 * TICK_NS
        pacer.wake(now)
        assertEquals(TICK_NS, pacer.delayNs(now))
    }

    @Test fun aStallWatchTripsOnlyAfterItsLimitWithoutOutput() {
        val watch = StallWatch(3 * 1_000_000_000L)
        assertFalse(watch.stalled(0))
        watch.output(1_000_000_000L)
        assertFalse(watch.stalled(4_000_000_000L))
        assertTrue(watch.stalled(4_000_000_001L))
    }

    @Test fun aStaticStreamWithNoNewFramesMakesZeroKeyframeRequests() {
        val pacer = KeyframePacer()
        pacer.keyframeOut(0L)
        val asks = (1..500).count { pacer.shouldRequest(it * 10_000_000L) } // 5 s static
        assertEquals(0, asks)
    }

    @Test fun aMovingStreamWithoutKeyframesGetsARequestEveryTwoSeconds() {
        val pacer = KeyframePacer()
        pacer.keyframeOut(0L)
        var asks = 0
        for (i in 1..600) { // 6 s in 10 ms steps
            val now = i * 10_000_000L
            if (i % 10 == 0) pacer.nonKeyframeOut(now) // 10 fps P-frames
            if (pacer.shouldRequest(now)) asks++
        }
        assertEquals(3, asks)
    }

    @Test fun keyframesArrivingOnTheirOwnNeedNoRequest() {
        val pacer = KeyframePacer()
        var asks = 0
        for (i in 0..300) {
            val now = i * 10_000_000L
            if (i % 50 == 0) pacer.keyframeOut(now) else pacer.nonKeyframeOut(now)
            if (pacer.shouldRequest(now)) asks++
        }
        assertEquals(0, asks)
    }

    @Test fun formatsPassButConfigEmptyAndStaleBuffersDoNot() {
        val filter = OutputFilter()
        assertTrue(filter.admit(EncoderOutput.Format(TrackFormat("video/avc", 2, 2))))
        assertFalse(filter.admit(buffer(0, 10, config = true)))
        assertFalse(filter.admit(buffer(1, 10, size = 0)))
        assertTrue(filter.admit(buffer(2, 10)))
        assertFalse(filter.admit(buffer(3, 10)))
        assertFalse(filter.admit(buffer(4, 9)))
        assertTrue(filter.admit(buffer(5, 11)))
    }

    @Test fun eachTrackKeepsItsOwnLastTime() {
        val video = OutputFilter()
        val audio = OutputFilter()
        assertTrue(video.admit(buffer(0, 1_000)))
        assertTrue(audio.admit(buffer(0, 500)))
        assertTrue(video.admit(buffer(1, 1_001)))
    }
}
