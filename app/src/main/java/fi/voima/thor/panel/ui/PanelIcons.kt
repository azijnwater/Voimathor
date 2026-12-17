package fi.voima.thor.panel.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import fi.voima.thor.R
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.theme.PanelThemeId

/** Clean-room icon reference: either a local drawable resource or a Material [ImageVector]. */
sealed interface PanelIcon {
    data class Drawable(@param:DrawableRes val resId: Int) : PanelIcon
    data class Vector(val imageVector: ImageVector) : PanelIcon
}

/** Renders a [PanelIcon] with an optional [tint] or explicit [colorFilter]. */
@Composable
fun PanelIconImage(
    icon: PanelIcon,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    colorFilter: ColorFilter? = tint?.let(ColorFilter::tint),
) {
    when (icon) {
        is PanelIcon.Drawable -> Image(
            painter = painterResource(icon.resId),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
        )
        is PanelIcon.Vector -> Image(
            imageVector = icon.imageVector,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
        )
    }
}

/**
 * Icon resolver for all Thor bottom-screen panel tiles, sliders, status indicators,
 * navigation bar buttons, and modal dialogs.
 */
object PanelIcons {
    // Navigation bar
    val navMode: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_screen_control)
    val navTasks: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_task_manage)
    val navSettings: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_system_set)
    val navEdit: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_nav_edit)

    // Mode page & display targets
    val displayDual: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_dual_screen_display)
    val displayTopOnly: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_just_screen_above)
    val displayBottomOnly: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_just_screen_below)
    val swapScreens: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_qs_swap_screens)

    // Sliders & telemetry
    val stickLights: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_qs_ambient_light)
    val bluetoothStatus: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_bluetooth)
    val temp: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_temp)
    val fan: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_fan_normal)
    val fanCustomProgress: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_fan_custom_progress)
    val tip: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_tip)

    // Performance options
    val perfAuto: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_qs_performance)
    val perfMax: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_height_performance_mode)
    val perfBalanced: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_performance_mode)
    val perfBatterySaver: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_normal_mode)
    val perfCustom: PanelIcon = PanelIcon.Vector(Icons.Filled.Memory)

    // Fan options
    val fanOff: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_ban_on_use)
    val fanQuiet: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_fan_quiet_mode)
    val fanSmart: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_fan_smart_mode)
    val fanSport: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_fan_sport_mode)
    val fanCustom: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_fan_custom_mode)

    // Focus options
    val focusAuto: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_screen_focus_lock_switchable)
    val focusTop: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_screen_focus_lock_upper)
    val focusBottom: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_screen_focus_lock_lower)

    // Controller style options
    val controllerDisabled: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_ban_on_use)
    val controllerXbox: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_controller__xbox_style)
    val controllerStandard: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_controller_odin_style)

    // Stock theme options
    val themeSystem: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_qs_system_theme)
    val themeLight: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_qs_light_theme)
    val themeDark: PanelIcon = PanelIcon.Drawable(R.drawable.panel_ic_qs_dark_theme)

    // Microphone mute states
    val micOn: PanelIcon = PanelIcon.Vector(Icons.Filled.Mic)
    val micOff: PanelIcon = PanelIcon.Vector(Icons.Filled.MicOff)

    fun forMicMuted(muted: Boolean): PanelIcon = if (muted) micOff else micOn

    fun forDisplayMode(mode: Int): PanelIcon = when (mode) {
        DisplayMode.TOP_ONLY -> displayTopOnly
        DisplayMode.BOTTOM_ONLY -> displayBottomOnly
        else -> displayDual
    }

    fun forBrightness(percent: Int): PanelIcon = when {
        percent <= 0 -> PanelIcon.Drawable(R.drawable.panel_ic_brightness_0)
        percent <= 50 -> PanelIcon.Drawable(R.drawable.panel_ic_brightness_1)
        else -> PanelIcon.Drawable(R.drawable.panel_ic_brightness_2)
    }

    fun forVolume(percent: Int): PanelIcon = when {
        percent <= 0 -> PanelIcon.Drawable(R.drawable.panel_ic_volume_0)
        percent <= 33 -> PanelIcon.Drawable(R.drawable.panel_ic_volume_1)
        percent <= 66 -> PanelIcon.Drawable(R.drawable.panel_ic_volume_2)
        else -> PanelIcon.Drawable(R.drawable.panel_ic_volume_3)
    }

    fun forWifiLevel(level: Int): PanelIcon = when (level.coerceIn(0, 3)) {
        0 -> PanelIcon.Drawable(R.drawable.panel_ic_status_wifi_0)
        1 -> PanelIcon.Drawable(R.drawable.panel_ic_status_wifi_1)
        2 -> PanelIcon.Drawable(R.drawable.panel_ic_status_wifi_2)
        else -> PanelIcon.Drawable(R.drawable.panel_ic_status_wifi_3)
    }

    fun forFocusLock(focusLock: Int): PanelIcon = when (focusLock) {
        DisplayMode.FOCUS_TOP -> focusTop
        DisplayMode.FOCUS_BOTTOM -> focusBottom
        else -> focusAuto
    }

    fun forControllerStyle(style: ControllerStyle): PanelIcon = when (style) {
        ControllerStyle.XBOX -> controllerXbox
        ControllerStyle.ODIN -> controllerStandard
        ControllerStyle.DISABLED -> controllerDisabled
    }

    fun forFanMode(fanMode: Int): PanelIcon = when (fanMode) {
        0 -> fanOff
        1 -> fanQuiet
        4 -> fanSmart
        5 -> fanSport
        6 -> fanCustom
        7, 8 -> fan
        else -> fanSmart
    }

    fun forStockTheme(themeId: Int): PanelIcon = when (themeId) {
        PanelThemeId.FOLLOW_SYSTEM -> themeSystem
        PanelThemeId.STOCK_LIGHT -> themeLight
        else -> themeDark
    }

    fun forPerformanceOption(option: PerformanceOption): PanelIcon {
        if (option.iconRes != 0) return PanelIcon.Drawable(option.iconRes)
        return when {
            option.label.equals("Auto", ignoreCase = true) -> perfAuto
            option.label.equals("Max", ignoreCase = true) ||
                option.label.contains("High", ignoreCase = true) -> perfMax
            option.label.equals("Balanced", ignoreCase = true) ||
                option.label.contains("Performance", ignoreCase = true) -> perfBalanced
            option.label.contains("Battery", ignoreCase = true) ||
                option.label.contains("Standard", ignoreCase = true) ||
                option.label.contains("Normal", ignoreCase = true) -> perfBatterySaver
            option.label.equals("Custom", ignoreCase = true) -> perfCustom
            else -> perfAuto
        }
    }

    fun forTile(
        tile: PanelTile,
        focusLock: Int = DisplayMode.FOCUS_AUTO,
    ): PanelIcon = when (tile) {
        PanelTile.FOCUS_LOCK -> when (focusLock) {
            DisplayMode.FOCUS_TOP -> focusTop
            DisplayMode.FOCUS_BOTTOM -> focusBottom
            else -> PanelIcon.Drawable(R.drawable.panel_ic_screen_focus_lock_mode)
        }
        PanelTile.PERFORMANCE_MODE -> perfAuto
        PanelTile.FAN_CONTROL -> PanelIcon.Drawable(R.drawable.panel_ic_qs_fan_control)
        PanelTile.CLEAR_MEMORY -> PanelIcon.Drawable(R.drawable.panel_ic_qs_clean)
        PanelTile.CONTROLLER_STYLE -> PanelIcon.Drawable(R.drawable.panel_ic_qs_controller_style)
        PanelTile.CHARGING_SEPARATION -> PanelIcon.Drawable(R.drawable.panel_ic_qs_charging_separation)
        PanelTile.VIBRATION -> PanelIcon.Drawable(R.drawable.panel_ic_qs_vibrate)
        PanelTile.AMBIENT_LIGHT -> stickLights
        PanelTile.FORCE_LANDSCAPE -> PanelIcon.Drawable(R.drawable.panel_ic_landscape)
        PanelTile.THEME_MODE -> PanelIcon.Drawable(R.drawable.panel_ic_qs_theme_mode)
        PanelTile.REFRESH_RATE -> PanelIcon.Drawable(R.drawable.panel_ic_qs_refresh_rate)
        PanelTile.WIFI -> PanelIcon.Vector(Icons.Filled.Wifi)
        PanelTile.BLUETOOTH -> bluetoothStatus
        PanelTile.DO_NOT_DISTURB -> PanelIcon.Vector(Icons.Filled.DoNotDisturbOn)
        PanelTile.AIRPLANE_MODE -> PanelIcon.Vector(Icons.Filled.Flight)
        PanelTile.SCREEN_CAST -> PanelIcon.Vector(Icons.Filled.Cast)
        PanelTile.MUTE -> PanelIcon.Drawable(R.drawable.panel_ic_qs_mute)
        PanelTile.NIGHT_LIGHT -> PanelIcon.Drawable(R.drawable.panel_ic_qs_night_light)
        PanelTile.TOUCH_LOCK -> PanelIcon.Vector(Icons.Filled.TouchApp)
        PanelTile.SCREENSHOT -> PanelIcon.Vector(Icons.Filled.PhotoCamera)
        PanelTile.SCREEN_RECORD -> PanelIcon.Drawable(R.drawable.panel_ic_qs_screen_record)
        PanelTile.INSTANT_REPLAY -> PanelIcon.Drawable(R.drawable.panel_ic_qs_instant_replay)
        PanelTile.PERF_OVERLAY -> PanelIcon.Drawable(R.drawable.panel_ic_qs_perf_overlay)
        PanelTile.CLOSE_GAME -> PanelIcon.Drawable(R.drawable.panel_ic_qs_close_game)
        PanelTile.FPS_TARGET -> PanelIcon.Drawable(R.drawable.panel_ic_qs_fps_target)
        PanelTile.WIRELESS_DEBUGGING -> PanelIcon.Drawable(R.drawable.panel_ic_qs_wireless_debugging)
        PanelTile.SWAP_SCREENS -> swapScreens
        PanelTile.TRIGGER_MODE -> PanelIcon.Drawable(R.drawable.panel_ic_qs_trigger_mode)
        PanelTile.CHARGE_LIMIT_80 -> PanelIcon.Drawable(R.drawable.panel_ic_qs_charge_limit)
        PanelTile.GAMEPAD_MOUSE_MODE -> PanelIcon.Vector(Icons.Filled.Mouse)
        PanelTile.KEY_MAPPER -> PanelIcon.Drawable(R.drawable.panel_ic_qs_key_mapper)
        PanelTile.KEEP_SCREEN_ON -> PanelIcon.Vector(Icons.Filled.Visibility)
        PanelTile.PREVENT_ACCIDENTAL_HOME -> PanelIcon.Drawable(R.drawable.panel_ic_qs_prevent_home)
        PanelTile.CLEAR_ALL_TASKS -> PanelIcon.Drawable(R.drawable.panel_ic_qs_clear_tasks)
        PanelTile.SLEEP -> PanelIcon.Drawable(R.drawable.panel_ic_close_screen)
        PanelTile.DISPLAYS_OFF -> PanelIcon.Vector(Icons.Filled.VisibilityOff)
        PanelTile.MIC_MUTE -> micOff
    }
}
