package fi.voima.thor.replay

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException

enum class Track { VIDEO, AUDIO }

/** What MediaMuxer needs to add a track: the codec, its size or sample layout, and the codec-specific data. */
class TrackFormat(
    val mime: String,
    val width: Int = 0,
    val height: Int = 0,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val csd: List<ByteArray> = emptyList(),
)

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
    private const val FORMAT = 1
    private const val SAMPLE = 2
    private const val FAILED = 3
    private const val MAX_SAMPLE = 16 shl 20

    /** Bytes [write] uses for a sample, so callers can track file offsets without asking the stream. */
    fun sampleSize(s: Record.Sample): Long = 1L + 1 + 1 + 8 + 4 + s.data.size

    /** A sample straight from an encoder's scratch buffer, without building a [Record.Sample]. */
    fun writeSample(out: DataOutputStream, track: Track, key: Boolean, ptsUs: Long, data: ByteArray, size: Int) {
        out.writeByte(SAMPLE)
        out.writeByte(track.ordinal)
        out.writeBoolean(key)
        out.writeLong(ptsUs)
        out.writeInt(size)
        out.write(data, 0, size)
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

    /** The next record, or null at a clean end of stream. Throws on a truncated or corrupt record. */
    fun read(input: DataInputStream): Record? {
        val tag = input.read()
        if (tag < 0) return null
        return when (tag) {
            SAMPLE -> {
                val track = Track.entries[input.readUnsignedByte()]
                val key = input.readBoolean()
                val pts = input.readLong()
                val size = input.readInt()
                require(size in 0..MAX_SAMPLE) { "sample size $size" }
                Record.Sample(track, pts, key, ByteArray(size).also { input.readFully(it) })
            }
            FORMAT -> {
                val track = Track.entries[input.readUnsignedByte()]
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
            FAILED -> Record.Failed(CaptureFailure.entries[input.readUnsignedByte()])
            else -> throw EOFException("unknown record tag $tag")
        }
    }
}
