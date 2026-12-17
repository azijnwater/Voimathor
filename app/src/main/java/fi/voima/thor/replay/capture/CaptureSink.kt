package fi.voima.thor.replay.capture

import fi.voima.thor.replay.CaptureFailure
import fi.voima.thor.replay.Track
import fi.voima.thor.replay.TrackFormat

/** Where both encoders' output goes. The video and audio output threads both call it, so it must be thread-safe. */
interface CaptureSink {
    fun format(track: Track, format: TrackFormat)

    /** The first [length] bytes of [bytes] are one encoded sample. [bytes] is reused once this returns. */
    fun sample(track: Track, key: Boolean, ptsUs: Long, bytes: ByteArray, length: Int)

    fun fail(reason: CaptureFailure)
}

/** What one wait for encoder output gives back. */
sealed interface EncoderOutput {
    data object None : EncoderOutput

    class Format(val format: TrackFormat) : EncoderOutput

    /** An output buffer already copied into [bytes]. [index] must go back through [Encoder.release]. */
    class Buffer(
        var index: Int,
        var ptsUs: Long,
        var key: Boolean,
        var config: Boolean,
        var bytes: ByteArray,
        var size: Int,
    ) : EncoderOutput
}

/** A started encoder, as the capture loops see it. */
interface Encoder {
    fun dequeueOutput(timeoutUs: Long): EncoderOutput

    fun release(index: Int)

    fun requestKeyframe()

    /** An input buffer index, or -1 when none came within [timeoutUs]. */
    fun dequeueInput(timeoutUs: Long): Int

    fun queueInput(index: Int, pcm: ShortArray, samples: Int, ptsUs: Long)

    /** Stops and releases the encoder and anything it owns. Swallows its own errors. */
    fun close()
}
