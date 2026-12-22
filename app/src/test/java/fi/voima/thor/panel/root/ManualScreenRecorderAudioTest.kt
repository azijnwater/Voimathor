package fi.voima.thor.panel.root

import fi.voima.thor.replay.capture.AudioFeed
import fi.voima.thor.replay.capture.CHANNELS
import fi.voima.thor.replay.capture.Encoder
import fi.voima.thor.replay.capture.EncoderOutput
import fi.voima.thor.replay.capture.PcmSource
import fi.voima.thor.replay.capture.SAMPLE_RATE
import org.junit.Assert.assertTrue
import org.junit.Test

/** A recording runs for minutes on a background thread that wakes late, so small losses must not add up. */
class ManualScreenRecorderAudioTest {
    private var nowNs = 1_000_000_000L

    /** Sound that keeps arriving at 48 kHz into the recorder's 500 ms buffer, whether or not it is read. */
    private inner class Playing : PcmSource {
        override val channels = CHANNELS
        private var arrivedAt = nowNs
        private var buffered = 0.0
        var lostFrames = 0.0

        override fun readNow(dst: ShortArray, max: Int): Int {
            buffered += (nowNs - arrivedAt) * SAMPLE_RATE / 1e9
            arrivedAt = nowNs
            val room = SAMPLE_RATE / 2.0
            if (buffered > room) { lostFrames += buffered - room; buffered = room }
            val frames = minOf(buffered.toInt(), max / CHANNELS)
            buffered -= frames
            return frames * CHANNELS
        }

        override fun readBlocking(dst: ShortArray, count: Int) = error("no microphone here")
        override fun close() = Unit
    }

    private class Stamps : Encoder {
        var endUs = 0L
        override fun dequeueOutput(timeoutUs: Long): EncoderOutput = EncoderOutput.None
        override fun release(index: Int) = Unit
        override fun requestKeyframe() = Unit
        override fun dequeueInput(timeoutUs: Long) = 0
        override fun queueInput(index: Int, pcm: ShortArray, samples: Int, ptsUs: Long) {
            endUs = ptsUs + samples / CHANNELS * 1_000_000L / SAMPLE_RATE
        }
        override fun close() = Unit
    }

    @Test fun tenMinutesOfLateWakesKeepTheSoundWithThePicture() {
        for (lateMs in listOf(1L, 5L, 40L)) {
            val game = Playing()
            val encoder = Stamps()
            val feed = AudioFeed(game, null, encoder, { nowNs }, { nowNs += it + lateMs * 1_000_000 })
            val end = nowNs + 600_000_000_000L
            while (nowNs < end) feed.step()

            val behindMs = nowNs / 1_000_000 - encoder.endUs / 1_000
            assertTrue("$lateMs ms late each time: the sound ends $behindMs ms off", behindMs in -100..150)
            assertTrue("$lateMs ms late each time: ${game.lostFrames} frames lost", game.lostFrames < 1.0)
        }
    }
}
