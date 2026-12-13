package fi.voima.thor

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.components.CheckChip
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app shell and shared pieces as a controller user meets them. Keys only: touch mode blocks focus. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class ShellUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun closeButtonIsReachableAndClosesTheApp() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.ABOUT) {} } }
        rule.mainClock.advanceTimeBy(500)
        // From the rail, Up leaves the rail for the header, where the close button is the only target.
        rule.onNodeWithText("Home").requestFocus()
        rule.onNodeWithText("Home").performKeyInput { pressKey(Key.DirectionUp) }
        rule.mainClock.advanceTimeBy(200)
        val close = rule.onNodeWithContentDescription("Close Voimathor")
        close.assertIsFocused()
        close.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.mainClock.advanceTimeBy(200)
        assertTrue(rule.activity.isFinishing)
    }

    @Test fun checkChipShowsAndTogglesItsState() {
        var on by mutableStateOf(false)
        rule.setContent { VoimaTheme { CheckChip("FPS", on) { on = !on } } }
        val chip = rule.onNodeWithText("FPS")
        chip.assertIsOff()
        chip.requestFocus()
        chip.performKeyInput { pressKey(Key.DirectionCenter) }
        chip.assertIsOn()
    }
}
