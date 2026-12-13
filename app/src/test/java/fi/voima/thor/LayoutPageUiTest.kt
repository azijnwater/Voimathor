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
import fi.voima.thor.ui.assistant.LayoutPage
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Bottom screen > Layout driven with the controller: D-pad steps the steppers, A flips switches and picks chips. */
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
                Column(Modifier.verticalScroll(rememberScrollState())) { LayoutPage(panel, snap) }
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
        press("Toggle names", Key.DirectionCenter)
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
}
