package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import fi.voima.thor.lights.LightSettings
import fi.voima.thor.lights.LightsPanel
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.lights.Presets
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.ThorPanelScreen
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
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

    fun show(rule: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>) {
        rule.setContent {
            val state by runtime.uiState.collectAsState()
            ThorPanelScreen(
                state = state.copy(activeTab = 1),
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

/** Section 10: the tile opens the Lights dialog; every row works from the D-pad. No native graphics, so focus holds. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w468dp-h538dp-xhdpi")
class LightsDialogUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val panel = PanelWithLights(ctx)

    @After fun tearDown() = panel.close()

    private fun key(k: Key) {
        rule.onNode(isFocused(), useUnmergedTree = true).performKeyInput { pressKey(k) }
        rule.waitForIdle()
    }

    /** The focused node, which shows [text] itself or in a child (the slider's label isn't merged into it). */
    private fun focusedShows(text: String): SemanticsNodeInteraction =
        rule.onNode(isFocused() and (hasText(text) or hasAnyDescendant(hasText(text))), useUnmergedTree = true).assertExists()

    private fun open() {
        panel.show(rule)
        // The tile names the selected preset and is lit while the sticks are on.
        rule.onNodeWithText(Presets.MY_COLOURS).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Sticks").assertExists()
    }

    private val keys get() = rule.runOnIdle { panel.lights.sys.keys.toMap() }

    @Test fun theTileOpensTheDialogWithTheSelectedChipMarkedAndFocused() {
        open()
        focusedShows(Presets.MY_COLOURS).assertIsSelected()
        rule.onNode(hasText("Thor blue") and isSelected()).assertDoesNotExist()
    }

    @Test fun theDpadWalksTheDialogAndAPicksAPresetWithTheDialogOpen() {
        open()
        key(Key.DirectionRight)
        focusedShows("Thor blue")
        key(Key.DirectionDown)
        focusedShows("Ember")
        key(Key.ButtonA)
        // The look goes to the helper at once, which plays it on the sticks.
        rule.runOnIdle { assertTrue(panel.lights.sys.log.last { it.startsWith("look ") }.startsWith("look STATIC #ffFF5A00,#ffFF1E00")) }
        // Still open, Ember now marked, and the preview names it.
        focusedShows("Ember").assertIsSelected()
        rule.onNode(hasText(Presets.MY_COLOURS) and isSelected()).assertDoesNotExist()

        repeat(2) { key(Key.DirectionDown) }
        focusedShows("Battery")
        key(Key.DirectionDown)
        focusedShows("Open Lights on top screen")
        key(Key.ButtonA)
        assertEquals(1, panel.opened)
        rule.onNodeWithText("Sticks").assertDoesNotExist()
    }

    @Test fun upReachesTheSliderAndTheSticksSwitch() {
        open()
        key(Key.DirectionUp)
        focusedShows("Brightness")
        key(Key.DirectionLeft)
        assertEquals("0.9", keys[LightSettings.KEY_BRIGHTNESS])
        focusedShows("Brightness")
        key(Key.DirectionUp)
        focusedShows("Sticks")
        key(Key.ButtonA)
        assertEquals("0,0", keys[LightSettings.KEY_ENABLED])
        // The tile and the preview line both say so.
        rule.onAllNodesWithText("Lights off", useUnmergedTree = true).assertCountEquals(2)
        key(Key.ButtonA)
        assertEquals("1,1", keys[LightSettings.KEY_ENABLED])
    }

    @Test fun bClosesTheDialog() {
        open()
        key(Key.ButtonB)
        rule.onNodeWithText("Sticks").assertDoesNotExist()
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

    private fun render(name: String, tile: String = Presets.MY_COLOURS, before: () -> Unit = {}) {
        val dir = System.getenv("VOIMA_SHOTS")
        assumeTrue(dir != null)
        before()
        rule.mainClock.autoAdvance = false
        panel.show(rule)
        rule.onNodeWithText(tile).performClick()
        rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500)
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir!!, "panel").apply { mkdirs() }.resolve("$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun dialog() = render("lights_dialog")

    @Test fun dialogSticksOff() = render("lights_dialog_sticks_off", tile = "Lights off") {
        panel.lights.sys.keys[LightSettings.KEY_ENABLED] = "0,0"
        panel.lights.core.refresh()
    }
}
