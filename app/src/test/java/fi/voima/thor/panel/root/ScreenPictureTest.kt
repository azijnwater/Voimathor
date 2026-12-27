package fi.voima.thor.panel.root

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenPictureTest {
    /**
     * What `screencap` writes for a screen in one colour. [bytes] is how much of the picture follows the header. The pixels
     * are in this computer's own order: Android's is red first, as in the raw data, but on a PC it can be blue first.
     */
    private fun raw(width: Int, height: Int, color: Int, format: Int = 1, colors: Int = 1, bytes: Int = width * height * 4): ByteArray {
        val out = ByteBuffer.allocate(16 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(width).putInt(height).putInt(format).putInt(colors)
        val pixel = ByteArray(4)
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.copyPixelsToBuffer(ByteBuffer.wrap(pixel))
        for (i in 0 until bytes) out.put(pixel[i % 4])
        return out.array()
    }

    private fun picture(width: Int, height: Int, color: Int) = ScreenPicture(RawScreencap.read(raw(width, height, color).inputStream()))

    private fun png(write: (OutputStream) -> Boolean): Bitmap {
        val out = ByteArrayOutputStream()
        assertTrue(write(out))
        return BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
    }

    @Test fun rawPixelsBecomeTheSamePicture() {
        val orange = Color.rgb(250, 120, 10)
        val saved = png(picture(5, 3, orange)::writePng)
        assertEquals(5 to 3, saved.width to saved.height)
        assertEquals(orange, saved.getPixel(4, 2))
    }

    /** `screencap -p` is asked after any of these. */
    @Test fun anythingUnexpectedIsRefused() {
        val answers = mapOf(
            "nothing" to ByteArray(0),
            "half a header" to raw(4, 4, Color.RED).copyOf(9),
            "565 pixels" to raw(4, 4, Color.RED, format = 4, bytes = 32),
            "BGRA pixels" to raw(4, 4, Color.RED, format = 5),
            "another colour space" to raw(4, 4, Color.RED, colors = 2),
            "a header without a colour space" to raw(4, 4, Color.RED).let { it.copyOf(12) + it.copyOfRange(16, it.size) },
            "a missing byte" to raw(4, 4, Color.RED, bytes = 63),
            "a byte too many" to raw(4, 4, Color.RED, bytes = 65),
            "no size" to raw(0, 4, Color.RED),
            "a PNG" to byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0),
            "more than a screen" to raw(1921, 1080, Color.RED, bytes = 0),
            "a size that overflows" to raw(65_536, 65_536, Color.RED, bytes = 0),
        )
        for ((what, answer) in answers) assertThrows(what, IOException::class.java) { RawScreencap.read(answer.inputStream()) }
    }

    @Test fun bothScreensAreOnePicture() {
        val both = png { ScreenPicture.writeBoth(picture(4, 2, Color.RED), picture(2, 3, Color.BLUE), it) }
        assertEquals(4 to 5, both.width to both.height)
        assertEquals("the top one", listOf(Color.RED, Color.RED), listOf(both.getPixel(0, 0), both.getPixel(3, 1)))
        assertEquals("the bottom one in the middle", listOf(Color.BLACK, Color.BLUE, Color.BLUE, Color.BLACK), (0..3).map { both.getPixel(it, 4) })
    }

    /** A Thor that gives no usable pixels. */
    @Test fun aFinishedPngIsSavedAsItIsAndJoinsToo() {
        val file = ByteArrayOutputStream().also { picture(2, 3, Color.BLUE).writePng(it) }.toByteArray()
        val out = ByteArrayOutputStream()
        assertTrue(ScreenPicture(file).writePng(out))
        assertTrue(file.contentEquals(out.toByteArray()))
        val both = png { ScreenPicture.writeBoth(picture(2, 2, Color.RED), ScreenPicture(file), it) }
        assertEquals(listOf(Color.RED, Color.BLUE), listOf(both.getPixel(1, 1), both.getPixel(1, 2)))
        assertFalse(ScreenPicture.writeBoth(picture(2, 2, Color.RED), ScreenPicture(byteArrayOf(1, 2, 3)), ByteArrayOutputStream()))
    }

    @Test fun aFullCardIsNotASavedPicture() {
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("no space left")
        }
        assertFalse(runCatching { picture(4, 4, Color.RED).writePng(full) }.getOrDefault(false))
        assertFalse(runCatching { ScreenPicture.writeBoth(picture(4, 4, Color.RED), picture(4, 4, Color.RED), full) }.getOrDefault(false))
    }
}
