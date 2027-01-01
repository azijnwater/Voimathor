package fi.voima.thor.panel.service

import android.provider.Settings
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.ui.PanelDialog
import fi.voima.thor.sleep.Tailscale
import fi.voima.thor.ui.Dest

/** Where holding a panel tile leads. */
internal sealed interface LongPressAction {
    data class Dialog(val dialog: PanelDialog) : LongPressAction
    data class SystemSettings(val actions: List<String>, val destinationName: String) : LongPressAction
    data class OpenAppExtra(val extraKey: String, val destinationName: String) : LongPressAction {
        /** Whether this device has the page. */
        val offered: Boolean
            get() = when (extraKey) {
                PanelOverlayHost.EXTRA_OPEN_LIGHTS -> Dest.LIGHTS.offered
                PanelOverlayHost.EXTRA_OPEN_SLEEP -> Dest.SLEEP.offered
                PanelOverlayHost.EXTRA_OPEN_FAN, PanelOverlayHost.EXTRA_OPEN_OVERLAY, PanelOverlayHost.EXTRA_OPEN_POWER_TUNE -> Dest.POWER.offered
                else -> true
            }
    }
    data class OpenApp(val packageName: String, val name: String) : LongPressAction
    data object None : LongPressAction
}

internal val CAST_SETTINGS_ACTIONS: List<String> = listOf(
    Settings.ACTION_CAST_SETTINGS,
    "android.settings.WIFI_DISPLAY_SETTINGS",
    "android.settings.CONNECTED_DEVICE_SETTINGS",
)

internal val DND_SETTINGS_ACTIONS: List<String> = listOf(
    "android.settings.ZEN_MODE_SETTINGS",
    "android.settings.ZEN_MODE_PRIORITY_SETTINGS",
    Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
    Settings.ACTION_SOUND_SETTINGS,
)

internal fun resolveLongPressAction(tile: PanelTile): LongPressAction = when (tile) {
    PanelTile.FOCUS_LOCK -> LongPressAction.Dialog(PanelDialog.FocusMode)
    PanelTile.CONTROLLER_STYLE -> LongPressAction.Dialog(PanelDialog.ControllerStyle)
    PanelTile.TRIGGER_MODE -> LongPressAction.Dialog(PanelDialog.TriggerMode)
    PanelTile.MINIMIZE -> LongPressAction.Dialog(PanelDialog.Minimize)
    PanelTile.SCREENSHOT -> LongPressAction.Dialog(PanelDialog.Screenshot)
    PanelTile.SCREEN_RECORD -> LongPressAction.Dialog(PanelDialog.ScreenRecord)
    PanelTile.INSTANT_REPLAY -> LongPressAction.Dialog(PanelDialog.InstantReplay)

    PanelTile.AMBIENT_LIGHT -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_LIGHTS, str(R.string.lights))
    PanelTile.THEME_MODE -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_APPEARANCE, str(R.string.appearance))
    PanelTile.FAN_CONTROL -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_FAN, str(R.string.fan))
    PanelTile.PERF_OVERLAY -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_OVERLAY, str(R.string.overlay))
    PanelTile.SWAP_SCREENS -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_SWAP_SCREENS, str(R.string.swap_screens))
    PanelTile.SLEEP -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, str(R.string.sleep))
    PanelTile.MANAGE_SLEEP -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_SLEEP, str(R.string.sleep))
    PanelTile.PERFORMANCE_MODE -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, str(R.string.performance))
    PanelTile.REFRESH_RATE -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, str(R.string.refresh_rate_2))
    PanelTile.FPS_TARGET -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, str(R.string.target_fps))
    PanelTile.CHARGE_LIMIT_80 -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, str(R.string.charge_limit_2))
    PanelTile.CHARGING_SEPARATION -> LongPressAction.OpenAppExtra(PanelOverlayHost.EXTRA_OPEN_POWER_TUNE, str(R.string.charging_2))

    PanelTile.TAILSCALE -> LongPressAction.OpenApp(Tailscale.PACKAGE, str(R.string.tailscale))

    PanelTile.WIFI -> LongPressAction.SystemSettings(listOf(Settings.ACTION_WIFI_SETTINGS), str(R.string.wi_fi_settings))
    PanelTile.BLUETOOTH -> LongPressAction.SystemSettings(listOf(Settings.ACTION_BLUETOOTH_SETTINGS), str(R.string.bluetooth_settings))
    PanelTile.SCREEN_CAST -> LongPressAction.SystemSettings(CAST_SETTINGS_ACTIONS, str(R.string.screen_cast_settings))
    PanelTile.VIBRATION -> LongPressAction.SystemSettings(listOf(Settings.ACTION_SOUND_SETTINGS), str(R.string.sound_settings))
    PanelTile.MUTE -> LongPressAction.SystemSettings(listOf(Settings.ACTION_SOUND_SETTINGS), str(R.string.sound_settings))
    PanelTile.DO_NOT_DISTURB -> LongPressAction.SystemSettings(DND_SETTINGS_ACTIONS, str(R.string.do_not_disturb_settings))
    PanelTile.AIRPLANE_MODE -> LongPressAction.SystemSettings(listOf(Settings.ACTION_AIRPLANE_MODE_SETTINGS), str(R.string.airplane_mode_settings))
    PanelTile.NIGHT_LIGHT -> LongPressAction.SystemSettings(listOf(Settings.ACTION_NIGHT_DISPLAY_SETTINGS), str(R.string.night_light_settings))
    PanelTile.WIRELESS_DEBUGGING -> LongPressAction.SystemSettings(listOf(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), str(R.string.wireless_debugging_2))
    PanelTile.KEEP_SCREEN_ON -> LongPressAction.SystemSettings(listOf(Settings.ACTION_DISPLAY_SETTINGS), str(R.string.display_settings))
    PanelTile.MIC_MUTE -> LongPressAction.SystemSettings(listOf(Settings.ACTION_PRIVACY_SETTINGS), str(R.string.microphone_privacy))

    // Tiles without a settings page of their own do nothing on hold (owner decision).
    else -> LongPressAction.None
}
