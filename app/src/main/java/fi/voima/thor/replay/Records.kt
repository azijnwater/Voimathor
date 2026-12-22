package fi.voima.thor.replay

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.RandomAccessFile

enum class Track { VIDEO, AUDIO }

/** What MediaMuxer needs to add a track: the codec, its size or sample layout, and the codec-specific data. */
class TrackFormat(
    val mime: String,
    val width: Int = 0,
    val height: Int = 0,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val csd: List<ByteArray> = emptyList(),
) {
    /** True when this audio track carries uncompressed 16-bit little-endian PCM to be AAC-encoded on save. */
    val isRawPcm: Boolean get() = mime == MIME_AUDIO_RAW

    /** True when two video formats can be remuxed into a single MP4 track without re-encoding. */
    fun videoMatches(other: TrackFormat): Boolean =
        mime == other.mime && width == other.width && height == other.height && csdMatches(other)

    /** True when two audio formats can be remuxed into a single MP4 track without re-encoding. */
    fun audioMatches(other: TrackFormat): Boolean =
        mime == other.mime && sampleRate == other.sampleRate && channels == other.channels && csdMatches(other)

    private fun csdMatches(other: TrackFormat): Boolean {
        if (csd.size != other.csd.size) return false
        for (i in csd.indices) {
            if (!csd[i].contentEquals(other.csd[i])) return false
        }
        return true
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TrackFormat) return false
        return mime == other.mime &&
            width == other.width &&
            height == other.height &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            csdMatches(other)
    }

    override fun hashCode(): Int {
        var result = mime.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + sampleRate
        result = 31 * result + channels
        for (bytes in csd) result = 31 * result + bytes.contentHashCode()
        return result
    }

    companion object {
        const val MIME_AUDIO_RAW = "audio/raw"
    }
}

/** Why the capture process gave up. Sent once over the stream, just before it closes. */
enum class CaptureFailure { MIRROR, ENCODER, PEER }

/**
 * One unit of the capture stream: the root process writes these to the socket, and the app stores the samples in
 * segment files in the same encoding. Timestamps are CLOCK_MONOTONIC microseconds, shared by both tracks.
 */
sealed interface Record {
    class Format(val track: Track, val format: TrackFormat) : Record
    class Sample(val track: Track, val ptsUs: Long, val key: Boolean, val data: ByteArray) : Record
    class Failed(val reason: CaptureFailure) : Record
}

object RecordCodec {
    @PublishedApi internal const val FORMAT = 1
    @PublishedApi internal const val SAMPLE = 2
    @PublishedApi internal const val FAILED = 3
    @PublishedApi internal const val MAX_SAMPLE = 16 shl 20

    @PublishedApi internal fun decodeTrack(ordinal: Int): Track =
        Track.entries.getOrNull(ordinal) ?: throw EOFException("unknown track $ordinal")

    @PublishedApi internal fun decodeFailure(ordinal: Int): CaptureFailure =
        CaptureFailure.entries.getOrNull(ordinal) ?: throw EOFException("unknown failure $ordinal")

    /** Bytes [write] uses for a sample, so callers can track file offsets without asking the stream. */
    fun sampleSize(s: Record.Sample): Long = sampleSize(s.data.size)

    fun sampleSize(dataSize: Int): Long = 1L + 1 + 1 + 8 + 4 + dataSize

    /** Encodes a [HEADER_SIZE]-byte sample record header into [dst] without allocating. */
    fun encodeSampleHeader(track: Track, key: Boolean, ptsUs: Long, size: Int, dst: ByteArray) {
        dst[0] = SAMPLE.toByte()
        dst[1] = track.ordinal.toByte()
        dst[2] = if (key) 1 else 0
        dst[3] = (ptsUs ushr 56).toByte()
        dst[4] = (ptsUs ushr 48).toByte()
        dst[5] = (ptsUs ushr 40).toByte()
        dst[6] = (ptsUs ushr 32).toByte()
        dst[7] = (ptsUs ushr 24).toByte()
        dst[8] = (ptsUs ushr 16).toByte()
        dst[9] = (ptsUs ushr 8).toByte()
        dst[10] = ptsUs.toByte()
        dst[11] = (size ushr 24).toByte()
        dst[12] = (size ushr 16).toByte()
        dst[13] = (size ushr 8).toByte()
        dst[14] = size.toByte()
    }

    /** A sample straight from an encoder's scratch buffer, without building a [Record.Sample]. */
    fun writeSample(
        out: DataOutputStream,
        track: Track,
        key: Boolean,
        ptsUs: Long,
        data: ByteArray,
        size: Int,
        header: ByteArray? = null,
    ) {
        if (header != null && header.size >= HEADER_SIZE) {
            encodeSampleHeader(track, key, ptsUs, size, header)
            out.write(header, 0, HEADER_SIZE)
        } else {
            out.writeByte(SAMPLE)
            out.writeByte(track.ordinal)
            out.writeBoolean(key)
            out.writeLong(ptsUs)
            out.writeInt(size)
        }
        out.write(data, 0, size)
    }

    const val HEADER_SIZE = 15

    /** After a short disk write, walk only the length fields after the last complete keyframe. */
    internal fun completeSampleEnd(input: RandomAccessFile, from: Long, limit: Long): Long {
        var end = from
        while (limit - end >= HEADER_SIZE) {
            input.seek(end + HEADER_SIZE - Int.SIZE_BYTES)
            val size = input.readInt()
            if (size !in 0..MAX_SAMPLE || sampleSize(size) > limit - end) break
            end += sampleSize(size)
        }
        return end
    }

    fun write(out: DataOutputStream, r: Record) {
        when (r) {
            is Record.Sample -> writeSample(out, r.track, r.key, r.ptsUs, r.data, r.data.size)
            is Record.Format -> {
                val f = r.format
                out.writeByte(FORMAT)
                out.writeByte(r.track.ordinal)
                out.writeUTF(f.mime)
                out.writeInt(f.width)
                out.writeInt(f.height)
                out.writeInt(f.sampleRate)
                out.writeInt(f.channels)
                out.writeByte(f.csd.size)
                f.csd.forEach { out.writeInt(it.size); out.write(it) }
            }
            is Record.Failed -> {
                out.writeByte(FAILED)
                out.writeByte(r.reason.ordinal)
            }
        }
    }

    /** Reusable scratch buffer for zero-allocation sample reads in [readInto]. */
    class SampleScratch(initialSize: Int = 64 * 1024) {
        @PublishedApi internal val header = ByteArray(HEADER_SIZE - 1)
        var data = ByteArray(initialSize)
            private set

        fun ensure(size: Int): ByteArray {
            if (data.size < size) data = ByteArray(maxOf(size, data.size * 2))
            return data
        }
    }

    /** Skips exactly [bytes] from [input], throwing [EOFException] if EOF is reached early. */
    fun skipExact(input: DataInputStream, bytes: Int) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = input.skipBytes(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                if (input.read() < 0) throw EOFException("unexpected EOF skipping $remaining bytes")
                remaining--
            }
        }
    }

    /**
     * Streams the next record without allocating per-sample byte arrays: invokes [onSample] with [scratch]'s array
     * (valid only for the duration of the callback), [onFormat] for formats, or [onFailed] for failures.
     * When [trackFilter] is non-null, samples for other tracks have their payload skipped without copying into
     * [scratch] and invoke [onSkippedSample] with the skipped payload byte length.
     * Returns false at clean EOF.
     */
    inline fun readInto(
        input: DataInputStream,
        scratch: SampleScratch,
        trackFilter: Track? = null,
        onSample: (track: Track, ptsUs: Long, key: Boolean, data: ByteArray, size: Int) -> Unit,
        onFormat: (track: Track, format: TrackFormat) -> Unit,
        onFailed: (reason: CaptureFailure) -> Unit,
        onSkippedSample: (size: Int) -> Unit = {},
    ): Boolean {
        val tag = input.read()
        if (tag < 0) return false
        when (tag) {
            SAMPLE -> {
                val h = scratch.header
                input.readFully(h, 0, HEADER_SIZE - 1)
                val track = decodeTrack(h[0].toInt() and 0xFF)
                val key = h[1].toInt() != 0
                val pts = ((h[2].toLong() and 0xFF) shl 56) or
                    ((h[3].toLong() and 0xFF) shl 48) or
                    ((h[4].toLong() and 0xFF) shl 40) or
                    ((h[5].toLong() and 0xFF) shl 32) or
                    ((h[6].toLong() and 0xFF) shl 24) or
                    ((h[7].toLong() and 0xFF) shl 16) or
                    ((h[8].toLong() and 0xFF) shl 8) or
                    (h[9].toLong() and 0xFF)
                val size = ((h[10].toInt() and 0xFF) shl 24) or
                    ((h[11].toInt() and 0xFF) shl 16) or
                    ((h[12].toInt() and 0xFF) shl 8) or
                    (h[13].toInt() and 0xFF)
                require(size in 0..MAX_SAMPLE) { "sample size $size" }
                if (trackFilter != null && track != trackFilter) {
                    skipExact(input, size)
                    onSkippedSample(size)
                } else {
                    val buf = scratch.ensure(size)
                    input.readFully(buf, 0, size)
                    onSample(track, pts, key, buf, size)
                }
            }
            FORMAT -> {
                val track = decodeTrack(input.readUnsignedByte())
                val mime = input.readUTF()
                val w = input.readInt()
                val h = input.readInt()
                val rate = input.readInt()
                val ch = input.readInt()
                val csd = List(input.readUnsignedByte()) {
                    val n = input.readInt()
                    require(n in 0..MAX_SAMPLE) { "csd size $n" }
                    ByteArray(n).also { input.readFully(it) }
                }
                onFormat(track, TrackFormat(mime, w, h, rate, ch, csd))
            }
            FAILED -> onFailed(decodeFailure(input.readUnsignedByte()))
            else -> throw EOFException("unknown record tag $tag")
        }
        return true
    }

    /** The next record, or null at a clean end of stream. Throws on a truncated or corrupt record. */
    fun read(input: DataInputStream): Record? {
        val tag = input.read()
        if (tag < 0) return null
        return when (tag) {
            SAMPLE -> {
                val track = decodeTrack(input.readUnsignedByte())
                val key = input.readBoolean()
                val pts = input.readLong()
                val size = input.readInt()
                require(size in 0..MAX_SAMPLE) { "sample size $size" }
                Record.Sample(track, pts, key, ByteArray(size).also { input.readFully(it) })
            }
            FORMAT -> {
                val track = decodeTrack(input.readUnsignedByte())
                val mime = input.readUTF()
                val w = input.readInt()
                val h = input.readInt()
                val rate = input.readInt()
                val ch = input.readInt()
                val csd = List(input.readUnsignedByte()) {
                    val n = input.readInt()
                    require(n in 0..MAX_SAMPLE) { "csd size $n" }
                    ByteArray(n).also { input.readFully(it) }
                }
                Record.Format(track, TrackFormat(mime, w, h, rate, ch, csd))
            }
            FAILED -> Record.Failed(decodeFailure(input.readUnsignedByte()))
            else -> throw EOFException("unknown record tag $tag")
        }
    }
}
