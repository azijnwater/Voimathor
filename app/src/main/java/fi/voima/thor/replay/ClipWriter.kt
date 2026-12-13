package fi.voima.thor.replay

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes a [ClipPlan] as an MP4 into Movies/Voimathor through MediaStore, so it shows in the gallery at once. */
object ClipWriter {
    const val FOLDER = "Movies/Voimathor"

    fun save(context: Context, plan: ClipPlan, now: Date = Date()): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Replay_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("MediaStore refused the clip")
        try {
            resolver.openFileDescriptor(uri, "rw")!!.use { mux(plan, it.fileDescriptor) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun mux(plan: ClipPlan, fd: FileDescriptor) {
        val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val tracks = plan.formats.mapValues { (track, f) -> muxer.addTrack(f.toMediaFormat(track)) }
            muxer.start()
            val info = MediaCodec.BufferInfo()
            plan.forEachSample { s ->
                val index = tracks[s.track] ?: return@forEachSample
                val flags = if (s.key || s.track == Track.AUDIO) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, s.data.size, s.ptsUs - plan.startUs, flags)
                muxer.writeSampleData(index, ByteBuffer.wrap(s.data), info)
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    private fun TrackFormat.toMediaFormat(track: Track): MediaFormat {
        val f = if (track == Track.VIDEO) MediaFormat.createVideoFormat(mime, width, height) else MediaFormat.createAudioFormat(mime, sampleRate, channels)
        csd.forEachIndexed { i, bytes -> f.setByteBuffer("csd-$i", ByteBuffer.wrap(bytes)) }
        return f
    }
}
