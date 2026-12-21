package fi.voima.thor.panel.root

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
