package fi.voima.thor

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Controller behaviour of the shared components: focusable, A/Enter activates, steppers own Left/Right. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FocusUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun dpadMovesBetweenRowsAndCenterToggles() {
        var wifi by mutableStateOf(false)
        var bt by mutableStateOf(false)
        rule.setContent {
            VoimaTheme {
                Column {
                    ToggleRow("Wi-Fi", wifi) { wifi = it }
                    ToggleRow("Bluetooth", bt) { bt = it }
                }
            }
        }
        rule.onNodeWithText("Wi-Fi").requestFocus()
        rule.onNodeWithText("Wi-Fi").performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Bluetooth").assertIsFocused()
        rule.onNodeWithText("Bluetooth").performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(true, bt); assertEquals(false, wifi) }
    }

    @Test fun chipsSelectWithEnter() {
        var sel by mutableStateOf("Balanced")
        rule.setContent { VoimaTheme { ChoiceChips(listOf("Max", "Balanced", "Saver"), sel, { it }) { sel = it } } }
        rule.onNodeWithText("Balanced").requestFocus()
        rule.onNodeWithText("Balanced").performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNodeWithText("Saver").assertIsFocused()
        rule.onNodeWithText("Saver").performKeyInput { pressKey(Key.Enter) }
        rule.runOnIdle { assertEquals("Saver", sel) }
    }

    @Test fun stepperOwnsLeftRight() {
        var v by mutableIntStateOf(10)
        rule.setContent { VoimaTheme { Stepper("Delay", "$v s", onDec = { v-- }, onInc = { v++ }) } }
        rule.onNodeWithText("Delay").requestFocus()
        rule.onNodeWithText("Delay").performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionRight); pressKey(Key.DirectionLeft) }
        rule.runOnIdle { assertEquals(11, v) }
    }
}
