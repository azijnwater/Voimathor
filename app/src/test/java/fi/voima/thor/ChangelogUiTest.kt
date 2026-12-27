package fi.voima.thor

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.ui.AppNav
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.screens.SystemPage
import fi.voima.thor.ui.screens.WhatsNewDialog
import fi.voima.thor.ui.screens.changeRoute
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.update.Change
import fi.voima.thor.update.ChangeKind
import fi.voima.thor.update.Changelog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class ChangelogUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val nav = AppNav(AppRoute(Dest.HOME))

    private fun show(change: Change = Change(ChangeKind.SETTINGS, "Choose wallpaper", "wallpaper")) {
        var visible by mutableStateOf(true)
        val changes = listOf(change)
        rule.setContent {
            VoimaTheme {
                AppShell(VoimaCore.get(rule.activity), nav = nav) {}
                if (visible) WhatsNewDialog(changes, { visible = false }) {
                    visible = false
                    nav.go(it)
                }
            }
        }
        rule.onNodeWithText("Got it").assertIsFocused()
    }

    @Test fun dismissWithController() {
        show()
        rule.onNodeWithText("Got it").performKeyInput { pressKey(Key.ButtonB) }
        rule.onNodeWithText("Got it").assertDoesNotExist()
        assertEquals(Dest.HOME, nav.route.dest)
    }

    @Test fun settingLinkRevealsItsRow() {
        show()
        rule.onNodeWithText("Choose wallpaper").performClick()
        rule.onNodeWithText("Got it").assertDoesNotExist()
        rule.onNodeWithContentDescription("Coast").assertIsDisplayed().assertIsFocused()
    }

    @Test fun homeAppLinkRevealsItsRow() {
        show(Change(ChangeKind.SETTINGS, "Pick a Home app", "home-apps"))
        rule.onNodeWithText("Pick a Home app").performClick()
        rule.onNodeWithText("Home app on the top screen").assertIsDisplayed().assertIsFocused()
    }

    @Test fun fullHistoryScrollsWithTheDpad() {
        show()
        rule.onNodeWithText("Got it").performKeyInput { pressKey(Key.DirectionLeft) }
        rule.onNodeWithText("Full changelog").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.onNodeWithText("Changelog").assertIsDisplayed()
        assertEquals(SystemPage.CHANGELOG.name, nav.route.child)
        // Down through the items until the page scrolls; a short newest entry fits without scrolling.
        val items = Changelog.read(rule.activity).sumOf { it.entries.size }
        for (i in 0..items) {
            if (nav.scrolls.getValue(nav.route.scrollKey).value > 0) break
            rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            rule.waitForIdle()
        }
        assertTrue(nav.scrolls.getValue(nav.route.scrollKey).value > 0)
    }
}

class ChangelogRouteTest {
    @Test fun appThemeAndPanelAppearanceOpenDifferentSettings() {
        assertEquals(AppRoute(Dest.SYSTEM, key = "app-theme"), changeRoute("app-theme"))
        assertEquals(Dest.BOTTOM_SCREEN, changeRoute("appearance").dest)
    }
}
