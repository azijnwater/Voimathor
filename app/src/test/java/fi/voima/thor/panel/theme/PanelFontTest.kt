package fi.voima.thor.panel.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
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
        for (font in listOf(PanelFont.NUNITO, PanelFont.FREDOKA, PanelFont.ATKINSON)) {
            val regular = ink(font, 400)
            val bold = ink(font, 700)
            assertTrue("${font.title}: regular $regular, bold $bold", bold > regular * 1.1)
            assertTrue("${font.title}: bold $bold against Roboto", bold > ink(PanelFont.ROBOTO, 400))
        }
    }
}
