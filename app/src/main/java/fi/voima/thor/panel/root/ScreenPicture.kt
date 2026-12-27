package fi.voima.thor.panel.root

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One screen as it was taken: its pixels, or a finished [png] when only that could be had. */
internal class ScreenPicture private constructor(private val pixels: Bitmap?, private val png: ByteArray?) {
    constructor(pixels: Bitmap) : this(pixels, null)
    constructor(png: ByteArray) : this(null, png)

    val isRaw: Boolean get() = pixels != null

    /** False when the file didn't take it all. */
    fun writePng(out: OutputStream): Boolean {
        if (pixels != null) return pixels.compress(Bitmap.CompressFormat.PNG, 100, out)
        out.write(png!!)
        return true
    }

    private fun bitmap(): Bitmap? = pixels ?: BitmapFactory.decodeByteArray(png!!, 0, png.size)

    fun recycle() {
        pixels?.recycle()
    }

    companion object {
        /** [top] above [bottom], each in the middle, as one PNG. */
        fun writeBoth(top: ScreenPicture, bottom: ScreenPicture, out: OutputStream): Boolean {
            val topBmp = top.bitmap() ?: return false
            val botBmp = bottom.bitmap() ?: return false
            val width = maxOf(topBmp.width, botBmp.width)
            val combined = Bitmap.createBitmap(width, topBmp.height + botBmp.height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(combined)
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(topBmp, (width - topBmp.width) / 2f, 0f, null)
                canvas.drawBitmap(botBmp, (width - botBmp.width) / 2f, topBmp.height.toFloat(), null)
                // The PNG takes the longest, and by now the single screens are only in the way.
                topBmp.recycle()
                botBmp.recycle()
                return combined.compress(Bitmap.CompressFormat.PNG, 100, out)
            } finally {
                combined.recycle()
            }
        }
    }
}

/** What `screencap` writes without `-p`: width, height, pixel format and colour space, then the rows without gaps. */
internal object RawScreencap {
    private const val HEADER_BYTES = 16
    private const val RGBA_8888 = 1
    private const val SRGB = 1
    /** The top screen's, the larger one. It also keeps a wrong header from asking for more memory than there is. */
    private const val MAX_PIXELS = 1920L * 1080

    /** Throws unless all of it is as expected, down to the last byte: a picture with wrong colours is worse than a slow one. */
    fun read(input: InputStream): Bitmap {
        val data = DataInputStream(input)
        val header = ByteBuffer.wrap(ByteArray(HEADER_BYTES).also(data::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        val width = header.int
        val height = header.int
        val format = header.int
        val colors = header.int
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS || format != RGBA_8888 || colors != SRGB) {
            throw IOException("unexpected raw screen: $width x $height, format $format, colour space $colors")
        }
        val pixels = ByteArray(width * height * 4).also(data::readFully)
        if (data.read() != -1) throw IOException("more data than $width x $height pixels")
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(pixels)) }
    }
}
