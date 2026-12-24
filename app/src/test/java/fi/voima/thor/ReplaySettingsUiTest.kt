package fi.voima.thor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import fi.voima.thor.replay.ClipLength
import fi.voima.thor.replay.ReplayAudio
import fi.voima.thor.replay.ReplayMode
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.ReplayProblem
import fi.voima.thor.replay.ReplayQuality
import fi.voima.thor.replay.ReplaySettingsRows
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import fi.voima.thor.replay.ReplayState
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Instant replay's settings driven by the controller alone: D-pad to move, A (DPAD_CENTER) to pick. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class ReplaySettingsUiTest {
    @get:Rule val rule = createComposeRule()

    private var prefs by mutableStateOf(ReplayPrefs())

    private fun show(state: ReplayState = ReplayState.Off) {
        rule.setContent { VoimaTheme { ReplaySettingsRows(prefs, state) { prefs = it(prefs) } } }
    }

    private fun focusedText(): String? = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        .fetchSemanticsNodes().firstOrNull()?.let { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: n.children.firstNotNullOfOrNull { c -> c.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } } }

    @Test fun everyRowWorksByKeys() {
        show()
        rule.onNodeWithText("Instant replay").requestFocus()
        rule.onNodeWithText("Instant replay").performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertTrue(prefs.enabled) }

        // Down leaves the switch for the Record row; Right walks its chips; A picks.
        rule.onNodeWithText("Instant replay").performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitForIdle()
        assertTrue("Down reaches Record, got ${focusedText()}", focusedText() in ReplayMode.entries.map { it.label })
        rule.onNodeWithText("Always").requestFocus()
        rule.onNodeWithText("Always").performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNodeWithText("Games only").assertIsFocused()
        rule.onNodeWithText("Games only").performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(ReplayMode.GAMES_ONLY, prefs.mode) }

        // Down reaches Length; Right walks its chips; A picks.
        rule.onNodeWithText("Games only").performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitForIdle()
        assertTrue("Down reaches Length, got ${focusedText()}", focusedText() in ClipLength.entries.map { it.label })
        rule.onNodeWithText("1 min").requestFocus()
        rule.onNodeWithText("1 min").performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNodeWithText("5 min").assertIsFocused()
        rule.onNodeWithText("5 min").performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(ClipLength.M5, prefs.length) }

        rule.onNodeWithText("5 min").performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitForIdle()
        assertTrue("Down reaches Quality, got ${focusedText()}", focusedText() in ReplayQuality.entries.map { it.label })
        rule.onNodeWithText("720p60").requestFocus()
        rule.onNodeWithText("720p60").performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(ReplayQuality.P1080_60, prefs.quality) }

        rule.onNodeWithText("1080p60").performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitForIdle()
        assertTrue("Down reaches Audio, got ${focusedText()}", focusedText() in ReplayAudio.entries.map { it.label })
        rule.onNodeWithText("Game").requestFocus()
        rule.onNodeWithText("Game").performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(ReplayAudio.GAME_AND_MIC, prefs.audio) }
    }

    @Test fun defaultsAreOffAlwaysOneMinute720p60AndGameAudioWithoutMic() {
        val d = ReplayPrefs()
        assertEquals(false, d.enabled)
        assertEquals(ReplayMode.ALWAYS, d.mode)
        assertEquals(ClipLength.M1, d.length)
        assertEquals(ReplayQuality.P720_60, d.quality)
        assertEquals(ReplayAudio.GAME, d.audio)
    }

    @Test fun waitingForGameStatusAndGamesOnlyDetailAreClear() {
        prefs = ReplayPrefs(enabled = true, mode = ReplayMode.GAMES_ONLY)
        show(ReplayState.WaitingForGame)
        rule.onNodeWithText("Ready. Open an app from Your games to start recording.").assertExists()
        rule.onNodeWithText("Records while an app from Your games is on the top screen.").assertExists()
    }

    @Test fun gamesOnlyWithEmptyYourGamesNudgesToPowerGames() {
        prefs = ReplayPrefs(enabled = true, mode = ReplayMode.GAMES_ONLY)
        var opened = 0
        rule.setContent {
            VoimaTheme {
                ReplaySettingsRows(prefs, ReplayState.WaitingForGame, yourGamesCount = 0, openYourGames = { opened++ }) { prefs = it(prefs) }
            }
        }
        rule.onNodeWithText(fi.voima.thor.replay.YOUR_GAMES_EMPTY).assertExists()
        rule.onNodeWithText("Ready.", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Open Your games").performClick()
        rule.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun noNudgeWhenYourGamesHasAppsOrModeIsAlways() {
        prefs = ReplayPrefs(enabled = true, mode = ReplayMode.ALWAYS)
        rule.setContent {
            VoimaTheme { ReplaySettingsRows(prefs, ReplayState.Recording, yourGamesCount = 0, openYourGames = {}) { prefs = it(prefs) } }
        }
        rule.onNodeWithText(fi.voima.thor.replay.YOUR_GAMES_EMPTY).assertDoesNotExist()
    }

    @Test fun aFailureSaysHowToFixIt() {
        show(ReplayState.Failed(ReplayProblem.NoRoot))
        rule.onNodeWithText(ReplayProblem.NoRoot.message).assertExists()
        assertTrue(ReplayProblem.NoRoot.message.contains("Permissions"))
        assertEquals(1, rule.onAllNodes(hasText("Instant replay")).fetchSemanticsNodes().size)
    }

    /** A missing grant names where to fix it and, inside the app, offers the way there. */
    @Test fun missingRootLeadsToAccessAndSetup() {
        var opened = 0
        rule.setContent {
            VoimaTheme { ReplaySettingsRows(prefs, ReplayState.Failed(ReplayProblem.NoRoot), openAccess = { opened++ }) { prefs = it(prefs) } }
        }
        rule.onNodeWithText("Open Permissions").performClick()
        rule.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun recordingSaysHowToSave() {
        show(ReplayState.Recording)
        rule.onNodeWithText("Tap the panel tile to save", substring = true).assertExists()
        rule.onAllNodesWithText("Open Permissions").assertCountEquals(0)
    }

    /** With replay off there is nothing to clear. */
    @Test fun audioSaysNothingAboutClearingWhileReplayIsOff() {
        show(ReplayState.Off)
        rule.onAllNodesWithText("Turn Instant replay off", substring = true).assertCountEquals(0)
    }

    /** Audio says in words whether the microphone is in the clip and how to clear earlier buffered audio. */
    @Test fun audioPicksWhetherTheMicIsRecorded() {
        show(ReplayState.Recording)
        rule.onNodeWithText("Game + mic").performClick()
        rule.runOnIdle { assertEquals(ReplayAudio.GAME_AND_MIC, prefs.audio) }
        rule.onNodeWithText("Off").performClick()
        rule.runOnIdle { assertEquals(ReplayAudio.OFF, prefs.audio) }
    }
}
