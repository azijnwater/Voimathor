package fi.voima.thor.panel.root

import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ManualScreenRecorderStopTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aRecordingIsBusyUntilItsFileIsFinished() {
        val phase = RecorderPhase()
        val first = phase.begin()!!
        assertTrue(phase.recording(first) && phase.busy)

        assertTrue("the automatic stop ends it", phase.end(first))
        assertFalse("a stop by the player finds it ended", phase.end())
        assertFalse(phase.recording(first))
        assertTrue("the file has no index yet", phase.busy && phase.finishing(first))
        assertNull("no second recording over the first one's threads", phase.begin())

        phase.finished()
        assertFalse(phase.busy)
        assertNotNull(phase.begin())
    }

    /** The first recording's automatic stop, its picture thread and its sound thread can all still be on their way. */
    @Test fun whatIsLeftOfARecordingDoesNotTouchTheNextOne() {
        val phase = RecorderPhase()
        val first = phase.begin()!!
        phase.end(first)
        phase.finished()
        val second = phase.begin()!!

        assertFalse("its automatic stop has nothing left to do", phase.finishing(first))
        assertFalse("its threads end", phase.recording(first))
        assertFalse("its samples stay out of the new file", phase.current(first))
        assertFalse("its errors end nothing", phase.end(first))
        assertTrue(phase.recording(second))

        assertTrue("the player's stop ends the one that runs", phase.end())
        assertTrue(phase.finishing(second) && phase.current(second))
    }

    @Test fun aFrameThatCouldNotBeWrittenIsNoPicture() {
        val gate = MuxerStartGate()
        gate.reset(expectAudio = false)
        gate.onVideoFormat { 0 }
        assertTrue(runCatching { gate.write(isVideo = true, ptsUs = 5) { throw IllegalStateException("disk full") } }.isFailure)
        assertFalse(gate.hasPicture)

        val written = mutableListOf<Int>()
        gate.write(isVideo = true, ptsUs = 5) { written += it }
        gate.write(isVideo = true, ptsUs = 5) { written += it }
        gate.write(isVideo = false, ptsUs = 9) { written += it }
        assertEquals("one frame, no repeated time and no sound without a track", listOf(0), written)
        assertTrue(gate.hasPicture)

        gate.reset(expectAudio = false)
        assertFalse("the next recording starts empty", gate.hasPicture)
    }

    /** The file is kept either way; only one that does not play is worth a message. */
    @Test fun aFileThatCouldNotBeFinishedIsReportedUnlessItPlays() {
        val after = ManualScreenRecorder.Companion::reasonAfterFinish
        assertEquals("user", after("user", false) { error("a clean stop doesn't open the file") })
        assertEquals("user", after("user", true) { true })
        assertEquals(ManualScreenRecorder.REASON_UNFINISHED, after("user", true) { false })
        assertEquals(ManualScreenRecorder.REASON_UNFINISHED, after("user", true) { error("extractor unavailable") })
    }

    /** No display can be mirrored here, so the start fails after the file is open. */
    @Test fun aStartThatFailsLeavesNoFileAndCanBeTriedAgain() {
        ShadowStatFs.registerStats(folder.root, 1_000_000, 900_000, 900_000)
        val file = File(folder.root, "Voimathor_1.mp4")
        val recorder = ManualScreenRecorder { ApplicationProvider.getApplicationContext() }

        repeat(2) {
            assertFalse(recorder.start(ScreenRecordState.RECORD_TARGET_TOP, false, false, 60, file.path))
            assertFalse(recorder.isRecording)
            // Windows can't delete it: Robolectric's muxer keeps the file open.
            if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) assertFalse("an empty video stays behind", file.exists())
            assertEquals(null, recorder.getState().outputPath)
        }
    }
}
