package fi.voima.thor.ui.power

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.BuiltFor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.ui.lights.LITE_LIGHTS
import fi.voima.thor.ui.lights.LightsPage
import fi.voima.thor.ui.screens.HomeScreen
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** On a Thor Lite each page says in words what is missing, and offers no control that would do nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h900dp-land-xxhdpi")
class LitePagesUiTest {
    @get:Rule(order = 0) val builtFor = BuiltFor(ThorModel.LITE)
    @get:Rule(order = 1) val rule = createComposeRule()

    @Before fun aLite() {
        ShadowBuild.setModel("AYN Thor Lite")
        ShadowBuild.setSystemOnChipModel("SM8250")
    }

    @Test fun powerExplainsAndOffersNoModes() {
        rule.setContent { VoimaTheme { Column { PowerPage() } } }
        rule.onNodeWithText(LITE_POWER).assertIsDisplayed()
        rule.onNodeWithText(NO_CHARGE_LIMIT).assertExists()
        for (label in listOf("Performance", "Fan", "Overlay", "Charge limit", "Direct Power Supply")) rule.onNodeWithText(label).assertDoesNotExist()
    }

    @Test fun homeKeepsStatsAndSleepAndDropsPowerModes() {
        rule.setContent { VoimaTheme { Column { HomeScreen(VoimaCore.get(LocalContext.current)) {} } } }
        rule.onNodeWithText("Live stats").assertIsDisplayed()
        rule.onNodeWithText(LITE_POWER).assertExists()
        rule.onNodeWithText("Archery").assertExists()
        rule.onNodeWithText("Power mode").assertDoesNotExist()
        rule.onNodeWithText("Balanced").assertDoesNotExist()
    }

    /** No game is ever noticed here, so the choice would do nothing. */
    @Test fun lightsLeaveOutWhileGaming() {
        LightsUiFakes.install(ApplicationProvider.getApplicationContext())
        try {
            rule.setContent { VoimaTheme { Column { LightsPage() } } }
            rule.onNodeWithText("While charging").assertExists()
            rule.onNodeWithText("While gaming").assertDoesNotExist()
        } finally {
            LightsUiFakes.uninstall()
        }
    }

    @Test fun lightsSayHowToMakeThemAppear() {
        rule.setContent { VoimaTheme { Column { LightsPage() } } }
        rule.onNodeWithText(LITE_LIGHTS).assertIsDisplayed()
    }
}
