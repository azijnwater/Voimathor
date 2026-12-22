package fi.voima.thor.ui.setup

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A new text size or language rebuilds setup. What the player switched off must not be suggested again as on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xhdpi")
class SetupRecreateTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private var actions = StepActions()

    private fun switchOffThenRecreate(row: String, suggested: String, step: @Composable () -> StepActions) {
        val window = StateRestorationTester(rule)
        window.setContent { VoimaTheme { actions = step() } }
        rule.waitForIdle()
        assertEquals(suggested, actions.primary)
        rule.onNodeWithText(row).performClick()
        rule.waitForIdle()
        assertEquals("Continue", actions.primary)

        window.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        assertEquals("Continue", actions.primary)
    }

    @Test fun replayStaysOff() {
        assertFalse(ReplaySettings.get(ctx).state.value.enabled)
        switchOffThenRecreate("Instant replay", "Turn on instant replay") {
            ReplayStep(StepUndo(), suggestReplay = true, dualScreenLive = false, stepIndex = 0, stepCount = 1)
        }
    }

    @Test fun sleepStaysOff() {
        assertFalse(VoimaSleep.hasSavedSettings(ctx))
        switchOffThenRecreate("Manage sleep", "Turn on sleep") {
            SleepStep(firstRun = true, dualScreenLive = false, stepIndex = 0, stepCount = 1, primary = FocusRequester())
        }
    }
}
