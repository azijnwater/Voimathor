package fi.voima.thor

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import org.junit.Assert.assertFalse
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.assertCountEquals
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
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.SYSTEM) {} } }
        rule.mainClock.advanceTimeBy(500)
        // From the rail, Up leaves the rail for the header: the search, and the close button to its right.
        rule.onNodeWithText("Home").requestFocus()
        rule.onNodeWithText("Home").performKeyInput { pressKey(Key.DirectionUp) }
        rule.mainClock.advanceTimeBy(200)
        rule.onNodeWithContentDescription("Search settings").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        rule.mainClock.advanceTimeBy(200)
        val close = rule.onNodeWithContentDescription(fi.voima.thor.ui.CloseLabel)
        close.assertIsFocused()
        close.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.mainClock.advanceTimeBy(200)
        assertTrue(rule.activity.isFinishing)
    }

    /** A touch leaves every control without focus. What the shell doesn't answer then, Android gives to Close as a click. */
    @Test fun buttonsAfterATouchNeverReachClose() {
        val input = TouchOrKeys()
        rule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides input) {
                VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.SYSTEM) {} }
            }
        }
        rule.waitForIdle()
        rule.onAllNodes(isFocused()).assertCountEquals(0)
        assertTrue(press(KeyEvent.KEYCODE_BUTTON_A))
        rule.onNodeWithContentDescription(fi.voima.thor.ui.CloseLabel).assertIsNotFocused()
        rule.onAllNodes(isFocused() and hasText("System")).assertCountEquals(1)
        assertFalse(rule.activity.isFinishing)
    }

    /** After a touch the first push puts the cursor on the open section. Held on, it goes down the menu. */
    @Test fun aHeldDirectionGoesOnAfterATouch() {
        val input = TouchOrKeys()
        rule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides input) {
                VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.HOME) {} }
            }
        }
        rule.waitForIdle()
        rule.onAllNodes(isFocused()).assertCountEquals(0)
        rule.runOnUiThread {
            repeat(12) { rule.activity.window.decorView.findFocus()!!.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, it)) }
        }
        rule.waitForIdle()
        rule.onAllNodes(isFocused() and hasText("System")).assertCountEquals(1)
    }

    /** Down and up, as Android delivers them; true when the app answered both. */
    private fun press(code: Int): Boolean {
        val answered = rule.runOnUiThread {
            listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { rule.activity.window.decorView.findFocus()?.dispatchKeyEvent(KeyEvent(it, code)) == true }
        }
        rule.waitForIdle()
        return answered.all { it }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private class TouchOrKeys : InputModeManager {
        override var inputMode by mutableStateOf(InputMode.Touch)
        override fun requestInputMode(inputMode: InputMode): Boolean { this.inputMode = inputMode; return true }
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

    @Test fun panelEditIntentOpensEditor() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), openAssistantSettings = 1) {} } }
        rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText("Undo").assertExists()
    }

    private fun shell(start: Dest) {
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = start) {} } }
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** A child opens with its title pinned at the top; Back returns to the parent where it was, with the row focused. */
    @Test fun childOpensAtItsTopAndBackRestoresTheParent() {
        shell(Dest.SLEEP)
        val row = rule.onNodeWithText("Activity")
        row.performScrollTo()
        val before = row.getBoundsInRoot()
        fun sleeps() = rule.onAllNodesWithText("Sleep").fetchSemanticsNodes().size
        val parentLabels = sleeps()
        row.performClick()
        rule.waitForIdle()
        // The pinned back pill names the parent and sits at the top, above the child's content.
        assertEquals(parentLabels + 1, sleeps())
        assertTrue(rule.onNodeWithText("Activity").getBoundsInRoot().top < before.top || before.top.value < 200f)
        back()
        assertEquals(parentLabels, sleeps())
        assertEquals(before, rule.onNodeWithText("Activity").getBoundsInRoot())
    }

    /** Edit panel lives on Bottom screen only (Home has no tiles card); closing the editor returns to the panel card. */
    @Test fun bottomScreenEditPanelReturnsToTheCard() {
        fi.voima.thor.ui.assistant.PanelSettings(rule.activity).runtime.resetTileOrder()
        shell(Dest.BOTTOM_SCREEN)
        rule.onNodeWithText("Edit panel").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Undo").assertExists()
        rule.onNodeWithText("Done").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Undo").assertDoesNotExist()
        rule.onNodeWithText("Edit panel").assertExists()
    }

    /** B closes an open choice list before it leaves the page, and a null choice shows its own label. */
    @Test fun choiceListClosesBeforeThePage() {
        var left = 0
        var picked by mutableStateOf<Int?>(null)
        rule.setContent {
            VoimaTheme {
                androidx.activity.compose.BackHandler { left++ }
                fi.voima.thor.ui.components.ChoiceRow("Fan", null, listOf(null, 30, 50, 70, 90, 100), picked, { it?.let { "$it %" } ?: "Use global" }) {
                    picked = it
                }
            }
        }
        rule.onNodeWithText("Use global").assertExists()
        rule.onNodeWithText("Fan").performClick()
        rule.onNodeWithText("70 %").assertExists()
        back()
        assertEquals(0, left)
        rule.onNodeWithText("70 %").assertDoesNotExist()
        back()
        assertEquals(1, left)
    }

    /** Capture's tile locator: Add to panel puts it on the panel and opens the editor there, and Done returns to Capture. */
    @Test fun captureAddsItsTileThroughTheEditor() {
        fi.voima.thor.ui.assistant.PanelSettings(rule.activity).runtime.resetTileOrder()
        shell(Dest.CAPTURE)
        rule.onNodeWithText("Not on the panel").assertExists()
        rule.onAllNodesWithText("Add to panel").onLast().performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Done").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Screenshot tile").assertExists()
        rule.onAllNodesWithText("Not on the panel").assertCountEquals(0)
        val order = fi.voima.thor.ui.assistant.PanelSettings(rule.activity).readSnapshot().let { fi.voima.thor.ui.assistant.QuickToggleModel(it).activeKeys }
        assertEquals("screenshot", order.last())
        fi.voima.thor.ui.assistant.PanelSettings(rule.activity).runtime.resetTileOrder()
    }
}
