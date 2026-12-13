package fi.voima.thor.replay.capture

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The microphone opener, with records whose startRecording() returns normally whether or not they start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AndroidAudioTest {
    private class ScriptedRecord(mask: Int, private val starts: Boolean) :
        AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT, 38_400) {
        val mono = mask == AudioFormat.CHANNEL_IN_MONO
        var released = false
        private var recording = false

        override fun getState() = STATE_INITIALIZED

        override fun startRecording() {
            recording = starts
        }

        override fun getRecordingState() = if (recording) RECORDSTATE_RECORDING else RECORDSTATE_STOPPED

        override fun release() {
            released = true
            super.release()
        }
    }

    private val made = mutableListOf<ScriptedRecord>()

    private fun platform(stereoStarts: Boolean, monoStarts: Boolean) = AndroidAudioPlatform(null) { mask, _ ->
        ScriptedRecord(mask, if (mask == AudioFormat.CHANNEL_IN_MONO) monoStarts else stereoStarts).also { made += it }
    }

    @Test fun aStereoMicThatSilentlyFailsToStartFallsBackToMono() {
        val mic = platform(stereoStarts = false, monoStarts = true).openMic()
        assertEquals(1, mic?.channels)
        assertTrue(made.single { !it.mono }.released)
        mic?.close()
    }

    @Test fun aMicThatNeverStartsIsReleasedAndGivesNone() {
        assertNull(platform(stereoStarts = false, monoStarts = false).openMic())
        assertEquals(2, made.size)
        assertTrue(made.all { it.released })
    }
}
