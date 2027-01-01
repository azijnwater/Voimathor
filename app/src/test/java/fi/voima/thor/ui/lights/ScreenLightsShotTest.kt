package fi.voima.thor.ui.lights

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.ShotTheme
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.lights.ScreenArea
import fi.voima.thor.lights.ScreenSpot
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the Lights page with Dynamic and the Custom spots popup at 832x420 dp, with a game picture and without. Skipped unless VOIMA_SHOTS is set. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class ScreenLightsShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before fun setup() {
        ShotTheme.apply()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        LightsUiFakes.install(ctx)
        val lights = VoimaLights.of(ctx)
        lights.setManage(true)
        lights.setEffect(Effect.SCREEN)
        lights.setScreenArea(ScreenArea.CUSTOM)
    }

    @After fun teardown() = LightsUiFakes.uninstall()

    private fun fakeGameBitmap(): Bitmap {
        val w = 640
        val h = 360
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // Sky
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.6f, Color.rgb(32, 92, 196), Color.rgb(240, 146, 72), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h * 0.6f, p)
        // Ground
        p.shader = LinearGradient(0f, h * 0.6f, 0f, h.toFloat(), Color.rgb(42, 128, 64), Color.rgb(22, 64, 34), Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.6f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        // Red health bar top-left
        p.color = Color.rgb(228, 44, 44)
        c.drawRoundRect(28f, 24f, 210f, 50f, 8f, 8f, p)
        // Cyan mana/minimap glow bottom-right
        p.color = Color.rgb(36, 206, 240)
        c.drawCircle(w - 86f, h - 76f, 54f, p)
        return bmp
    }

    private fun captureDialog(name: String, bitmap: Bitmap?, startOnLastGame: Boolean = false, phase: Float = 0.12f, popup: Boolean = true) {
        val shots = System.getenv("VOIMA_SHOTS")
        assumeTrue(shots != null)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                Box(Modifier.fillMaxSize().background(Voima.Surface)) {
                    LightsPage()
                    if (popup) ScreenSpotDialog(
                        left = ScreenSpot(18, 12),
                        right = ScreenSpot(80, 50),
                        sampleBitmap = bitmap,
                        onChange = { _, _ -> },
                        onClose = {},
                        initialPhase = phase,
                        startOnLastGame = startOnLastGame,
                    )
                }
            }
        }
        repeat(4) { rule.mainClock.advanceTimeBy(16) }
        val theme = if (System.getenv("VOIMA_THEME") == "dark") "dark" else "light"
        val dir = File(shots!!).also { it.mkdirs() }
        // Draw both the activity window and the dialog window on top so the capture shows the real popup over the page.
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        root.draw(canvas)
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        val views = wm.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(wm) as List<*>
        val dialogs = views.filterIsInstance<android.view.View>().filter { it !== root && it.isShown }
        if (dialogs.isNotEmpty()) {
            // Match Android's real Dialog window dim & centered gravity (Robolectric places child windows at 0,0 without dim).
            canvas.drawColor(Color.argb(140, 0, 0, 0))
            dialogs.forEach { v ->
                val dx = ((root.width - v.width) / 2f).coerceAtLeast(0f)
                val dy = ((root.height - v.height) / 2f).coerceAtLeast(0f)
                canvas.save()
                canvas.translate(dx, dy)
                v.draw(canvas)
                canvas.restore()
            }
        }
        File(dir, "$name-$theme.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun pageDynamic() {
        VoimaLights.of(ApplicationProvider.getApplicationContext()).setScreenArea(ScreenArea.DYNAMIC)
        captureDialog("305-page-dynamic", null, popup = false)
    }

    @Test fun popupPreview() = captureDialog("200-popup-preview", null, startOnLastGame = false, phase = 0.08f)

    @Test fun popupPreviewNight() = captureDialog("200-popup-preview-night", null, startOnLastGame = false, phase = 0.5f)

    @Test fun popupLastGame() = captureDialog("200-popup-lastgame", fakeGameBitmap(), startOnLastGame = true, phase = 0.08f)
}
