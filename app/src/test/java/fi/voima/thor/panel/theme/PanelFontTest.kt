package fi.voima.thor.panel.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class PanelFontTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    /** How much of a picture of the FPS number is ink. */
    private fun ink(font: PanelFont, weight: Int): Int {
        val bmp = Bitmap.createBitmap(300, 120, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 100f; typeface = font.typeface(ctx, weight) }
        Canvas(bmp).drawText("120", 10f, 100f, paint)
        val px = IntArray(300 * 120)
        bmp.getPixels(px, 0, 300, 0, 0, 300, 120)
        return px.sumOf { it ushr 24 } / 255
    }

    @Test fun aFontIsLoadedOncePerWeight() {
        for (font in PanelFont.entries) for (weight in listOf(400, 700)) {
            assertSame("${font.title} $weight", font.typeface(ctx, weight), font.typeface(ctx, weight))
        }
    }

    /** The bundled fonts are variable: asked for the wrong way, a bold number comes out hair-thin. */
    @Test fun theCanvasNumberIsAsBoldAsItIsAskedToBe() {
        for (font in listOf(PanelFont.NUNITO, PanelFont.FREDOKA, PanelFont.ATKINSON, PanelFont.PIXELIFY)) {
            val regular = ink(font, 400)
            val bold = ink(font, 700)
            assertTrue("${font.title}: regular $regular, bold $bold", bold > regular * 1.1)
            assertTrue("${font.title}: bold $bold against Roboto", bold > ink(PanelFont.ROBOTO, 400))
        }
    }

    private fun picture(sign: String, face: Typeface): IntArray {
        val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(sign, 10f, 110f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 80f; typeface = face })
        return IntArray(120 * 160).also { bmp.getPixels(it, 0, 120, 0, 0, 120, 160) }
    }

    /** A sign the font lacks looks like Android's own at that weight. A blank box would be worse than another font. */
    @Test fun thePixelFontHasTheLettersAndBorrowsTheRest() {
        val pixel = PanelFont.PIXELIFY.typeface(ctx, 400)
        val android = Typeface.create(Typeface.SANS_SERIF, 400, false)
        val paint = Paint().apply { typeface = pixel }
        fun borrowed(signs: String) = signs.filter { picture("$it", pixel).contentEquals(picture("$it", android)) }
        val letters = ('a'..'z').joinToString("") + ('A'..'Z').joinToString("") + "0123456789"
        val signs = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~€£¥°…–·•×"
        val accents = "àáâãäåæçèéêëìíîïñòóôõöøùúûüýÿßœčďěňřšťůžąćęłńśźżőűđľĺŕışășțėįų"
        val russian = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
        for (c in letters + signs + accents + russian + russian.uppercase() + "₽←→↑↓键盘") assertTrue("$c", paint.hasGlyph("$c"))
        assertEquals(
            mapOf("letters" to "0123456789", "accents" to "", "russian" to "", "Russian" to "КОП", "signs" to "", "arrows" to "←→↑↓"),
            mapOf(
                "letters" to letters, "accents" to accents, "russian" to russian, "Russian" to russian.uppercase(), "signs" to signs, "arrows" to "←→↑↓",
            ).mapValues { borrowed(it.value) },
        )
    }

    /** Letters that reach out of their line would be cut off. The box is in whole pixels, so one over is none. */
    @Test fun thePixelFontStaysInItsLine() {
        for (weight in listOf(400, 700)) {
            val paint = Paint().apply { textSize = 100f; typeface = PanelFont.PIXELIFY.typeface(ctx, weight) }
            val box = android.graphics.Rect().also { paint.getTextBounds("ÅÉЙgjpyЩ", 0, 8, it) }
            val line = paint.fontMetrics
            assertTrue("$box in ${line.ascent}..${line.descent}", box.top >= line.ascent - 1 && box.bottom <= line.descent + 1)
        }
    }
}
