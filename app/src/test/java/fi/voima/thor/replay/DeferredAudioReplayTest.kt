package fi.voima.thor.replay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Unit tests for Batch 3 replay optimizations:
 * - In-memory slab-backed [SegmentRing] (append, rotate, prune, pin/release, multi-slab crossing, close, zero-alloc raw iteration)
 * - [PcmGapFiller] (leading, interior, trailing, continuous, and overlapping PCM gaps)
 * - [Replay.shouldUseInMemory] and [ReplayPrefs.bitsPerSecond] RAM vs disk selection
 */
class DeferredAudioReplayTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sec = 1_000_000L
    private val fmt720 = TrackFormat("video/avc", 1280, 720, csd = listOf(byteArrayOf(0, 0, 1, 0x67, 1)))
    private val fmt1080 = TrackFormat("video/avc", 1920, 1080, csd = listOf(byteArrayOf(0, 0, 1, 0x67, 2)))
    private val fmtRawPcm = TrackFormat(TrackFormat.MIME_AUDIO_RAW, sampleRate = 48_000, channels = 2)

    private fun SegmentRing.feedRaw(
        fromUs: Long,
        durationUs: Long,
        withAudio: Boolean = true,
        videoPayloadSize: Int = 200,
        keyEveryUs: Long = sec,
    ) {
        val frame = sec / 30
        val events = buildList {
            var t = fromUs
            var vIdx = 0
            while (t < fromUs + durationUs) {
                val payload = ByteArray(videoPayloadSize) { ((vIdx + it) and 0xFF).toByte() }
                add(Record.Sample(Track.VIDEO, t, (t - fromUs) % keyEveryUs < frame, payload))
                t += frame
                vIdx++
            }
            if (withAudio) {
                t = fromUs
                var aIdx = 0
                while (t < fromUs + durationUs) {
                    val payload = ByteArray(64) { ((aIdx + it) and 0xFF).toByte() }
                    add(Record.Sample(Track.AUDIO, t, true, payload))
                    t += 100_000L
                    aIdx++
                }
            }
        }.sortedBy { it.ptsUs }
        events.forEach(::append)
    }

    // In-memory SegmentRing

    @Test
    fun `in-memory ring buffers across multiple 256 KiB slabs with zero bytes on disk`() {
        val ring = SegmentRing.inMemory(windowUs = 30 * sec, segmentUs = 10 * sec)
        assertTrue(ring.inMemory)
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtRawPcm)

        // Feed 35 s with 4 KB video frames (~4.2 MB total -> crosses many 256 KiB slab boundaries).
        ring.feedRaw(fromUs = 10 * sec, durationUs = 35 * sec, videoPayloadSize = 4096)

        assertEquals(0L, ring.bytesOnDisk)
        assertTrue("expected > 2 MB buffered in RAM, got ${ring.bytesBuffered}", ring.bytesBuffered > 2_000_000L)
        assertTrue("bufferedUs should reach window: ${ring.bufferedUs}", ring.bufferedUs >= 30 * sec)

        val plan = ring.plan(20 * sec)
        assertNotNull(plan)
        plan!!
        assertTrue("raw PCM clip requires deferred audio encode", plan.needsAudioEncode)
        assertFalse("raw PCM clip is not fast path", plan.isFastPath)
        assertFalse(plan.needsVideoTranscode)
        assertFalse(plan.needsAudioSilenceFill)
        assertTrue(plan.pieces.all { it.file == null })

        // Compare forEachSample vs zero-alloc forEachSampleRaw byte-for-byte.
        val copied = buildList { plan.forEachSample { add(it) } }
        val raw = mutableListOf<Triple<Track, Long, ByteArray>>()
        val scratch = RecordCodec.SampleScratch()
        plan.forEachSampleRaw(scratch) { track, ptsUs, _, data, size ->
            raw += Triple(track, ptsUs, data.copyOf(size))
        }
        assertEquals(copied.size, raw.size)
        for (i in copied.indices) {
            assertEquals(copied[i].track, raw[i].first)
            assertEquals(copied[i].ptsUs, raw[i].second)
            assertArrayEquals(copied[i].data, raw[i].third)
        }
        ring.release(plan)
    }

    @Test
    fun `in-memory ring prunes old segments and preserves pinned plan bytes during active recording and close`() {
        val ring = SegmentRing.inMemory(windowUs = 20 * sec, segmentUs = 5 * sec)
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtRawPcm)
        ring.feedRaw(fromUs = 0L, durationUs = 25 * sec, videoPayloadSize = 1024)

        val plan = ring.plan(20 * sec)!!
        val expected = buildList { plan.forEachSample { add(it) } }

        // Continue recording long enough to prune every segment pinned by `plan`, plus switch sessions & shorten window.
        ring.beginSession()
        ring.setFormat(Track.VIDEO, fmt1080)
        ring.setFormat(Track.AUDIO, fmtRawPcm)
        ring.setWindowUs(10 * sec)
        ring.feedRaw(fromUs = 30 * sec, durationUs = 45 * sec, videoPayloadSize = 1024)

        // Window shortened to 10 s + 5 s segment -> bounded RAM.
        assertTrue("pruned window should be < 17 s, was ${ring.bufferedUs}", ring.bufferedUs < 17 * sec)
        assertEquals(0L, ring.bytesOnDisk)

        // Pinned plan must still read identically even after pruning and new slab writes.
        val afterPrune = buildList { plan.forEachSample { add(it) } }
        assertEquals(expected.size, afterPrune.size)
        for (i in expected.indices) {
            assertEquals(expected[i].ptsUs, afterPrune[i].ptsUs)
            assertArrayEquals(expected[i].data, afterPrune[i].data)
        }

        // Closing while pinned must not corrupt the in-flight plan.
        ring.close()
        assertNull(ring.plan(10 * sec))
        assertEquals(0L, ring.bytesBuffered)
        val afterClose = buildList { plan.forEachSample { add(it) } }
        assertEquals(expected.size, afterClose.size)
        for (i in expected.indices) {
            assertArrayEquals(expected[i].data, afterClose[i].data)
        }
        ring.release(plan)
    }

    @Test
    fun `forEachSampleRaw matches forEachSample on disk-backed ring as well`() {
        val ring = SegmentRing(tmp.newFolder(), windowUs = 20 * sec, segmentUs = 5 * sec)
        assertFalse(ring.inMemory)
        ring.setFormat(Track.VIDEO, fmt720)
        ring.setFormat(Track.AUDIO, fmtRawPcm)
        ring.feedRaw(fromUs = 5 * sec, durationUs = 12 * sec, videoPayloadSize = 512)

        assertTrue(ring.bytesOnDisk > 0L)
        assertEquals(ring.bytesBuffered, ring.bytesOnDisk)

        val plan = ring.plan(10 * sec)!!
        val copied = buildList { plan.forEachSample { add(it) } }
        val scratch = RecordCodec.SampleScratch()
        var idx = 0
        plan.forEachSampleRaw(scratch) { track, ptsUs, key, data, size ->
            val s = copied[idx++]
            assertEquals(s.track, track)
            assertEquals(s.ptsUs, ptsUs)
            assertEquals(s.key, key)
            assertArrayEquals(s.data, data.copyOf(size))
        }
        assertEquals(copied.size, idx)
        ring.release(plan)
        ring.close()
    }

    // PcmGapFiller

    private data class EmittedPcm(val ptsUs: Long, val bytes: ByteArray) {
        val isAllZero: Boolean get() = bytes.all { it == 0.toByte() }
    }

    @Test
    fun `PcmGapFiller synthesizes exact zeroed PCM across leading, interior, and trailing gaps`() {
        val sampleRate = 48_000
        val channels = 2
        val bytesPerFrame = channels * 2
        val chunkBytes = (sampleRate / 10) * bytesPerFrame // 100 ms = 19,200 bytes
        val realChunk = ByteArray(chunkBytes) { 0x2A }
        val emitted = mutableListOf<EmittedPcm>()

        val filler = PcmGapFiller(
            sampleRate = sampleRate,
            channels = channels,
            durationUs = 3 * sec,
        ) { ptsUs, data, offset, length ->
            emitted += EmittedPcm(ptsUs, data.copyOfRange(offset, offset + length))
        }

        // Real audio in [1.0s .. 1.3s) and [2.0s .. 2.2s) -> 1.0s leading, 0.7s interior, 0.8s trailing silence.
        for (i in 0 until 3) filler.onRealSample(1_000_000L + i * 100_000L, realChunk, realChunk.size)
        for (i in 0 until 2) filler.onRealSample(2_000_000L + i * 100_000L, realChunk, realChunk.size)
        filler.finish()

        assertTrue("must start with leading silence", emitted.first().isAllZero)
        assertEquals(0L, emitted.first().ptsUs)
        assertTrue("must end with trailing silence", emitted.last().isAllZero)
        assertEquals("5 real chunks expected", 5, emitted.count { !it.isAllZero })

        // Verify exact sample/PTS continuity across the entire 3.0 s clip.
        var expectedNextPts = 0L
        var totalFrames = 0L
        for (chunk in emitted) {
            assertEquals("PTS must be continuous without drift", expectedNextPts, chunk.ptsUs)
            assertEquals("bytes must be frame-aligned", 0, chunk.bytes.size % bytesPerFrame)
            val frames = (chunk.bytes.size / bytesPerFrame).toLong()
            totalFrames += frames
            expectedNextPts = chunk.ptsUs + (frames * 1_000_000L) / sampleRate
        }
        assertEquals("total frames should equal exactly 3.0 s at 48 kHz", 3L * sampleRate, totalFrames)
        assertEquals(3 * sec, expectedNextPts)
    }

    @Test
    fun `PcmGapFiller emits zero silence when audio is continuous`() {
        val sampleRate = 48_000
        val channels = 2
        val chunkBytes = (sampleRate / 10) * channels * 2
        val realChunk = ByteArray(chunkBytes) { 0x11 }
        val emitted = mutableListOf<EmittedPcm>()

        val filler = PcmGapFiller(
            sampleRate = sampleRate,
            channels = channels,
            durationUs = 1_000_000L,
        ) { ptsUs, data, offset, length ->
            emitted += EmittedPcm(ptsUs, data.copyOfRange(offset, offset + length))
        }

        // 10 continuous 100 ms chunks covering [0 .. 1.0s) with 20 ms initial video-to-audio offset (< 100 ms threshold).
        for (i in 0 until 10) {
            filler.onRealSample(20_000L + i * 100_000L, realChunk, realChunk.size)
        }
        filler.finish()

        assertEquals(10, emitted.size)
        assertTrue("no silence should be synthesized for continuous audio", emitted.none { it.isAllZero })
        assertEquals(20_000L, emitted.first().ptsUs)
        assertEquals(920_000L, emitted.last().ptsUs)
    }

    @Test
    fun `PcmGapFiller enforces monotonic PTS on overlapping chunks`() {
        val sampleRate = 48_000
        val channels = 2
        val chunkBytes = (sampleRate / 10) * channels * 2
        val realChunk = ByteArray(chunkBytes) { 0x05 }
        val pts = mutableListOf<Long>()

        val filler = PcmGapFiller(sampleRate, channels, durationUs = 300_000L) { p, _, _, _ ->
            pts += p
        }
        filler.onRealSample(0L, realChunk, chunkBytes)
        // Completely stale duplicate chunk -> dropped.
        filler.onRealSample(0L, realChunk, chunkBytes)
        // Slightly early chunk (jittered by 1 ms) -> clamped forward to 100_000 us.
        filler.onRealSample(99_000L, realChunk, chunkBytes)
        filler.finish()

        assertEquals(listOf(0L, 100_000L), pts)
    }

    // RAM vs disk selection & bitrate estimation

    @Test
    fun `ReplayPrefs bitsPerSecond accounts for raw PCM and Replay selects RAM vs disk safely`() {
        val p720Audio = ReplayPrefs(enabled = true, length = ClipLength.M1, quality = ReplayQuality.P720_60, audio = ReplayAudio.GAME)
        assertEquals(7_000_000L + 1_536_000L, p720Audio.bitsPerSecond)
        assertEquals(7_000_000L + 128_000L, p720Audio.savedBitsPerSecond)

        val p720Off = p720Audio.copy(audio = ReplayAudio.OFF)
        assertEquals(7_000_000L, p720Off.bitsPerSecond)
        assertEquals(7_000_000L, p720Off.savedBitsPerSecond)

        val largeHeap = 512L shl 20 // 512 MiB ART largeHeap on Thor
        // All 30 s and 1 min presets fit well under 256 MiB -> RAM.
        for (len in listOf(ClipLength.S30, ClipLength.M1)) {
            for (q in ReplayQuality.entries) {
                for (a in ReplayAudio.entries) {
                    val p = ReplayPrefs(enabled = true, length = len, quality = q, audio = a)
                    assertTrue("$len $q $a should use RAM", Replay.shouldUseInMemory(p, maxHeapBytes = largeHeap))
                }
            }
        }
        // 5 min 720p30 + audio (~214 MB) fits in 256 MiB on 512 MiB heap, but falls back to disk on a 256 MiB heap.
        val m5Low = ReplayPrefs(enabled = true, length = ClipLength.M5, quality = ReplayQuality.P720_30, audio = ReplayAudio.GAME)
        assertTrue(Replay.shouldUseInMemory(m5Low, maxHeapBytes = largeHeap))
        assertFalse(Replay.shouldUseInMemory(m5Low, maxHeapBytes = 256L shl 20))

        // 5 min 720p60 (~331 MB) and 5 min 1080p60 (~525 MB) exceed 256 MiB -> disk fallback.
        val m5Med = ReplayPrefs(enabled = true, length = ClipLength.M5, quality = ReplayQuality.P720_60, audio = ReplayAudio.GAME)
        val m5High = ReplayPrefs(enabled = true, length = ClipLength.M5, quality = ReplayQuality.P1080_60, audio = ReplayAudio.GAME)
        assertFalse(Replay.shouldUseInMemory(m5Med, maxHeapBytes = largeHeap))
        assertFalse(Replay.shouldUseInMemory(m5High, maxHeapBytes = largeHeap))
    }

    @Test
    fun `track-filtered forEachSampleRaw skips unwanted payloads across slab boundaries and disk`() {
        fun verifyRing(ring: SegmentRing) {
            ring.setFormat(Track.VIDEO, fmt720)
            ring.setFormat(Track.AUDIO, fmtRawPcm)
            // 16 KB video payloads cross multiple 256 KiB slabs; audio payloads are 3840 bytes.
            ring.feedRaw(fromUs = 0L, durationUs = 12 * sec, videoPayloadSize = 16_384)

            val plan = ring.plan(10 * sec)!!
            val all = buildList { plan.forEachSample { add(it) } }
            val expectedVideo = all.filter { it.track == Track.VIDEO }
            val expectedAudio = all.filter { it.track == Track.AUDIO }
            assertTrue(expectedVideo.isNotEmpty())
            assertTrue(expectedAudio.isNotEmpty())

            // Filtering AUDIO skips 16 KB video payloads without growing a 4 KB scratch buffer.
            val audioScratch = RecordCodec.SampleScratch(initialSize = 4096)
            val gotAudio = mutableListOf<Pair<Long, ByteArray>>()
            plan.forEachSampleRaw(audioScratch, trackFilter = Track.AUDIO) { track, ptsUs, _, data, size ->
                assertEquals(Track.AUDIO, track)
                gotAudio += ptsUs to data.copyOf(size)
            }
            assertEquals("video payloads must be skipped without resizing scratch", 4096, audioScratch.data.size)
            assertEquals(expectedAudio.size, gotAudio.size)
            for (i in expectedAudio.indices) {
                assertEquals(expectedAudio[i].ptsUs, gotAudio[i].first)
                assertArrayEquals(expectedAudio[i].data, gotAudio[i].second)
            }

            // Filtering VIDEO returns identical video samples while skipping all audio payloads.
            val videoScratch = RecordCodec.SampleScratch(initialSize = 4096)
            val gotVideo = mutableListOf<Pair<Long, ByteArray>>()
            plan.forEachSampleRaw(videoScratch, trackFilter = Track.VIDEO) { track, ptsUs, _, data, size ->
                assertEquals(Track.VIDEO, track)
                gotVideo += ptsUs to data.copyOf(size)
            }
            assertEquals(expectedVideo.size, gotVideo.size)
            for (i in expectedVideo.indices) {
                assertEquals(expectedVideo[i].ptsUs, gotVideo[i].first)
                assertArrayEquals(expectedVideo[i].data, gotVideo[i].second)
            }

            ring.release(plan)
            ring.close()
        }

        verifyRing(SegmentRing.inMemory(windowUs = 15 * sec, segmentUs = 5 * sec))
        verifyRing(SegmentRing(tmp.newFolder(), windowUs = 15 * sec, segmentUs = 5 * sec))
    }

    @Test
    fun `holding a short plan recycles unrelated expired segments immediately on both RAM and disk`() {
        // RAM backend: 20 s window, 5 s segments. Fill 20 s (4 segments), pin only the last 4 s (1 segment).
        val ramRing = SegmentRing.inMemory(windowUs = 20 * sec, segmentUs = 5 * sec)
        ramRing.setFormat(Track.VIDEO, fmt720)
        ramRing.setFormat(Track.AUDIO, fmtRawPcm)
        ramRing.feedRaw(fromUs = 0L, durationUs = 20 * sec, videoPayloadSize = 4096)

        val shortPlan = ramRing.plan(4 * sec)!!
        assertTrue("short suffix should span at most 2 segments, got ${shortPlan.pieces.size}", shortPlan.pieces.size <= 2)
        val expectedRam = buildList { shortPlan.forEachSample { add(it) } }
        val slabsBeforeMoreRecording = ramRing.allocatedSlabCount

        // Record 15 s more (3 rotations): the 3 older unpinned segments expire and recycle slabs immediately!
        ramRing.feedRaw(fromUs = 20 * sec, durationUs = 15 * sec, videoPayloadSize = 4096)
        // With global pinning, 3 expired segments would have stayed pinned and forced ~3 segments' worth of new slabs.
        // With per-segment refcounting, their slabs returned to the pool and were reused!
        assertTrue(
            "expected recycled slabs to bound allocations (before=$slabsBeforeMoreRecording, after=${ramRing.allocatedSlabCount})",
            ramRing.allocatedSlabCount <= slabsBeforeMoreRecording + 6,
        )

        // Short plan still reads byte-identically.
        val afterMore = buildList { shortPlan.forEachSample { add(it) } }
        assertEquals(expectedRam.size, afterMore.size)
        for (i in expectedRam.indices) {
            assertEquals(expectedRam[i].ptsUs, afterMore[i].ptsUs)
            assertArrayEquals(expectedRam[i].data, afterMore[i].data)
        }

        // Release and verify trimPool drops pooled slabs to 0.
        ramRing.release(shortPlan)
        ramRing.setWindowUs(5 * sec)
        assertTrue("shrinking window should pool recycled slabs", ramRing.pooledSlabCount > 0)
        ramRing.trimPool(0)
        assertEquals(0, ramRing.pooledSlabCount)
        ramRing.close()

        // Disk backend: expired unpinned files are deleted immediately while short plan is held.
        val dir = tmp.newFolder()
        val diskRing = SegmentRing(dir, windowUs = 15 * sec, segmentUs = 5 * sec)
        diskRing.setFormat(Track.VIDEO, fmt720)
        diskRing.setFormat(Track.AUDIO, fmtRawPcm)
        diskRing.feedRaw(fromUs = 0L, durationUs = 15 * sec, videoPayloadSize = 2048)

        val oldestFile = dir.listFiles()!!.minBy { it.name }
        val diskPlan = diskRing.plan(4 * sec)!!
        assertFalse(diskPlan.pieces.any { it.file == oldestFile })
        val expectedDisk = buildList { diskPlan.forEachSample { add(it) } }

        // Advance 10 s so oldestFile expires while diskPlan is still held.
        diskRing.feedRaw(fromUs = 15 * sec, durationUs = 10 * sec, videoPayloadSize = 2048)
        assertFalse("unrelated expired segment file should be deleted immediately", oldestFile.exists())

        // Pinned disk plan still reads identically.
        val afterDiskPrune = buildList { diskPlan.forEachSample { add(it) } }
        assertEquals(expectedDisk.size, afterDiskPrune.size)
        for (i in expectedDisk.indices) {
            assertArrayEquals(expectedDisk[i].data, afterDiskPrune[i].data)
        }
        diskRing.release(diskPlan)
        diskRing.close()
    }
}
