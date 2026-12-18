package fi.voima.thor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

    @Test fun pickATargetThenTheRowFollowsTheRefreshRate() {
        var hz by mutableStateOf(120)
        var target by mutableStateOf(FrameShare.MATCH)
        rule.setContent {
            VoimaTheme { FrameTargetRow(FrameTarget.offered(hz), FrameTarget.resolve(target, hz).running) { target = it } }
        }
        rule.onNodeWithText("120 fps").assertExists()

        // Four short targets fit one segmented pill: one press picks.
        rule.onNodeWithText("40 fps").performClick()
        rule.runOnIdle { assertEquals(FrameShare.THIRD, target) }
        rule.onNodeWithText("40 fps").assertExists()

        // The screen drops to 60 Hz: 40 can't pace there, so the row shows what runs (60) and keeps 40 saved.
        hz = 60
        rule.onNodeWithText("60 fps").assertExists()
        rule.runOnIdle { assertEquals(FrameShare.THIRD, target) }
        hz = 120
        rule.onNodeWithText("40 fps").assertExists()
    }
}
