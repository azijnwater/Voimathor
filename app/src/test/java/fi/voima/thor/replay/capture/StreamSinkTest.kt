package fi.voima.thor.replay.capture

import fi.voima.thor.replay.CaptureFailure
import fi.voima.thor.replay.Record
import fi.voima.thor.replay.RecordCodec
import fi.voima.thor.replay.StreamSink
import fi.voima.thor.replay.Track
import fi.voima.thor.replay.TrackFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream

/** What the capture writes through [StreamSink] is what the app reads back. */
class StreamSinkTest {
    @Test fun formatsSamplesAndFailuresReadBackAsTheSameRecords() {
        val bytes = ByteArrayOutputStream()
        val sink: CaptureSink = StreamSink(bytes) {}
        val aac = TrackFormat("audio/mp4a-latm", sampleRate = 48_000, channels = 2, csd = listOf(byteArrayOf(0x11, 0x90.toByte())))
        sink.format(Track.AUDIO, aac)
        sink.sample(Track.VIDEO, true, 1_000, byteArrayOf(1, 2, 3, 9, 9), 3)
        sink.sample(Track.AUDIO, true, 1_500, byteArrayOf(4), 1)
        sink.fail(CaptureFailure.ENCODER)

        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        val format = RecordCodec.read(input) as Record.Format
        assertEquals(Track.AUDIO, format.track)
        assertEquals("audio/mp4a-latm", format.format.mime)
        assertEquals(48_000, format.format.sampleRate)
        assertEquals(2, format.format.channels)
        assertArrayEquals(aac.csd[0], format.format.csd.single())
        val video = RecordCodec.read(input) as Record.Sample
        assertEquals(listOf(Track.VIDEO, 1_000L, true), listOf(video.track, video.ptsUs, video.key))
        assertArrayEquals(byteArrayOf(1, 2, 3), video.data)
        val audio = RecordCodec.read(input) as Record.Sample
        assertEquals(listOf(Track.AUDIO, 1_500L), listOf(audio.track, audio.ptsUs))
        assertArrayEquals(byteArrayOf(4), audio.data)
        assertEquals(CaptureFailure.ENCODER, (RecordCodec.read(input) as Record.Failed).reason)
        assertNull(RecordCodec.read(input))
    }

    @Test fun audioOnlyStillScreenFlushesWithinThreeChunks() {
        var flushes = 0
        val bytes = object : ByteArrayOutputStream() {
            override fun flush() {
                super.flush()
                flushes++
            }
        }
        var nowNs = 1_000_000_000L
        val sink = StreamSink(bytes, onBroken = {}, nowNs = { nowNs })
        val pcm = ByteArray(1024)
        sink.sample(Track.AUDIO, true, 100_000L, pcm, pcm.size)
        nowNs += 100_000_000L
        sink.sample(Track.AUDIO, true, 200_000L, pcm, pcm.size)
        nowNs += 160_000_000L
        sink.sample(Track.AUDIO, true, 300_000L, pcm, pcm.size)
        assertEquals("still-screen audio must flush by the 3rd chunk (>250ms)", 1, flushes)
        assertEquals(3 * RecordCodec.sampleSize(pcm.size).toInt(), bytes.size())
    }
}
