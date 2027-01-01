package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.LightSettings
import fi.voima.thor.lights.LightsPanel
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.lights.Presets
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.ThorPanelScreen
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The panel at the bottom screen's size, with lights on the fakes behind [LightsPanelContract]. */
private class PanelWithLights(private val ctx: Context) {
    val lights = LightsUiFakes.install(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    var opened = 0
    private val runtime get() = PanelRuntime.get(ctx)

    init {
        LightsPanelContract.install(LightsPanel(lights.core, scope, onOpenApp = { opened++ }))
        // The Lights tile first, so it is on the first page of toggles at this size.
        val key = PanelTile.AMBIENT_LIGHT.key
        val current = runtime.getTileOrderState()
        val reordered = listOf(key) + (current.order - key)
        runtime.prefs.putString(PanelPrefs.KEY_QUICK_TILE_ORDER, reordered.joinToString(","))
        runtime.setTileEnabled(key, true)
        runtime.selectTab(1)
    }

    fun show(
        rule: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>,
        theme: Int = PanelThemeId.DEFAULT,
        style: PanelStyle = PanelStyle.AYN,
    ) {
        rule.setContent {
            val state by runtime.uiState.collectAsState()
            ThorPanelScreen(
                state = state.copy(activeTab = 1, themeId = theme, palette = PanelThemes.resolve(theme), style = style),
                callbacks = runtime.callbacks,
            )
        }
        rule.waitForIdle()
    }

    fun close() {
        LightsPanelContract.delegate = null
        runtime.callbacks.onDismissDialog()
        scope.cancel()
        LightsUiFakes.uninstall()
        runtime.resetTileOrder()
    }
}

/** The tile opens the Lights dialog, and every row works by touch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w468dp-h538dp-xhdpi")
class LightsDialogUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val panel = PanelWithLights(ctx)

    @After fun tearDown() = panel.close()

    private fun open() {
        panel.show(rule)
        // The tile names the selected preset and is lit while the sticks are on.
        rule.onNodeWithText("My colors").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Sticks").assertExists()
    }

    private val keys get() = rule.runOnIdle { panel.lights.sys.keys.toMap() }

    @Test fun theTileOpensTheDialogWithTheSelectedChipMarked() {
        open()
        rule.onNode(hasText("My colors") and isSelected()).assertExists()
        rule.onNode(hasText("Thor blue") and isSelected()).assertDoesNotExist()
    }

    @Test fun aChipPicksAPresetWithTheDialogOpen() {
        open()
        rule.onNodeWithText("Ember").performClick()
        // The look goes to the helper at once, which plays it on the sticks.
        rule.runOnIdle { assertTrue(panel.lights.sys.log.last { it.startsWith("look ") }.startsWith("look STATIC #ffFF5A00,#ffFF1E00")) }
        // Still open, Ember now marked, and the preview names it.
        rule.onNode(hasText("Ember") and isSelected()).assertExists()
        rule.onNode(hasText("My colors") and isSelected()).assertDoesNotExist()

        rule.onNodeWithText("Open Lights on top screen").performClick()
        rule.waitForIdle()
        assertEquals(1, panel.opened)
        rule.onNodeWithText("Sticks").assertDoesNotExist()
    }

    @Test fun eachStickTurnsOffAndOn() {
        open()
        fun picks(choice: String, key: String) {
            // The dialog is drawn over the page, which has some of these words too.
            rule.onAllNodesWithText(choice).onLast().performClick()
            assertEquals(choice, key, keys[LightSettings.KEY_ENABLED])
            rule.onNode(hasText(choice) and isSelected()).assertExists()
        }
        picks("Left", "1,0")
        picks("Right", "0,1")
        picks("Off", "0,0")
        // The tile and the preview line both say so.
        rule.onAllNodesWithText("Lights off", useUnmergedTree = true).assertCountEquals(2)
        picks("Both", "1,1")
    }

    private val look get() = rule.runOnIdle { panel.lights.settings.look }
    private fun field() = rule.onNodeWithContentDescription("Color field")

    @Test fun aColourPickedOnTheFieldGoesToTheStickItIsFor() {
        open()
        rule.onNodeWithText("Colors").performClick()
        // The player's colours differ, so it opens on the left stick.
        rule.onNode(hasText("Each stick") and isSelected()).assertExists()
        field().performTouchInput { click(topLeft) }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(Rgb(255, 0, 0), look.left)
        assertEquals(LightsUiFakes.MINE.right, look.right)

        rule.onAllNodesWithText("Right").onLast().performClick()
        field().performTouchInput { swipe(topLeft, bottomLeft) }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(Rgb(255, 0, 0), look.left)
        assertEquals("where the finger lifted", Rgb(255, 255, 255), look.right)

        rule.onNodeWithText("Same for both").performClick()
        assertTrue(look.same)
        assertEquals("kept for later", Rgb(255, 255, 255), look.right)
        rule.runOnIdle { assertTrue(panel.lights.sys.log.last { it.startsWith("look ") }.startsWith("look STATIC #ffFF0000,#ffFF0000")) }
    }

    @Test fun aColourPickedOverRainbowOrWithoutManageLightsShows() {
        open()
        rule.onNodeWithText("Rainbow").performClick()
        rule.runOnIdle { panel.lights.core.setManage(false) }
        rule.onNodeWithText("Colors").performClick()
        // Looking at the colours changes nothing yet.
        assertEquals(Effect.CYCLE, look.effect)
        rule.runOnIdle { assertFalse(panel.lights.settings.manage) }
        field().performTouchInput { click(topLeft) }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(Effect.STATIC, look.effect)
        rule.runOnIdle { assertTrue(panel.lights.settings.manage) }
    }

    @Test fun thePresetsComeBackWhenTheColoursClose() {
        open()
        rule.onNodeWithText("Colors").performClick()
        rule.onNodeWithText("Ember").assertDoesNotExist()
        rule.onNodeWithText("Colors").performClick()
        rule.onNodeWithText("Ember").assertExists()
        field().assertDoesNotExist()
    }

    @Test fun theSliderSetsTheBrightness() {
        open()
        // The dialog is drawn over the page, so its slider is the last one.
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true)
            .onLast().performTouchInput { click(center) }
        rule.waitForIdle()
        assertEquals("0.5", keys[LightSettings.KEY_BRIGHTNESS])
    }
}

/**
 * The Lights dialog at the bottom screen's size, for looking at; skipped unless VOIMA_SHOTS names an output directory
 * (with PanelRenderTest, the panel's screen tour).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w468dp-h538dp-xhdpi")
class LightsDialogRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val panel = PanelWithLights(ctx)

    @After fun tearDown() = panel.close()

    private fun render(
        name: String,
        tile: String = "My colors",
        theme: Int = PanelThemeId.DEFAULT,
        style: PanelStyle = PanelStyle.AYN,
        colours: String? = null,
        before: () -> Unit = {},
    ) {
        val dir = System.getenv("VOIMA_SHOTS")
        assumeTrue(dir != null)
        before()
        rule.mainClock.autoAdvance = false
        panel.show(rule, theme, style)
        fun tap(text: String) {
            rule.onNodeWithText(text).performClick()
            rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500)
        }
        tap(tile)
        colours?.let(::tap)
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir!!, "panel").apply { mkdirs() }.resolve("$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun same() = panel.lights.core.setColours(same = true)
    private fun leftOnly() = panel.lights.core.setSticks(Sticks.LEFT)

    @Test fun dialog() = render("lights_dialog")
    @Test fun dialogLight() = render("lights_dialog_light", theme = PanelThemeId.STOCK_LIGHT)
    @Test fun dialogLeftOnly() = render("lights_dialog_left_only") { leftOnly() }
    @Test fun colours() = render("lights_colours", colours = "Colors")
    @Test fun coloursLight() = render("lights_colours_light", theme = PanelThemeId.STOCK_LIGHT, colours = "Colors")
    @Test fun coloursSame() = render("lights_colours_same", tile = "Ice", colours = "Colors") { same() }
    @Test fun coloursVoima() = render("lights_colours_voima_style", theme = PanelThemeId.DARK, style = PanelStyle.VOIMA, colours = "Colors")
    @Test fun coloursVoimaLight() = render("lights_colours_voima_style_light", theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA, colours = "Colors")

    @Test @Config(sdk = [33], qualifiers = "+zh-rCN") fun dialogChinese() = render("lights_dialog_zh", tile = "我的颜色")
    @Test @Config(sdk = [33], qualifiers = "+zh-rCN") fun coloursChinese() = render("lights_colours_zh", tile = "我的颜色", colours = "颜色")

    @Test fun dialogSticksOff() = render("lights_dialog_sticks_off", tile = "Lights off") {
        panel.lights.sys.keys[LightSettings.KEY_ENABLED] = "0,0"
        panel.lights.core.refresh()
    }
}
