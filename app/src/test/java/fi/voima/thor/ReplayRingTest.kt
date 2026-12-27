package fi.voima.thor

import fi.voima.thor.replay.ClipPlan
import fi.voima.thor.replay.Record
import fi.voima.thor.replay.RecordCodec
import fi.voima.thor.replay.SegmentRing
import fi.voima.thor.replay.Track
import fi.voima.thor.replay.TrackFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The replay buffer as a save sees it: what a clip contains, where it starts, and how much disk it keeps. */
class ReplayRingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sec = 1_000_000L

    /** A 30 fps stream with a keyframe every second and 20 ms audio packets, from [fromUs] for [durationUs]. */
    private fun SegmentRing.feed(fromUs: Long, durationUs: Long, keyEveryUs: Long = sec) {
        val frame = sec / 30
        val events = buildList {
            var t = fromUs
            while (t < fromUs + durationUs) { add(Record.Sample(Track.VIDEO, t, (t - fromUs) % keyEveryUs < frame, ByteArray(100))); t += frame }
            t = fromUs
            while (t < fromUs + durationUs) { add(Record.Sample(Track.AUDIO, t, false, ByteArray(10))); t += 20_000 }
        }.sortedBy { it.ptsUs }
        events.forEach(::append)
    }

    private fun ring(windowUs: Long) = SegmentRing(tmp.newFolder(), windowUs).apply {
        setFormat(Track.VIDEO, TrackFormat("video/avc", 1280, 720))
        setFormat(Track.AUDIO, TrackFormat("audio/mp4a-latm", sampleRate = 48_000, channels = 2))
    }

    private fun ClipPlan.samples() = buildList { forEachSample { add(it) } }

    @Test fun clipStartsOnKeyframeAndCoversTheAskedLength() {
        val r = ring(60 * sec)
        r.feed(100 * sec, 90 * sec)
        val plan = r.plan(30 * sec)!!
        val samples = plan.samples()
        val first = samples.first()
        assertEquals(Track.VIDEO, first.track)
        assertTrue("starts on a keyframe", first.key)
        assertTrue("at least 30 s: ${plan.durationUs}", plan.durationUs >= 30 * sec)
        assertTrue("at most one keyframe interval more: ${plan.durationUs}", plan.durationUs < 31 * sec)
        assertEquals(plan.endUs, samples.maxOf { it.ptsUs })
        assertTrue("no audio from before the first frame", samples.none { it.ptsUs < plan.startUs })
        assertTrue("audio included", samples.any { it.track == Track.AUDIO })
        r.release(plan)
    }

    @Test fun shorterBufferThanAskedGivesEverythingFromTheFirstKeyframe() {
        val r = ring(60 * sec)
        r.feed(0, 12 * sec)
        val plan = r.plan(60 * sec)!!
        assertEquals(0L, plan.startUs)
        assertTrue(plan.durationUs in 11 * sec..12 * sec)
        r.release(plan)
    }

    @Test fun soundThatArrivesAfterThePictureIsKeptWhereASegmentEnds() {
        val r = ring(60 * sec)
        val lateUs = 100_000L
        val video = (0 until 25 * 30).map { Record.Sample(Track.VIDEO, it * sec / 30, it % 30 == 0, ByteArray(100)) }
        val audio = (0 until 25 * 50).map { Record.Sample(Track.AUDIO, it * 20_000L, false, ByteArray(10)) }
        (video + audio).sortedBy { if (it.track == Track.AUDIO) it.ptsUs + lateUs else it.ptsUs }.forEach(r::append)

        val whole = r.plan(60 * sec)!!
        assertEquals(audio.map { it.ptsUs }, whole.samples().filter { it.track == Track.AUDIO }.map { it.ptsUs }.takeLast(audio.size))
        r.release(whole)
        // A clip that starts at a segment's first keyframe still has no sound from before it.
        val short = r.plan(4 * sec)!!
        assertTrue(short.samples().none { it.ptsUs < short.startUs })
        r.release(short)
    }

    @Test fun nothingBeforeTheFirstKeyframe() {
        val r = ring(60 * sec)
        // Joins a stream mid-GOP: the first keyframe comes 500 ms in.
        r.append(Record.Sample(Track.VIDEO, 0, false, ByteArray(10)))
        r.append(Record.Sample(Track.AUDIO, 10_000, false, ByteArray(10)))
        assertNull(r.plan(30 * sec))
        r.append(Record.Sample(Track.VIDEO, 500_000, true, ByteArray(10)))
        val plan = r.plan(30 * sec)!!
        assertEquals(listOf(500_000L), plan.samples().map { it.ptsUs })
    }

    @Test fun diskStaysBoundedByWindowPlusOneSegment() {
        val dir = tmp.newFolder()
        val r = SegmentRing(dir, windowUs = 60 * sec, segmentUs = 10 * sec).apply { setFormat(Track.VIDEO, TrackFormat("video/avc", 2, 2)) }
        r.feed(0, 10 * 60 * sec)
        assertTrue("still reaches the whole window: ${r.bufferedUs}", r.bufferedUs >= 60 * sec)
        assertTrue("keeps under window + segment: ${r.bufferedUs}", r.bufferedUs < 71 * sec)
        assertTrue("old segment files deleted: ${dir.list()!!.size}", dir.list()!!.size <= 8)
        // A 60 s clip from 10 minutes of recording is exactly the last minute.
        val plan = r.plan(60 * sec)!!
        assertTrue(plan.startUs >= 9 * 60 * sec - sec)
        r.release(plan)
    }

    @Test fun aSaveInProgressKeepsItsFilesWhileRecordingGoesOn() {
        val dir = tmp.newFolder()
        val r = SegmentRing(dir, windowUs = 30 * sec, segmentUs = 5 * sec).apply { setFormat(Track.VIDEO, TrackFormat("video/avc", 2, 2)) }
        r.feed(0, 40 * sec)
        val plan = r.plan(30 * sec)!!
        val expected = plan.samples().size
        // Recording continues long enough to prune every segment the plan names.
        r.feed(40 * sec, 120 * sec)
        assertTrue(plan.pieces.all { it.file!!.exists() })
        assertEquals(expected, plan.samples().size)
        r.release(plan)
        assertTrue("pruned files go once released", plan.pieces.none { it.file!!.exists() })
    }

    @Test fun closeDeletesTheBuffer() {
        val dir = tmp.newFolder()
        val r = SegmentRing(dir, 30 * sec).apply { setFormat(Track.VIDEO, TrackFormat("video/avc", 2, 2)) }
        r.feed(0, 20 * sec)
        assertTrue(dir.list()!!.isNotEmpty())
        r.close()
        assertEquals(0, dir.list()!!.size)
        assertNull(r.plan(10 * sec))
    }

    @Test fun cutStartPicksTheLatestKeyframeThatStillCoversTheClip() {
        val keys = listOf(0L, 1, 2, 3, 4, 5).map { it * sec }
        assertEquals(2 * sec, SegmentRing.cutStart(keys, newestUs = 5 * sec + 500_000, clipUs = 3 * sec))
        assertEquals(0L, SegmentRing.cutStart(keys, newestUs = 5 * sec, clipUs = 60 * sec))
        assertNull(SegmentRing.cutStart(emptyList(), 5 * sec, sec))
    }

    @Test fun diskBudgetCountsWindowSpareSegmentAndTheSavedClip() {
        // 5 minutes at 8 Mbit/s: 300 MB buffer + 10 MB spare segment + 300 MB clip.
        assertEquals(610_000_000L, SegmentRing.diskBudgetBytes(300 * sec, 8_000_000, 10 * sec))
    }

    @Test fun recordsRoundTrip() {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        val fmt = TrackFormat("video/avc", 1920, 1080, csd = listOf(byteArrayOf(0, 0, 1, 0x67), byteArrayOf(0, 0, 1, 0x68)))
        RecordCodec.write(out, Record.Format(Track.VIDEO, fmt))
        val sample = Record.Sample(Track.AUDIO, 123_456_789L, true, byteArrayOf(9, 8, 7))
        val beforeSample = bytes.size()
        RecordCodec.write(out, sample)
        assertEquals(RecordCodec.sampleSize(sample), (bytes.size() - beforeSample).toLong())
        RecordCodec.write(out, Record.Failed(fi.voima.thor.replay.CaptureFailure.ENCODER))
        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        val f = RecordCodec.read(input) as Record.Format
        assertEquals(1920, f.format.width)
        assertEquals(listOf(0x67, 0x68), f.format.csd.map { it[3].toInt() })
        val s = RecordCodec.read(input) as Record.Sample
        assertEquals(123_456_789L, s.ptsUs)
        assertTrue(s.key)
        assertEquals(listOf<Byte>(9, 8, 7), s.data.toList())
        assertEquals(fi.voima.thor.replay.CaptureFailure.ENCODER, (RecordCodec.read(input) as Record.Failed).reason)
        assertNull(RecordCodec.read(input))
        assertNotNull(f)
    }

    @Test fun recordCodecRejectsInvalidEnumOrdinalsAsEof() {
        val scratch = RecordCodec.SampleScratch()
        val badSample = ByteArray(RecordCodec.HEADER_SIZE).apply {
            this[0] = RecordCodec.SAMPLE.toByte()
            this[1] = 99
        }
        val badFailure = byteArrayOf(RecordCodec.FAILED.toByte(), 99)

        assertThrowsEof { RecordCodec.read(DataInputStream(ByteArrayInputStream(badSample))) }
        assertThrowsEof {
            RecordCodec.readInto(DataInputStream(ByteArrayInputStream(badSample)), scratch, onSample = { _, _, _, _, _ -> }, onFormat = { _, _ -> }, onFailed = {})
        }
        assertThrowsEof { RecordCodec.read(DataInputStream(ByteArrayInputStream(badFailure))) }
        assertThrowsEof {
            RecordCodec.readInto(DataInputStream(ByteArrayInputStream(badFailure)), scratch, onSample = { _, _, _, _, _ -> }, onFormat = { _, _ -> }, onFailed = {})
        }
    }

    private fun assertThrowsEof(block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected EOFException")
        } catch (_: java.io.EOFException) {
            // expected
        }
    }
}

/** What the panel tile says and what a save confirms, from the replay's state alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReplayTileTextTest {
    private val prefs = fi.voima.thor.replay.ReplayPrefs(enabled = true, length = fi.voima.thor.replay.ClipLength.M1)

    @Test fun tileFollowsTheState() {
        fun look(s: fi.voima.thor.replay.ReplayState, saving: Boolean = false) =
            fi.voima.thor.replay.ReplayTileLook.of(fi.voima.thor.replay.ReplayStatus(s, saving), prefs)
        assertEquals(fi.voima.thor.replay.ReplayTileLook("Instant Replay", false), look(fi.voima.thor.replay.ReplayState.Off))
        assertEquals(fi.voima.thor.replay.ReplayTileLook("Save 1 min", true), look(fi.voima.thor.replay.ReplayState.Recording))
        assertEquals(fi.voima.thor.replay.ReplayTileLook("Saving…", true), look(fi.voima.thor.replay.ReplayState.Recording, saving = true))
        assertEquals(fi.voima.thor.replay.ReplayTileLook("Replay error", false), look(fi.voima.thor.replay.ReplayState.Failed(fi.voima.thor.replay.ReplayProblem.Stopped)))
    }

    @Test fun saveChoicesStopAtTheKeptLength() {
        val rec = fi.voima.thor.replay.ReplayStatus(fi.voima.thor.replay.ReplayState.Recording)
        assertEquals(listOf(fi.voima.thor.replay.ClipLength.S30, fi.voima.thor.replay.ClipLength.M1), fi.voima.thor.replay.ReplayTileLook.saveChoices(rec, prefs))
        assertEquals(emptyList<fi.voima.thor.replay.ClipLength>(), fi.voima.thor.replay.ReplayTileLook.saveChoices(fi.voima.thor.replay.ReplayStatus(), prefs))
    }

    @Test fun savedMessageNamesTheLengthOrWhatThereWas() {
        val sec = 1_000_000L
        assertEquals("Saved last 1 min", fi.voima.thor.replay.Replay.savedMessage(60 * sec + 400_000, fi.voima.thor.replay.ClipLength.M1))
        assertEquals("Saved last 42 s", fi.voima.thor.replay.Replay.savedMessage(42 * sec, fi.voima.thor.replay.ClipLength.M1))
        assertEquals("Saved last 2 min 5 s", fi.voima.thor.replay.Replay.savedMessage(125 * sec, fi.voima.thor.replay.ClipLength.M5))
        fun saved(withoutSound: Boolean, insteadIn: String?) =
            fi.voima.thor.replay.Replay.savedMessage(60 * sec, fi.voima.thor.replay.ClipLength.M1, withoutSound, insteadIn)
        assertEquals("Saved last 1 min (without sound)", saved(true, null))
        assertEquals("Saved last 1 min. Your clip folder isn't available, so it went to Movies", saved(false, "Movies"))
        assertEquals("Saved last 1 min (without sound). Your clip folder isn't available, so it went to Movies", saved(true, "Movies"))
    }
}

class ReplayTilePlacementTest {
    @Test fun replayGoesRightAfterScreenshotOnce() {
        val order = listOf("performance_mode", "screenshot", "plugin:fi.voima.thor:sleep", "theme_mode", "instant_replay")
        assertEquals(listOf("performance_mode", "screenshot", "instant_replay", "plugin:fi.voima.thor:sleep", "theme_mode"),
            fi.voima.thor.dual.Assistant.replayNextToScreenshot(order))
        assertEquals(listOf("wifi", "instant_replay"), fi.voima.thor.dual.Assistant.replayNextToScreenshot(listOf("wifi")))
    }
}
