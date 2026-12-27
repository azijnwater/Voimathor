package fi.voima.thor.replay

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.StatFs
import android.util.Log
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes a [ClipPlan] as an MP4 into a [CaptureOutput]: the default Movies folder or one the user picked. */
object ClipWriter {
    private const val TAG = "VoimaReplay"

    fun fileName(now: Date = Date()): String = "Replay_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)}.mp4"

    data class SaveResult(val folder: String, val audioOmitted: Boolean = false)

    /** Muxes [plan] into [output] and commits it; aborts it (deleting the file) on failure. */
    fun save(context: Context, plan: ClipPlan, output: CaptureOutput, freeOn: (FileDescriptor) -> Long? = ::freeBytes): SaveResult {
        try {
            val start = System.nanoTime()
            val fd = output.pfd.fileDescriptor
            val audioOmitted = if (seekable(fd)) {
                freeOn(fd)?.let { requireSpace(plan, it) }
                mux(plan, fd)
            } else {
                requireSpace(plan, StatFs(context.cacheDir.path).availableBytes)
                // MediaMuxer seeks back to write the index; a provider that hands out a pipe gets a finished copy.
                val temp = File.createTempFile("clip", ".mp4", context.cacheDir)
                try {
                    val omitted = RandomAccessFile(temp, "rw").use { mux(plan, it.fd) }
                    temp.inputStream().use { input -> FileOutputStream(fd).use { input.copyTo(it, 1 shl 20) } }
                    omitted
                } finally {
                    temp.delete()
                }
            }
            val muxed = System.nanoTime()
            output.commit()
            Log.i(TAG, "clip ${plan.durationUs / 1000} ms: mux ${(muxed - start) / 1_000_000} ms, commit ${(System.nanoTime() - muxed) / 1_000_000} ms")
            return SaveResult(output.folder, audioOmitted = audioOmitted)
        } catch (t: Throwable) {
            output.abort()
            throw t
        }
    }

    /** Removes copies a killed process left in [cacheDir]. Not while a save runs: it would take the one being written. */
    fun removeLeftOvers(cacheDir: File) {
        cacheDir.listFiles { f -> f.name.startsWith("clip") && f.name.endsWith(".mp4") }?.forEach { it.delete() }
    }

    /**
     * Throws when [free] bytes surely can't hold [plan]'s clip. Its pictures are copied as they are. Raw sound becomes
     * about a tenth, so it isn't counted, and neither is a clip whose pictures are encoded again.
     */
    internal fun requireSpace(plan: ClipPlan, free: Long) {
        if (plan.needsVideoTranscode) return
        val rawAudio = plan.pieces.mapNotNull { it.audioFormat }.filter { it.isRawPcm }.maxOfOrNull { it.sampleRate * it.channels * 2L } ?: 0L
        val least = plan.pieces.sumOf { it.to - it.from } - plan.durationUs * rawAudio / 1_000_000
        if (free < least) throw IOException("the clip takes at least $least bytes, $free are free")
    }

    /** What is free where [fd]'s file is, or null when that can't be read. */
    private fun freeBytes(fd: FileDescriptor): Long? = runCatching { Os.fstatvfs(fd) }.getOrNull()?.let { it.f_bavail * it.f_frsize }

    private fun seekable(fd: FileDescriptor): Boolean =
        runCatching { Os.lseek(fd, 0, OsConstants.SEEK_CUR) }.isSuccess

    /** Returns true if audio encoding failed and the clip was saved video-only. */
    private fun mux(plan: ClipPlan, fd: FileDescriptor): Boolean = when {
        plan.needsVideoTranscode -> muxTranscodedVideo(plan, fd)
        plan.needsAudioEncode -> muxFastVideoWithDeferredAac(plan, fd)
        plan.isFastPath -> { muxFastPath(plan, fd); false }
        else -> { muxWithAudioSilenceFill(plan, fd); false }
    }

    /** Zero-re-encode direct remux when every segment shares the same video and (optional pre-encoded) audio formats. */
    private fun muxFastPath(plan: ClipPlan, fd: FileDescriptor) {
        val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val tracks = plan.formats.mapValues { (track, f) -> muxer.addTrack(f.toMediaFormat(track)) }
            muxer.start()
            val info = MediaCodec.BufferInfo()
            val scratch = RecordCodec.SampleScratch()
            var wrapped = ByteBuffer.wrap(scratch.data)
            var videoSamples = 0
            plan.forEachSampleRaw(scratch) { track, ptsUs, key, data, size ->
                val index = tracks[track] ?: return@forEachSampleRaw
                if (wrapped.array() !== data) wrapped = ByteBuffer.wrap(data)
                wrapped.limit(size)
                wrapped.position(0)
                val flags = if (key || track == Track.AUDIO) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, ptsUs - plan.startUs, flags)
                muxer.writeSampleData(index, wrapped, info)
                if (track == Track.VIDEO) videoSamples++
            }
            requireVideoWritten(muxerStarted = true, videoSamples = videoSamples)
            finishMuxer(muxer, fd)
        } finally {
            muxer.release()
        }
    }

    /** Zero-re-encode video remux paired with deferred PCM -> AAC-LC audio encoding (including gap silence fill). */
    private fun muxFastVideoWithDeferredAac(plan: ClipPlan, fd: FileDescriptor): Boolean {
        val targetVideo = plan.formats[Track.VIDEO] ?: error("ClipPlan has no video format")
        val targetAudio = plan.formats[Track.AUDIO] ?: run { muxFastPath(plan, fd); return false }
        val encodeStart = System.nanoTime()
        val encodedAudio = runCatching { PcmToAacEncoder.encode(plan, targetAudio) }
            .onFailure {
                Log.w(TAG, "AAC encode failed; saving clip without sound", it)
            }
            .getOrNull()
        val audioOmitted = encodedAudio == null
        Log.i(TAG, "audio encode ${(System.nanoTime() - encodeStart) / 1_000_000} ms")
        val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val videoTrack = muxer.addTrack(targetVideo.toMediaFormat(Track.VIDEO))
            val audioTrack = if (encodedAudio != null) muxer.addTrack(encodedAudio.format) else -1
            muxer.start()
            val info = MediaCodec.BufferInfo()
            val scratch = RecordCodec.SampleScratch()
            var videoBuf = ByteBuffer.wrap(scratch.data)
            val audioBuf = encodedAudio?.let { ByteBuffer.wrap(it.data) }
            var audioIdx = 0
            var videoSamples = 0

            plan.forEachSampleRaw(scratch, trackFilter = Track.VIDEO) { track, ptsUs, key, data, size ->
                if (track != Track.VIDEO) return@forEachSampleRaw
                val relPts = ptsUs - plan.startUs
                if (encodedAudio != null && audioBuf != null && audioTrack >= 0) {
                    while (audioIdx < encodedAudio.count && encodedAudio.ptsUs[audioIdx] <= relPts) {
                        encodedAudio.writePacket(audioIdx, muxer, audioTrack, audioBuf, info)
                        audioIdx++
                    }
                }
                if (videoBuf.array() !== data) videoBuf = ByteBuffer.wrap(data)
                videoBuf.limit(size)
                videoBuf.position(0)
                val flags = if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, relPts, flags)
                muxer.writeSampleData(videoTrack, videoBuf, info)
                videoSamples++
            }
            requireVideoWritten(muxerStarted = true, videoSamples = videoSamples)
            if (encodedAudio != null && audioBuf != null && audioTrack >= 0) {
                while (audioIdx < encodedAudio.count) {
                    encodedAudio.writePacket(audioIdx, muxer, audioTrack, audioBuf, info)
                    audioIdx++
                }
            }
            finishMuxer(muxer, fd)
        } finally {
            muxer.release()
        }
        return audioOmitted
    }

    /** Zero-re-encode video remux with synthesized silent AAC frames across audio-off portions (pre-encoded AAC). */
    private fun muxWithAudioSilenceFill(plan: ClipPlan, fd: FileDescriptor) {
        val targetAudio = plan.formats[Track.AUDIO] ?: return muxFastPath(plan, fd)
        val silentFrame = AudioGapFiller.encodeSilentAacFrame(targetAudio)
        val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val tracks = plan.formats.mapValues { (track, f) -> muxer.addTrack(f.toMediaFormat(track)) }
            muxer.start()
            val videoTrack = tracks[Track.VIDEO]
            val audioTrack = tracks[Track.AUDIO]
            val info = MediaCodec.BufferInfo()
            val scratch = RecordCodec.SampleScratch()
            var videoBuf = ByteBuffer.wrap(scratch.data)
            val filler = AudioGapFiller(
                sampleRate = targetAudio.sampleRate.takeIf { it > 0 } ?: 48_000,
                durationUs = plan.durationUs,
                silentFrame = silentFrame,
            ) { ptsUs, data ->
                if (audioTrack != null) {
                    info.set(0, data.size, ptsUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(audioTrack, ByteBuffer.wrap(data), info)
                }
            }
            var videoSamples = 0
            plan.forEachSampleRaw(scratch) { track, ptsUs, key, data, size ->
                val relPts = ptsUs - plan.startUs
                when (track) {
                    Track.VIDEO -> if (videoTrack != null) {
                        if (videoBuf.array() !== data) videoBuf = ByteBuffer.wrap(data)
                        videoBuf.limit(size)
                        videoBuf.position(0)
                        val flags = if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        info.set(0, size, relPts, flags)
                        muxer.writeSampleData(videoTrack, videoBuf, info)
                        videoSamples++
                    }
                    Track.AUDIO -> filler.onRealSample(relPts, data.copyOf(size))
                }
            }
            requireVideoWritten(muxerStarted = true, videoSamples = videoSamples)
            filler.finish()
            finishMuxer(muxer, fd)
        } finally {
            muxer.release()
        }
    }

    /** Mixed-resolution/codec video stitcher (hardware decode -> EGL scale -> single H.264 encode) + audio. */
    private fun muxTranscodedVideo(plan: ClipPlan, fd: FileDescriptor): Boolean {
        val targetVideo = plan.formats[Track.VIDEO] ?: error("ClipPlan has no video format")
        val targetAudio = plan.formats[Track.AUDIO]
        val encodedAudio = if (targetAudio != null && targetAudio.isRawPcm) {
            runCatching { PcmToAacEncoder.encode(plan, targetAudio) }
                .onFailure {
                    Log.w(TAG, "AAC encode failed during transcode; saving clip without sound", it)
                }
                .getOrNull()
        } else {
            null
        }
        val audioOmitted = targetAudio != null && targetAudio.isRawPcm && encodedAudio == null
        val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var videoTrack = -1
        var audioTrack = -1
        var videoSamples = 0
        try {
            VideoStitcher.transcodeVideo(
                plan = plan,
                targetVideo = targetVideo,
                onOutputFormat = { encFormat ->
                    if (muxerStarted) return@transcodeVideo
                    videoTrack = muxer.addTrack(encFormat)
                    when {
                        encodedAudio != null -> audioTrack = muxer.addTrack(encodedAudio.format)
                        targetAudio != null && !targetAudio.isRawPcm -> {
                            audioTrack = muxer.addTrack(targetAudio.toMediaFormat(Track.AUDIO))
                        }
                    }
                    muxer.start()
                    muxerStarted = true
                },
                onEncodedSample = { buf, info ->
                    if (muxerStarted && videoTrack >= 0) {
                        muxer.writeSampleData(videoTrack, buf, info)
                        videoSamples++
                    }
                },
            )
            requireVideoWritten(muxerStarted = muxerStarted, videoSamples = videoSamples)
            if (audioTrack >= 0) {
                when {
                    encodedAudio != null -> encodedAudio.writeAll(muxer, audioTrack)
                    targetAudio != null && !targetAudio.isRawPcm -> writeAacAudioTrack(plan, targetAudio, muxer, audioTrack)
                }
            }
            finishMuxer(muxer, fd)
        } finally {
            muxer.release()
        }
        return audioOmitted
    }

    private fun writeAacAudioTrack(plan: ClipPlan, targetAudio: TrackFormat, muxer: MediaMuxer, audioTrack: Int) {
        val info = MediaCodec.BufferInfo()
        val scratch = RecordCodec.SampleScratch()
        if (plan.needsAudioSilenceFill) {
            val silentFrame = AudioGapFiller.encodeSilentAacFrame(targetAudio)
            val filler = AudioGapFiller(
                sampleRate = targetAudio.sampleRate.takeIf { it > 0 } ?: 48_000,
                durationUs = plan.durationUs,
                silentFrame = silentFrame,
            ) { ptsUs, data ->
                info.set(0, data.size, ptsUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(audioTrack, ByteBuffer.wrap(data), info)
            }
            plan.forEachSampleRaw(scratch, trackFilter = Track.AUDIO) { track, ptsUs, _, data, size ->
                if (track == Track.AUDIO) {
                    filler.onRealSample(ptsUs - plan.startUs, data.copyOf(size))
                }
            }
            filler.finish()
        } else {
            var lastPts = -1L
            var wrapped = ByteBuffer.wrap(scratch.data)
            plan.forEachSampleRaw(scratch, trackFilter = Track.AUDIO) { track, ptsUs, _, data, size ->
                if (track == Track.AUDIO) {
                    val relPts = ptsUs - plan.startUs
                    if (relPts > lastPts) {
                        if (wrapped.array() !== data) wrapped = ByteBuffer.wrap(data)
                        wrapped.limit(size)
                        wrapped.position(0)
                        info.set(0, size, relPts, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                        muxer.writeSampleData(audioTrack, wrapped, info)
                        lastPts = relPts
                    }
                }
            }
        }
    }

    internal fun requireVideoWritten(muxerStarted: Boolean, videoSamples: Int) {
        if (!muxerStarted || videoSamples <= 0) {
            throw IOException("Replay clip produced no video")
        }
    }

    private fun finishMuxer(muxer: MediaMuxer, fd: FileDescriptor) {
        finishMuxer(
            stop = { muxer.stop() },
            hasVideoTrack = {
                Log.w(TAG, "MediaMuxer.stop failed, checking the saved video track")
                hasVideoTrack(fd)
            },
        )
    }

    internal fun finishMuxer(stop: () -> Unit, hasVideoTrack: () -> Boolean) {
        try {
            stop()
        } catch (stopError: Exception) {
            val foundVideo = try {
                hasVideoTrack()
            } catch (probeError: Exception) {
                stopError.addSuppressed(probeError)
                throw stopError
            }
            if (!foundVideo) throw stopError
        }
    }

    private fun hasVideoTrack(fd: FileDescriptor): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(fd)
            (0 until extractor.trackCount).any { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
        } finally {
            extractor.release()
        }
    }

    private fun TrackFormat.toMediaFormat(track: Track): MediaFormat {
        val f = if (track == Track.VIDEO) MediaFormat.createVideoFormat(mime, width, height) else MediaFormat.createAudioFormat(mime, sampleRate, channels)
        csd.forEachIndexed { i, bytes -> f.setByteBuffer("csd-$i", ByteBuffer.wrap(bytes)) }
        return f
    }
}
