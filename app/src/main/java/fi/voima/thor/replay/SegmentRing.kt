package fi.voima.thor.replay

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.EnumMap
import java.util.IdentityHashMap

/**
 * The replay buffer: encoded video and audio samples stored as rolling segments. Each starts on a video keyframe, except
 * over a still screen (below).
 *
 * Supports two storage modes:
 * - **In-memory** ([inMemory] == true, via [SegmentRing.inMemory]): stores segments in fixed-size [SlabBuffer] slabs
 *   with a bounded slab pool for zero steady-state flash writes and minimal GC pressure.
 * - **Disk-backed** ([inMemory] == false, via `SegmentRing(dir, ...)`): writes rolling segment files under `dir`,
 *   used as a fallback when a configured clip window/bitrate exceeds the RAM budget.
 *
 * Samples before the first keyframe are dropped. A new segment starts on the first keyframe at least [segmentUs]
 * after the current one began, or immediately when a new capture session begins via [beginSession] (preserving
 * existing segments across setting changes). The oldest segment is pruned once a later one has a keyframe at least
 * [windowUs] back from the newest sample, so buffer usage stays at about [windowUs] + [segmentUs] of stream.
 *
 * A still screen sends no frames, and so no keyframes, for as long as it lasts. Its sound then gets segments of its own.
 * The one with the last picture stays, and sound older than [windowUs] goes. Frames after it go on in the newest segment
 * until the next keyframe, so that one can have frames that build on an earlier segment.
 *
 * A save takes a [ClipPlan] (pinning the segments it names) and reads them lock-free while recording goes on;
 * segments pruned while a plan is out are reclaimed when the last plan is released. All methods are thread-safe.
 */
class SegmentRing(
    private val dir: File?,
    windowUs: Long,
    private val segmentUs: Long = DEFAULT_SEGMENT_US,
    private val deleteDirOnClose: Boolean = false,
    private val openSegmentStream: (File) -> java.io.OutputStream = ::FileOutputStream,
    private var maxBytes: Long? = null,
) {
    private class KeyPoint(val ptsUs: Long, val offset: Long, val endOffset: Long)

    private class Segment(
        val file: File?,
        val slabs: SlabBuffer?,
        val startUs: Long,
        val videoFormat: TrackFormat,
        var audioFormat: TrackFormat?,
    ) {
        val keyframes = ArrayList<KeyPoint>()
        var bytes = 0L
        var hasAudio = false
        var hasVideo = false
        var pins = 0
        var doomed = false
    }

    /** True when buffered segments live in RAM slabs instead of segment files on disk. */
    val inMemory: Boolean get() = dir == null

    /** Directory backing a disk ring, or null for an in-memory ring. */
    internal val storageDir: File? get() = dir

    private var windowUs: Long = windowUs
    private val sessionFormats = EnumMap<Track, TrackFormat>(Track::class.java)
    private val segments = ArrayDeque<Segment>()
    private var out: DataOutputStream? = null
    private val headerBuf = ByteArray(RecordCodec.HEADER_SIZE)
    private var newestUs = Long.MIN_VALUE
    private var lastVideoUs = Long.MIN_VALUE
    private var lastAudioUs = Long.MIN_VALUE
    private var nextIndex = 0
    private var activePlans = 0
    private val planSegments = IdentityHashMap<ClipPlan, List<Segment>>()
    private val slabPool = ArrayDeque<ByteArray>()
    private var allocatedSlabs = 0
    private var closed = false

    private var awaitingSessionKeyframe = true
    private var sessionAnchorUs = Long.MIN_VALUE
    private var sessionStartUs = Long.MIN_VALUE
    private var sessionPtsOffsetUs = 0L

    init {
        dir?.mkdirs()
    }

    /** Updates the retention window (and optional hard byte cap) without dropping buffered segments unless over budget. */
    @Synchronized fun setWindowUs(newWindowUs: Long, newMaxBytes: Long? = maxBytes) {
        if (closed) return
        windowUs = newWindowUs
        maxBytes = newMaxBytes
        prune()
        maxBytes?.let { cap -> if (bytesBuffered > cap) enforceByteCap(cap) }
    }

    /**
     * Prepares the ring to accept a new capture session (e.g. after quality or audio settings changed)
     * without clearing buffered segments or interrupting in-flight saves. The next session's first
     * video keyframe starts a fresh segment and bridges its timestamps monotonically onto [newestUs].
     */
    @Synchronized fun beginSession() {
        if (closed) return
        finishDiskSegment()
        sessionFormats.clear()
        awaitingSessionKeyframe = true
        sessionAnchorUs = newestUs
        sessionPtsOffsetUs = 0L
    }

    @Synchronized fun setFormat(track: Track, format: TrackFormat) {
        if (closed) return
        sessionFormats[track] = format
        if (!awaitingSessionKeyframe) {
            val current = segments.lastOrNull()
            if (track == Track.AUDIO && current != null && current.audioFormat == null) {
                current.audioFormat = format
            } else if (track == Track.VIDEO && current != null && !current.videoFormat.videoMatches(format)) {
                awaitingSessionKeyframe = true
                sessionAnchorUs = newestUs
                sessionPtsOffsetUs = 0L
            }
        }
    }

    @Synchronized fun append(s: Record.Sample) = appendRaw(s.track, s.ptsUs, s.key, s.data, s.data.size)

    /** Zero-allocation append from a reusable scratch buffer. */
    @Synchronized fun appendRaw(track: Track, ptsUs: Long, key: Boolean, data: ByteArray, size: Int) {
        if (closed) return
        if (awaitingSessionKeyframe) {
            if (track != Track.VIDEO || !key) return
            val vFmt = sessionFormats[Track.VIDEO] ?: return
            val offset = computeSessionOffset(sessionAnchorUs, ptsUs)
            val adjPts = ptsUs + offset
            rotate(adjPts, vFmt, sessionFormats[Track.AUDIO])
            sessionPtsOffsetUs = offset
            sessionStartUs = adjPts
            awaitingSessionKeyframe = false
            writeSampleToCurrent(track, adjPts, key, data, size)
            return
        }
        val adjPts = ptsUs + sessionPtsOffsetUs
        val current = segments.lastOrNull()
        if (track == Track.VIDEO && adjPts <= lastVideoUs) return
        // Sound arrives a little after the picture, so a segment also takes sound from just before its first keyframe.
        if (track == Track.AUDIO && (adjPts <= lastAudioUs || adjPts < sessionStartUs)) return
        if (track == Track.VIDEO && key && (current == null || adjPts - current.startUs >= segmentUs)) {
            val vFmt = sessionFormats[Track.VIDEO] ?: current?.videoFormat ?: return
            rotate(adjPts, vFmt, sessionFormats[Track.AUDIO])
        } else if (track == Track.AUDIO && current != null && adjPts - maxOf(current.startUs, lastVideoUs) >= segmentUs) {
            rotate(adjPts, current.videoFormat, sessionFormats[Track.AUDIO])
        }
        writeSampleToCurrent(track, adjPts, key, data, size)
    }

    private fun abandonDiskStream() {
        finishDiskSegment(writeFailed = true)
        awaitingSessionKeyframe = true
        sessionAnchorUs = newestUs
        sessionPtsOffsetUs = 0L
    }

    private fun finishDiskSegment(writeFailed: Boolean = false) {
        val stream = out ?: return
        out = null
        val flushed = !writeFailed && runCatching { stream.flush() }.isSuccess
        val closedCleanly = runCatching { stream.close() }.isSuccess
        if (flushed && closedCleanly) return

        val seg = segments.lastOrNull() ?: return
        val file = seg.file ?: return
        val actual = file.length()
        if (seg.bytes > 0L && actual >= seg.bytes) return
        seg.keyframes.removeAll { it.endOffset > actual }
        // A full disk can leave half a sample. Reading it would also lose the next segment of the clip.
        var end = seg.keyframes.lastOrNull()?.endOffset ?: 0L
        if (end > 0L && end < actual) runCatching {
            RandomAccessFile(file, "r").use { input ->
                end = RecordCodec.completeSampleEnd(input, end, actual)
            }
        }
        seg.bytes = end
        if (end == 0L && seg.pins == 0) {
            segments.removeLast()
            runCatching { file.delete() }
        }
    }

    private fun writeSampleToCurrent(track: Track, ptsUs: Long, key: Boolean, data: ByteArray, size: Int) {
        val seg = segments.lastOrNull() ?: return
        val slabBuf = seg.slabs
        val stream = if (slabBuf == null) out ?: return else null
        val offset = seg.bytes
        if (slabBuf != null) {
            RecordCodec.encodeSampleHeader(track, key, ptsUs, size, headerBuf)
            slabBuf.write(headerBuf, 0, RecordCodec.HEADER_SIZE, ::acquireSlab)
            slabBuf.write(data, 0, size, ::acquireSlab)
        } else {
            try {
                RecordCodec.writeSample(stream!!, track, key, ptsUs, data, size, headerBuf)
            } catch (t: Throwable) {
                // Close and abandon the failed stream so no later write can append after partial bytes.
                abandonDiskStream()
                throw t
            }
        }
        val endOffset = offset + RecordCodec.sampleSize(size)
        if (track == Track.VIDEO && key) seg.keyframes += KeyPoint(ptsUs, offset, endOffset)
        seg.bytes = endOffset
        if (ptsUs > newestUs) newestUs = ptsUs
        if (track == Track.VIDEO) {
            seg.hasVideo = true
            lastVideoUs = ptsUs
        } else {
            seg.hasAudio = true
            lastAudioUs = ptsUs
        }
        if (segments.size >= 2 && segments[1].startUs <= newestUs - windowUs) prune()
        maxBytes?.let { cap -> if (bytesBuffered > cap) enforceByteCap(cap) }
    }

    /** How far back a save can reach right now. */
    @get:Synchronized val bufferedUs: Long
        get() = segments.firstOrNull()?.let { (newestUs - it.startUs).coerceAtLeast(0) } ?: 0

    /** Total bytes currently held across active segments (in RAM or on disk). */
    @get:Synchronized val bytesBuffered: Long get() = segments.sumOf { it.bytes }

    /** Total bytes currently stored in segment files on disk (always 0 when [inMemory]). */
    @get:Synchronized val bytesOnDisk: Long get() = if (inMemory) 0L else segments.sumOf { it.bytes }

    /** Number of unused recycled slabs currently held in the pool (for tests and diagnostics). */
    @get:Synchronized internal val pooledSlabCount: Int get() = slabPool.size

    /** Total number of 256 KiB slabs allocated from the heap over this ring's lifetime (for tests). */
    @get:Synchronized internal val allocatedSlabCount: Int get() = allocatedSlabs

    /** Drops unused recycled slabs down to [maxKeep] (called on `onTrimMemory`). */
    @Synchronized fun trimPool(maxKeep: Int = 0) {
        val keep = maxKeep.coerceAtLeast(0)
        while (slabPool.size > keep) slabPool.removeLast()
    }

    @androidx.annotation.VisibleForTesting
    internal var onFlushForTest: (() -> Unit)? = null

    /** Flushes any buffered disk writes so pinned segments can be read off the caller thread. */
    @Synchronized fun flush() {
        onFlushForTest?.invoke()
        if (closed) return
        val stream = out ?: return
        try {
            stream.flush()
        } catch (t: Throwable) {
            abandonDiskStream()
            throw t
        }
    }

    /**
     * The last [clipUs] of the buffer, starting on a keyframe: the latest one at or before (newest - [clipUs]), so the
     * clip is at least that long when enough is buffered, or the oldest one when less is. Null before any keyframe.
     * Release the plan with [release] when done reading.
     */
    @Synchronized fun plan(clipUs: Long, flush: Boolean = true): ClipPlan? {
        if (closed || segments.isEmpty()) return null
        if (flush) flush()
        val keys = segments.flatMap { seg -> seg.keyframes.map { seg to it } }
        val startUs = cutStart(keys.map { it.second.ptsUs }, newestUs, clipUs) ?: return null
        val (first, key) = keys.first { it.second.ptsUs == startUs }
        val selected = segments.dropWhile { it !== first }
        val pieces = selected.map { seg ->
            ClipPlan.Piece(
                file = seg.file,
                from = if (seg === first) key.offset else 0L,
                to = seg.bytes,
                videoFormat = seg.videoFormat,
                audioFormat = seg.audioFormat,
                hasAudio = seg.hasAudio,
                slabs = seg.slabs?.snapshotUpTo(seg.bytes),
                slabSize = SlabBuffer.SLAB_SIZE,
            )
        }
        if (pieces.isEmpty()) return null
        selected.forEach { it.pins++ }
        activePlans++
        val targetVideo = pieces.last().videoFormat
        // MediaMuxer can't finish a file with an empty track, so audio goes in only if the clip has some.
        val hasAnyAudioInClip = lastAudioUs >= startUs && pieces.any { it.hasAudio && it.audioFormat != null }
        val targetAudio = if (hasAnyAudioInClip) pieces.lastOrNull { it.hasAudio && it.audioFormat != null }?.audioFormat else null
        val clipFormats = EnumMap<Track, TrackFormat>(Track::class.java).apply {
            put(Track.VIDEO, targetVideo)
            if (targetAudio != null) put(Track.AUDIO, targetAudio)
        }
        return ClipPlan(clipFormats, pieces, startUs, newestUs).also { plan ->
            planSegments[plan] = selected
        }
    }

    @Synchronized fun release(plan: ClipPlan) {
        val selected = planSegments.remove(plan) ?: return
        activePlans = (activePlans - 1).coerceAtLeast(0)
        for (seg in selected) {
            seg.pins = (seg.pins - 1).coerceAtLeast(0)
            if (seg.doomed && seg.pins == 0) {
                reclaimSegment(seg)
            }
        }
        if (closed && activePlans == 0) {
            slabPool.clear()
            dir?.listFiles()?.forEach { it.delete() }
            if (deleteDirOnClose) dir?.delete()
        }
    }

    /** Stops taking samples and drops the buffer (segments a plan still reads go when it is released). */
    @Synchronized fun close() {
        if (closed) return
        closed = true
        runCatching { out?.close() }
        out = null
        segments.forEach { seg ->
            seg.doomed = true
            if (seg.pins == 0) reclaimSegment(seg)
        }
        segments.clear()
        slabPool.clear()
        if (activePlans == 0) {
            dir?.listFiles()?.forEach { it.delete() }
            if (deleteDirOnClose) dir?.delete()
        }
    }

    private fun rotate(startUs: Long, videoFormat: TrackFormat, audioFormat: TrackFormat?) {
        val baseDir = dir
        if (baseDir == null) {
            segments.addLast(Segment(file = null, slabs = SlabBuffer(), startUs = startUs, videoFormat = videoFormat, audioFormat = audioFormat))
        } else {
            finishDiskSegment()
            val file = File(baseDir, "seg-${nextIndex++}.bin")
            val raw = try {
                openSegmentStream(file)
            } catch (t: Throwable) {
                runCatching { file.delete() }
                abandonDiskStream()
                throw t
            }
            out = DataOutputStream(BufferedOutputStream(raw, 1 shl 18))
            segments.addLast(Segment(file = file, slabs = null, startUs = startUs, videoFormat = videoFormat, audioFormat = audioFormat))
        }
    }

    private fun prune() {
        val horizonUs = newestUs - windowUs
        while ((1 until segments.size).any { i -> segments[i].keyframes.firstOrNull()?.let { it.ptsUs <= horizonUs } == true }) {
            drop(segments.removeFirst())
        }
        // The first one has the picture a clip starts with. Frames after it build on it, but old sound can go.
        var i = 1
        while (i + 1 < segments.size && segments[i + 1].startUs <= horizonUs) {
            if (segments[i].hasVideo) i++ else drop(segments.removeAt(i))
        }
    }

    /** Hard cap so a missing-keyframe encoder stall can never fill storage. */
    private fun enforceByteCap(cap: Long) {
        while (segments.size > 1 && bytesBuffered > cap) {
            drop(segments.removeFirst())
        }
        if (segments.size == 1 && bytesBuffered > cap) {
            finishDiskSegment()
            drop(segments.removeFirst())
            awaitingSessionKeyframe = true
            sessionAnchorUs = newestUs
            sessionPtsOffsetUs = 0L
        }
    }

    private fun drop(old: Segment) {
        old.doomed = true
        if (old.pins == 0) reclaimSegment(old)
    }

    private fun acquireSlab(): ByteArray = slabPool.removeLastOrNull() ?: run {
        allocatedSlabs++
        ByteArray(SlabBuffer.SLAB_SIZE)
    }

    private fun reclaimSegment(seg: Segment) {
        seg.file?.delete()
        seg.slabs?.let { buf ->
            if (closed) {
                buf.clear()
            } else {
                // The next segment needs about as many as the largest one here. More would only lie around.
                val keep = minOf(MAX_POOLED_SLABS, segments.maxOfOrNull { it.slabs?.slabCount ?: 0 } ?: 0)
                buf.drainSlabs { slab ->
                    if (slabPool.size < keep) slabPool.addLast(slab)
                }
            }
        }
    }

    companion object {
        const val DEFAULT_SEGMENT_US = 10_000_000L
        /**
         * Shorter in memory, where a segment costs no file: up to one more than the clip length is held. Keyframes come every
         * 2 s, so this makes 4 s segments even when one is a little early.
         */
        const val MEMORY_SEGMENT_US = 3_000_000L
        /** Gaps up to 250 ms across a capture restart are preserved verbatim; larger or non-monotonic jumps are bridged. */
        const val MAX_NATURAL_GAP_US = 250_000L
        /** Bridged step (~1 frame at 30 fps) inserted between sessions when compacting a restart gap. */
        const val BRIDGE_GAP_US = 33_333L
        /** Max recycled 256 KiB slabs kept in the pool (~20 MiB) to eliminate steady-state GC churn. */
        private const val MAX_POOLED_SLABS = 80

        /** Creates an in-memory slab-backed [SegmentRing] with zero disk writes during recording. */
        fun inMemory(windowUs: Long, segmentUs: Long = MEMORY_SEGMENT_US): SegmentRing =
            SegmentRing(dir = null, windowUs = windowUs, segmentUs = segmentUs)

        /** Computes the PTS offset applied to a new session so timestamps stay monotonic and free of long restart freezes. */
        fun computeSessionOffset(previousNewestUs: Long, firstSamplePtsUs: Long): Long {
            if (previousNewestUs == Long.MIN_VALUE) return 0L
            val gap = firstSamplePtsUs - previousNewestUs
            return if (gap <= 0L || gap > MAX_NATURAL_GAP_US) {
                (previousNewestUs + BRIDGE_GAP_US) - firstSamplePtsUs
            } else {
                0L
            }
        }

        /** Start of a clip of [clipUs] ending at [newestUs], given the buffered keyframe times in order. */
        fun cutStart(keyframesUs: List<Long>, newestUs: Long, clipUs: Long): Long? {
            if (keyframesUs.isEmpty()) return null
            return keyframesUs.lastOrNull { it <= newestUs - clipUs } ?: keyframesUs.first()
        }

        /** Estimated bytes held in the ring itself ([windowUs] + one spare [segmentUs]). */
        fun ringBudgetBytes(windowUs: Long, bitsPerSecond: Long, segmentUs: Long = DEFAULT_SEGMENT_US): Long {
            val bytesPerUs = bitsPerSecond / 8.0 / 1_000_000.0
            return ((windowUs + segmentUs) * bytesPerUs).toLong()
        }

        /** Estimated bytes for a single saved clip of [clipUs] at [bitsPerSecond]. */
        fun clipBytes(clipUs: Long, bitsPerSecond: Long): Long {
            val bytesPerUs = bitsPerSecond / 8.0 / 1_000_000.0
            return (clipUs * bytesPerUs).toLong()
        }

        /** Disk the buffer needs at [bitsPerSecond], with one spare segment and the clip a save writes next to it. */
        fun diskBudgetBytes(windowUs: Long, bitsPerSecond: Long, segmentUs: Long = DEFAULT_SEGMENT_US): Long {
            val bytesPerUs = bitsPerSecond / 8.0 / 1_000_000.0
            return ((2 * windowUs + segmentUs) * bytesPerUs).toLong()
        }
    }
}

/**
 * Append-only chunked byte storage using fixed-size [ByteArray] slabs. Avoids giant array doubling/copying and lets
 * readers safely read `[0, byteLimit)` lock-free from a snapshot while appends continue past `byteLimit`.
 */
internal class SlabBuffer(private val slabSize: Int = SLAB_SIZE) {
    private val slabs = ArrayList<ByteArray>()
    var size: Long = 0L
        private set
    val slabCount: Int get() = slabs.size

    fun write(src: ByteArray, srcOff: Int, len: Int, allocate: () -> ByteArray) {
        var remaining = len
        var off = srcOff
        while (remaining > 0) {
            val slabIdx = (size / slabSize).toInt()
            val slabOff = (size % slabSize).toInt()
            if (slabIdx == slabs.size) slabs.add(allocate())
            val slab = slabs[slabIdx]
            val copy = minOf(remaining, slabSize - slabOff)
            System.arraycopy(src, off, slab, slabOff, copy)
            size += copy
            off += copy
            remaining -= copy
        }
    }

    fun snapshotUpTo(byteLimit: Long): Array<ByteArray> {
        if (byteLimit <= 0L) return emptyArray()
        val count = ((byteLimit + slabSize - 1) / slabSize).toInt().coerceAtMost(slabs.size)
        return Array(count) { slabs[it] }
    }

    fun drainSlabs(recycle: (ByteArray) -> Unit) {
        for (i in 0 until slabs.size) recycle(slabs[i])
        slabs.clear()
        size = 0L
    }

    fun clear() {
        slabs.clear()
        size = 0L
    }

    companion object {
        const val SLAB_SIZE = 256 * 1024
    }
}

/** Lock-free [InputStream] over a snapshot of [SlabBuffer] slabs within `[pos, end)`. */
internal class SlabInputStream(
    private val slabs: Array<ByteArray>,
    private val slabSize: Int,
    private var pos: Long,
    private val end: Long,
) : InputStream() {
    override fun read(): Int {
        if (pos >= end) return -1
        val slabIdx = (pos / slabSize).toInt()
        val slabOff = (pos % slabSize).toInt()
        pos++
        return slabs[slabIdx][slabOff].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val remaining = end - pos
        if (remaining <= 0L) return -1
        var toRead = minOf(len.toLong(), remaining).toInt()
        var dstOff = off
        var totalRead = 0
        while (toRead > 0) {
            val slabIdx = (pos / slabSize).toInt()
            val slabOff = (pos % slabSize).toInt()
            val take = minOf(toRead, slabSize - slabOff)
            System.arraycopy(slabs[slabIdx], slabOff, b, dstOff, take)
            pos += take
            dstOff += take
            toRead -= take
            totalRead += take
        }
        return totalRead
    }

    override fun skip(n: Long): Long {
        if (n <= 0L) return 0L
        val remaining = end - pos
        if (remaining <= 0L) return 0L
        val advance = minOf(n, remaining)
        pos += advance
        return advance
    }
}

/** What a save reads: byte ranges of segments (in-memory slabs or files), in order, and the clip's time span. */
class ClipPlan(
    val formats: Map<Track, TrackFormat>,
    val pieces: List<Piece>,
    val startUs: Long,
    val endUs: Long,
) {
    class Piece(
        val file: File?,
        val from: Long,
        val to: Long,
        val videoFormat: TrackFormat,
        val audioFormat: TrackFormat? = null,
        val hasAudio: Boolean = audioFormat != null,
        internal val slabs: Array<ByteArray>? = null,
        internal val slabSize: Int = SlabBuffer.SLAB_SIZE,
    ) {
        /** Zero-allocation sample iteration within `[startUs, endUs]` using a reusable [scratch] buffer. */
        fun forEachSampleRaw(
            startUs: Long,
            endUs: Long,
            scratch: RecordCodec.SampleScratch,
            trackFilter: Track? = null,
            block: (track: Track, ptsUs: Long, key: Boolean, data: ByteArray, size: Int) -> Unit,
        ) {
            if (from >= to) return
            val rawStream: InputStream = when {
                slabs != null -> SlabInputStream(slabs, slabSize, from, to)
                file != null -> BufferedInputStream(FileInputStream(file), 1 shl 16)
                else -> return
            }
            DataInputStream(rawStream).use { input ->
                if (slabs == null) {
                    var skipped = 0L
                    while (skipped < from) {
                        val n = input.skip(from - skipped)
                        if (n <= 0) return@use
                        skipped += n
                    }
                }
                var at = from
                while (at < to) {
                    var sampleBytes = 0L
                    val more = RecordCodec.readInto(
                        input = input,
                        scratch = scratch,
                        trackFilter = trackFilter,
                        onSample = { track, ptsUs, key, data, size ->
                            sampleBytes = RecordCodec.sampleSize(size)
                            if (ptsUs in startUs..endUs) {
                                block(track, ptsUs, key, data, size)
                            }
                        },
                        onFormat = { _, _ -> },
                        onFailed = { _ -> },
                        onSkippedSample = { size ->
                            sampleBytes = RecordCodec.sampleSize(size)
                        },
                    )
                    if (!more || sampleBytes == 0L) break
                    at += sampleBytes
                }
            }
        }

        /** Reads this piece's samples in stream order within `[startUs, endUs]`. */
        fun forEachSample(startUs: Long, endUs: Long, block: (Record.Sample) -> Unit) {
            val scratch = RecordCodec.SampleScratch()
            forEachSampleRaw(startUs, endUs, scratch) { track, ptsUs, key, data, size ->
                block(Record.Sample(track, ptsUs, key, data.copyOf(size)))
            }
        }
    }

    val durationUs: Long get() = endUs - startUs

    /** True when pieces differ in video resolution/codec config and must be stitched via transcode. */
    val needsVideoTranscode: Boolean
        get() {
            val target = formats[Track.VIDEO] ?: return false
            return pieces.any { !it.videoFormat.videoMatches(target) }
        }

    /**
     * Pieces in a row with the same video format, for one decoder each. After a still screen a piece can start on a frame
     * that builds on the piece before it, so a decoder of its own couldn't read it.
     */
    internal val videoRuns: List<List<Piece>>
        get() = buildList<MutableList<Piece>> {
            for (p in pieces) {
                val run = lastOrNull()
                if (run != null && run.last().videoFormat.videoMatches(p.videoFormat)) run += p else add(mutableListOf(p))
            }
        }

    /** True when the clip has an audio track but some pieces lack matching audio (silence fill needed). */
    val needsAudioSilenceFill: Boolean
        get() {
            val target = formats[Track.AUDIO] ?: return false
            return pieces.any { !it.hasAudio || it.audioFormat?.audioMatches(target) != true }
        }

    /** True when the clip's audio track is raw PCM and must be AAC-encoded during save. */
    val needsAudioEncode: Boolean
        get() = formats[Track.AUDIO]?.isRawPcm == true

    /** True when all pieces can be remuxed directly with zero re-encoding and no silence synthesis. */
    val isFastPath: Boolean get() = !needsVideoTranscode && !needsAudioSilenceFill && !needsAudioEncode

    /** Zero-allocation stream-order sample iteration across all pieces. */
    fun forEachSampleRaw(
        scratch: RecordCodec.SampleScratch = RecordCodec.SampleScratch(),
        trackFilter: Track? = null,
        block: (track: Track, ptsUs: Long, key: Boolean, data: ByteArray, size: Int) -> Unit,
    ) {
        for (p in pieces) {
            p.forEachSampleRaw(startUs, endUs, scratch, trackFilter, block)
        }
    }

    /** The clip's samples in stream order. Audio from before the first frame is skipped. */
    fun forEachSample(block: (Record.Sample) -> Unit) {
        val scratch = RecordCodec.SampleScratch()
        for (p in pieces) {
            p.forEachSampleRaw(startUs, endUs, scratch) { track, ptsUs, key, data, size ->
                block(Record.Sample(track, ptsUs, key, data.copyOf(size)))
            }
        }
    }
}
