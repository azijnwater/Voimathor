package fi.voima.thor.panel.service

import android.provider.Settings
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.ui.PanelDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelRuntimeLongPressTest {
    @Test
    fun universalLongPressTilesHaveSupportsLongPressEnabled() {
        val expectedLongPressTiles = listOf(
            PanelTile.SCREENSHOT,
            PanelTile.INSTANT_REPLAY,
            PanelTile.AMBIENT_LIGHT,
            PanelTile.WIFI,
            PanelTile.BLUETOOTH,
            PanelTile.SCREEN_CAST,
            PanelTile.PERFORMANCE_MODE,
            PanelTile.FAN_CONTROL,
            PanelTile.FPS_TARGET,
            PanelTile.CHARGE_LIMIT_80,
            PanelTile.REFRESH_RATE,
            PanelTile.SLEEP,
        )
        for (tile in expectedLongPressTiles) {
            assertTrue("${tile.key} should support long press", tile.supportsLongPress)
        }
    }

    @Test
    fun longPressActionDispatchMatchesSpec() {
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.Screenshot),
            PanelRuntime.resolveLongPressAction(PanelTile.SCREENSHOT),
        )
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.InstantReplay),
            PanelRuntime.resolveLongPressAction(PanelTile.INSTANT_REPLAY),
        )
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.Lights),
            PanelRuntime.resolveLongPressAction(PanelTile.AMBIENT_LIGHT),
        )
        assertEquals(
            PanelRuntime.LongPressAction.SystemSettings(listOf(Settings.ACTION_WIFI_SETTINGS)),
            PanelRuntime.resolveLongPressAction(PanelTile.WIFI),
        )
        assertEquals(
            PanelRuntime.LongPressAction.SystemSettings(listOf(Settings.ACTION_BLUETOOTH_SETTINGS)),
            PanelRuntime.resolveLongPressAction(PanelTile.BLUETOOTH),
        )
        assertEquals(
            PanelRuntime.LongPressAction.SystemSettings(PanelRuntime.CAST_SETTINGS_ACTIONS),
            PanelRuntime.resolveLongPressAction(PanelTile.SCREEN_CAST),
        )
        assertEquals(
            PanelRuntime.LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_FAN),
            PanelRuntime.resolveLongPressAction(PanelTile.FAN_CONTROL),
        )
        for (tile in listOf(
            PanelTile.PERFORMANCE_MODE,
            PanelTile.FPS_TARGET,
            PanelTile.CHARGE_LIMIT_80,
            PanelTile.REFRESH_RATE,
        )) {
            assertEquals(
                PanelRuntime.LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER),
                PanelRuntime.resolveLongPressAction(tile),
            )
        }
        assertEquals(
            PanelRuntime.LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP),
            PanelRuntime.resolveLongPressAction(PanelTile.SLEEP),
        )
        assertEquals(
            PanelRuntime.LongPressAction.FallbackClick,
            PanelRuntime.resolveLongPressAction(PanelTile.VIBRATION),
        )
    }
}
