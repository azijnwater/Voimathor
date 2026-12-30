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
        PanelTile.EXTRA_DIM,
    )

    @Test
    fun supportsLongPressMatchesEveryTileWithDestination() {
        for (tile in PanelTile.entries) {
            val action = resolveLongPressAction(tile)
            if (tile in tilesWithoutSettings) {
                assertFalse("${tile.key} should not support long press", tile.supportsLongPress)
                assertEquals(LongPressAction.None, action)
            } else {
                assertTrue("${tile.key} should support long press", tile.supportsLongPress)
                assertTrue("${tile.key} should have a long-press destination", action != LongPressAction.None)
            }
        }
    }

    @Test
    fun longPressActionDispatchMatchesSpec() {
        assertEquals(
            LongPressAction.Dialog(PanelDialog.FocusMode),
            resolveLongPressAction(PanelTile.FOCUS_LOCK),
        )
        assertEquals(
            LongPressAction.Dialog(PanelDialog.ControllerStyle),
            resolveLongPressAction(PanelTile.CONTROLLER_STYLE),
        )
        assertEquals(
            LongPressAction.Dialog(PanelDialog.TriggerMode),
            resolveLongPressAction(PanelTile.TRIGGER_MODE),
        )
        assertEquals(
            LongPressAction.Dialog(PanelDialog.Minimize),
            resolveLongPressAction(PanelTile.MINIMIZE),
        )
        assertEquals(
            LongPressAction.Dialog(PanelDialog.Screenshot),
            resolveLongPressAction(PanelTile.SCREENSHOT),
        )
        assertEquals(
            LongPressAction.Dialog(PanelDialog.ScreenRecord),
            resolveLongPressAction(PanelTile.SCREEN_RECORD),
        )
        assertEquals(
            LongPressAction.Dialog(PanelDialog.InstantReplay),
            resolveLongPressAction(PanelTile.INSTANT_REPLAY),
        )
        assertEquals(
            LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_LIGHTS, "Lights"),
            resolveLongPressAction(PanelTile.AMBIENT_LIGHT),
        )
        assertEquals(
            LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_APPEARANCE, "Appearance"),
            resolveLongPressAction(PanelTile.THEME_MODE),
        )
        assertEquals(
            LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_FAN, "Fan"),
            resolveLongPressAction(PanelTile.FAN_CONTROL),
        )
        assertEquals(
            LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_OVERLAY, "Overlay"),
            resolveLongPressAction(PanelTile.PERF_OVERLAY),
        )
        assertEquals(
            LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, "Sleep"),
            resolveLongPressAction(PanelTile.SLEEP),
        )
        assertEquals(
            LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, "Sleep"),
            resolveLongPressAction(PanelTile.MANAGE_SLEEP),
        )
        assertEquals(
            LongPressAction.OpenApp("com.tailscale.ipn", "Tailscale"),
            resolveLongPressAction(PanelTile.TAILSCALE),
        )
        for (tile in listOf(
            PanelTile.PERFORMANCE_MODE,
            PanelTile.FPS_TARGET,
            PanelTile.CHARGE_LIMIT_80,
            PanelTile.REFRESH_RATE,
            PanelTile.CHARGING_SEPARATION,
        )) {
            val action = resolveLongPressAction(tile) as LongPressAction.OpenAppExtra
            assertEquals(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, action.extraKey)
        }
        assertEquals(
            LongPressAction.SystemSettings(listOf(Settings.ACTION_WIFI_SETTINGS), "Wi-Fi settings"),
            resolveLongPressAction(PanelTile.WIFI),
        )
        assertEquals(
            LongPressAction.SystemSettings(listOf(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth settings"),
            resolveLongPressAction(PanelTile.BLUETOOTH),
        )
        assertEquals(
            LongPressAction.SystemSettings(CAST_SETTINGS_ACTIONS, "Screen Cast settings"),
            resolveLongPressAction(PanelTile.SCREEN_CAST),
        )
        assertEquals(
            LongPressAction.SystemSettings(listOf(Settings.ACTION_SOUND_SETTINGS), "Sound settings"),
            resolveLongPressAction(PanelTile.VIBRATION),
        )
        assertEquals(
            LongPressAction.None,
            resolveLongPressAction(PanelTile.CLEAR_MEMORY),
        )
    }
}
