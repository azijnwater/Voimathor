package fi.voima.thor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the launcher icon, in-app mark and notification icon to PNGs at the sizes they are shown at.
 * Skipped unless VOIMA_ICONS names an output directory:
 * `VOIMA_ICONS=/tmp/voima-icons ./gradlew :app:testDebugUnitTest --tests fi.voima.thor.IconRenderTest`
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class IconRenderTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun out(): File {
        val dir = System.getenv("VOIMA_ICONS")
        assumeTrue(dir != null)
        return File(dir!!).also { it.mkdirs() }
    }

    private fun save(bmp: Bitmap, name: String) =
        File(out(), "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun draw(px: Int, background: Int?, paint: (Canvas) -> Unit): Bitmap {
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        background?.let { c.drawColor(it) }
        paint(c)
        return bmp
    }

    private fun Drawable.at(c: Canvas, l: Int, t: Int, r: Int, b: Int) { setBounds(l, t, r, b); draw(c) }

    /** Background and foreground layers clipped to a rounded square that shows [visible] of the 108 dp canvas. */
    private fun masked(icon: AdaptiveIconDrawable, px: Int, visible: Float, corner: Float, mono: Boolean = false): Bitmap =
        draw(px, null) { c ->
            val full = (px * 108f / visible).toInt()
            val inset = (px - full) / 2
            val clip = Path().apply { addRoundRect(RectF(0f, 0f, px.toFloat(), px.toFloat()), px * corner, px * corner, Path.Direction.CW) }
            c.clipPath(clip)
            if (mono) {
                c.drawColor(Color.parseColor("#D6E3F7"))
                icon.monochrome!!.mutate().apply { colorFilter = PorterDuffColorFilter(Color.parseColor("#1E3A64"), PorterDuff.Mode.SRC_IN) }
                    .at(c, inset, inset, inset + full, inset + full)
            } else {
                icon.background.at(c, inset, inset, inset + full, inset + full)
                icon.foreground.at(c, inset, inset, inset + full, inset + full)
            }
        }

    @Test fun launcher() {
        val icon = ctx.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        assertNotNull(icon.monochrome)
        // Cocoon's resume card crops close to the safe zone; a stock launcher shows 72 of 108 dp.
        save(masked(icon, 600, 67f, 0.22f), "launcher_cocoon_600px")
        for (px in listOf(192, 144, 48)) save(masked(icon, px, 72f, 0.25f), "launcher_${px}px")
        save(masked(icon, 144, 72f, 0.5f), "launcher_round_144px")
        save(masked(icon, 144, 72f, 0.25f, mono = true), "launcher_themed_144px")
        save(masked(icon, 48, 72f, 0.25f, mono = true), "launcher_themed_48px")
        // The full 108 dp canvas with the 66 dp safe zone outlined.
        save(draw(432, null) { c ->
            icon.background.at(c, 0, 0, 432, 432)
            icon.foreground.at(c, 0, 0, 432, 432)
            c.drawCircle(216f, 216f, 216f * 66 / 108, Paint().apply { style = Paint.Style.STROKE; color = Color.RED; strokeWidth = 2f })
        }, "launcher_canvas_safezone")
    }

    /** The header pill: Voima.Sunken behind a 20 dp mark, at the Thor's density (~2.6x) and at 1x. */
    @Test fun mark() {
        for ((scale, label) in listOf(2.625f to "xxhdpi", 1f to "mdpi")) {
            val pillW = (36 * scale).toInt(); val pillH = (28 * scale).toInt(); val m = (20 * scale).toInt()
            val bmp = Bitmap.createBitmap(pillW, pillH, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.parseColor("#E4E5EA"))
            c.drawRoundRect(RectF(0f, 0f, pillW.toFloat(), pillH.toFloat()), pillH / 2f, pillH / 2f, Paint().apply { color = Color.parseColor("#D6D8DE"); isAntiAlias = true })
            ctx.getDrawable(R.drawable.ic_mark)!!.at(c, (pillW - m) / 2, (pillH - m) / 2, (pillW + m) / 2, (pillH + m) / 2)
            save(bmp, "mark_20dp_$label")
        }
        save(draw(96, Color.parseColor("#E4E5EA")) { ctx.getDrawable(R.drawable.ic_mark)!!.at(it, 0, 0, 96, 96) }, "mark_32dp_xxhdpi")
    }

    /** Status-bar icon: white on the dark status bar, at 24 dp xxhdpi and 1x. */
    @Test fun notification() {
        for (px in listOf(63, 24)) save(draw(px, Color.parseColor("#3B414A")) { ctx.getDrawable(R.drawable.ic_stat_voima)!!.at(it, 0, 0, px, px) }, "stat_${px}px")
    }
}
