package fi.voima.thor

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.lights.Presets
import fi.voima.thor.lights.Rgb
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.lights.LightsPage
import fi.voima.thor.ui.lights.Hsv
import fi.voima.thor.ui.lights.quickPicks
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.LightSettings
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Preset
import fi.voima.thor.lights.ScreenArea
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Lights page with the D-pad and A/B: the colour picker, the brightness slider and the
 * preset chips. No native
 * graphics here, so focus holds.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class LightsPageUiTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @After fun tearDown() = LightsUiFakes.uninstall()

    private fun show() {
        // Hosted as AppShell hosts it: in a scrolling column, so a focused row scrolls into view.
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { LightsPage() } } }
        rule.waitForIdle()
    }

    private fun key(k: Key) {
        rule.onNode(isFocused()).performKeyInput { pressKey(k) }
        rule.waitForIdle()
    }

    private fun field() = rule.onNodeWithContentDescription("Color field")
    private fun left() = rule.runOnIdle { lights.settings.look.left }
    private lateinit var lights: LightsUiFakes.Installed

    /** The Sticks row, further up, has the same words. */
    private fun colourRow(name: String) = rule.onAllNodesWithText(name).onLast()

    private fun open(row: String) {
        lights = LightsUiFakes.install(ctx)
        show()
        colourRow(row).requestFocus()
        key(Key.DirectionCenter)
    }

    @Test fun theFieldsCursorMovesWithTheDpadTheStickFollowsAndAKeeps() {
        open("Left")
        // Opens on the left stick's colour, #00E6FF: hue 186°, whiteness 0.
        field().assertIsFocused()
        rule.onNodeWithContentDescription("Now #00E6FF").assertExists()
        repeat(2) { key(Key.DirectionRight) }
        assertEquals(Rgb.hsv(196.0, 1.0, 1.0), left())
        key(Key.DirectionDown)
        assertEquals("the stick follows each move", Rgb.hsv(196.0, 0.95, 1.0), left())
        rule.onNodeWithContentDescription("Now ${Rgb.hsv(196.0, 0.95, 1.0).hex}").assertExists()
        rule.onNodeWithContentDescription("Before #00E6FF").assertExists()

        key(Key.DirectionCenter)
        field().assertDoesNotExist()
        colourRow("Left").assertIsFocused()
        assertEquals(Rgb.hsv(196.0, 0.95, 1.0), left())
        // The right stick was never touched.
        rule.runOnIdle { assertEquals(LightsUiFakes.MINE.right, lights.settings.look.right) }
    }

    @Test fun bPutsBackTheColourFromBeforeThePickerOpened() {
        open("Right")
        repeat(3) { key(Key.DirectionLeft) }
        rule.runOnIdle { assertTrue(lights.settings.look.right != LightsUiFakes.MINE.right) }
        key(Key.ButtonB)
        field().assertDoesNotExist()
        colourRow("Right").assertIsFocused()
        rule.runOnIdle { assertEquals(LightsUiFakes.MINE.right, lights.settings.look.right) }
    }

    @Test fun upFromTheFieldReachesTheShadeAndTheQuickPicks() {
        open("Left")
        key(Key.DirectionUp)
        rule.onNodeWithText("Shade").assertIsFocused()
        assertEquals("leaving the field changes nothing", LightsUiFakes.MINE.left, left())
        repeat(2) { key(Key.DirectionLeft) }
        assertEquals(Rgb.hsv(186.0, 1.0, 0.9), left())
        key(Key.DirectionUp)
        rule.onNode(isFocused()).assertExists()
        // A quick pick is chosen and kept with one press, at its exact colour.
        rule.onNodeWithContentDescription("Orange").requestFocus()
        key(Key.DirectionCenter)
        assertEquals(Rgb.parse("#FF5A00"), left())
        field().assertDoesNotExist()
    }

    private fun hex() = rule.onNodeWithContentDescription("Hex color")
    private fun type(text: String) {
        hex().performTextReplacement(text)
        rule.waitForIdle()
    }

    @Test fun aTypedHexColourShowsOnTheStickAndStays() {
        open("Left")
        hex().requestFocus()
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        key(Key.DirectionCenter)
        type("ff5a00")
        assertEquals("six digits show at once", Rgb.parse("#FF5A00"), left())
        key(Key.Enter)
        hex().assertIsFocused()
        rule.onNodeWithContentDescription("Now #FF5A00").assertExists()

        key(Key.DirectionCenter)
        type("#0F8")
        assertEquals("three are also the start of six", Rgb.parse("#FF5A00"), left())
        hex().performImeAction()
        rule.waitForIdle()
        assertEquals(Rgb.parse("#00FF88"), left())

        rule.onNodeWithText("Keep").requestFocus()
        key(Key.DirectionCenter)
        assertEquals(Rgb.parse("#00FF88"), left())
    }

    @Test fun somethingThatIsNoColourNeverChangesTheLight() {
        open("Left")
        listOf("", "#12", "12345", "blue", "FFFF5A00").forEach {
            hex().performClick()
            rule.waitForIdle()
            type(it)
            assertEquals(it, LightsUiFakes.MINE.left, left())
            key(Key.Enter)
            assertEquals(it, LightsUiFakes.MINE.left, left())
            rule.onNodeWithContentDescription("Now #00E6FF").assertExists()
        }
    }

    @Test fun bEndsTheTypingFirstAndThenThePicker() {
        open("Left")
        hex().performClick()
        rule.waitForIdle()
        type("#FF5A00")
        key(Key.ButtonB)
        assertEquals(LightsUiFakes.MINE.left, left())
        field().assertExists()
        hex().assertIsFocused()
        key(Key.ButtonB)
        field().assertDoesNotExist()
    }

    @Test fun leavingTheTypingWithTheDpadKeepsTheColour() {
        open("Left")
        hex().performClick()
        rule.waitForIdle()
        type("F50")
        key(Key.DirectionDown)
        assertEquals(Rgb.parse("#FF5500"), left())
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test fun eachStickTurnsOffByItselfAndItsRingGoesDark() {
        val lights = LightsUiFakes.install(ctx)
        show()
        rule.onAllNodesWithText("Right").onFirst().requestFocus()
        key(Key.DirectionCenter)
        rule.runOnIdle { assertEquals("0,1", lights.sys.keys[LightSettings.KEY_ENABLED]) }
        rule.onNodeWithContentDescription("L stick off").assertExists()
        rule.onNodeWithContentDescription("R stick #3F6BFF").assertExists()
    }

    @Test fun theBrightnessSliderStepsByFiveAndTheSticksFollow() {
        val lights = LightsUiFakes.install(ctx)
        show()
        rule.onNodeWithText("Brightness").requestFocus()
        repeat(3) { key(Key.DirectionLeft) }
        rule.runOnIdle { assertEquals("0.85", lights.sys.keys[LightSettings.KEY_BRIGHTNESS]) }
        rule.onNodeWithText("85%").assertExists()
        key(Key.DirectionRight)
        rule.runOnIdle { assertEquals("0.9", lights.sys.keys[LightSettings.KEY_BRIGHTNESS]) }
        repeat(3) { key(Key.DirectionRight) }
        rule.runOnIdle { assertEquals("1.0", lights.sys.keys[LightSettings.KEY_BRIGHTNESS]) }
    }

    @Test fun theBrightnessSliderFollowsTouch() {
        val lights = LightsUiFakes.install(ctx)
        show()
        // The track's left end: the row ends with the value (58 dp) after the 160 dp track.
        rule.onNodeWithText("Brightness").performTouchInput {
            val x = width - with(this) { (58 + 160 - 4).dp.toPx() }
            down(Offset(x, centerY))
            moveTo(Offset(x + with(this) { 80.dp.toPx() }, centerY))
            up()
        }
        rule.runOnIdle {
            val percent = (lights.sys.keys[LightSettings.KEY_BRIGHTNESS]!!.toDouble() * 100).toInt()
            assertTrue("dragged to the middle: $percent", percent in 40..60)
        }
    }

    @Test fun presetChipsPickWithAAndMarkTheSelectedOne() {
        val lights = LightsUiFakes.install(ctx, manage = false)
        show()
        rule.onNodeWithText("My colors").assertIsSelected()
        rule.onNodeWithText("Custom").assertDoesNotExist()

        rule.onNodeWithText("My colors").requestFocus()
        key(Key.DirectionRight)
        rule.onNodeWithText("Thor blue").assertIsFocused()
        key(Key.DirectionRight)
        rule.onNodeWithText("Ice").assertIsFocused()
        key(Key.DirectionCenter)
        rule.runOnIdle {
            // Picking a preset is the owner asking for a look: Manage lights goes on.
            assertTrue(lights.settings.manage)
            assertEquals(Presets.BUILT_INS.first { it.name == "Ice" }.look, lights.settings.look)
        }
        rule.onNodeWithText("Ice").assertIsSelected()
        rule.onNodeWithText("My colors").assertIsNotSelected()

        // A look no preset has leads with a selected Custom chip.
        rule.onNodeWithText("Color").requestFocus()
        key(Key.DirectionCenter)
        rule.onNodeWithContentDescription("Violet").requestFocus()
        key(Key.DirectionCenter)
        rule.onNodeWithText("Custom").assertIsSelected()
        rule.onNodeWithText("Ice").assertIsNotSelected()
    }

    /** Left open, the picker's Cancel would put its old colour back over the preset. */
    @Test fun pickingAPresetClosesTheColourPicker() {
        val lights = LightsUiFakes.install(ctx)
        show()
        rule.onNodeWithText("Ice").requestFocus()
        key(Key.DirectionCenter)
        rule.onNodeWithText("Color").requestFocus()
        key(Key.DirectionCenter)
        key(Key.DirectionRight)
        rule.onNodeWithText("Cancel").assertExists()
        rule.onNodeWithText("Thor blue").requestFocus()
        key(Key.DirectionCenter)
        rule.onNodeWithText("Cancel").assertDoesNotExist()
        rule.onNodeWithText("Thor blue").assertIsFocused()
        rule.runOnIdle { assertEquals(Presets.BUILT_INS.first { it.name == "Thor blue" }.look, lights.settings.look) }
    }

    @Test fun saveAsPresetAddsAChipAndPresetsSubPageRenamesAndDeletes() {
        val lights = LightsUiFakes.install(ctx)
        // A static look no preset has (an animated one would keep the clock from ever idling here).
        lights.core.setLeft(Rgb.parse("#A000FF")!!)
        show()
        rule.onNodeWithText("Custom").assertIsSelected()
        rule.onNodeWithText("Save as new").requestFocus()
        key(Key.DirectionCenter)
        rule.onNodeWithText("Preset 1").assertIsSelected()

        rule.onNodeWithText("All presets").requestFocus()
        key(Key.DirectionCenter)
        rule.onAllNodesWithText("Rename")[1].requestFocus()
        key(Key.DirectionCenter)
        rule.onNode(hasSetTextAction()).performTextReplacement("Night")
        rule.onNodeWithText("Save name").requestFocus()
        key(Key.DirectionCenter)
        rule.runOnIdle { assertEquals(listOf("My colors", "Night"), lights.settings.presets.map { it.name }) }
        rule.onAllNodesWithText("Delete for good")[1].requestFocus()
        key(Key.DirectionCenter)
        rule.runOnIdle { assertEquals(listOf("My colors"), lights.settings.presets.map { it.name }) }
        // Built-ins are listed with no actions.
        rule.onNodeWithText("Temperature").assertExists()
        rule.onAllNodesWithText("Delete for good").assertCountEquals(1)
    }

    @Test fun capacityCountsOnlyYourPresetsAndBuiltInsAreGroupedApart() {
        LightsUiFakes.install(ctx)
        show()
        // The Lights page names the preset in use beside All presets, and says nothing about capacity.
        rule.onNodeWithText("In use: My colors").assertExists()
        assertTrue(rule.onAllNodesWithText("of ${Presets.MAX_OWN}", substring = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("All presets").requestFocus()
        key(Key.DirectionCenter)
        rule.onNodeWithText("Yours · 1 of ${Presets.MAX_OWN}").assertExists()
        rule.onNodeWithText("Built in").assertExists()
    }

    @Test fun effectAndColoursSitBesideThePreview() {
        LightsUiFakes.install(ctx)
        show()
        val top = { t: String -> rule.onNodeWithText(t).fetchSemanticsNode().positionInRoot.y }
        // In the preview card, above the presets.
        assertTrue(top("Effect") < top("Presets"))
        assertTrue(top("Brightness") < top("Effect"))
    }

    @Test fun screenAreaOffersDynamicBesideAutoAndCustom() {
        val lights = LightsUiFakes.install(ctx)
        lights.core.setEffect(Effect.SCREEN)
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { LightsPage() } } }
        rule.mainClock.advanceTimeBy(200)
        rule.onNodeWithText("Screen area").assertExists()
        rule.onNodeWithText("Dynamic").performClick()
        rule.mainClock.advanceTimeBy(200)
        assertEquals(ScreenArea.DYNAMIC, lights.settings.look.screenArea)
    }

    @Test fun theOpenLightsExtraSelectsTheLightsPage() {
        LightsUiFakes.install(ctx)
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), openLights = 1) {} } }
        rule.waitForIdle()
        rule.onNodeWithText("Manage lights").assertExists()
    }

    @Test fun dpadRightFromTheRailLandsOnManageLights() {
        LightsUiFakes.install(ctx)
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.LIGHTS) {} } }
        rule.waitForIdle()
        key(Key.DirectionRight)
        rule.onNodeWithText("Manage lights").assertIsFocused()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LightsQuickPicksTest {
    @Test fun theQuickPicksAreTheOwnersColoursThenTheBasics() {
        val picks = quickPicks(listOf(Preset("mine", Presets.MY_COLOURS, LightsUiFakes.MINE), Preset("b", "Rainbow", Look(effect = Effect.CYCLE))))
        assertEquals(listOf("My colors left", "My colors right"), picks.take(2).map { it.first })
        // Cyan and Blue are the owner's colours already; Rainbow has no colours of its own.
        assertEquals(listOf("Red", "Orange", "Yellow", "Green", "Violet", "Magenta", "White", "Off"), picks.drop(2).map { it.first })
    }

    @Test fun offLightsAtTheFirstMove() {
        assertEquals(Hsv(0, 0, 0), Hsv.of(Rgb.OFF))
        assertEquals(Rgb.hsv(5.0, 1.0, 1.0), Hsv.of(Rgb.OFF).turn(5).rgb)
        assertEquals(Hsv(355, 0, 100), Hsv(0, 0, 100).turn(-5))
    }
}
