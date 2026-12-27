package fi.voima.thor.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A still screen sends no frames, and the game's music goes on. */
class StillScreenSoundTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sec = 1_000_000L
    /** 48 kHz stereo, a tenth of a second at a time, as the capture sends it. */
    private val chunk = ByteArray(19_200)
    private val perMinute = 60 * 192_000L

    private fun SegmentRing.formats() = apply {
        setFormat(Track.VIDEO, TrackFormat("video/avc", 1280, 720))
        setFormat(Track.AUDIO, TrackFormat(TrackFormat.MIME_AUDIO_RAW, sampleRate = 48_000, channels = 2))
    }

    /** 30 fps with sound. After a pause the first frames build on the ones before it, until the keyframe that was asked for. */
    private fun SegmentRing.play(fromSec: Long, toSec: Long, firstKeyAt: Int = 0) {
        for (i in 0 until (toSec - fromSec).toInt() * 30) {
            val at = fromSec * sec + i * sec / 30
            appendRaw(Track.VIDEO, at, i % 60 == firstKeyAt, ByteArray(200), 200)
            if (i % 3 == 0) appendRaw(Track.AUDIO, at + 1, true, chunk, chunk.size)
        }
    }

    private fun SegmentRing.still(fromSec: Long, toSec: Long, each: () -> Unit = {}) {
        for (i in 0 until (toSec - fromSec) * 10) {
            appendRaw(Track.AUDIO, fromSec * sec + i * sec / 10 + 1, true, chunk, chunk.size)
            each()
        }
    }

    private fun times(plan: ClipPlan, track: Track) = buildList {
        plan.forEachSampleRaw(trackFilter = track) { _, ptsUs, _, _, _ -> add(ptsUs) }
    }

    private fun anHourOfSound(ring: SegmentRing) {
        ring.formats().play(0, 20)
        var most = 0L
        ring.still(20, 3_620) { most = maxOf(most, ring.bytesBuffered) }

        // Without a limit this is 690 MB, more than the app may have.
        assertTrue("${most / 1_000_000} MB", most < 2 * perMinute)

        val plan = ring.plan(60 * sec)!!
        assertEquals("the last picture is there", 0L, plan.startUs % (2 * sec))
        assertTrue(times(plan, Track.VIDEO).last() > 19 * sec)
        val lastMinute = times(plan, Track.AUDIO).filter { it > 3_560 * sec }
        assertEquals("all sound of the last minute", 600, lastMinute.size)
        ring.release(plan)
    }

    @Test fun anHourOfSoundOverAStillScreenFitsInMemory() = anHourOfSound(SegmentRing.inMemory(windowUs = 60 * sec))

    @Test fun anHourOfSoundOverAStillScreenFitsOnDisk() {
        val dir = tmp.newFolder()
        val ring = SegmentRing(dir, windowUs = 60 * sec)
        anHourOfSound(ring)
        assertTrue("${dir.listFiles()!!.size} files", dir.listFiles()!!.size < 12)
        ring.close()
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun theFramesAfterTheStillScreenKeepWhatTheyBuildOn() {
        val ring = SegmentRing.inMemory(windowUs = 60 * sec).formats()
        ring.play(0, 20)
        ring.still(20, 620)
        ring.play(620, 621, firstKeyAt = 59)

        val plan = ring.plan(60 * sec)!!
        val video = times(plan, Track.VIDEO)
        assertEquals("in order", video.sorted().distinct(), video)
        assertEquals("every frame since the keyframe", 30 + (20 * sec - plan.startUs) * 30 / sec, video.size.toLong())
        val sound = times(plan, Track.AUDIO)
        assertEquals("in order", sound.sorted().distinct(), sound)
        ring.release(plan)

        // With a new keyframe far enough back, the buffer is as long as ever.
        ring.play(621, 700)
        assertTrue("${ring.bufferedUs / sec} s", ring.bufferedUs in 60 * sec..75 * sec)
        assertTrue(ring.bytesBuffered < 2 * perMinute)
    }

    @Test fun eachDecoderStartsOnAKeyframeWhenTheQualityChangedBeforeTheStillScreen() {
        val ring = SegmentRing.inMemory(windowUs = 60 * sec).formats()
        ring.play(0, 15)
        ring.beginSession()
        ring.setFormat(Track.VIDEO, TrackFormat("video/avc", 1920, 1080))
        ring.setFormat(Track.AUDIO, TrackFormat(TrackFormat.MIME_AUDIO_RAW, sampleRate = 48_000, channels = 2))
        ring.play(15, 20)
        ring.still(20, 35)
        ring.play(35, 37, firstKeyAt = 59)

        val plan = ring.plan(60 * sec)!!
        assertTrue(plan.needsVideoTranscode)
        val runs = plan.videoRuns
        assertEquals("every piece once, in order", plan.pieces, runs.flatten())
        for (run in runs) {
            val keys = buildList {
                for (piece in run) {
                    assertTrue(piece.videoFormat.videoMatches(run.first().videoFormat))
                    piece.forEachSampleRaw(plan.startUs, plan.endUs, RecordCodec.SampleScratch(), Track.VIDEO) { _, _, key, _, _ -> add(key) }
                }
            }
            assertEquals("starts on a keyframe", true, keys.firstOrNull())
        }
        assertEquals("one decoder for each quality", listOf(1280, 1920), runs.map { it.first().videoFormat.width })
        ring.release(plan)
    }

    @Test fun aSaveKeepsTheSoundItReadsWhileOlderSoundGoes() {
        val ring = SegmentRing.inMemory(windowUs = 60 * sec).formats()
        ring.play(0, 20)
        ring.still(20, 120)
        val plan = ring.plan(60 * sec)!!
        val before = times(plan, Track.AUDIO)

        ring.still(120, 400)

        assertEquals(before, times(plan, Track.AUDIO))
        ring.release(plan)
        assertTrue(ring.bytesBuffered < 2 * perMinute)
    }
}
