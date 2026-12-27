package fi.voima.thor.replay

import fi.voima.thor.BrokenAacEncoder
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [BrokenAacEncoder::class])
class PcmToAacEncoderTest {
    private val pcm = TrackFormat(TrackFormat.MIME_AUDIO_RAW, sampleRate = 48_000, channels = 2)

    @After fun reset() = BrokenAacEncoder.reset()

    private fun encodeOneSecond(): EncodedAacTrack? {
        val ring = SegmentRing.inMemory(windowUs = 10_000_000L, segmentUs = 5_000_000L)
        ring.setFormat(Track.VIDEO, TrackFormat("video/avc", 1280, 720, csd = listOf(byteArrayOf(0, 0, 1, 0x67, 1))))
        ring.setFormat(Track.AUDIO, pcm)
        for (i in 0 until 10) {
            ring.append(Record.Sample(Track.VIDEO, i * 100_000L, i == 0, ByteArray(200)))
            ring.append(Record.Sample(Track.AUDIO, i * 100_000L, true, ByteArray(64)))
        }
        // Every look at the clock is one of the encoder's waits of 10 ms.
        var now = 0L
        return PcmToAacEncoder.encode(ring.plan(5_000_000L)!!, pcm, NoProgressDeadline(nowMs = { now += 10; now }))
    }

    @Test fun aWorkingEncoderGivesASound() {
        assertTrue(encodeOneSecond()!!.count > 0)
        assertEquals(1, BrokenAacEncoder.released)
    }

    /** A sound without its end would be saved as if it were whole. An error saves the clip without sound and says so. */
    @Test fun anEncoderThatHangsAtTheEndIsAnError() {
        BrokenAacEncoder.hangsAtTheEnd = true
        assertThrows(IOException::class.java) { encodeOneSecond() }
        assertEquals("and it is released", 1, BrokenAacEncoder.released)
    }
}
