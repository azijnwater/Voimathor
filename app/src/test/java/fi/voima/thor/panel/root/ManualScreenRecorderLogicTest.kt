package fi.voima.thor.panel.root

import android.media.MediaCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualScreenRecorderLogicTest {

    @Test
    fun muxerStartsWithVideoOnlyWhenAudioFailsBeforeFormat() {
        val gate = MuxerStartGate()
        gate.reset(expectAudio = true)

        // Video format arrives first; muxer waits for audio.
        assertFalse(gate.onVideoFormat { 0 })
        assertFalse(gate.started)

        // Audio loop fails before producing a format -> muxer starts immediately with video only.
        assertTrue(gate.onAudioUnavailable())
        assertTrue(gate.started)
        assertEquals(0, gate.videoTrackIndex)
        assertEquals(-1, gate.audioTrackIndex)
    }

    @Test
    fun muxerStartsWhenVideoArrivesAfterAudioAlreadyFailed() {
        val gate = MuxerStartGate()
        gate.reset(expectAudio = true)

        // Audio fails before video format arrives -> not ready yet.
        assertFalse(gate.onAudioUnavailable())
        assertFalse(gate.started)

        // Video format arrives -> muxer starts immediately.
        assertTrue(gate.onVideoFormat { 0 })
        assertTrue(gate.started)
    }

    @Test
    fun muxerWaitsForBothTracksWhenAudioSucceeds() {
        val gate = MuxerStartGate()
        gate.reset(expectAudio = true)

        assertFalse(gate.onVideoFormat { 0 })
        assertFalse(gate.started)
        assertTrue(gate.onAudioFormat { 1 })
        assertTrue(gate.started)
        // Subsequent audio failure is a no-op once started.
        assertFalse(gate.onAudioUnavailable())
    }

    /** Encoded frames build on the key frame, and a still screen gives no other frame. */
    @Test
    fun framesFromBeforeTheSoundIsReadyAreWritten() {
        val gate = MuxerStartGate()
        gate.reset(expectAudio = true)
        gate.onVideoFormat { 0 }
        gate.hold(HeldFrame(byteArrayOf(1), ptsUs = 10, flags = MediaCodec.BUFFER_FLAG_KEY_FRAME))
        gate.hold(HeldFrame(byteArrayOf(2), ptsUs = 20, flags = 0))
        gate.onAudioFormat { 1 }

        val written = mutableListOf<Pair<Int, Long>>()
        gate.writeHeld { track, frame -> written += track to frame.ptsUs }

        assertEquals(listOf(0 to 10L, 0 to 20L), written)
        assertTrue(gate.hasPicture)
        gate.writeHeld { _, _ -> error("written twice") }
    }

    @Test
    fun aNewKeyFrameReplacesTheFramesHeldBeforeIt() {
        val gate = MuxerStartGate()
        gate.reset(expectAudio = true)
        gate.onVideoFormat { 0 }
        gate.hold(HeldFrame(byteArrayOf(1), ptsUs = 10, flags = MediaCodec.BUFFER_FLAG_KEY_FRAME))
        gate.hold(HeldFrame(byteArrayOf(2), ptsUs = 20, flags = 0))
        gate.hold(HeldFrame(byteArrayOf(3), ptsUs = 30, flags = MediaCodec.BUFFER_FLAG_KEY_FRAME))
        gate.onAudioUnavailable()

        val written = mutableListOf<Long>()
        gate.writeHeld { _, frame -> written += frame.ptsUs }

        assertEquals(listOf(30L), written)
    }

    @Test
    fun dualFrameGateReturnsZeroWhenStaticAndCoalescesDirtyDisplays() {
        val gate = DualFrameGate()
        assertEquals(0, gate.awaitDirty(1L))

        gate.markTopDirty()
        assertEquals(DualFrameGate.TOP, gate.awaitDirty(1L))
        assertEquals(0, gate.awaitDirty(1L))

        gate.markTopDirty()
        gate.markBottomDirty()
        assertEquals(DualFrameGate.TOP or DualFrameGate.BOTTOM, gate.awaitDirty(1L))
        assertEquals(0, gate.awaitDirty(1L))
    }
}
