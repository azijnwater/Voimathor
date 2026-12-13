package fi.voima.thor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.ui.power.FrameTargetRow
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Target fps row as the Power page and the game editor draw it, driven by the controller. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FrameTargetUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun pickByPadThenTheRowFollowsTheRefreshRate() {
        var hz by mutableStateOf(120)
        var target by mutableStateOf(FrameShare.MATCH)
        rule.setContent {
            VoimaTheme { FrameTargetRow(FrameTarget.offered(hz), FrameTarget.resolve(target, hz).running) { target = it } }
        }
        rule.onNodeWithText("Match screen (120)").assertExists()

        rule.onNodeWithText("Target fps").requestFocus()
        rule.onNodeWithText("Target fps").performKeyInput { pressKey(Key.DirectionCenter) } // A opens the list
        // D-pad down walks the open list: Match, Half, Third. A picks.
        repeat(3) { rule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) } }
        rule.onNode(isFocused() and hasText("Third (40)")).assertExists()
        rule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(FrameShare.THIRD, target) }
        rule.onNodeWithText("Third (40)").assertExists()

        // The screen drops to 60 Hz: Third can't pace there, so the row shows what runs (30) and keeps Third saved.
        hz = 60
        rule.onNodeWithText("Half (30)").assertExists()
        rule.runOnIdle { assertEquals(FrameShare.THIRD, target) }
        hz = 120
        rule.onNodeWithText("Third (40)").assertExists()
    }
}
