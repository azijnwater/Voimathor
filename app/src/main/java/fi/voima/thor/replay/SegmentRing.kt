package fi.voima.thor.replay

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.EnumMap

/**
 * The replay buffer: encoded samples on disk as rolling segment files, each starting on a video keyframe.
 *
 * Samples before the first keyframe are dropped. A new segment starts on the first keyframe at least [segmentUs]
 * after the current one began. The oldest segment is deleted once the next one alone still reaches [windowUs] back
 * from the newest sample, so disk use stays at about [windowUs] + [segmentUs] of stream.
 *
 * A save takes a [ClipPlan] (pinning the files it names) and reads them while recording goes on; files pruned while
 * a plan is out are deleted when the last plan is released. All methods are thread-safe.
 */
class SegmentRing(
    private val dir: File,
    private val windowUs: Long,
    private val segmentUs: Long = DEFAULT_SEGMENT_US,
) {
    private class KeyPoint(val ptsUs: Long, val offset: Long)

    private class Segment(val file: File, val startUs: Long) {
        val keyframes = ArrayList<KeyPoint>()
        var bytes = 0L
    }

    private val formats = EnumMap<Track, TrackFormat>(Track::class.java)
    private val segments = ArrayDeque<Segment>()
    private var out: DataOutputStream? = null
    private var newestUs = Long.MIN_VALUE
    private var lastAudioUs = Long.MIN_VALUE
    private var nextIndex = 0
    private var pins = 0
    private val doomed = ArrayList<File>()
    private var closed = false

    init {
        dir.mkdirs()
    }

    @Synchronized fun setFormat(track: Track, format: TrackFormat) {
        formats[track] = format
    }

    @Synchronized fun append(s: Record.Sample) {
        if (closed) return
        val current = segments.lastOrNull()
        if (s.track == Track.VIDEO && s.key && (current == null || s.ptsUs - current.startUs >= segmentUs)) rotate(s.ptsUs)
        val seg = segments.lastOrNull() ?: return
        if (s.track == Track.VIDEO && s.key) seg.keyframes += KeyPoint(s.ptsUs, seg.bytes)
        RecordCodec.write(out!!, s)
        seg.bytes += RecordCodec.sampleSize(s)
        if (s.ptsUs > newestUs) newestUs = s.ptsUs
        if (s.track == Track.AUDIO) lastAudioUs = s.ptsUs
        prune()
    }

    /** How far back a save can reach right now. */
    @get:Synchronized val bufferedUs: Long
        get() = segments.firstOrNull()?.let { (newestUs - it.startUs).coerceAtLeast(0) } ?: 0

    @get:Synchronized val bytesOnDisk: Long get() = segments.sumOf { it.bytes }

    /**
     * The last [clipUs] of the buffer, starting on a keyframe: the latest one at or before (newest - [clipUs]), so the
     * clip is at least that long when enough is buffered, or the oldest one when less is. Null before any keyframe.
     * Release the plan with [release] when done reading.
     */
    @Synchronized fun plan(clipUs: Long): ClipPlan? {
        if (closed || formats[Track.VIDEO] == null) return null
        out?.flush()
        val keys = segments.flatMap { seg -> seg.keyframes.map { seg to it } }
        val startUs = cutStart(keys.map { it.second.ptsUs }, newestUs, clipUs) ?: return null
        val (first, key) = keys.first { it.second.ptsUs == startUs }
        val pieces = segments.dropWhile { it !== first }.map { seg ->
            ClipPlan.Piece(seg.file, if (seg === first) key.offset else 0L, seg.bytes)
        }
        pins++
        // MediaMuxer can't finish a file with an empty track, so audio goes in only if the clip has some.
        val clipFormats = EnumMap(formats).apply { if (lastAudioUs < startUs) remove(Track.AUDIO) }
        return ClipPlan(clipFormats, pieces, startUs, newestUs)
    }

    @Synchronized fun release(@Suppress("UNUSED_PARAMETER") plan: ClipPlan) {
        pins = (pins - 1).coerceAtLeast(0)
        if (pins == 0) deleteDoomed()
    }

    /** Stops taking samples and deletes the buffer (files a plan still reads go when it is released). */
    @Synchronized fun close() {
        if (closed) return
        closed = true
        runCatching { out?.close() }
        out = null
        segments.forEach { doomed += it.file }
        segments.clear()
        if (pins == 0) {
            deleteDoomed()
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    private fun rotate(startUs: Long) {
        runCatching { out?.close() }
        val file = File(dir, "seg-${nextIndex++}.bin")
        out = DataOutputStream(BufferedOutputStream(FileOutputStream(file), 1 shl 16))
        segments.addLast(Segment(file, startUs))
    }

    private fun prune() {
        while (segments.size >= 2 && segments[1].startUs <= newestUs - windowUs) doomed += segments.removeFirst().file
        if (pins == 0) deleteDoomed()
    }

    private fun deleteDoomed() {
        doomed.forEach { it.delete() }
        doomed.clear()
    }

    companion object {
        const val DEFAULT_SEGMENT_US = 10_000_000L

        /** Start of a clip of [clipUs] ending at [newestUs], given the buffered keyframe times in order. */
        fun cutStart(keyframesUs: List<Long>, newestUs: Long, clipUs: Long): Long? {
            if (keyframesUs.isEmpty()) return null
            return keyframesUs.lastOrNull { it <= newestUs - clipUs } ?: keyframesUs.first()
        }

        /** Disk the buffer needs at [bitsPerSecond], with one spare segment and the clip a save writes next to it. */
        fun diskBudgetBytes(windowUs: Long, bitsPerSecond: Long, segmentUs: Long = DEFAULT_SEGMENT_US): Long {
            val bytesPerUs = bitsPerSecond / 8.0 / 1_000_000.0
            return ((2 * windowUs + segmentUs) * bytesPerUs).toLong()
        }
    }
}

/** What a save reads: byte ranges of segment files, in order, and the clip's time span. */
class ClipPlan(
    val formats: Map<Track, TrackFormat>,
    val pieces: List<Piece>,
    val startUs: Long,
    val endUs: Long,
) {
    class Piece(val file: File, val from: Long, val to: Long)

    val durationUs: Long get() = endUs - startUs

    /** The clip's samples in stream order. Audio from before the first frame is skipped. */
    fun forEachSample(block: (Record.Sample) -> Unit) {
        for (p in pieces) {
            DataInputStream(BufferedInputStream(FileInputStream(p.file), 1 shl 16)).use { input ->
                var skipped = 0L
                while (skipped < p.from) {
                    val n = input.skip(p.from - skipped)
                    if (n <= 0) return@use
                    skipped += n
                }
                var at = p.from
                while (at < p.to) {
                    val s = RecordCodec.read(input) as? Record.Sample ?: break
                    at += RecordCodec.sampleSize(s)
                    if (s.ptsUs < startUs || s.ptsUs > endUs) continue
                    block(s)
                }
            }
        }
    }
}
