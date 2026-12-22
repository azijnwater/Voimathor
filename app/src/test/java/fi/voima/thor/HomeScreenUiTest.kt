package fi.voima.thor

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.ui.screens.HomeLiveStatsSection
import fi.voima.thor.ui.screens.HomeScreen
import fi.voima.thor.ui.screens.homeFanSummary
import fi.voima.thor.ui.screens.homeStats
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class HomeScreenUiTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun statsThenPowerModeThenFanAndSleep() {
        rule.setContent {
            VoimaTheme {
                Column {
                    HomeScreen(VoimaCore.get(LocalContext.current)) {}
                }
            }
        }
        val statsTop = rule.onNodeWithText("Live stats").getBoundsInRoot().top
        val powerTop = rule.onNodeWithText("Power mode").getBoundsInRoot().top
        val fanTop = rule.onNodeWithText("Fan and sleep").getBoundsInRoot().top
        assertTrue("Live stats should sit above Power mode", statsTop < powerTop)
        assertTrue("Power mode should sit above Fan and sleep", powerTop < fanTop)
        // The panel's tiles have one home, Bottom screen.
        rule.onNodeWithText("Bottom screen panel").assertDoesNotExist()
        rule.onNodeWithText("Edit panel").assertDoesNotExist()
    }

    @Test
    fun liveStatsShowFourReadingsAndOpenDeviceHealth() {
        var openedHealth = 0
        val sample = PowerSample(
            cpuMhz = mapOf(0 to 1804, 4 to 2457),
            gpuMhz = 680,
            cpuC = 54,
            gpuC = 49,
            skinC = 36.4,
            batteryC = 33.2,
            batteryPercent = 82,
            fanPercent = 42,
            watts = 5.4,
            charging = false,
        )
        rule.setContent {
            VoimaTheme {
                HomeLiveStatsSection(sample = sample, onOpenDeviceHealth = { openedHealth++ })
            }
        }

        rule.onNodeWithText("54°C").assertExists()
        rule.onNodeWithText("5.4 W").assertExists()
        rule.onNodeWithText("42%").assertExists()
        rule.onNodeWithText("82%").assertExists()
        rule.onNodeWithText("49°C").assertDoesNotExist()
        rule.onNodeWithText("2457 MHz").assertDoesNotExist()

        rule.onNodeWithText("Device health").performClick()
        assertEquals(1, openedHealth)
    }

    @Test
    fun missingReadingsShowAnEnDashAndFanSummaryReadsProfileFirst() {
        val empty = PowerSample()
        assertEquals(listOf("–", "–", "–", "–"), homeStats(empty).map { it.second })
        assertEquals("Auto, 38%", homeFanSummary(empty.copy(fanPercent = 38), FanMode.AUTO))
        assertEquals(null, homeFanSummary(empty, null))
    }
}
