package fi.voima.thor

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCrypto
import android.media.MediaFormat
import android.view.Surface
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowMediaCodec

/** The sound encoder with what a broken one does. Other encoders work as in every test. */
@Implements(MediaCodec::class)
class BrokenAacEncoder : ShadowMediaCodec() {
    @RealObject private lateinit var codec: MediaCodec
    private var aac = false
    private var ended = false

    private val real: MediaCodec get() = Shadow.directlyOn(codec, MediaCodec::class.java)

    @Implementation
    fun configure(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
        aac = format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        if (aac) {
            opened++
            if (refuses) throw IllegalArgumentException("this format is refused")
        }
        real.configure(format, surface, crypto, flags)
    }

    @Implementation
    fun queueInputBuffer(index: Int, offset: Int, size: Int, ptsUs: Long, flags: Int) {
        if (aac && flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
        real.queueInputBuffer(index, offset, size, ptsUs, flags)
    }

    @Implementation
    fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int =
        if (hangsAtTheEnd && ended) MediaCodec.INFO_TRY_AGAIN_LATER else real.dequeueOutputBuffer(info, timeoutUs)

    /** Robolectric has none, and a recording stops there before it comes to its sound. */
    @Implementation
    fun createInputSurface(): Surface = Surface(SurfaceTexture(0))

    @Implementation
    fun release() {
        if (aac) released++
        real.release()
    }

    companion object {
        /** It takes no format. */
        var refuses = false
        /** It stops giving sound once it is told that no more comes. */
        var hangsAtTheEnd = false
        var opened = 0
        var released = 0

        fun reset() {
            refuses = false
            hangsAtTheEnd = false
            opened = 0
            released = 0
        }
    }
}
