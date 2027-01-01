package fi.voima.thor.ui.assistant

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.keyboard.KeyboardColours
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class ThemeStripTest {
    @get:Rule val rule = createComposeRule()

    private fun open(selected: Int, panelTheme: Int?) = rule.setContent {
        VoimaTheme { Box(Modifier.width(560.dp)) { ThemeStrip(selected, PanelThemes.DEFAULT_CUSTOM_ACCENT.toArgb(), panelTheme = panelTheme) {} } }
    }

    @Test fun theKeyboardsPickedThemeIsSeenAtOnce() {
        open(PanelThemeId.SAND, panelTheme = PanelThemeId.STOCK_DARK)
        rule.onNodeWithText("Sand").assertIsDisplayed()
    }

    @Test fun followPanelIsSeenAtOnce() {
        open(KeyboardColours.FOLLOW_PANEL, panelTheme = PanelThemeId.STOCK_DARK)
        rule.onNodeWithText("Follow panel").assertIsDisplayed()
    }

    /** A new panel has the last theme of the list, and a player in setup should see the first ones. */
    @Test fun setupStartsAtTheFirstTheme() {
        open(PanelThemeId.STOCK_DARK, panelTheme = null)
        rule.onNodeWithText("Voimathor").assertIsDisplayed()
        rule.onNodeWithText("Stock dark").assertIsNotDisplayed()
    }
}
