package fi.voima.thor.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.core.OnAThor
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.core.str
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.screens.HomeScreen
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Archery opens straight from Home with its best score, default gyro settings, and focus return. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h620dp-land-369dpi")
class HomeArcheryTest {
    @get:Rule(order = 0) val onAThor = OnAThor()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun opensFromHomeWithDefaultsLeavesGamesAloneAndReturnsFocus() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val settings = VoimaSettings.get(ctx)
        settings.update { it.copy(archeryRecord = 684) }
        val beforeGames = VoimaPower.of(ctx).state.value.settings.games

        rule.setContent {
            VoimaTheme {
                Column(Modifier.fillMaxSize().background(Voima.Surface).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    HomeScreen(VoimaCore.get(LocalContext.current)) {}
                }
            }
        }
        rule.onNodeWithText(str(R.string.archery)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.best_score, 684)).assertIsDisplayed()

        // GyroPreviewDialog runs a continuous 60 fps frame loop, so step frames manually while open.
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText(str(R.string.archery)).performClick()
        repeat(4) { rule.mainClock.advanceTimeByFrame() }
        // Default sensitivity 5, Invert Y-axis off, and honest no-gyro status when no sensor exists.
        rule.onNodeWithText("5").assertIsDisplayed()
        rule.onNodeWithText(str(R.string.no_gyroscope)).assertIsDisplayed()
        rule.onNodeWithText("+").performClick()
        repeat(4) { rule.mainClock.advanceTimeByFrame() }
        rule.onNodeWithText("6").assertIsDisplayed()
        rule.onNodeWithText(str(R.string.done)).performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        rule.onNodeWithText(str(R.string.done)).assertDoesNotExist()
        rule.onNodeWithText(str(R.string.archery)).assertIsFocused()
        assertTrue(VoimaPower.of(ctx).state.value.settings.games == beforeGames)
    }

    @Test fun hidesBestScoreWhenZero() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        VoimaSettings.get(ctx).update { it.copy(archeryRecord = 0) }
        rule.setContent {
            VoimaTheme {
                Column(Modifier.fillMaxSize().background(Voima.Surface).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    HomeScreen(VoimaCore.get(LocalContext.current)) {}
                }
            }
        }
        rule.onNodeWithText(str(R.string.archery)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.best_score, 0)).assertDoesNotExist()
    }
}

/** Renders Home with the Archery row in light and dark, English and Chinese, when VOIMA_SHOTS is set. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h620dp-land-369dpi")
open class HomeArcheryShotTest {
    @get:Rule(order = 0) val onAThor = OnAThor()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()
    protected open val lang = "en"

    private fun snap(theme: AppTheme, label: String) {
        val shots = System.getenv("VOIMA_SHOTS")
        assumeTrue(shots != null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        VoimaSettings.get(ctx).update { it.copy(archeryRecord = 684, appTheme = theme) }
        rule.setContent {
            VoimaTheme(dark = theme == AppTheme.DARK) {
                Column(Modifier.fillMaxSize().background(Voima.Surface).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    HomeScreen(VoimaCore.get(LocalContext.current)) {}
                }
            }
        }
        rule.waitForIdle()
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val dir = File(shots!!).also { it.mkdirs() }
        File(dir, "home_${label}_${lang}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun light() = snap(AppTheme.LIGHT, "light")
    @Test fun dark() = snap(AppTheme.DARK, "dark")
}

@Config(sdk = [33], qualifiers = "zh-rCN-w832dp-h620dp-land-369dpi")
class HomeArcheryShotChineseTest : HomeArcheryShotTest() {
    override val lang = "zh"
}
