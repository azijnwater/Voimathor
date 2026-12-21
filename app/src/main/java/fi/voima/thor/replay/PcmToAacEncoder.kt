package fi.voima.thor.replay

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Emits a continuous, strictly monotonic stream of raw 16-bit interleaved PCM chunks covering `[0, durationUs]`,
 * synthesizing zeroed PCM bytes across leading, interior, or trailing gaps larger than [gapThresholdUs]
 * (e.g. when the user toggled Replay audio between Off and Game/Game+Mic mid-buffer).
 */
internal class PcmGapFiller(
    sampleRate: Int,
    channels: Int,
    private val durationUs: Long,
    private val gapThresholdUs: Long = GAP_THRESHOLD_US,
    private val emit: (ptsUs: Long, data: ByteArray, offset: Int, length: Int) -> Unit,
) {
    private val rate: Int = sampleRate.coerceAtLeast(1)
    private val bytesPerFrame: Int = channels.coerceAtLeast(1) * 2
    private val silenceChunkFrames: Int = (rate / 10).coerceAtLeast(1024)
    private val silenceBuf = ByteArray(silenceChunkFrames * bytesPerFrame)

    private var nextExpectedPtsUs: Long = 0L
    private var hasEmitted: Boolean = false

    /** Accepts a real PCM chunk at [relPtsUs] (relative to clip start) with [length] valid bytes in [data]. */
    fun onRealSample(relPtsUs: Long, data: ByteArray, length: Int) {
        if (relPtsUs < 0L || length < bytesPerFrame) return
        val alignedLen = (length / bytesPerFrame) * bytesPerFrame
        val chunkFrames = (alignedLen / bytesPerFrame).toLong()
        val chunkDurationUs = framesToUs(chunkFrames)

        if (!hasEmitted) {
            if (relPtsUs > gapThresholdUs) {
                fillSilence(fromUs = 0L, untilUs = relPtsUs)
            }
        } else {
            val gapUs = relPtsUs - nextExpectedPtsUs
            if (gapUs > gapThresholdUs) {
                fillSilence(fromUs = nextExpectedPtsUs, untilUs = relPtsUs)
            }
        }

        val emitPts = if (hasEmitted) {
            if (relPtsUs + chunkDurationUs <= nextExpectedPtsUs) return
            maxOf(relPtsUs, nextExpectedPtsUs)
        } else {
            relPtsUs
        }

        emit(emitPts, data, 0, alignedLen)
        nextExpectedPtsUs = emitPts + chunkDurationUs
        hasEmitted = true
    }

    /** Fills any trailing silence up to [durationUs] after all real PCM chunks have been processed. */
    fun finish() {
        val start = if (hasEmitted) nextExpectedPtsUs else 0L
        if (durationUs > start && (!hasEmitted || durationUs - start > gapThresholdUs)) {
            fillSilence(fromUs = start, untilUs = durationUs)
        }
    }

    private fun fillSilence(fromUs: Long, untilUs: Long) {
        val totalUs = untilUs - fromUs
        if (totalUs <= 0L) return
        var remainingFrames = usToFrames(totalUs)
        if (remainingFrames <= 0L) return
        var emittedFrames = 0L
        while (remainingFrames > 0L) {
            val takeFrames = minOf(remainingFrames, silenceChunkFrames.toLong()).toInt()
            val pts = fromUs + framesToUs(emittedFrames)
            emit(pts, silenceBuf, 0, takeFrames * bytesPerFrame)
            emittedFrames += takeFrames
            remainingFrames -= takeFrames
        }
        nextExpectedPtsUs = fromUs + framesToUs(emittedFrames)
        hasEmitted = true
    }

    private fun framesToUs(frames: Long): Long = (frames * 1_000_000L) / rate

    private fun usToFrames(us: Long): Long = (us * rate) / 1_000_000L

    companion object {
        /** Gaps larger than 100 ms are filled with zeroed PCM silence. */
        const val GAP_THRESHOLD_US = 100_000L
    }
}

/** Packed AAC-LC frames produced by [PcmToAacEncoder.encode], ready to write to [MediaMuxer]. */
internal class EncodedAacTrack(
    val format: MediaFormat,
    val data: ByteArray,
    val offsets: IntArray,
    val sizes: IntArray,
    val ptsUs: LongArray,
    val count: Int,
) {
    /** Writes packet [index] to [muxer] on [audioTrack] using a shared [buf] and [info]. */
    fun writePacket(index: Int, muxer: MediaMuxer, audioTrack: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val off = offsets[index]
        val sz = sizes[index]
        buf.limit(off + sz)
        buf.position(off)
        info.set(off, sz, ptsUs[index], MediaCodec.BUFFER_FLAG_KEY_FRAME)
        muxer.writeSampleData(audioTrack, buf, info)
    }

    /** Writes all remaining packets starting from [startIndex] to [muxer]. */
    fun writeAll(muxer: MediaMuxer, audioTrack: Int, startIndex: Int = 0) {
        if (startIndex >= count) return
        val buf = ByteBuffer.wrap(data)
        val info = MediaCodec.BufferInfo()
        for (i in startIndex until count) {
            writePacket(i, muxer, audioTrack, buf, info)
        }
    }
}

/**
 * Encodes a [ClipPlan]'s raw 16-bit PCM audio track into AAC-LC on demand during clip save.
 *
 * Encoding up front into a compact packed buffer yields the exact `MediaFormat` (including `csd-0`
 * AudioSpecificConfig) required by `MediaMuxer.addTrack` before `muxer.start()`. A 60 s clip at
 * 128 kbps AAC is ~960 KB and encodes in a fraction of a second.
 */
internal object PcmToAacEncoder {
    private const val TIMEOUT_US = 10_000L
    private const val MAX_INPUT_BYTES = 64 * 1024
    private const val MAX_EOS_POLLS = 500

    private class ExposedByteArrayOutputStream(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
        fun rawBuffer(): ByteArray = buf
    }

    fun encode(plan: ClipPlan, targetAudio: TrackFormat): EncodedAacTrack? {
        val sampleRate = targetAudio.sampleRate.takeIf { it > 0 } ?: 48_000
        val channels = targetAudio.channels.takeIf { it > 0 } ?: 2
        val bytesPerFrame = channels * 2

        val codecFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, ReplayPrefs.AUDIO_BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_BYTES)
        }

        val estBytes = (((plan.durationUs.coerceAtLeast(1_000_000L) / 1_000_000L) + 1L) * (ReplayPrefs.AUDIO_BIT_RATE / 8))
            .toInt()
            .coerceIn(16 * 1024, 8 * 1024 * 1024)
        val estFrames = ((plan.durationUs.coerceAtLeast(1_000_000L) * sampleRate) / (1_000_000L * 1024L) + 16)
            .toInt()
            .coerceIn(64, 65_536)

        val outBytes = ExposedByteArrayOutputStream(estBytes)
        var offsets = IntArray(estFrames)
        var sizes = IntArray(estFrames)
        var ptsArr = LongArray(estFrames)
        var count = 0
        var lastOutPtsUs = Long.MIN_VALUE
        var outputFormat: MediaFormat? = null
        var copyScratch = ByteArray(4096)

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val outInfo = MediaCodec.BufferInfo()

        fun appendPacket(ptsUs: Long, outBuf: ByteBuffer, offset: Int, size: Int) {
            if (ptsUs <= lastOutPtsUs) return
            if (copyScratch.size < size) copyScratch = ByteArray(maxOf(size, copyScratch.size * 2))
            outBuf.position(offset)
            outBuf.get(copyScratch, 0, size)
            if (count == offsets.size) {
                val nextCap = offsets.size * 2
                offsets = offsets.copyOf(nextCap)
                sizes = sizes.copyOf(nextCap)
                ptsArr = ptsArr.copyOf(nextCap)
            }
            offsets[count] = outBytes.size()
            sizes[count] = size
            ptsArr[count] = ptsUs
            outBytes.write(copyScratch, 0, size)
            count++
            lastOutPtsUs = ptsUs
        }

        val deadline = NoProgressDeadline()

        fun drainEncoder(waitForEos: Boolean): Boolean {
            var emptyPolls = 0
            var progressed = false
            while (true) {
                val outIdx = codec.dequeueOutputBuffer(outInfo, if (waitForEos) TIMEOUT_US else 0L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!waitForEos) break
                        deadline.check("aac-eos-drain")
                        if (++emptyPolls >= MAX_EOS_POLLS) break
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        emptyPolls = 0
                        progressed = true
                        deadline.noteProgress()
                        outputFormat = codec.outputFormat
                    }
                    outIdx >= 0 -> {
                        emptyPolls = 0
                        progressed = true
                        deadline.noteProgress()
                        val isConfig = (outInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val eos = (outInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (!isConfig && outInfo.size > 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null) {
                                appendPacket(outInfo.presentationTimeUs, outBuf, outInfo.offset, outInfo.size)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (eos) break
                    }
                }
            }
            return progressed
        }

        fun feedPcm(ptsUs: Long, data: ByteArray, offset: Int, length: Int) {
            var pos = 0
            while (pos < length) {
                var inIdx = codec.dequeueInputBuffer(0L)
                var drained = false
                if (inIdx < 0) {
                    drained = drainEncoder(waitForEos = false)
                    inIdx = codec.dequeueInputBuffer(if (drained) 0L else TIMEOUT_US)
                }
                if (inIdx >= 0) {
                    deadline.noteProgress()
                    val inBuf = codec.getInputBuffer(inIdx)!!
                    inBuf.clear()
                    val maxBytes = (inBuf.remaining() / bytesPerFrame) * bytesPerFrame
                    val take = minOf(length - pos, maxBytes)
                    if (take <= 0) break
                    val chunkPtsUs = ptsUs + ((pos / bytesPerFrame).toLong() * 1_000_000L) / sampleRate
                    inBuf.put(data, offset + pos, take)
                    codec.queueInputBuffer(inIdx, 0, take, chunkPtsUs, 0)
                    pos += take
                    drainEncoder(waitForEos = false)
                } else if (!drained && !drainEncoder(waitForEos = false)) {
                    deadline.check("aac-feed")
                }
            }
        }

        try {
            codec.configure(codecFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val filler = PcmGapFiller(
                sampleRate = sampleRate,
                channels = channels,
                durationUs = plan.durationUs,
            ) { ptsUs, data, offset, length ->
                feedPcm(ptsUs, data, offset, length)
            }

            val scratch = RecordCodec.SampleScratch()
            for (piece in plan.pieces) {
                if (!piece.hasAudio || piece.audioFormat?.isRawPcm != true) continue
                piece.forEachSampleRaw(plan.startUs, plan.endUs, scratch, trackFilter = Track.AUDIO) { track, ptsUs, _, data, size ->
                    if (track == Track.AUDIO) {
                        filler.onRealSample(ptsUs - plan.startUs, data, size)
                    }
                }
            }
            filler.finish()

            // Signal EOS and drain remaining AAC frames.
            deadline.noteProgress()
            while (true) {
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    deadline.noteProgress()
                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                if (!drainEncoder(waitForEos = false)) {
                    deadline.check("aac-eos-in")
                }
            }
            drainEncoder(waitForEos = true)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }

        val finalFormat = outputFormat ?: return null
        if (count == 0) return null
        return EncodedAacTrack(
            format = finalFormat,
            data = outBytes.rawBuffer(),
            offsets = offsets,
            sizes = sizes,
            ptsUs = ptsArr,
            count = count,
        )
    }
}
