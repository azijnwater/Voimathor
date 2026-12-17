package fi.voima.thor.ui.setup

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class SetupNotThorUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun aThorLiteGetsTheMessageAndNoWayIn() {
        ShadowBuild.setModel("AYN Thor Lite")
        ShadowBuild.setSystemOnChipModel("SM8250")
        rule.setContent { VoimaTheme { SetupWizard(VoimaCore.get(LocalContext.current)) {} } }
        rule.onNodeWithText(NOT_THOR_TITLE).assertIsDisplayed()
        rule.onNodeWithText(NOT_THOR_BODY).assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("Let's go").fetchSemanticsNodes().size)
    }

    @Test fun aThorGetsTheWelcome() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        // The wizard animates for ever: drive its clock by hand.
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { SetupWizard(VoimaCore.get(LocalContext.current)) {} } }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("Welcome to Voimathor").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText(NOT_THOR_TITLE).fetchSemanticsNodes().size)
    }
}
