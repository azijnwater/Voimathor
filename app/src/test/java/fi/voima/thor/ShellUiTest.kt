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
        // From the rail, Up leaves the rail for the header, where the close button is the only target.
        rule.onNodeWithText("Home").requestFocus()
        rule.onNodeWithText("Home").performKeyInput { pressKey(Key.DirectionUp) }
        rule.mainClock.advanceTimeBy(200)
        val close = rule.onNodeWithContentDescription(fi.voima.thor.ui.CloseLabel)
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

    @Test fun railKeepsSevenDestinationsInOrder() {
        assertEquals(listOf("Home", "Bottom screen", "Power", "Capture", "Sleep", "Lights", "System"), Dest.entries.map { it.label })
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

    /** Edit tiles lives on Bottom screen only (Home has no tiles card); closing the editor returns to the panel card. */
    @Test fun bottomScreenEditTilesReturnsToTheCard() {
        fi.voima.thor.ui.assistant.PanelSettings(rule.activity).runtime.resetTileOrder()
        shell(Dest.BOTTOM_SCREEN)
        rule.onNodeWithText("Edit tiles").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Undo").assertExists()
        rule.onNodeWithText("Back").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Undo").assertDoesNotExist()
        rule.onNodeWithText("Edit tiles").assertExists()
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

    /** Capture's tile locator: Add to panel opens the editor holding the tile ready to place, and Back returns to Capture. */
    @Test fun captureAddsItsTileThroughTheEditor() {
        fi.voima.thor.ui.assistant.PanelSettings(rule.activity).runtime.resetTileOrder()
        shell(Dest.CAPTURE)
        rule.onNodeWithText("Not on the panel").assertExists()
        rule.onAllNodesWithText("Add to panel").onLast().performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Place Screenshot", substring = true).assertExists()
        rule.onNodeWithText("Add at end").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Back").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Screenshot tile").assertExists()
        rule.onAllNodesWithText("Not on the panel").assertCountEquals(0)
        val order = fi.voima.thor.ui.assistant.PanelSettings(rule.activity).snapshot.value.let { fi.voima.thor.ui.assistant.QuickToggleModel(it).activeKeys }
        assertEquals("screenshot", order.last())
        fi.voima.thor.ui.assistant.PanelSettings(rule.activity).runtime.resetTileOrder()
    }
}
