package fi.voima.thor.panel.ui

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.model.PanelTile
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A new reading reaches the card that shows it and nothing else on the panel. */
@OptIn(InternalComposeTracingApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w827dp-h720dp-land-hdpi")
class PanelReadingRecomposeTest {
    @get:Rule val rule = createComposeRule()

    /** The panel's composables that ran since the last [change], by name. */
    private val ran = mutableListOf<String>()
    private val callbacks = ThorPanelCallbacks()
    private val state = mutableStateOf(
        ThorPanelUiState(
            activeTab = 1,
            quickTiles = PanelTile.entries.take(16).map { QuickToggleTileUi(it) },
            telemetry = TelemetrySnapshot(fps = 60, powerWatts = 2.55f, ramUsedGb = 3.98f, ramTotalGb = 16f),
            statusBar = PanelStatusBarState(clockText = "12:34"),
        ),
    )

    private fun trace(on: Boolean) = Composer.setTracer(object : CompositionTracer {
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            if (on && info.startsWith(PACKAGE)) ran += info.removePrefix(PACKAGE).substringBefore(' ')
        }
        override fun traceEventEnd() = Unit
        override fun isTraceInProgress() = on
    })

    @Before fun open() {
        rule.mainClock.autoAdvance = false
        rule.setContent { ThorPanelScreen(state.value, callbacks) }
        rule.mainClock.advanceTimeBy(2_000)
        trace(on = true)
    }

    @After fun stopTracing() = trace(on = false)

    private fun change(next: ThorPanelUiState) {
        ran.clear()
        state.value = next
        Snapshot.sendApplyNotifications()
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
    }

    private fun assertRan(vararg names: String) = names.forEach { assertTrue("$it ran: $ran", it in ran) }
    private fun assertStill(vararg names: String) = names.forEach { assertFalse("$it stood still: $ran", it in ran) }

    @Test fun aHardwareReadingLeavesThePagesAlone() {
        change(state.value.copy(telemetry = state.value.telemetry.copy(ramUsedGb = 4.12f)))
        rule.onNodeWithText("4.12", useUnmergedTree = true).assertExists()
        assertRan("GaugesCard")
        assertStill("PanelScreen", "PanelPage", "QuickTogglesCard", "FpsRefreshCard", "PanelStatusBar", "PanelNavBar")
    }

    @Test fun aFrameRateLeavesTheOtherReadingsAlone() {
        change(state.value.copy(telemetry = state.value.telemetry.copy(fps = 59)))
        assertRan("FpsRefreshCard")
        assertStill("PanelScreen", "PanelPage", "GaugesCard", "PanelRingGauge", "PanelStatusBar")
    }

    @Test fun theClockLeavesThePagesAlone() {
        change(state.value.copy(statusBar = state.value.statusBar.copy(clockText = "12:35")))
        rule.onNodeWithText("12:35", useUnmergedTree = true).assertExists()
        assertStill("PanelScreen", "PanelPage", "GaugesCard")
    }

    @Test fun anythingElseStillReachesThePage() {
        change(state.value.copy(tempFahrenheit = true, refreshRateHz = 60))
        assertRan("PanelScreen", "PartCard", "TemperatureCard", "FpsRefreshCard")
    }

    /** The readings stop at zero behind the Mode page, where nobody sees them. */
    @Test fun aHiddenPageKeepsItsLastReadings() {
        change(state.value.copy(activeTab = 0))
        change(state.value.copy(telemetry = TelemetrySnapshot()))
        assertStill("GaugesCard", "FpsRefreshCard")
        change(state.value.copy(activeTab = 1, telemetry = TelemetrySnapshot(ramUsedGb = 5.5f, ramTotalGb = 16f)))
        rule.onNodeWithText("5.50", useUnmergedTree = true).assertExists()
    }

    @Test fun aBrightnessSliderChangeLeavesOtherCardsAlone() {
        change(state.value.copy(activeTab = 0))
        change(state.value.copy(topBrightness = 72, isDualBrightnessActive = false))
        assertRan("BrightnessCard")
        assertStill("PanelScreen", "PanelPage", "ScreenModesCard", "VolumeCard", "QuickTogglesCard", "PanelStatusBar", "PanelNavBar")
    }

    @Test fun aVolumeSliderChangeLeavesOtherCardsAlone() {
        change(state.value.copy(activeTab = 0))
        change(state.value.copy(dualVolume = 83, topVolume = 83, bottomVolume = 83, isDualVolumeActive = true))
        assertRan("VolumeCard")
        assertStill("PanelScreen", "PanelPage", "ScreenModesCard", "BrightnessCard", "QuickTogglesCard", "PanelStatusBar", "PanelNavBar")
    }

    @Test fun fanAndLightsDialogSlidersLeaveThePanelBehindThemAlone() {
        change(state.value.copy(activeDialog = PanelDialog.FanControl, fanMode = 6, customFanSpeed = 65))
        change(state.value.copy(customFanSpeed = 80))
        rule.onNodeWithText("80%", useUnmergedTree = true).assertExists()
        assertStill("PanelScreen", "PanelPage", "QuickTogglesCard", "PanelStatusBar", "PanelNavBar")

        val lights = LightsPanelState("Static", fi.voima.thor.lights.Sticks.BOTH, 50, LightDot(0xFFFFFF, 0xFFFFFF), emptyList(), null)
        change(state.value.copy(activeDialog = PanelDialog.Lights, lightsState = lights))
        change(state.value.copy(lightsState = lights.copy(brightness = 85)))
        rule.onNodeWithText("85%", useUnmergedTree = true).assertExists()
        assertStill("PanelScreen", "PanelPage", "QuickTogglesCard", "PanelStatusBar", "PanelNavBar")
    }

    private companion object {
        const val PACKAGE = "fi.voima.thor.panel.ui."
    }
}
