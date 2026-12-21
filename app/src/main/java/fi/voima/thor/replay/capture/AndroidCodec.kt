package fi.voima.thor.replay.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.view.Surface
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.TrackFormat
import java.nio.ByteOrder

/** A started [MediaCodec] as an [Encoder]. Output is copied into one reused array, read on one thread. */
internal open class CodecEncoder(private val codec: MediaCodec) : Encoder {
    private val info = MediaCodec.BufferInfo()
    private val syncFrameParams = Bundle(1).apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
    private var scratch = ByteArray(64 * 1024)
    private val reusableOutput = EncoderOutput.Buffer(0, 0L, key = false, config = false, bytes = scratch, size = 0)

    override fun dequeueOutput(timeoutUs: Long): EncoderOutput {
        val index = codec.dequeueOutputBuffer(info, timeoutUs)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) return EncoderOutput.Format(trackFormat(codec.outputFormat))
        if (index < 0) return EncoderOutput.None
        val buffer = codec.getOutputBuffer(index)
        val size = if (buffer == null) 0 else info.size
        if (scratch.size < size) scratch = ByteArray(size * 2)
        if (buffer != null && size > 0) {
            buffer.position(info.offset)
            buffer.get(scratch, 0, size)
        }
        reusableOutput.index = index
        reusableOutput.ptsUs = info.presentationTimeUs
        reusableOutput.key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        reusableOutput.config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        reusableOutput.bytes = scratch
        reusableOutput.size = size
        return reusableOutput
    }

    override fun release(index: Int) = codec.releaseOutputBuffer(index, false)

    override fun requestKeyframe() = codec.setParameters(syncFrameParams)

    override fun dequeueInput(timeoutUs: Long): Int = codec.dequeueInputBuffer(timeoutUs)

    override fun queueInput(index: Int, pcm: ShortArray, samples: Int, ptsUs: Long) {
        val buffer = checkNotNull(codec.getInputBuffer(index)) { "no input buffer $index" }
        buffer.clear()
        buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, 0, samples)
        codec.queueInputBuffer(index, 0, samples * 2, ptsUs, 0)
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }
}

private class SurfaceEncoder(codec: MediaCodec, override val surface: Surface) : CodecEncoder(codec), VideoEncoder<Surface> {
    override fun close() {
        super.close()
        runCatching { surface.release() }
    }
}

internal fun trackFormat(f: MediaFormat): TrackFormat {
    val mime = f.getString(MediaFormat.KEY_MIME)!!
    val csd = listOf("csd-0", "csd-1", "csd-2").mapNotNull { key ->
        f.getByteBuffer(key)?.let { b -> ByteArray(b.remaining()).also { b.duplicate().get(it) } }
    }
    return if (mime.startsWith("video/")) {
        TrackFormat(mime, f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT), csd = csd)
    } else {
        TrackFormat(mime, sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), csd = csd)
    }
}

/** The hardware H.264 encoder with its input surface, started; null when any step fails. */
internal fun openAvc(width: Int, height: Int, fps: Int, bitRate: Int): VideoEncoder<Surface>? {
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
        setInteger(MediaFormat.KEY_PRIORITY, 1)
    }
    val codec = runCatching { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }
        .getOrElse { captureLog("no AVC encoder", it); return null }
    var surface: Surface? = null
    return try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
        SurfaceEncoder(codec, surface)
    } catch (t: Exception) {
        captureLog("AVC encoder did not start", t)
        runCatching { codec.release() }
        runCatching { surface?.release() }
        null
    }
}

/** AAC-LC at 48 kHz stereo, started; null when any step fails. */
internal fun openAac(): Encoder? {
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, ReplayPrefs.AUDIO_BIT_RATE)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, TickPacer.MAX_TAKE * TICK_SAMPLES * 2)
        setInteger(MediaFormat.KEY_PRIORITY, 1)
    }
    val codec = runCatching { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC) }
        .getOrElse { captureLog("no AAC encoder", it); return null }
    return try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        CodecEncoder(codec)
    } catch (t: Exception) {
        captureLog("AAC encoder did not start", t)
        runCatching { codec.release() }
        null
    }
}
