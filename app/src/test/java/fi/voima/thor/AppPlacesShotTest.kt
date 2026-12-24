package fi.voima.thor

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.rememberAppNav
import fi.voima.thor.ui.AppNav
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The place each section is in, in both themes, and the moves between them. Skipped unless VOIMA_SHOTS is set. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class AppPlacesShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun snap(name: String) {
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val dir = File(System.getenv("VOIMA_SHOTS")!!, "places").also { it.mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun walk(theme: AppTheme, moves: Boolean) {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        fi.voima.thor.lights.LightsUiFakes.install(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        VoimaSettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext()).update { it.copy(appTheme = theme) }
        lateinit var nav: AppNav
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { nav = rememberAppNav(Dest.HOME); AppShell(VoimaCore.get(LocalContext.current), nav = nav) {} } }
        rule.mainClock.advanceTimeBy(2000)
        for (d in Dest.entries) {
            rule.runOnUiThread { nav.select(d) }
            if (moves && d != Dest.HOME) for (i in 1..6) { rule.mainClock.advanceTimeBy(160); snap("move_${d.ordinal}_${d.name.lowercase()}_$i") }
            rule.mainClock.advanceTimeBy(2000); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500)
            snap("${theme.name.lowercase()}_${d.ordinal}_${d.name.lowercase()}")
        }
        fi.voima.thor.lights.LightsUiFakes.uninstall()
    }

    @Test fun light() = walk(AppTheme.LIGHT, true)
    @Test fun dark() = walk(AppTheme.DARK, false)
}
