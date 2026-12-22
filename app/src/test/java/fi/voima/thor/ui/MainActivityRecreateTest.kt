package fi.voima.thor.ui

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.overlay.PanelOverlayHost
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** Android recreates the window for a new text size or language, and after it ended the process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xhdpi")
class MainActivityRecreateTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Before fun thorWithSetupDone() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        VoimaSettings.get(ctx).update { it.copy(onboardingDone = true) }
    }

    @Test fun recreatingKeepsThePageInsteadOfRepeatingThePanelsRequest() {
        val intent = Intent(ctx, MainActivity::class.java).putExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, true)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            rule.onNodeWithText("Manage sleep").assertIsDisplayed()
            rule.onAllNodesWithText("Capture").onFirst().performClick()
            rule.onNodeWithText("Instant replay").assertIsDisplayed()

            scenario.recreate()

            rule.onNodeWithText("Instant replay").assertIsDisplayed()
        }
    }

    /** The panel's request was answered when the window opened; leaving a rerun of setup lands on System. */
    @Test fun leavingARerunOfSetupDoesNotRepeatThePanelsRequest() {
        val intent = Intent(ctx, MainActivity::class.java).putExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, true)
        ActivityScenario.launch<MainActivity>(intent).use {
            rule.onNodeWithText("Manage sleep").assertIsDisplayed()
            // The wizard animates all the time, so from here the clock is stepped by hand.
            rule.mainClock.autoAdvance = false
            for (label in listOf("System", "Permissions and setup", "Run setup again", "Exit setup")) {
                rule.onAllNodesWithText(label).onFirst().performSemanticsAction(SemanticsActions.OnClick)
                rule.waitForIdle()
                rule.mainClock.advanceTimeBy(1_000)
                rule.waitForIdle()
            }
            rule.onAllNodesWithText("Permissions and setup").onFirst().assertExists()
            assertTrue(rule.onAllNodesWithText("Manage sleep").fetchSemanticsNodes().isEmpty())
        }
    }
}
