package fi.voima.thor.ui.assistant

import android.content.Context
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.service.PanelRuntime
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.ui.components.AppIcons
import fi.voima.thor.ui.power.AppRows
import fi.voima.thor.ui.theme.Voima
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import fi.voima.thor.ui.power.InstalledApp
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w960dp-h540dp-land")
class SwapScreensPageTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val apps = listOf(InstalledApp("a.apple", "Apple"), InstalledApp("b.browser", "Browser"), InstalledApp("f.frontend", "Frontend"))
    private var stay by mutableStateOf(setOf("f.frontend"))

    private fun top(label: String) = rule.onNodeWithText(label).getUnclippedBoundsInRoot().top

    @Test fun aRowKeepsOrReleasesItsAppAndStaysInPlace() {
        rule.setContent { VoimaTheme { Column { SwapScreensContent(apps, stay) { stay = it } } } }
        assertTrue("the chosen app is listed first", top("Frontend") < top("Apple"))
        val before = top("Browser")
        rule.onNodeWithText("Browser").performClick()
        assertEquals(setOf("b.browser", "f.frontend"), stay)
        assertEquals(before, top("Browser"))
        rule.onNodeWithText("Frontend").performClick()
        assertEquals(setOf("b.browser"), stay)
        assertTrue(top("Frontend") < top("Apple"))
    }

    @Test fun anUninstalledAppCanBeTakenOut() {
        stay = setOf("f.frontend", "gone.app")
        rule.setContent { VoimaTheme { Column { SwapScreensContent(apps, stay) { stay = it } } } }
        rule.onNodeWithText("Not installed").assertExists()
        assertTrue("with the chosen ones", top("gone.app") < top("Apple"))
        rule.onNodeWithText("gone.app").performClick()
        assertEquals(setOf("f.frontend"), stay)
    }

    /** With VOIMA_SHOTS it saves pictures of the lists, wide and narrow. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xhdpi")
    @Test fun everyAppListShowsTheAppsOwnIcons() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val colours = listOf(Color.RED, Color.GREEN, Color.BLUE)
        apps.forEachIndexed { i, app ->
            shadowOf(ctx.packageManager).installPackage(PackageInfo().apply { packageName = app.packageName })
            shadowOf(ctx.packageManager).setApplicationIcon(app.packageName, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colours[i]) })
        }
        stay = setOf("f.frontend", "gone.app")
        rule.setContent { VoimaTheme { Column(Modifier.background(Voima.Surface).padding(16.dp)) {
            SwapScreensContent(apps, stay) { stay = it }
            AppRows(apps) {}
        } } }
        rule.waitUntil(5_000) { apps.all { AppIcons.cached(it.packageName) != null } }
        rule.waitForIdle()
        val icon = AppIcons.cached("b.browser")!!.asAndroidBitmap()
        assertEquals("only a small copy is kept", 64, icon.width)
        assertEquals(Color.GREEN, icon.getPixel(32, 32))
        System.getenv("VOIMA_SHOTS")?.let { dir ->
            // The last icon is cached a moment before its row gets it.
            Thread.sleep(300)
            rule.waitForIdle()
            File(dir, "apps").apply { mkdirs() }.resolve("lists.png").outputStream().use {
                val root = rule.activity.window.decorView
                val picture = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(picture))
                picture.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        AppIcons.clear()
        assertEquals(null, AppIcons.cached("b.browser"))
    }

    @Test fun theBottomScreenPageOffersItForTheTileAndForTheModeButton() {
        val runtime = PanelRuntime.get(ApplicationProvider.getApplicationContext())
        runtime.setLayout(PanelLayout())
        runtime.resetTileOrder()
        runtime.showSwapScreensButton = false
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BottomScreenPage() } } }
        rule.waitForIdle()
        rule.onAllNodesWithText("Moves every app").assertCountEquals(0)
        rule.runOnIdle { runtime.showSwapScreensButton = true }
        rule.waitForIdle()
        rule.onAllNodesWithText("Moves every app").assertCountEquals(1)
    }

    @Test fun theSummaryCountsTheApps() {
        assertEquals("Moves every app", stayingSummary(emptySet()))
        assertEquals("1 app stays", stayingSummary(setOf("a")))
        assertEquals("2 apps stay", stayingSummary(setOf("a", "b")))
    }
}
