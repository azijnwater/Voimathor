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
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.ui.screens.UpdatePrompt
import fi.voima.thor.ui.screens.UpdatesSection
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.update.Release
import fi.voima.thor.update.ReleaseApk
import fi.voima.thor.update.UpdateAction
import fi.voima.thor.update.UpdateChannel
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

/** System > Updates driven with the controller: A runs the row's step, D-pad moves to the switch, A flips it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h1400dp-land-xxhdpi")
class UpdatesSectionUiTest {
    @get:Rule val rule = createComposeRule()

    private val release = Release(Version(0, 2, 0), ReleaseApk("Voimathor-0.2.0.apk", 1000, null, "u"))
    private var state by mutableStateOf<UpdateState>(UpdateState.UpToDate)
    private var auto by mutableStateOf(true)
    private var channel by mutableStateOf(UpdateChannel.STABLE)
    private val actions = mutableListOf<UpdateAction>()
    private val installs = mutableListOf<Release>()

    private fun show() = rule.setContent {
        VoimaTheme {
            Column {
                UpdatesSection(
                    Version(0, 1, 0), state, auto, channel,
                    onCheck = { actions += UpdateAction.CHECK }, onInstall = { installs += it },
                    onAutoUpdate = { auto = it }, onChannel = { channel = it },
                )
            }
        }
    }

    private fun press(text: String, key: Key) {
        rule.onAllNodesWithText(text).onFirst().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    /** A dialog's button, when the row's pill has the same text: the dialog's window comes last. */
    private fun pressInDialog(text: String, key: Key) {
        rule.onAllNodesWithText(text).onLast().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    @Test fun checkThenUpdateAsksFirstThenInstallsByController() {
        show()
        rule.onNodeWithText("0.1.0").assertIsDisplayed()
        rule.onNodeWithText("Up to date").requestFocus()
        press("Up to date", Key.DirectionCenter)
        assertEquals(listOf(UpdateAction.CHECK), actions)

        state = UpdateState.Available(release.copy(notes = "- Calmer updates"))
        rule.waitForIdle()
        // Focus stays on the row as its text changes.
        rule.onNodeWithText("Version 0.2.0 available").assertIsFocused()
        press("Version 0.2.0 available", Key.DirectionCenter)
        // Update asks first, with what happens and the notes; Install has focus, Cancel is to its right.
        rule.onNodeWithText("Install Voimathor 0.2.0?").assertIsDisplayed()
        rule.onNodeWithText("Voimathor closes and opens again in a few seconds. Your settings stay.").assertIsDisplayed()
        rule.onNodeWithText("- Calmer updates").assertIsDisplayed()
        assertEquals(emptyList<Release>(), installs)
        rule.onNodeWithText("Install").assertIsFocused()
        press("Install", Key.DirectionRight)
        rule.onNodeWithText("Cancel").assertIsFocused()
        press("Cancel", Key.DirectionCenter)
        rule.onAllNodesWithText("Install Voimathor 0.2.0?").assertCountEquals(0)
        assertEquals(emptyList<Release>(), installs)

        press("Version 0.2.0 available", Key.DirectionCenter)
        press("Install", Key.DirectionCenter)
        assertEquals(listOf(release.copy(notes = "- Calmer updates")), installs)
        rule.onAllNodesWithText("Install Voimathor 0.2.0?").assertCountEquals(0)

        state = UpdateState.Downloading(release, 450)
        rule.waitForIdle()
        rule.onNodeWithText("45%").assertIsDisplayed()
        // Nothing to do while it downloads.
        press("Downloading 0.2.0", Key.DirectionCenter)
        rule.onAllNodesWithText("Install Voimathor 0.2.0?").assertCountEquals(0)
        state = UpdateState.Ready(release)
        rule.waitForIdle()
        press("Version 0.2.0 ready", Key.DirectionCenter)
        rule.onNodeWithText("Install Voimathor 0.2.0?").assertIsDisplayed()
        pressInDialog("Install", Key.DirectionCenter)
        assertEquals(2, installs.size)
        assertEquals(listOf(UpdateAction.CHECK), actions)

        // D-pad down reaches the auto-update switch; A turns it off.
        press("Version 0.2.0 ready", Key.DirectionDown)
        rule.onNodeWithText("Download updates automatically").assertIsFocused()
        rule.onNodeWithText("Asks before installing.").assertIsDisplayed()
        press("Download updates automatically", Key.DirectionCenter)
        assertFalse(auto)
    }

    @Test fun backToStableAsksWithSwitch() {
        state = UpdateState.Available(release.copy(version = Version(0, 1, 0), toStable = true))
        show()
        rule.onNodeWithText("Back to Stable 0.1.0").requestFocus()
        press("Back to Stable 0.1.0", Key.DirectionCenter)
        rule.onNodeWithText("Switch to Stable 0.1.0?").assertIsDisplayed()
        rule.onNodeWithText("Voimathor closes and opens again in a few seconds. Your settings stay. A copy of them is saved first.").assertIsDisplayed()
        pressInDialog("Switch", Key.DirectionCenter)
        assertEquals(listOf(release.copy(version = Version(0, 1, 0), toStable = true)), installs)
    }

    @Test fun promptAsksOncePerOpenWithLaterFocused() {
        var waiting by mutableStateOf<Release?>(release)
        var open by mutableStateOf(1)
        val laters = mutableListOf<Release>()
        rule.setContent {
            VoimaTheme { UpdatePrompt(open, waiting, onInstall = { installs += it; waiting = null }, onLater = { laters += it }) }
        }
        rule.onNodeWithText("Install Voimathor 0.2.0?").assertIsDisplayed()
        rule.onNodeWithText("Later").assertIsFocused()
        press("Later", Key.DirectionCenter)
        assertEquals(listOf(release), laters)
        rule.onAllNodesWithText("Install Voimathor 0.2.0?").assertCountEquals(0)
        // Still waiting (the updater keeps it when not snoozed): not again in this open.
        waiting = release.copy(version = Version(0, 3, 0))
        rule.waitForIdle()
        rule.onAllNodesWithText("Install Voimathor 0.3.0?").assertCountEquals(0)
        // The next open asks again; Install installs.
        open = 2
        rule.waitForIdle()
        press("Later", Key.DirectionLeft)
        rule.onNodeWithText("Install").assertIsFocused()
        press("Install", Key.DirectionCenter)
        assertEquals(listOf(release.copy(version = Version(0, 3, 0))), installs)
        rule.onAllNodesWithText("Install Voimathor 0.3.0?").assertCountEquals(0)
        // Installed or snoozed elsewhere: it goes away.
        open = 3
        waiting = release
        rule.waitForIdle()
        rule.onNodeWithText("Install Voimathor 0.2.0?").assertIsDisplayed()
        waiting = null
        rule.waitForIdle()
        rule.onAllNodesWithText("Install Voimathor 0.2.0?").assertCountEquals(0)
    }

    @Test fun channelPicksNightlyByControllerAndExplainsItself() {
        show()
        rule.onNodeWithText(UpdateChannel.STABLE.detail).assertIsDisplayed()
        rule.onNodeWithText("Nightly").requestFocus()
        press("Nightly", Key.DirectionCenter)
        assertEquals(UpdateChannel.NIGHTLY, channel)
        rule.onNodeWithText(UpdateChannel.NIGHTLY.detail).assertIsDisplayed()
        // Left reaches Stable again.
        press("Nightly", Key.DirectionLeft)
        rule.onNodeWithText("Stable").assertIsFocused()
        press("Stable", Key.DirectionCenter)
        assertEquals(UpdateChannel.STABLE, channel)
    }

    @Test fun aheadOfStableSaysWhyNothingIsOffered() {
        state = UpdateState.AheadOfStable(Version(1, 0, 3))
        show()
        rule.onNodeWithText("On nightly 1.0.3").assertIsDisplayed()
        rule.onNodeWithText("Stable updates resume with the next stable release above it.").assertIsDisplayed()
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
        offersNothing(UpdateState.Off.DEBUG, "Off in debug builds")
    }

    @Test fun theLiteTestSaysItDoesNotUpdateItselfAndWhereNewerOnesAre() {
        offersNothing(UpdateState.Off.LITE, "This test version doesn't update itself")
        rule.onNodeWithText("Look for a newer Thor Lite test on Voimathor's GitHub releases page.").assertIsDisplayed()
    }

    private fun offersNothing(off: UpdateState.Off, title: String) {
        state = off
        show()
        rule.onNodeWithText(title).assertIsDisplayed()
        rule.onNodeWithText(title).requestFocus()
        press(title, Key.DirectionCenter)
        assertEquals(emptyList<UpdateAction>(), actions)
        rule.onAllNodesWithText("Download updates automatically").assertCountEquals(0)
        rule.onAllNodesWithText("Channel").assertCountEquals(0)
    }
}
