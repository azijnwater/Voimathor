package fi.voima.thor.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeamlessReplayTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sec = 1_000_000L
    private val fmt720 = TrackFormat("video/avc", 1280, 720, csd = listOf(byteArrayOf(0, 0, 1, 0x67, 1), byteArrayOf(0, 0, 1, 0x68, 1)))
    private val fmt1080 = TrackFormat("video/avc", 1920, 1080, csd = listOf(byteArrayOf(0, 0, 1, 0x67, 2), byteArrayOf(0, 0, 1, 0x68, 2)))
    private val fmtAac = TrackFormat("audio/mp4a-latm", sampleRate = 48_000, channels = 2, csd = listOf(byteArrayOf(0x11, 0x90.toByte())))

    private fun SegmentRing.feed(
        fromUs: Long,
        durationUs: Long,
        withAudio: Boolean = true,
        keyEveryUs: Long = sec,
    ) {
        val frame = sec / 30
        val events = buildList {
            var t = fromUs
            while (t < fromUs + durationUs) {
                add(Record.Sample(Track.VIDEO, t, (t - fromUs) % keyEveryUs < frame, ByteArray(64)))
                t += frame
            }
            if (withAudio) {
                t = fromUs
                while (t < fromUs + durationUs) {
                    add(Record.Sample(Track.AUDIO, t, false, ByteArray(16)))
                    t += 21_333
                }
            }
        }.sortedBy { it.ptsUs }
        events.forEach(::append)
    }

    @Test
    fun `ring preserves buffer and bridges timestamps monotonically across resolution change`() {
        val dir = tmp.newFolder()
        val ring = SegmentRing(dir, windowUs = 30 * sec, segmentUs = 10 * sec)

        // Session 1: 15 s of 720p60 + Game audio.
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtAac)
        ring.feed(fromUs = 100 * sec, durationUs = 15 * sec, withAudio = true)

        // User switches to 1080p60 + Game audio; capture restarts after a 1.5 s gap.
        ring.beginSession()
        ring.setFormat(Track.VIDEO, fmt1080)
        ring.setFormat(Track.AUDIO, fmtAac)
        // Pre-keyframe samples from the new session must be dropped cleanly.
        ring.append(Record.Sample(Track.AUDIO, 116 * sec, false, ByteArray(8)))
        ring.append(Record.Sample(Track.VIDEO, 116 * sec + 10_000, false, ByteArray(32)))
        // Now 15 s of 1080p60 starting 1.5 s after session 1 ended.
        ring.feed(fromUs = 116 * sec + 500_000, durationUs = 15 * sec, withAudio = true)

        val plan = ring.plan(30 * sec)
        assertNotNull(plan)
        plan!!
        assertTrue("expected ~30 s total buffered across both sessions: ${plan.durationUs}", plan.durationUs >= 29 * sec)
        assertTrue("mixed 720p -> 1080p requires video transcode", plan.needsVideoTranscode)
        assertFalse("both sessions had matching AAC audio", plan.needsAudioSilenceFill)
        assertFalse("mixed video is not fast path", plan.isFastPath)
        assertEquals("target video format should be latest (1080p)", fmt1080, plan.formats[Track.VIDEO])
        assertEquals(fmtAac, plan.formats[Track.AUDIO])

        // Verify monotonic video & audio timestamps with no 1.5 s restart freeze.
        var prevVideo = -1L
        var maxVideoGap = 0L
        plan.forEachSample { s ->
            if (s.track == Track.VIDEO) {
                if (prevVideo >= 0) {
                    assertTrue("video PTS must be monotonic: $prevVideo -> ${s.ptsUs}", s.ptsUs > prevVideo)
                    maxVideoGap = maxOf(maxVideoGap, s.ptsUs - prevVideo)
                }
                prevVideo = s.ptsUs
            }
        }
        assertTrue("restart gap should be bridged (<= 100 ms), was $maxVideoGap us", maxVideoGap <= 100_000L)

        // Verify monotonic segment filenames (seg-0.bin, seg-1.bin, seg-2.bin, ...).
        val names = plan.pieces.map { it.file!!.name }
        assertEquals(names.distinct(), names)
        assertTrue(names.size >= 3)

        ring.release(plan)
    }

    @Test
    fun `switching Game to Game plus Mic stays on zero-re-encode fast path`() {
        val ring = SegmentRing(tmp.newFolder(), windowUs = 30 * sec, segmentUs = 10 * sec)

        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtAac)
        ring.feed(fromUs = 10 * sec, durationUs = 15 * sec, withAudio = true)

        // Switch audio source (GAME -> GAME_AND_MIC): identical 720p video & 48kHz stereo AAC.
        ring.beginSession()
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtAac)
        ring.feed(fromUs = 27 * sec, durationUs = 15 * sec, withAudio = true)

        val plan = ring.plan(30 * sec)!!
        assertTrue("identical formats across audio source change should take fast path", plan.isFastPath)
        assertFalse(plan.needsVideoTranscode)
        assertFalse(plan.needsAudioSilenceFill)
        assertTrue(plan.durationUs >= 29 * sec)
        ring.release(plan)
    }

    @Test
    fun `switching audio Off to Game triggers silence fill without video transcode`() {
        val ring = SegmentRing(tmp.newFolder(), windowUs = 30 * sec, segmentUs = 10 * sec)

        // Session 1: 720p60 with audio OFF.
        ring.setFormat(Track.VIDEO, fmt720)
        ring.feed(fromUs = 0L, durationUs = 15 * sec, withAudio = false)

        // Session 2: 720p60 with audio GAME.
        ring.beginSession()
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtAac)
        ring.feed(fromUs = 16 * sec, durationUs = 15 * sec, withAudio = true)

        val plan = ring.plan(30 * sec)!!
        assertFalse("same 720p video needs no transcode", plan.needsVideoTranscode)
        assertTrue("OFF -> GAME needs audio silence fill", plan.needsAudioSilenceFill)
        assertFalse(plan.isFastPath)
        assertEquals(fmtAac, plan.formats[Track.AUDIO])
        ring.release(plan)
    }

    @Test
    fun `switching audio Game to Off triggers trailing silence fill and drops audio once Game ages out`() {
        val ring = SegmentRing(tmp.newFolder(), windowUs = 30 * sec, segmentUs = 10 * sec)

        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtAac)
        ring.feed(fromUs = 0L, durationUs = 15 * sec, withAudio = true)

        ring.beginSession()
        ring.setFormat(Track.VIDEO, fmt720)
        ring.feed(fromUs = 16 * sec, durationUs = 15 * sec, withAudio = false)

        val mixedPlan = ring.plan(30 * sec)!!
        assertFalse(mixedPlan.needsVideoTranscode)
        assertTrue(mixedPlan.needsAudioSilenceFill)
        assertNotNull(mixedPlan.formats[Track.AUDIO])
        ring.release(mixedPlan)

        // Feed 35 more seconds of video-only so the audio-bearing segment ages out of the 30 s clip.
        ring.feed(fromUs = 31 * sec, durationUs = 35 * sec, withAudio = false)
        val videoOnlyPlan = ring.plan(30 * sec)!!
        assertNull("audio track should be omitted once no audio remains in clip window", videoOnlyPlan.formats[Track.AUDIO])
        assertTrue("pure video-only clip returns to fast path", videoOnlyPlan.isFastPath)
        ring.release(videoOnlyPlan)
    }

    @Test
    fun `changing clip length preserves buffer without restarting capture`() {
        val base = ReplayPrefs(enabled = true, length = ClipLength.S30, quality = ReplayQuality.P720_60, audio = ReplayAudio.GAME)
        assertTrue(base.sameCaptureAs(base.copy(length = ClipLength.M1)))
        assertFalse(base.sameCaptureAs(base.copy(quality = ReplayQuality.P1080_60)))
        assertFalse(base.sameCaptureAs(base.copy(audio = ReplayAudio.OFF)))

        val ring = SegmentRing(tmp.newFolder(), windowUs = 60 * sec, segmentUs = 10 * sec)
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtAac)
        ring.feed(fromUs = 0L, durationUs = 65 * sec, withAudio = true)
        assertTrue(ring.bufferedUs >= 60 * sec)

        // Shortening window prunes excess segments while keeping >= 30 s.
        ring.setWindowUs(30 * sec)
        assertTrue(ring.bufferedUs >= 30 * sec)
        assertTrue(ring.bufferedUs < 45 * sec)
    }

    @Test
    fun `active save is never interrupted by setting changes or pruning`() {
        val ring = SegmentRing(tmp.newFolder(), windowUs = 20 * sec, segmentUs = 5 * sec)
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtAac)
        ring.feed(fromUs = 0L, durationUs = 25 * sec, withAudio = true)

        // Start a save (pins the current 720p segments).
        val activeSave = ring.plan(20 * sec)!!
        val expectedSamples = buildList { activeSave.forEachSample { add(it) } }.size

        // Mid-save: switch to 1080p, shorten window, and record enough to prune every old segment.
        ring.beginSession()
        ring.setFormat(Track.VIDEO, fmt1080)
        ring.setWindowUs(10 * sec)
        ring.feed(fromUs = 30 * sec, durationUs = 40 * sec, withAudio = false)

        // The in-progress save's files must still exist and read identically.
        assertTrue(activeSave.pieces.all { it.file!!.exists() })
        val actualSamples = buildList { activeSave.forEachSample { add(it) } }.size
        assertEquals(expectedSamples, actualSamples)

        // Once released, pruned files are deleted cleanly.
        ring.release(activeSave)
        assertTrue(activeSave.pieces.none { it.file!!.exists() })
    }

    @Test
    fun `second disk ring does not overwrite or delete files of an in-progress save`() {
        val baseDir = tmp.newFolder("replay-base")
        val ring1Dir = Replay.newDiskRingDir(baseDir)
        val ring1 = SegmentRing(ring1Dir, windowUs = 20 * sec, segmentUs = 5 * sec, deleteDirOnClose = true)
        ring1.setFormat(Track.VIDEO, fmt720)
        ring1.feed(fromUs = 0L, durationUs = 12 * sec, withAudio = false)

        val activeSave = ring1.plan(10 * sec)!!
        val expectedSamples = buildList { activeSave.forEachSample { add(it) } }.size

        // Top screen turns off while save is in progress, then back on -> new disk ring.
        ring1.close()
        val ring2Dir = Replay.newDiskRingDir(baseDir)
        val ring2 = SegmentRing(ring2Dir, windowUs = 20 * sec, segmentUs = 5 * sec, deleteDirOnClose = true)
        ring2.setFormat(Track.VIDEO, fmt1080)
        ring2.feed(fromUs = 0L, durationUs = 12 * sec, withAudio = false)

        // Old save still reads all its original samples untouched.
        assertTrue(activeSave.pieces.all { it.file!!.exists() })
        val actualSamples = buildList { activeSave.forEachSample { add(it) } }.size
        assertEquals(expectedSamples, actualSamples)

        // Releasing the old save removes only ring1's directory, leaving ring2 intact.
        ring1.release(activeSave)
        assertFalse(ring1Dir.exists())
        val plan2 = ring2.plan(10 * sec)!!
        assertTrue(plan2.pieces.all { it.file!!.exists() })
        assertTrue(buildList { plan2.forEachSample { add(it) } }.isNotEmpty())
        ring2.release(plan2)
        ring2.close()
        assertFalse(ring2Dir.exists())
    }

    @Test
    fun `computeSessionOffset bridges non-monotonic and large gaps while preserving small gaps`() {
        assertEquals(0L, SegmentRing.computeSessionOffset(Long.MIN_VALUE, 500_000L))
        // Small natural gap (100 ms) -> preserved verbatim (offset 0).
        assertEquals(0L, SegmentRing.computeSessionOffset(1_000_000L, 1_100_000L))
        // Large restart gap (1.5 s) -> bridged to BRIDGE_GAP_US.
        val largeOffset = SegmentRing.computeSessionOffset(1_000_000L, 2_500_000L)
        assertEquals(1_000_000L + SegmentRing.BRIDGE_GAP_US, 2_500_000L + largeOffset)
        // Non-monotonic restart (clock reset to 0) -> bridged to BRIDGE_GAP_US.
        val resetOffset = SegmentRing.computeSessionOffset(10_000_000L, 0L)
        assertEquals(10_000_000L + SegmentRing.BRIDGE_GAP_US, 0L + resetOffset)
    }

    @Test
    fun `AudioGapFiller synthesizes leading, interior, and trailing silence monotonically`() {
        val silent = AudioGapFiller.FALLBACK_STEREO_SILENT_AAC
        val real = byteArrayOf(1, 2, 3, 4)
        val emitted = mutableListOf<Pair<Long, Boolean>>() // ptsUs to isSilent

        val filler = AudioGapFiller(
            sampleRate = 48_000,
            durationUs = 3 * sec,
            silentFrame = silent,
        ) { pts, data ->
            emitted += pts to (data === silent)
        }

        // Real audio only in [1.0s .. 1.5s] and [2.0s .. 2.2s] -> leading, interior, and trailing gaps!
        var t = 1 * sec
        while (t <= 1_500_000L) {
            filler.onRealSample(t, real)
            t += 21_333L
        }
        t = 2 * sec
        while (t <= 2_200_000L) {
            filler.onRealSample(t, real)
            t += 21_333L
        }
        filler.finish()

        assertTrue("should emit leading silent frames", emitted.first().second)
        assertEquals(0L, emitted.first().first)
        assertTrue("should emit trailing silent frames", emitted.last().second)
        assertTrue("should reach close to clip end", emitted.last().first >= 2_950_000L)
        assertTrue("should include real audio samples", emitted.any { !it.second })

        // Strictly monotonic timestamps and no gap > 45 ms across the entire clip.
        for (i in 1 until emitted.size) {
            val dt = emitted[i].first - emitted[i - 1].first
            assertTrue("non-monotonic audio at $i: ${emitted[i - 1].first} -> ${emitted[i].first}", dt > 0L)
            assertTrue("audio gap too large at $i: $dt us", dt <= 45_000L)
        }
    }
}
