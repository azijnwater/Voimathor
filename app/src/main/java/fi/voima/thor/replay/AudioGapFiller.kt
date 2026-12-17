package fi.voima.thor.replay

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.nio.ByteBuffer

/**
 * Emits a continuous, strictly monotonic stream of audio samples covering `[0, durationUs]`,
 * synthesizing silent AAC frames across any leading, interior, or trailing gaps (e.g. when the
 * user switched Replay audio between Off and Game/Game+Mic mid-buffer).
 */
internal class AudioGapFiller(
    private val sampleRate: Int,
    private val durationUs: Long,
    private val silentFrame: ByteArray,
    private val emit: (ptsUs: Long, data: ByteArray) -> Unit,
) {
    private val frameUs: Long = (SAMPLES_PER_AAC_FRAME * 1_000_000L) / sampleRate.coerceAtLeast(1)
    private var lastEmittedPtsUs: Long = -1L

    /** Accepts a real audio sample at [relPtsUs] (relative to clip start). */
    fun onRealSample(relPtsUs: Long, data: ByteArray) {
        if (relPtsUs < 0L) return
        if (lastEmittedPtsUs < 0L) {
            fillSilence(fromUs = 0L, untilUs = relPtsUs)
        } else if (relPtsUs - lastEmittedPtsUs > GAP_THRESHOLD_US) {
            fillSilence(fromUs = lastEmittedPtsUs + frameUs, untilUs = relPtsUs)
        }
        if (relPtsUs > lastEmittedPtsUs) {
            emit(relPtsUs, data)
            lastEmittedPtsUs = relPtsUs
        }
    }

    /** Fills any trailing silence up to [durationUs] after all real samples have been processed. */
    fun finish() {
        val start = if (lastEmittedPtsUs < 0L) 0L else lastEmittedPtsUs + frameUs
        if (start < durationUs) {
            fillSilence(fromUs = start, untilUs = durationUs + frameUs)
        }
    }

    private fun fillSilence(fromUs: Long, untilUs: Long) {
        var idx = 0L
        while (true) {
            val pts = fromUs + (idx * SAMPLES_PER_AAC_FRAME * 1_000_000L) / sampleRate.coerceAtLeast(1)
            if (pts + frameUs > untilUs && untilUs <= durationUs) break
            if (pts >= durationUs) break
            if (pts > lastEmittedPtsUs) {
                emit(pts, silentFrame)
                lastEmittedPtsUs = pts
            }
            idx++
        }
    }

    companion object {
        const val SAMPLES_PER_AAC_FRAME = 1024L

        /** Gaps larger than ~100 ms (~4.5 AAC frames at 48 kHz) are filled with silent frames. */
        const val GAP_THRESHOLD_US = 100_000L

        /** Minimal valid raw AAC-LC stereo silent frame (ID_CPE zeroed + ID_END), fallback if encoder unavailable. */
        val FALLBACK_STEREO_SILENT_AAC: ByteArray = byteArrayOf(0x21, 0x10, 0x04, 0x60, 0x8c.toByte(), 0x1c)

        /**
         * Encodes a single silent AAC-LC frame matching [audioFormat]'s sample rate and channel count,
         * falling back to [FALLBACK_STEREO_SILENT_AAC] if the platform AAC encoder is unavailable.
         */
        fun encodeSilentAacFrame(audioFormat: TrackFormat): ByteArray {
            val rate = audioFormat.sampleRate.takeIf { it > 0 } ?: 48_000
            val channels = audioFormat.channels.takeIf { it > 0 } ?: 2
            return runCatching {
                val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                try {
                    val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, ReplayPrefs.AUDIO_BIT_RATE)
                    }
                    codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    codec.start()

                    val pcmBytes = ByteArray(SAMPLES_PER_AAC_FRAME.toInt() * channels * 2)
                    val info = MediaCodec.BufferInfo()
                    var queued = false
                    var result: ByteArray? = null

                    for (attempt in 0 until 40) {
                        if (!queued) {
                            val inIdx = codec.dequeueInputBuffer(10_000L)
                            if (inIdx >= 0) {
                                val buf: ByteBuffer = codec.getInputBuffer(inIdx)!!
                                buf.clear()
                                buf.put(pcmBytes)
                                codec.queueInputBuffer(inIdx, 0, pcmBytes.size, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                queued = true
                            }
                        }
                        val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                        if (outIdx >= 0) {
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && info.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)!!
                                outBuf.position(info.offset)
                                result = ByteArray(info.size).also { outBuf.get(it) }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (result != null || (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                    result ?: FALLBACK_STEREO_SILENT_AAC
                } finally {
                    runCatching { codec.stop() }
                    runCatching { codec.release() }
                }
            }.getOrDefault(FALLBACK_STEREO_SILENT_AAC)
        }
    }
}
