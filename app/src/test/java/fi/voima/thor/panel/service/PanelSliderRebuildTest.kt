package fi.voima.thor.panel.service

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelDelegate
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.PowerPanelDelegate
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Continuous slider drags must update [PanelRuntime.uiState] without rebuilding tiles or re-parsing tile CSVs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelSliderRebuildTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(app)

    @Before fun setUp() {
        RootClient.shared.transport = RootTransport { null }
        PowerPanelContract.delegate = null
        LightsPanelContract.delegate = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun tearDown() {
        PowerPanelContract.delegate = null
        LightsPanelContract.delegate = null
        RootClient.shared.transport = BinderTransport
    }

    @Test fun brightnessAndVolumeDragsSkipBuildUiStateAndTileOrderParsing() {
        // Seed initial state before measuring the 50-step drags.
        runtime.controls.setDualBrightness(10, temporary = true)
        runtime.controls.setDualVolume(10, temporary = true)
        shadowOf(Looper.getMainLooper()).idle()

        val initialTiles = runtime.uiState.value.quickTiles
        val buildsBeforeBright = runtime.uiStateBuildCount.get()
        val parsesBeforeBright = runtime.prefs.tileOrderNormalizeCount

        for (step in 11..60) {
            runtime.controls.setTopBrightness(step, temporary = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(step, runtime.uiState.value.topBrightness)
            assertFalse(runtime.uiState.value.isDualBrightnessActive)
        }
        assertEquals(0, runtime.uiStateBuildCount.get() - buildsBeforeBright)
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesBeforeBright)
        assertSame(initialTiles, runtime.uiState.value.quickTiles)

        val buildsBeforeDualBright = runtime.uiStateBuildCount.get()
        val parsesBeforeDualBright = runtime.prefs.tileOrderNormalizeCount
        for (step in 20..69) {
            runtime.controls.setDualBrightness(step, temporary = false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(step, runtime.uiState.value.dualBrightness)
            assertEquals(step, runtime.uiState.value.topBrightness)
            assertEquals(step, runtime.uiState.value.bottomBrightness)
            assertTrue(runtime.uiState.value.isDualBrightnessActive)
        }
        assertEquals(0, runtime.uiStateBuildCount.get() - buildsBeforeDualBright)
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesBeforeDualBright)

        val buildsBeforeVol = runtime.uiStateBuildCount.get()
        val parsesBeforeVol = runtime.prefs.tileOrderNormalizeCount
        for (step in 11..60) {
            runtime.controls.setDualVolume(step, temporary = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(step, runtime.uiState.value.dualVolume)
            assertEquals(step, runtime.uiState.value.topVolume)
            assertEquals(step, runtime.uiState.value.bottomVolume)
            assertTrue(runtime.uiState.value.isDualVolumeActive)
        }
        assertEquals(0, runtime.uiStateBuildCount.get() - buildsBeforeVol)
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesBeforeVol)
        assertSame(initialTiles, runtime.uiState.value.quickTiles)

        val buildsBeforePrimaryVol = runtime.uiStateBuildCount.get()
        val parsesBeforePrimaryVol = runtime.prefs.tileOrderNormalizeCount
        for (step in 20..69) {
            runtime.controls.setPrimaryVolume(step, temporary = false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(step, runtime.uiState.value.topVolume)
            assertFalse(runtime.uiState.value.isDualVolumeActive)
        }
        assertEquals(0, runtime.uiStateBuildCount.get() - buildsBeforePrimaryVol)
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesBeforePrimaryVol)
    }

    @Test fun customFanAndStickLightsDragsSkipBuildUiStateWhileTogglesStillRebuild() {
        val powerDelegate = object : PowerPanelDelegate {
            override val performanceOptions = listOf(
                PerformanceOption(0, "Balanced"),
                PerformanceOption(2, "Max"),
            )
            override val performanceMode = MutableStateFlow(0)
            override val fanMode = MutableStateFlow(6)
            override val fanSpeed = MutableStateFlow(35)
            override fun setPerformanceMode(mode: Int) { performanceMode.value = mode }
            override fun setFanMode(mode: Int) { fanMode.value = mode }
            override fun setCustomFanSpeed(speed: Int, temporary: Boolean) { fanSpeed.value = speed }
        }
        val lightsDelegate = object : LightsPanelDelegate {
            override val state = MutableStateFlow(
                LightsPanelState("Static", Sticks.BOTH, 10, LightDot(0xFFFFFF, 0xFFFFFF), emptyList(), null),
            )
            override val messages = MutableSharedFlow<String>()
            override fun setSticks(sticks: Sticks) { state.value = state.value.copy(sticks = sticks) }
            override fun setSticks(on: Boolean) = setSticks(if (on) Sticks.BOTH else Sticks.OFF)
            override fun setSameColour(same: Boolean) = Unit
            override fun pickColour(right: Boolean, colour: Rgb) = Unit
            override fun setBrightness(percent: Int) { state.value = state.value.copy(brightness = percent) }
            override fun pick(chipId: String) = Unit
            override fun refresh() = Unit
        }
        PowerPanelContract.install(powerDelegate)
        LightsPanelContract.install(lightsDelegate)
        shadowOf(Looper.getMainLooper()).idle()

        val buildsBeforeFan = runtime.uiStateBuildCount.get()
        val parsesBeforeFan = runtime.prefs.tileOrderNormalizeCount
        for (speed in 40..89) {
            runtime.callbacks.onCustomFanSpeedChange(speed, true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(speed, runtime.uiState.value.customFanSpeed)
        }
        assertEquals(0, runtime.uiStateBuildCount.get() - buildsBeforeFan)
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesBeforeFan)

        // Switching performance mode still rebuilds the tile label immediately.
        powerDelegate.setPerformanceMode(2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, runtime.uiState.value.performanceMode)
        assertEquals("Max", runtime.uiState.value.quickTiles.first { it.tile == PanelTile.PERFORMANCE_MODE }.label)

        val buildsBeforeLights = runtime.uiStateBuildCount.get()
        val parsesBeforeLights = runtime.prefs.tileOrderNormalizeCount
        for (pct in 11..60) {
            runtime.callbacks.onStickLightsSliderChange(pct, true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(pct, runtime.uiState.value.lightsState?.brightness)
        }
        assertEquals(0, runtime.uiStateBuildCount.get() - buildsBeforeLights)
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesBeforeLights)

        // Toggling stick lights on/off still rebuilds the tile active state immediately.
        lightsDelegate.setSticks(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(runtime.uiState.value.quickTiles.first { it.tile == PanelTile.AMBIENT_LIGHT }.active)
        assertEquals(60, runtime.uiState.value.lightsState?.brightness)
    }

    @Test fun stockFanAndStockLightsSlidersSkipBuildUiState() {
        shadowOf(Looper.getMainLooper()).idle()
        val buildsBefore = runtime.uiStateBuildCount.get()
        val parsesBefore = runtime.prefs.tileOrderNormalizeCount

        for (step in 40..89) {
            runtime.callbacks.onCustomFanSpeedChange(step, true)
            runtime.controls.setStockLightsBrightness(step, temporary = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(step, runtime.uiState.value.customFanSpeed)
            assertEquals(step, runtime.uiState.value.stockLightsBrightness)
        }

        assertEquals(0, runtime.uiStateBuildCount.get() - buildsBefore)
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesBefore)
    }

    @Test fun tileOrderIsMemoizedAndUpdatesImmediatelyWhenPrefsChange() {
        val supported = runtime.computeSupportedTileKeys()
        val first = runtime.prefs.tileOrder(supported)
        val parsesAfterFirst = runtime.prefs.tileOrderNormalizeCount

        repeat(50) {
            assertSame(first, runtime.prefs.tileOrder(supported))
        }
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesAfterFirst)

        // Unrelated pref mutation does not re-parse tile CSVs.
        runtime.tempFahrenheit = !runtime.tempFahrenheit
        assertSame(first, runtime.prefs.tileOrder(supported))
        assertEquals(0, runtime.prefs.tileOrderNormalizeCount - parsesAfterFirst)

        // Tile order mutation updates revision and re-parses immediately.
        val revBefore = runtime.prefs.revision.value
        val key = PanelTile.WIFI.key
        val updated = runtime.prefs.updateTiles(supported) { TileOrder.place(it, key, 0, supported) }
        assertTrue(runtime.prefs.revision.value > revBefore)
        val afterUpdate = runtime.prefs.tileOrder(supported)
        assertEquals(updated, afterUpdate)
        assertEquals(key, afterUpdate.enabledKeys(supported).first())
        assertTrue(runtime.prefs.tileOrderNormalizeCount > parsesAfterFirst)

        // Direct key write also invalidates the cache immediately.
        val parsesAfterUpdate = runtime.prefs.tileOrderNormalizeCount
        val moved = listOf(PanelTile.BLUETOOTH.key) + (afterUpdate.order - PanelTile.BLUETOOTH.key)
        runtime.prefs.putString(PanelPrefs.KEY_QUICK_TILE_ORDER, moved.joinToString(","))
        val afterDirectWrite = runtime.prefs.tileOrder(supported)
        assertEquals(PanelTile.BLUETOOTH.key, afterDirectWrite.order.first())
        assertNotEquals(afterUpdate.order, afterDirectWrite.order)
        assertEquals(1, runtime.prefs.tileOrderNormalizeCount - parsesAfterUpdate)

        // Different supported set recomputes cleanly.
        val reduced = supported - PanelTile.WIFI.key
        val afterReduced = runtime.prefs.tileOrder(reduced)
        assertFalse(PanelTile.WIFI.key in afterReduced.enabledKeys(reduced))
    }

    @Test fun aggregationStaysLiveWhilePanelIsClosed() {
        runtime.onOverlayVisibilityChanged(false)
        shadowOf(Looper.getMainLooper()).idle()

        runtime.controls.setTopBrightness(77, temporary = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(77, runtime.uiState.value.topBrightness)

        val powerDelegate = object : PowerPanelDelegate {
            override val performanceOptions = listOf(PerformanceOption(0, "Auto"), PerformanceOption(2, "Max"))
            override val performanceMode = MutableStateFlow(0)
            override val fanMode = MutableStateFlow(4)
            override val fanSpeed = MutableStateFlow(50)
            override fun setPerformanceMode(mode: Int) { performanceMode.value = mode }
            override fun setFanMode(mode: Int) { fanMode.value = mode }
            override fun setCustomFanSpeed(speed: Int, temporary: Boolean) { fanSpeed.value = speed }
        }
        PowerPanelContract.install(powerDelegate)
        shadowOf(Looper.getMainLooper()).idle()
        runtime.nextPerformanceMode()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, runtime.uiState.value.performanceMode)
    }
}
