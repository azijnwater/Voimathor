package fi.voima.thor

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.ButtonSections
import fi.voima.thor.ui.assistant.ModePageSection
import fi.voima.thor.ui.assistant.QuickToggleModel
import fi.voima.thor.ui.assistant.TileGridControls
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Bottom screen's grid, Mode controls and opening pages driven with the controller: D-pad steps the steppers, A flips switches and picks chips. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h1400dp-land-xxhdpi")
class LayoutPageUiTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime get() = PanelRuntime.get(ctx)
    private lateinit var panel: PanelSettings
    private val layout get() = runtime.layout.value

    @After fun reset() {
        runtime.setLayout(PanelLayout())
        runtime.rememberLastTab = true
        runtime.showSwapScreensButton = true
    }

    private fun show() {
        runtime.setLayout(PanelLayout())
        runtime.rememberLastTab = true
        runtime.showSwapScreensButton = true
        panel = PanelSettings(ctx)
        rule.setContent {
            VoimaTheme {
                val snap = panel.snapshot.collectAsState().value
                val layout = runtime.layout.collectAsState().value
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TileGridControls(layout, QuickToggleModel(snap).activeKeys.size) { runtime.updateLayout(it) }
                    ModePageSection(panel, snap)
                    ButtonSections(panel, snap)
                }
            }
        }
    }

    private fun node(text: String) = rule.onAllNodesWithText(text).onFirst()
    private fun press(text: String, key: Key) {
        node(text).requestFocus()
        node(text).performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    @Test fun dpadStepsTheGridWithinWhatFits() {
        show()
        press("Columns", Key.DirectionLeft)
        assertEquals(3, layout.shownColumns)
        // Beside the FPS card, with names, four columns is the most.
        press("Columns", Key.DirectionRight)
        press("Columns", Key.DirectionRight)
        assertEquals(4, layout.shownColumns)
        press("Rows", Key.DirectionRight)
        assertEquals(2, layout.shownRows)
        // Without the FPS card and with the readouts on one line there is room for more.
        press("FPS and refresh rate", Key.DirectionCenter)
        press("One line", Key.DirectionCenter)
        assertEquals(Readouts.LINE, layout.readouts)
        press("Columns", Key.DirectionRight)
        press("Columns", Key.DirectionRight)
        press("Rows", Key.DirectionRight)
        assertEquals(6 to 3, layout.shownColumns to layout.shownRows)
    }

    @Test fun switchesHideParts() {
        show()
        // Icons-only tiles need five columns: at four the names switch is not offered.
        assertEquals(0, rule.onAllNodesWithText("Tile names").fetchSemanticsNodes().size)
        press("FPS and refresh rate", Key.DirectionCenter)
        press("Columns", Key.DirectionRight)
        assertEquals(5, layout.shownColumns)
        press("Tile names", Key.DirectionCenter)
        assertFalse(layout.toggleNames)
        assertEquals(1, rule.onAllNodesWithText("Swap screens button").fetchSemanticsNodes().size)
        press("Display modes", Key.DirectionCenter)
        assertFalse(layout.displayModes)
        // The swap button belongs to the display modes card, so its row goes with it.
        assertEquals(0, rule.onAllNodesWithText("Swap screens button").fetchSemanticsNodes().size)
        press("Brightness", Key.DirectionCenter)
        press("Volume", Key.DirectionCenter)
        assertFalse(layout.modePageShown)
        // With no Mode page, "Opens on" offers only Last page and Settings.
        assertEquals(0, rule.onAllNodesWithText("Mode").fetchSemanticsNodes().size)
    }

    @Test fun opensOnWritesBothStores() {
        show()
        press("Settings", Key.DirectionCenter)
        assertEquals(StartPage.SETTINGS, layout.startPage)
        rule.waitUntil(3000) { !panel.snapshot.value.rememberLastTab }
        press("Last page", Key.DirectionCenter)
        rule.waitUntil(3000) { panel.snapshot.value.rememberLastTab }
    }

    @Test fun clampedGridReturnsWhenSpaceIsAvailable() {
        show()
        runtime.setLayout(PanelLayout(columns = 7, rows = 4))
        press("Columns", Key.DirectionRight)
        press("Rows", Key.DirectionRight)
        assertEquals(7 to 4, layout.columns to layout.rows)
        press("FPS and refresh rate", Key.DirectionCenter)
        press("Tile names", Key.DirectionCenter)
        press("Off", Key.DirectionCenter)
        assertEquals(28, layout.perPage)
    }

    /** Each limit names what to turn off for more room, and a saved larger grid is kept, not erased. */
    @Test fun gridExplainsWhatLimitsIt() {
        show()
        node("Hide the FPS card for more columns").assertExists()
        node("Shorten Temperature and load for more rows").assertExists()
        assertEquals(1, rule.onAllNodesWithText("4 × 2 · 8 tiles per page", substring = true).fetchSemanticsNodes().size)
        runtime.setLayout(PanelLayout(columns = 7, rows = 4))
        rule.waitForIdle()
        assertEquals(1, rule.onAllNodesWithText("7 columns saved for when there is room", substring = true).fetchSemanticsNodes().size)
        press("FPS and refresh rate", Key.DirectionCenter)
        assertEquals(1, rule.onAllNodesWithText("Hide tile names for more columns", substring = true).fetchSemanticsNodes().size)
        assertEquals(7, layout.columns)
    }

    /** With every Mode control off, both pages say why the panel opens on Settings and how to bring Mode back. */
    @Test fun hiddenModeExplainsItself() {
        show()
        press("Display modes", Key.DirectionCenter)
        press("Brightness", Key.DirectionCenter)
        press("Volume", Key.DirectionCenter)
        assertFalse(layout.modePageShown)
        node("Mode page hidden").assertExists()
        node("Opens on Settings").assertExists()
        assertEquals(0, rule.onAllNodesWithText("Opens on").fetchSemanticsNodes().size)
        press("Volume", Key.DirectionCenter)
        assertEquals(0, rule.onAllNodesWithText("Mode page hidden").fetchSemanticsNodes().size)
        node("Opens on").assertExists()
    }
}
