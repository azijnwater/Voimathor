package fi.voima.thor.replay

import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.dual.ControllerShortcuts
import fi.voima.thor.waitUntil
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** What a player hears back from a save: an answer at the press, then the result once the clip is written. */
@RunWith(RobolectricTestRunner::class)
class ReplayFeedbackTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val sec = 1_000_000L

    @Before fun fresh() {
        ctx.getSharedPreferences("voima_replay", Context.MODE_PRIVATE).edit().clear().commit()
        ReplaySettings.resetForTest()
    }

    @After fun clean() = fresh()

    private fun bufferedRing(seconds: Int) = SegmentRing.inMemory(60 * sec).apply {
        setFormat(Track.VIDEO, TrackFormat("video/avc", 1280, 720))
        var t = 0L
        while (t < seconds * sec) {
            append(Record.Sample(Track.VIDEO, t, t % sec == 0L, ByteArray(100)))
            t += sec / 30
        }
    }

    @Test fun aSaveIsAnsweredBeforeTheClipIsWrittenThenReportsTheResult() = runBlocking {
        val replay = Replay.get(ctx)
        replay.recordIntoForTest(bufferedRing(40))
        val heard = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(30_000) { replay.messages.take(3).toList() } }

        replay.save(ClipLength.S30)
        replay.save(ClipLength.S30)

        val lines = heard.await()
        assertEquals("Saving last 30 s…", lines[0])
        assertEquals("Still saving the last clip.", lines[1])
        assertTrue("ends in the result: ${lines[2]}", lines[2] == "Saved last 30 s" || lines[2].startsWith("Couldn't save the clip"))
    }

    @Test fun flushFailureDuringSaveIsHandledOffMainThreadAndClearsSaving() = runBlocking {
        val replay = Replay.get(ctx)
        val ring = bufferedRing(40).apply {
            onFlushForTest = { throw java.io.IOException("ENOSPC") }
        }
        replay.recordIntoForTest(ring)
        val heard = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(30_000) { replay.messages.take(2).toList() } }

        // Must not throw synchronously on the caller/panel thread.
        replay.save(ClipLength.S30)

        val lines = heard.await()
        assertEquals("Saving last 30 s…", lines[0])
        assertEquals("Couldn't save the clip. Free up some space and try again.", lines[1])
        // The message goes out just before the status changes.
        waitUntil("saving to end") { !replay.status.value.saving }
    }

    @Test fun theSavingLineSaysHowMuchThereIsWhenLessWasBuffered() {
        assertEquals("Saving last 1 min…", Replay.savingMessage(60 * sec, ClipLength.M1))
        assertEquals("Saving last 12 s…", Replay.savingMessage(12 * sec, ClipLength.M1))
    }

    @Test fun theShortcutVibrationIsOnByDefaultAndStored() {
        val settings = ReplaySettings.get(ctx)
        assertTrue(settings.value.shortcutVibration)
        settings.update { it.copy(shortcutVibration = false) }
        ReplaySettings.resetForTest()
        assertFalse(ReplaySettings.get(ctx).value.shortcutVibration)
    }

    @Test fun theVibrationUsesTheUsageThatPlaysWithVibrateOff() {
        val vibrator = shadowOf(ctx.getSystemService(Vibrator::class.java))
        vibrator.setSupportedPrimitives(listOf(VibrationEffect.Composition.PRIMITIVE_CLICK))
        ControllerShortcuts.vibrate(ctx)
        val attrs = vibrator.vibrationAttributesFromLastVibration as VibrationAttributes
        assertEquals(VibrationAttributes.USAGE_ACCESSIBILITY, attrs.usage)
    }

    @Test fun cleanStaleDiskRingsPreservesExcludedActiveRingDirectory() {
        val base = java.io.File(ctx.cacheDir, "replay-clean-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val stale = java.io.File(base, "ring-stale").apply { mkdirs() }
            java.io.File(stale, "seg-0.bin").writeBytes(byteArrayOf(1, 2, 3))
            val active = java.io.File(base, "ring-active").apply { mkdirs() }
            val activeSeg = java.io.File(active, "seg-0.bin").apply { writeBytes(byteArrayOf(4, 5, 6)) }

            Replay.cleanStaleDiskRings(base, exclude = active)

            assertFalse("stale ring directory should be deleted", stale.exists())
            assertTrue("active ring directory must be preserved", active.exists())
            assertTrue("active segment must be preserved", activeSeg.exists())
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun throwingOnClipSavedHookDoesNotFailClipSave() {
        val prev = Replay.onClipSaved
        try {
            var invoked = false
            Replay.onClipSaved = {
                invoked = true
                throw IllegalStateException("lights hook failed")
            }
            Replay.notifyClipSaved(ctx)
            assertTrue(invoked)
        } finally {
            Replay.onClipSaved = prev
        }
    }
}
