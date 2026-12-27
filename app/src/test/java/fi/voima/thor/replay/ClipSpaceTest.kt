package fi.voima.thor.replay

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.timeToGoWrong
import fi.voima.thor.waitUntil
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A clip that can't fit isn't written at all, and copies left by a save that was cut off go at the next start. */
@RunWith(RobolectricTestRunner::class)
class ClipSpaceTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val sec = 1_000_000L

    @Before fun fresh() {
        ctx.getSharedPreferences("voima_replay", Context.MODE_PRIVATE).edit().clear().commit()
        ReplaySettings.resetForTest()
    }

    @After fun clean() = fresh()

    /** 10 s with 30 pictures a second of 1000 bytes, and raw sound when [withSound]. */
    private fun ring(withSound: Boolean = false) = SegmentRing.inMemory(60 * sec).apply {
        setFormat(Track.VIDEO, TrackFormat("video/avc", 1280, 720))
        if (withSound) setFormat(Track.AUDIO, TrackFormat("audio/raw", sampleRate = 48_000, channels = 2))
        for (i in 0..300) {
            val t = i * sec / 30
            append(Record.Sample(Track.VIDEO, t, i % 30 == 0, ByteArray(1000)))
            if (withSound) append(Record.Sample(Track.AUDIO, t, true, ByteArray(48_000 / 30 * 4)))
        }
    }

    @Test fun aClipThatCannotFitIsRefusedBeforeAnythingIsWritten() {
        val file = File.createTempFile("saved", ".mp4")
        var committed = false
        var aborted = false
        val output = CaptureOutput(
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE), "Clips", missing = false, lost = false,
            onCommit = { committed = true }, onAbort = { aborted = true },
        )
        val refused = assertThrows(IOException::class.java) { ClipWriter.save(ctx, ring().plan(30 * sec)!!, output, freeOn = { 40_960 }) }
        assertTrue("$refused", refused.message!!.endsWith("40960 are free"))
        assertTrue(aborted && !committed)
        file.delete()
    }

    @Test fun onlyAClipThatSurelyIsLargerThanTheFreeSpaceIsRefused() {
        val pictures = 301 * 1000L
        ClipWriter.requireSpace(ring().plan(30 * sec)!!, pictures + 10_000)
        assertThrows(IOException::class.java) { ClipWriter.requireSpace(ring().plan(30 * sec)!!, pictures - 1) }
        // Raw sound takes 1.9 MB of the buffer here and a tenth of that in the clip.
        ClipWriter.requireSpace(ring(withSound = true).plan(30 * sec)!!, pictures + 20_000)
        // A clip that is encoded again can become smaller than what is buffered.
        val mixed = ring().apply {
            beginSession()
            setFormat(Track.VIDEO, TrackFormat("video/avc", 1920, 1080))
            append(Record.Sample(Track.VIDEO, 11 * sec, true, ByteArray(1000)))
        }
        ClipWriter.requireSpace(mixed.plan(30 * sec)!!, 1)
    }

    @Test fun aStartRemovesLeftOverCopiesButNotTheOneBeingWritten() {
        val old = File(ctx.cacheDir, "clip123.mp4").apply { writeText("left over") }
        val other = File(ctx.cacheDir, "other.mp4").apply { writeText("x") }
        val writing = File(ctx.cacheDir, "clip456.mp4")
        val saving = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val replay = Replay.get(ctx)
        replay.recordIntoForTest(
            ring().apply {
                onFlushForTest = {
                    writing.writeText("being written")
                    saving.countDown()
                    goOn.await(20, TimeUnit.SECONDS)
                }
            },
        )
        replay.save(ClipLength.S30)
        assertTrue(saving.await(20, TimeUnit.SECONDS))
        replay.start()
        timeToGoWrong(200)
        assertTrue("the save still writes it", writing.exists())
        goOn.countDown()
        waitUntil("left-overs gone") { !old.exists() }
        assertTrue(other.exists())
    }
}
