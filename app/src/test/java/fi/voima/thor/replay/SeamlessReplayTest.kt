package fi.voima.thor.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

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

    @Test
    fun `pre-roll audio from new session after quality change cannot invert audio PTS or poison new segment`() {
        val ring = SegmentRing.inMemory(windowUs = 30 * sec, segmentUs = 10 * sec)
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtAac)
        ring.append(Record.Sample(Track.VIDEO, 0L, key = true, ByteArray(64)))
        ring.append(Record.Sample(Track.AUDIO, 500_000L, key = false, ByteArray(16)))
        ring.append(Record.Sample(Track.AUDIO, 9_950_000L, key = false, ByteArray(16)))
        ring.append(Record.Sample(Track.VIDEO, 10_000_000L, key = false, ByteArray(64)))

        // Quality change restarts capture after a 2 s gap.
        ring.beginSession()
        ring.setFormat(Track.VIDEO, fmt1080)
        ring.setFormat(Track.AUDIO, fmtAac)
        // Session 2 video keyframe arrives at 12.0s (bridged to 10.033333s).
        ring.append(Record.Sample(Track.VIDEO, 12_000_000L, key = true, ByteArray(64)))
        // Audio thread delivers a 100 ms pre-roll chunk stamped 11.9s (adjusted 9.933333s < 9.95s and < seg2.startUs).
        ring.append(Record.Sample(Track.AUDIO, 11_900_000L, key = false, ByteArray(16)))
        // Normal audio chunk at 12.05s (adjusted 10.083333s).
        ring.append(Record.Sample(Track.AUDIO, 12_050_000L, key = false, ByteArray(16)))

        val fullPlan = ring.plan(30 * sec)!!
        val audioPts = mutableListOf<Long>()
        val videoPts = mutableListOf<Long>()
        fullPlan.forEachSample { s ->
            if (s.track == Track.AUDIO) audioPts += s.ptsUs else videoPts += s.ptsUs
        }
        for (i in 1 until audioPts.size) {
            assertTrue("audio PTS must stay strictly monotonic: ${audioPts[i - 1]} -> ${audioPts[i]}", audioPts[i] > audioPts[i - 1])
        }
        assertEquals(3, audioPts.size)
        assertEquals(3, videoPts.size)
        ring.release(fullPlan)
    }

    @Test
    fun `interrupted disk write abandons failed stream so earlier footage stays readable and next keyframe recovers`() {
        val dir = tmp.newFolder()
        var failAfterBytes = Long.MAX_VALUE
        val ring = SegmentRing(
            dir = dir,
            windowUs = 30 * sec,
            segmentUs = 10 * sec,
            openSegmentStream = { file ->
                val raw = java.io.FileOutputStream(file)
                object : java.io.FilterOutputStream(raw) {
                    private var written = 0L
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (written + len > failAfterBytes) {
                            val partial = (failAfterBytes - written).toInt().coerceAtLeast(0)
                            if (partial > 0) {
                                out.write(b, off, partial)
                                written += partial
                            }
                            throw java.io.IOException("simulated ENOSPC")
                        }
                        out.write(b, off, len)
                        written += len
                    }
                }
            },
        )
        ring.setFormat(Track.VIDEO, fmt720)
        // A failed first keyframe has no usable data and must not leave a file for each retry.
        failAfterBytes = 50L
        val firstWrite = runCatching { ring.append(Record.Sample(Track.VIDEO, 0L, key = true, ByteArray(400_000))) }
        assertTrue(firstWrite.exceptionOrNull() is java.io.IOException)
        assertTrue(dir.listFiles()!!.isEmpty())
        assertNull(ring.plan(30 * sec))

        failAfterBytes = Long.MAX_VALUE
        // Write two healthy video samples and flush to disk.
        ring.append(Record.Sample(Track.VIDEO, 0L, key = true, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, 33_333L, key = false, ByteArray(100)))
        ring.flush()

        // Next huge write exceeds BufferedOutputStream (256 KiB) and fails mid-sample with IOException.
        failAfterBytes = 300_000L
        var failed = false
        try {
            ring.append(Record.Sample(Track.VIDEO, 66_666L, key = true, ByteArray(400_000)))
        } catch (_: java.io.IOException) {
            failed = true
        }
        assertTrue("expected simulated IOException", failed)

        // Space freed: non-keyframe is ignored while awaiting fresh segment; next keyframe opens a clean new segment.
        failAfterBytes = Long.MAX_VALUE
        ring.append(Record.Sample(Track.VIDEO, 100_000L, key = false, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, 133_333L, key = true, ByteArray(100)))

        val plan = ring.plan(30 * sec)!!
        val samples = buildList { plan.forEachSample { add(it) } }
        assertEquals("two pre-failure samples plus recovered keyframe must read cleanly", 3, samples.size)
        assertEquals(listOf(0L, 33_333L, 133_333L), samples.map { it.ptsUs })
        ring.release(plan)
    }

    @Test
    fun `clip writer rejects format-only muxer with zero video samples`() {
        var threwFormatOnly = false
        try {
            ClipWriter.requireVideoWritten(muxerStarted = true, videoSamples = 0)
        } catch (_: java.io.IOException) {
            threwFormatOnly = true
        }
        assertTrue("muxerStarted=true with 0 video samples must fail", threwFormatOnly)

        var threwUnstarted = false
        try {
            ClipWriter.requireVideoWritten(muxerStarted = false, videoSamples = 0)
        } catch (_: java.io.IOException) {
            threwUnstarted = true
        }
        assertTrue("muxerStarted=false with 0 video samples must fail", threwUnstarted)

        // Valid clip with at least one video sample succeeds.
        ClipWriter.requireVideoWritten(muxerStarted = true, videoSamples = 1)
    }

    @Test
    fun `rapid toggles and overlapping saves reclaim slabs and delete disk ring directory on final release`() {
        // 1. In-memory rapid quality/window toggles + overlapping save plans must bound slab allocations and reclaim pool.
        val memRing = SegmentRing.inMemory(windowUs = 10 * sec, segmentUs = 2 * sec)
        val formats = listOf(fmt720, fmt1080)
        var pts = 0L
        val payload = ByteArray(16_384)
        val plans = mutableListOf<ClipPlan>()
        for (cycle in 0 until 12) {
            if (cycle > 0) memRing.beginSession()
            memRing.setFormat(Track.VIDEO, formats[cycle % formats.size])
            memRing.setWindowUs(if (cycle % 2 == 0) 6 * sec else 10 * sec)
            for (f in 0 until 20) {
                memRing.append(Record.Sample(Track.VIDEO, pts, key = (f % 10 == 0), payload))
                pts += 50_000L
            }
            memRing.plan(5 * sec)?.let { plans += it }
            if (plans.size > 2) memRing.release(plans.removeAt(0))
        }
        memRing.close()
        plans.forEach { memRing.release(it) }
        memRing.trimPool(0)
        assertEquals("all pooled slabs must be dropped after trimPool(0)", 0, memRing.pooledSlabCount)
        assertTrue("slab reuse must stay bounded across 12 rapid toggles (was ${memRing.allocatedSlabCount})", memRing.allocatedSlabCount <= 40)

        // 2. Disk-backed ring closed while a save plan is still pinned must keep files until release, then delete its dir.
        val diskDir = java.io.File(tmp.root, "disk-ring-stress")
        val diskRing = SegmentRing(diskDir, windowUs = 10 * sec, segmentUs = 2 * sec, deleteDirOnClose = true)
        diskRing.setFormat(Track.VIDEO, fmt720)
        diskRing.append(Record.Sample(Track.VIDEO, 0L, key = true, ByteArray(1024)))
        diskRing.append(Record.Sample(Track.VIDEO, 1_000_000L, key = false, ByteArray(1024)))
        val pinned = diskRing.plan(10 * sec)!!
        diskRing.close()
        assertTrue("disk dir must remain while save plan is pinned", diskDir.exists())
        val count = buildList { pinned.forEachSample { add(it) } }.size
        assertEquals(2, count)
        diskRing.release(pinned)
        assertFalse("disk dir must be deleted once final pinned plan releases", diskDir.exists())
    }

    @Test
    fun `failed openSegmentStream during session start or rotation keeps old segment readable and recovers`() {
        val dir = tmp.newFolder()
        var failNextOpen = false
        val ring = SegmentRing(
            dir = dir,
            windowUs = 30 * sec,
            segmentUs = 10 * sec,
            openSegmentStream = { file ->
                if (failNextOpen) {
                    failNextOpen = false
                    throw java.io.IOException("simulated open failure")
                }
                java.io.FileOutputStream(file)
            },
        )
        ring.setFormat(Track.VIDEO, fmt720)
        ring.append(Record.Sample(Track.VIDEO, 0L, key = true, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, 5 * sec, key = false, ByteArray(100)))

        // 1. Periodic rotation fails on openSegmentStream: old segment stays readable, ring awaits next keyframe.
        failNextOpen = true
        var rotationFailed = false
        try {
            ring.append(Record.Sample(Track.VIDEO, 11 * sec, key = true, ByteArray(100)))
        } catch (_: java.io.IOException) {
            rotationFailed = true
        }
        assertTrue("expected open failure on periodic rotation", rotationFailed)

        // Old segment is still intact and readable immediately after the failed open.
        val midPlan = ring.plan(30 * sec)!!
        val midPts = buildList { midPlan.forEachSample { add(it.ptsUs) } }
        assertEquals(listOf(0L, 5 * sec), midPts)
        ring.release(midPlan)

        // Non-keyframe after failed open is ignored; next keyframe opens a fresh segment cleanly.
        ring.append(Record.Sample(Track.VIDEO, 12 * sec, key = false, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, 13 * sec, key = true, ByteArray(100)))

        // 2. beginSession() followed by failed openSegmentStream must keep awaitingSessionKeyframe=true.
        ring.beginSession()
        ring.setFormat(Track.VIDEO, fmt1080)
        failNextOpen = true
        var sessionOpenFailed = false
        try {
            ring.append(Record.Sample(Track.VIDEO, 1_000_000L, key = true, ByteArray(100)))
        } catch (_: java.io.IOException) {
            sessionOpenFailed = true
        }
        assertTrue("expected open failure on new session keyframe", sessionOpenFailed)

        // Non-keyframe is still ignored; subsequent keyframe opens cleanly and bridges monotonically.
        ring.append(Record.Sample(Track.VIDEO, 1_500_000L, key = false, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, 2_000_000L, key = true, ByteArray(100)))

        val finalPlan = ring.plan(30 * sec)!!
        val finalPts = buildList { finalPlan.forEachSample { add(it.ptsUs) } }
        assertEquals("old segment (2) + recovered rotation (1) + recovered session (1)", 4, finalPts.size)
        for (i in 1 until finalPts.size) {
            assertTrue("PTS must remain strictly monotonic: ${finalPts[i - 1]} -> ${finalPts[i]}", finalPts[i] > finalPts[i - 1])
        }
        ring.release(finalPlan)
    }

    @Test
    fun `failed flush abandons broken disk stream and recovers on next keyframe`() {
        val dir = tmp.newFolder()
        var failFlush = false
        val ring = SegmentRing(
            dir = dir,
            windowUs = 30 * sec,
            segmentUs = 10 * sec,
            openSegmentStream = { file ->
                val raw = java.io.FileOutputStream(file)
                object : java.io.FilterOutputStream(raw) {
                    override fun flush() {
                        if (failFlush) throw java.io.IOException("simulated flush ENOSPC")
                        super.flush()
                    }
                }
            },
        )
        ring.setFormat(Track.VIDEO, fmt720)
        ring.append(Record.Sample(Track.VIDEO, 0L, key = true, ByteArray(100)))
        ring.flush()

        ring.append(Record.Sample(Track.VIDEO, 100_000L, key = false, ByteArray(100)))
        failFlush = true
        var flushFailed = false
        try {
            ring.flush()
        } catch (_: java.io.IOException) {
            flushFailed = true
        }
        assertTrue("expected simulated flush IOException", flushFailed)

        // Space freed: non-keyframe is ignored while awaiting fresh segment; next keyframe opens a clean segment.
        failFlush = false
        ring.append(Record.Sample(Track.VIDEO, 200_000L, key = false, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, 300_000L, key = true, ByteArray(100)))

        val plan = ring.plan(30 * sec)!!
        val pts = buildList { plan.forEachSample { add(it.ptsUs) } }
        assertTrue("pre-failure keyframe must remain readable", 0L in pts)
        assertTrue("recovered keyframe must be present", pts.last() > 100_000L)
        for (i in 1 until pts.size) {
            assertTrue("PTS must stay monotonic: ${pts[i - 1]} -> ${pts[i]}", pts[i] > pts[i - 1])
        }
        ring.release(plan)
    }

    @Test
    fun `a partial frame on disk does not prevent saving the complete frames around it`() {
        val ring = SegmentRing(tmp.newFolder(), windowUs = 30 * sec, segmentUs = 10 * sec, openSegmentStream = { file ->
            val raw = java.io.FileOutputStream(file)
            object : java.io.FilterOutputStream(raw) {
                var room = 2 * RecordCodec.sampleSize(100).toInt() + RecordCodec.HEADER_SIZE + 3

                override fun write(b: ByteArray, off: Int, len: Int) {
                    val written = minOf(room, len)
                    out.write(b, off, written)
                    room -= written
                    if (written < len) throw java.io.IOException("no space left")
                }
            }
        })
        ring.setFormat(Track.VIDEO, fmt720)
        ring.append(Record.Sample(Track.VIDEO, 0L, key = true, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, sec, key = false, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, 5 * sec, key = true, ByteArray(100)))
        ring.append(Record.Sample(Track.VIDEO, 11 * sec, key = true, ByteArray(100)))
        val plan = ring.plan(30 * sec)!!
        try {
            assertEquals(listOf(0L, sec, 11 * sec), buildList { plan.forEachSample { add(it.ptsUs) } })
        } finally {
            ring.release(plan)
            ring.close()
        }
    }

    @Test
    fun `rotate flush failure prunes unflushed keyframes past EOF so short clip plan still reads flushed footage`() {
        val dir = tmp.newFolder()
        var failWrites = false
        val ring = SegmentRing(
            dir = dir,
            windowUs = 30 * sec,
            segmentUs = 10 * sec,
            openSegmentStream = { file ->
                val raw = java.io.FileOutputStream(file)
                object : java.io.FilterOutputStream(raw) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (failWrites) throw java.io.IOException("simulated ENOSPC on rotate flush")
                        out.write(b, off, len)
                    }
                }
            },
        )
        ring.setFormat(Track.VIDEO, fmt720)
        // Keyframe 0 at t=0s is flushed to disk.
        ring.append(Record.Sample(Track.VIDEO, 0L, key = true, ByteArray(100)))
        ring.flush()

        // Keyframe 1 at t=5s stays in the 256 KiB BufferedOutputStream; disk becomes full before rotate flushes it.
        ring.append(Record.Sample(Track.VIDEO, 5 * sec, key = true, ByteArray(100)))
        failWrites = true

        // Rotate at t=11s: flush/close of segment 0 fails (so KF 1 never reaches disk), while segment 1 opens.
        // Without trimming unflushed keyframes, plan(5s) would pick KF 1 (5s <= 11s-5s) pointing past EOF of segment 0.
        ring.append(Record.Sample(Track.VIDEO, 11 * sec, key = true, ByteArray(100)))
        failWrites = false
        ring.flush()

        val plan = ring.plan(5 * sec)!!
        assertEquals("plan must fall back to flushed KF 0 once unflushed KF 1 is pruned", 0L, plan.startUs)
        val pts = buildList { plan.forEachSample { add(it.ptsUs) } }
        assertEquals(listOf(0L, 11 * sec), pts)
        ring.release(plan)
    }

    @Test
    fun `clip writer checks for a video track only when stop fails`() {
        ClipWriter.finishMuxer(stop = {}, hasVideoTrack = { error("unexpected video check") })
        val original = IllegalStateException("empty audio track")
        ClipWriter.finishMuxer(stop = { throw original }, hasVideoTrack = { true })
        val error = assertThrows(IllegalStateException::class.java) {
            ClipWriter.finishMuxer(stop = { throw original }, hasVideoTrack = { false })
        }
        assertSame(original, error)
    }

    @Test
    fun `clip writer reports the original stop error if the video check also fails`() {
        val original = IllegalStateException("muxer failed")
        val probe = IOException("unreadable output")
        val error = assertThrows(IllegalStateException::class.java) {
            ClipWriter.finishMuxer({ throw original }, { throw probe })
        }
        assertSame(original, error)
        assertSame(probe, error.suppressed.single())
    }

    @Test
    fun `concurrent disk ring rotation pruning and saves stay consistent and leave zero files on close`() {
        val dir = java.io.File(tmp.root, "concurrent-disk-ring")
        val ring = SegmentRing(dir = dir, windowUs = 4 * sec, segmentUs = 1 * sec, deleteDirOnClose = true)
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val savesCompleted = java.util.concurrent.atomic.AtomicInteger(0)

        val producer = Thread {
            try {
                val videoPayload = ByteArray(512) { 1 }
                val audioPayload = ByteArray(128) { 2 }
                var pts = 0L
                ring.setFormat(Track.VIDEO, fmt720)
                ring.setFormat(Track.AUDIO, fmtAac)
                for (i in 0 until 200) {
                    if (i > 0 && i % 50 == 0) {
                        ring.beginSession()
                        ring.setFormat(Track.VIDEO, if ((i / 50) % 2 == 0) fmt720 else fmt1080)
                        ring.setFormat(Track.AUDIO, fmtAac)
                    }
                    val key = (i % 10 == 0)
                    ring.append(Record.Sample(Track.VIDEO, pts, key = key, videoPayload))
                    ring.append(Record.Sample(Track.AUDIO, pts + 10_000L, key = false, audioPayload))
                    pts += 100_000L
                    if (i % 7 == 0) Thread.yield()
                }
            } catch (t: Throwable) {
                errors += t
            } finally {
                done.set(true)
            }
        }

        val saver = Thread {
            try {
                while (!done.get() || savesCompleted.get() < 5) {
                    val plan = ring.plan(3 * sec, flush = false)
                    if (plan == null) {
                        if (done.get()) break
                        Thread.yield()
                        continue
                    }
                    try {
                        ring.flush()
                        var lastVideo = Long.MIN_VALUE
                        var lastAudio = Long.MIN_VALUE
                        var videoCount = 0
                        plan.forEachSample { s ->
                            if (s.track == Track.VIDEO) {
                                assertTrue("video PTS must be strictly monotonic", s.ptsUs > lastVideo)
                                lastVideo = s.ptsUs
                                videoCount++
                            } else {
                                assertTrue("audio PTS must be strictly monotonic", s.ptsUs > lastAudio)
                                lastAudio = s.ptsUs
                            }
                        }
                        assertTrue("every saved plan must have >= 1 video sample", videoCount > 0)
                        savesCompleted.incrementAndGet()
                    } finally {
                        ring.release(plan)
                    }
                }
            } catch (t: Throwable) {
                errors += t
            }
        }

        producer.start()
        saver.start()
        producer.join(10_000)
        saver.join(10_000)
        ring.close()

        assertTrue("concurrent disk rotation/save errors: $errors", errors.isEmpty())
        assertTrue("expected multiple concurrent saves to complete (got ${savesCompleted.get()})", savesCompleted.get() >= 5)
        assertFalse("disk ring directory must be completely removed after close and release", dir.exists())
    }

    @Test
    fun `disk ring hard byte cap prevents unbounded growth when keyframes stop arriving`() {
        val dir = java.io.File(tmp.root, "capped-disk-ring")
        val cap = 16_384L
        val ring = SegmentRing(dir = dir, windowUs = 60 * sec, segmentUs = 10 * sec, deleteDirOnClose = true, maxBytes = cap)
        ring.setFormat(Track.VIDEO, fmt1080)
        val payload = ByteArray(2048) { 7 }

        // Initial keyframe followed by many P-frames with no further keyframes.
        for (i in 0 until 50) {
            ring.append(Record.Sample(Track.VIDEO, i * 100_000L, key = (i == 0), payload))
            assertTrue("bytesBuffered=${ring.bytesBuffered} exceeded cap=$cap at frame $i", ring.bytesBuffered <= cap)
        }
        // Once a fresh keyframe arrives after the cap reset, recording resumes cleanly.
        ring.append(Record.Sample(Track.VIDEO, 60 * 100_000L, key = true, payload))
        assertTrue(ring.bytesBuffered in 1..cap)
        val diskBytes = dir.listFiles()?.sumOf { it.length() } ?: 0L
        assertTrue("disk files=$diskBytes exceeded cap=$cap", diskBytes <= cap)
        ring.close()
        assertFalse(dir.exists())
    }
}
