package fi.voima.thor.ui.setup

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import fi.voima.thor.core.BuiltFor
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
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
    @get:Rule(order = 0) val builtFor = BuiltFor(ThorModel.THOR)
    @get:Rule(order = 1) val rule = createComposeRule()

    @Test fun aThorLiteIsToldItIsExperimentalAndMayGoOn() {
        Thor.builtFor = ThorModel.LITE
        ShadowBuild.setModel("AYN Thor Lite")
        ShadowBuild.setSystemOnChipModel("SM8250")
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { SetupWizard(VoimaCore.get(LocalContext.current)) {} } }
        rule.mainClock.advanceTimeBy(1_000)
        pastLanguage()
        rule.onNodeWithText("Welcome to Voimathor").assertIsDisplayed()
        rule.onNodeWithText(LITE_NOTE).assertIsDisplayed()
    }

    @Test fun anotherDeviceGetsTheMessageAndNoWayIn() = noWayIn("Pixel 8", "Tensor G3", NOT_THOR_TITLE, NOT_THOR_BODY)

    @Test fun aRegularBuildTellsALiteTheSame() = noWayIn("AYN Thor Lite", "SM8250", NOT_THOR_TITLE, NOT_THOR_BODY)

    @Test fun aLiteBuildSendsOtherThorsToTheRegularVoimathor() {
        Thor.builtFor = ThorModel.LITE
        noWayIn("AYN Thor", "QCS8550", NOT_LITE_TITLE, NOT_LITE_BODY)
    }

    private fun noWayIn(model: String, soc: String, title: String, body: String) {
        ShadowBuild.setModel(model)
        ShadowBuild.setSystemOnChipModel(soc)
        rule.setContent { VoimaTheme { SetupWizard(VoimaCore.get(LocalContext.current)) {} } }
        rule.onNodeWithText(title).assertIsDisplayed()
        rule.onNodeWithText(body).assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("Continue").fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithText("Let's go").fetchSemanticsNodes().size)
    }

    private fun pastLanguage() {
        rule.onNodeWithText("Continue").performSemanticsAction(SemanticsActions.OnClick)
        rule.mainClock.advanceTimeBy(1_000)
    }

    @Test fun aThorGetsTheWelcome() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        // The wizard animates for ever: drive its clock by hand.
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { SetupWizard(VoimaCore.get(LocalContext.current)) {} } }
        rule.mainClock.advanceTimeBy(1_000)
        pastLanguage()
        rule.onNodeWithText("Welcome to Voimathor").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText(LITE_NOTE).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithText(NOT_THOR_TITLE).fetchSemanticsNodes().size)
    }
}
