package fi.voima.thor.panel.service

import android.provider.Settings
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.ui.PanelDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelRuntimeLongPressTest {
    private val tilesWithoutSettings = setOf(
        PanelTile.KEYBOARD,
        PanelTile.CLEAR_MEMORY,
        PanelTile.FORCE_LANDSCAPE,
        PanelTile.TOUCH_LOCK,
        PanelTile.CLOSE_GAME,
        PanelTile.GAMEPAD_MOUSE_MODE,
        PanelTile.KEY_MAPPER,
        PanelTile.PREVENT_ACCIDENTAL_HOME,
        PanelTile.CLEAR_ALL_TASKS,
        PanelTile.DISPLAYS_OFF,
        PanelTile.ULTRA_BLACK,
    )

    @Test
    fun supportsLongPressMatchesEveryTileWithDestination() {
        for (tile in PanelTile.entries) {
            val action = PanelRuntime.resolveLongPressAction(tile)
            if (tile in tilesWithoutSettings) {
                assertFalse("${tile.key} should not support long press", tile.supportsLongPress)
                assertEquals(PanelRuntime.LongPressAction.None, action)
            } else {
                assertTrue("${tile.key} should support long press", tile.supportsLongPress)
                assertTrue("${tile.key} should have a long-press destination", action != PanelRuntime.LongPressAction.None)
            }
        }
    }

    @Test
    fun longPressActionDispatchMatchesSpec() {
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.FocusMode),
            PanelRuntime.resolveLongPressAction(PanelTile.FOCUS_LOCK),
        )
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.ControllerStyle),
            PanelRuntime.resolveLongPressAction(PanelTile.CONTROLLER_STYLE),
        )
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.TriggerMode),
            PanelRuntime.resolveLongPressAction(PanelTile.TRIGGER_MODE),
        )
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.Screenshot),
            PanelRuntime.resolveLongPressAction(PanelTile.SCREENSHOT),
        )
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.ScreenRecord),
            PanelRuntime.resolveLongPressAction(PanelTile.SCREEN_RECORD),
        )
        assertEquals(
            PanelRuntime.LongPressAction.Dialog(PanelDialog.InstantReplay),
            PanelRuntime.resolveLongPressAction(PanelTile.INSTANT_REPLAY),
        )
        assertEquals(
            PanelRuntime.LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_LIGHTS, "Lights"),
            PanelRuntime.resolveLongPressAction(PanelTile.AMBIENT_LIGHT),
        )
        assertEquals(
            PanelRuntime.LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_APPEARANCE, "Appearance"),
            PanelRuntime.resolveLongPressAction(PanelTile.THEME_MODE),
        )
        assertEquals(
            PanelRuntime.LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_FAN, "Fan"),
            PanelRuntime.resolveLongPressAction(PanelTile.FAN_CONTROL),
        )
        assertEquals(
            PanelRuntime.LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_OVERLAY, "Overlay"),
            PanelRuntime.resolveLongPressAction(PanelTile.PERF_OVERLAY),
        )
        assertEquals(
            PanelRuntime.LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, "Sleep"),
            PanelRuntime.resolveLongPressAction(PanelTile.SLEEP),
        )
        for (tile in listOf(
            PanelTile.PERFORMANCE_MODE,
            PanelTile.FPS_TARGET,
            PanelTile.CHARGE_LIMIT_80,
            PanelTile.REFRESH_RATE,
            PanelTile.CHARGING_SEPARATION,
        )) {
            val action = PanelRuntime.resolveLongPressAction(tile) as PanelRuntime.LongPressAction.OpenAppExtra
            assertEquals(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, action.extraKey)
        }
        assertEquals(
            PanelRuntime.LongPressAction.SystemSettings(listOf(Settings.ACTION_WIFI_SETTINGS), "Wi-Fi settings"),
            PanelRuntime.resolveLongPressAction(PanelTile.WIFI),
        )
        assertEquals(
            PanelRuntime.LongPressAction.SystemSettings(listOf(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth settings"),
            PanelRuntime.resolveLongPressAction(PanelTile.BLUETOOTH),
        )
        assertEquals(
            PanelRuntime.LongPressAction.SystemSettings(PanelRuntime.CAST_SETTINGS_ACTIONS, "Screen Cast settings"),
            PanelRuntime.resolveLongPressAction(PanelTile.SCREEN_CAST),
        )
        assertEquals(
            PanelRuntime.LongPressAction.SystemSettings(listOf(Settings.ACTION_SOUND_SETTINGS), "Sound settings"),
            PanelRuntime.resolveLongPressAction(PanelTile.VIBRATION),
        )
        assertEquals(
            PanelRuntime.LongPressAction.None,
            PanelRuntime.resolveLongPressAction(PanelTile.CLEAR_MEMORY),
        )
    }
}
