package fi.voima.thor

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.ui.screens.UpdatesSection
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.update.Release
import fi.voima.thor.update.ReleaseApk
import fi.voima.thor.update.UpdateAction
import fi.voima.thor.update.UpdateProblem
import fi.voima.thor.update.UpdateState
import fi.voima.thor.update.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** About > Updates driven with the controller: A runs the row's step, D-pad moves to the switch, A flips it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h1400dp-land-xxhdpi")
class UpdatesSectionUiTest {
    @get:Rule val rule = createComposeRule()

    private val release = Release(Version(0, 2, 0), ReleaseApk("Voimathor-0.2.0.apk", 1000, null, "u"))
    private var state by mutableStateOf<UpdateState>(UpdateState.UpToDate)
    private var auto by mutableStateOf(true)
    private val actions = mutableListOf<UpdateAction>()

    private fun show() = rule.setContent {
        VoimaTheme {
            Column {
                UpdatesSection(Version(0, 1, 0), state, auto, { actions += it }, { auto = it })
            }
        }
    }

    private fun press(text: String, key: Key) {
        rule.onAllNodesWithText(text).onFirst().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    @Test fun checkThenUpdateThenInstallByController() {
        show()
        rule.onNodeWithText("0.1.0").assertIsDisplayed()
        rule.onNodeWithText("Up to date").requestFocus()
        press("Up to date", Key.DirectionCenter)
        assertEquals(listOf(UpdateAction.CHECK), actions)

        state = UpdateState.Available(release)
        rule.waitForIdle()
        // Focus stays on the row as its text changes.
        rule.onNodeWithText("Version 0.2.0 available").assertIsFocused()
        press("Version 0.2.0 available", Key.DirectionCenter)
        state = UpdateState.Downloading(release, 450)
        rule.waitForIdle()
        rule.onNodeWithText("45%").assertIsDisplayed()
        // Nothing to do while it downloads.
        press("Downloading 0.2.0", Key.DirectionCenter)
        state = UpdateState.Ready(release)
        rule.waitForIdle()
        press("Version 0.2.0 ready", Key.DirectionCenter)
        assertEquals(listOf(UpdateAction.CHECK, UpdateAction.UPDATE, UpdateAction.INSTALL), actions)

        // D-pad down reaches the auto-update switch; A turns it off.
        press("Version 0.2.0 ready", Key.DirectionDown)
        rule.onNodeWithText("Install updates automatically").assertIsFocused()
        press("Install updates automatically", Key.DirectionCenter)
        assertFalse(auto)
    }

    @Test fun failureShowsItsFixAndChecksAgain() {
        state = UpdateState.Failed(UpdateProblem.OFFLINE)
        show()
        rule.onNodeWithText("Can't reach GitHub").assertIsDisplayed()
        rule.onNodeWithText(UpdateProblem.OFFLINE.fix).assertIsDisplayed()
        rule.onNodeWithText("Can't reach GitHub").requestFocus()
        press("Can't reach GitHub", Key.DirectionCenter)
        assertEquals(listOf(UpdateAction.CHECK), actions)
    }

    @Test fun debugBuildSaysUpdatesAreOffAndOffersNothing() {
        state = UpdateState.Off
        show()
        rule.onNodeWithText("Off in debug builds").assertIsDisplayed()
        rule.onNodeWithText("Off in debug builds").requestFocus()
        press("Off in debug builds", Key.DirectionCenter)
        assertEquals(emptyList<UpdateAction>(), actions)
        rule.onAllNodesWithText("Install updates automatically").assertCountEquals(0)
    }
}
