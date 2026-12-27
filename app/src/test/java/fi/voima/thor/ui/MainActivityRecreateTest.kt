package fi.voima.thor.ui

import android.content.Context
import android.content.Intent
import android.os.Looper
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
import fi.voima.thor.power.facade.VoimaPower
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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

    /** The window starts power, which would go on ruling the panel's tiles in the tests that follow. */
    @After fun stopPower() {
        VoimaPower.reset(ctx)
        shadowOf(Looper.getMainLooper()).idle()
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
            for (label in listOf("System", "Run setup again", "Exit setup")) {
                rule.onAllNodesWithText(label).onFirst().performSemanticsAction(SemanticsActions.OnClick)
                rule.waitForIdle()
                rule.mainClock.advanceTimeBy(1_000)
                rule.waitForIdle()
            }
            rule.onAllNodesWithText("Run setup again").onFirst().assertExists()
            assertTrue(rule.onAllNodesWithText("Manage sleep").fetchSemanticsNodes().isEmpty())
        }
    }
}
