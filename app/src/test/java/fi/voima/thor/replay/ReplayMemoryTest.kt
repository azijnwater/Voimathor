package fi.voima.thor.replay

import org.junit.Assert.assertTrue
import org.junit.Test

/** What the buffer in memory holds at 720p60 with sound: the clip length, and little more. */
class ReplayMemoryTest {
    private val sec = 1_000_000L
    private val prefs = ReplayPrefs(quality = ReplayQuality.P720_60, audio = ReplayAudio.GAME)
    private val bytesPerSecond = prefs.bitsPerSecond / 8
    private val frame = ByteArray(prefs.quality.bitRate / 8 / 60)
    /** A tenth of a second of 48 kHz stereo, as the capture sends it. */
    private val chunk = ByteArray(19_200)

    private fun ring(windowSec: Long) = SegmentRing.inMemory(windowUs = windowSec * sec).apply {
        setFormat(Track.VIDEO, TrackFormat("video/avc", 1280, 720))
        setFormat(Track.AUDIO, TrackFormat(TrackFormat.MIME_AUDIO_RAW, sampleRate = 48_000, channels = 2))
    }

    private fun SegmentRing.play(fromSec: Int, toSec: Int, each: () -> Unit = {}) {
        for (i in fromSec * 60 until toSec * 60) {
            val at = i * sec / 60
            appendRaw(Track.VIDEO, at, i % 120 == 0, frame, frame.size)
            if (i % 6 == 0) appendRaw(Track.AUDIO, at + 1, true, chunk, chunk.size)
            each()
        }
    }

    private val SegmentRing.pooledBytes get() = pooledSlabCount.toLong() * SlabBuffer.SLAB_SIZE

    @Test fun aMinuteOfReplayHoldsLittleMoreThanAMinute() {
        val ring = ring(60)
        var most = 0L
        ring.play(0, 150) { most = maxOf(most, ring.bytesBuffered + ring.pooledBytes) }

        assertTrue("a minute is ${60 * bytesPerSecond / 1000} KB, held ${most / 1000} KB", most <= 66 * bytesPerSecond)
        val plan = ring.plan(60 * sec)!!
        assertTrue("${plan.durationUs} us", plan.durationUs >= 60 * sec)
        ring.release(plan)
        ring.close()
    }

    @Test fun aShorterClipLengthGivesItsMemoryBack() {
        val ring = ring(60)
        ring.play(0, 90)

        ring.setWindowUs(30 * sec)

        assertTrue("kept ${ring.pooledBytes / 1000} KB for later", ring.pooledBytes <= 11 * bytesPerSecond)
        val plan = ring.plan(30 * sec)!!
        assertTrue("${plan.durationUs} us", plan.durationUs >= 29 * sec)
        ring.release(plan)
        ring.close()
    }
}
