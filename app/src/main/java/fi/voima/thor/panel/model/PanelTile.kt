package fi.voima.thor.panel.model

import fi.voima.thor.core.str
import androidx.annotation.StringRes
import fi.voima.thor.R

/** Logical grouping for organizing quick-toggle tiles in the editor and registry. */
enum class TileCategory {
    DISPLAY,
    PERFORMANCE,
    CONTROLS,
    POWER,
    CONNECTIVITY,
    CAPTURE,
}

/**
 * Thor-only quick-toggle tile catalogue covering built-in Thor controls and Voimathor host tiles.
 *
 * Enum declaration order is the canonical default order on the Settings quick-toggle carousel.
 */
enum class PanelTile(
    val key: String,
    @StringRes private val defaultLabelRes: Int,
    val defaultOn: Boolean,
    val category: TileCategory,
    val isHostTile: Boolean = false,
    val dualScreenOnly: Boolean = false,
    val supportsLongPress: Boolean = false,
) {
    FOCUS_LOCK(
        key = "focus_lock",
        defaultLabelRes = R.string.auto_lock,
        defaultOn = true,
        category = TileCategory.DISPLAY,
        dualScreenOnly = true,
        supportsLongPress = true,
    ),
    PERFORMANCE_MODE(
        key = "performance_mode",
        defaultLabelRes = R.string.performance,
        defaultOn = true,
        category = TileCategory.PERFORMANCE,
        supportsLongPress = true,
    ),
    FAN_CONTROL(
        key = "fan_control",
        defaultLabelRes = R.string.fan_control,
        defaultOn = true,
        category = TileCategory.PERFORMANCE,
        supportsLongPress = true,
    ),
    CLEAR_MEMORY(
        key = "clear_memory",
        defaultLabelRes = R.string.clean_memory,
        defaultOn = true,
        category = TileCategory.PERFORMANCE,
    ),
    CONTROLLER_STYLE(
        key = "controller_style",
        defaultLabelRes = R.string.controller_layout,
        defaultOn = true,
        category = TileCategory.CONTROLS,
        supportsLongPress = true,
    ),
    CHARGING_SEPARATION(
        key = "charging_separation",
        defaultLabelRes = R.string.direct_power_supply,
        defaultOn = true,
        category = TileCategory.POWER,
        supportsLongPress = true,
    ),
    VIBRATION(
        key = "vibration",
        defaultLabelRes = R.string.system_vibration,
        defaultOn = true,
        category = TileCategory.CONTROLS,
        supportsLongPress = true,
    ),
    AMBIENT_LIGHT(
        key = "ambient_light",
        defaultLabelRes = R.string.stick_lights,
        defaultOn = true,
        category = TileCategory.POWER,
        supportsLongPress = true,
    ),
    FORCE_LANDSCAPE(
        key = "force_landscape",
        defaultLabelRes = R.string.force_landscape,
        defaultOn = true,
        category = TileCategory.DISPLAY,
    ),
    THEME_MODE(
        key = "theme_mode",
        defaultLabelRes = R.string.theme_mode,
        defaultOn = true,
        category = TileCategory.DISPLAY,
        supportsLongPress = true,
    ),
    REFRESH_RATE(
        key = "refresh_rate",
        defaultLabelRes = R.string.refresh_rate,
        defaultOn = false,
        category = TileCategory.DISPLAY,
        supportsLongPress = true,
    ),
    WIFI(
        key = "wifi",
        defaultLabelRes = R.string.wi_fi,
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    BLUETOOTH(
        key = "bluetooth",
        defaultLabelRes = R.string.bluetooth,
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    DO_NOT_DISTURB(
        key = "do_not_disturb",
        defaultLabelRes = R.string.do_not_disturb,
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    AIRPLANE_MODE(
        key = "airplane_mode",
        defaultLabelRes = R.string.airplane_mode,
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    SCREEN_CAST(
        key = "screen_cast",
        defaultLabelRes = R.string.screen_cast,
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    MUTE(
        key = "mute",
        defaultLabelRes = R.string.media_mute,
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        isHostTile = true,
        supportsLongPress = true,
    ),
    NIGHT_LIGHT(
        key = "night_light",
        defaultLabelRes = R.string.night_light,
        defaultOn = false,
        category = TileCategory.DISPLAY,
        isHostTile = true,
        supportsLongPress = true,
    ),
    TOUCH_LOCK(
        key = "touch_lock",
        defaultLabelRes = R.string.touch_lock,
        defaultOn = false,
        category = TileCategory.DISPLAY,
        dualScreenOnly = true,
    ),
    SCREENSHOT(
        key = "screenshot",
        defaultLabelRes = R.string.screenshot,
        defaultOn = false,
        category = TileCategory.CAPTURE,
        supportsLongPress = true,
    ),
    SCREEN_RECORD(
        key = "screen_record",
        defaultLabelRes = R.string.record_screen,
        defaultOn = false,
        category = TileCategory.CAPTURE,
        supportsLongPress = true,
    ),
    INSTANT_REPLAY(
        key = "instant_replay",
        defaultLabelRes = R.string.instant_replay,
        defaultOn = true,
        category = TileCategory.CAPTURE,
        isHostTile = true,
        supportsLongPress = true,
    ),
    PERF_OVERLAY(
        key = "perf_overlay",
        defaultLabelRes = R.string.performance_overlay,
        defaultOn = false,
        category = TileCategory.PERFORMANCE,
        isHostTile = true,
        supportsLongPress = true,
    ),
    CLOSE_GAME(
        key = "close_game",
        defaultLabelRes = R.string.close_game,
        defaultOn = false,
        category = TileCategory.PERFORMANCE,
        isHostTile = true,
    ),
    FPS_TARGET(
        key = "fps_target",
        defaultLabelRes = R.string.fps_target,
        defaultOn = false,
        category = TileCategory.PERFORMANCE,
        isHostTile = true,
        supportsLongPress = true,
    ),
    WIRELESS_DEBUGGING(
        key = "wireless_debugging",
        defaultLabelRes = R.string.wireless_debugging,
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        isHostTile = true,
        supportsLongPress = true,
    ),
    SWAP_SCREENS(
        key = "swap_screens",
        defaultLabelRes = R.string.swap_screens,
        defaultOn = false,
        category = TileCategory.DISPLAY,
        supportsLongPress = true,
    ),
    TRIGGER_MODE(
        key = "trigger_mode",
        defaultLabelRes = R.string.trigger_mode,
        defaultOn = false,
        category = TileCategory.CONTROLS,
        supportsLongPress = true,
    ),
    CHARGE_LIMIT_80(
        key = "charge_limit_80",
        defaultLabelRes = R.string.charge_limit,
        defaultOn = false,
        category = TileCategory.POWER,
        supportsLongPress = true,
    ),
    GAMEPAD_MOUSE_MODE(
        key = "gamepad_mouse_mode",
        defaultLabelRes = R.string.mouse_mode,
        defaultOn = false,
        category = TileCategory.CONTROLS,
    ),
    KEY_MAPPER(
        key = "key_mapper",
        defaultLabelRes = R.string.key_mapper,
        defaultOn = false,
        category = TileCategory.CONTROLS,
    ),
    KEEP_SCREEN_ON(
        key = "keep_screen_on",
        defaultLabelRes = R.string.keep_screen_on,
        defaultOn = false,
        category = TileCategory.DISPLAY,
        supportsLongPress = true,
    ),
    PREVENT_ACCIDENTAL_HOME(
        key = "prevent_accidental_home",
        defaultLabelRes = R.string.home_lock,
        defaultOn = false,
        category = TileCategory.CONTROLS,
    ),
    CLEAR_ALL_TASKS(
        key = "clear_all_tasks",
        defaultLabelRes = R.string.clear_all_tasks,
        defaultOn = false,
        category = TileCategory.PERFORMANCE,
    ),
    SLEEP(
        key = "sleep",
        defaultLabelRes = R.string.sleep_now,
        defaultOn = true,
        category = TileCategory.POWER,
        isHostTile = true,
        supportsLongPress = true,
    ),
    MANAGE_SLEEP(
        key = "manage_sleep",
        defaultLabelRes = R.string.manage_sleep,
        defaultOn = false,
        category = TileCategory.POWER,
        isHostTile = true,
        supportsLongPress = true,
    ),
    DISPLAYS_OFF(
        key = "displays_off",
        defaultLabelRes = R.string.turn_off_displays,
        defaultOn = true,
        category = TileCategory.DISPLAY,
    ),
    MIC_MUTE(
        key = "mic_mute",
        defaultLabelRes = R.string.mute_mic,
        defaultOn = true,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    KEYBOARD(
        key = "keyboard",
        defaultLabelRes = R.string.keyboard,
        defaultOn = false,
        category = TileCategory.CONTROLS,
    ),
    TAILSCALE(
        key = "tailscale",
        defaultLabelRes = R.string.tailscale,
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        isHostTile = true,
        supportsLongPress = true,
    ),
    ULTRA_BLACK(
        key = "ultra_black",
        defaultLabelRes = R.string.ultra_black,
        defaultOn = false,
        category = TileCategory.DISPLAY,
    ),
    MINIMIZE(
        key = "minimize",
        defaultLabelRes = R.string.minimize,
        defaultOn = false,
        category = TileCategory.DISPLAY,
        supportsLongPress = true,
    ),
    EXTRA_DIM(
        key = "extra_dim",
        defaultLabelRes = R.string.extra_dim,
        defaultOn = false,
        category = TileCategory.DISPLAY,
    ),
    ;

    val defaultLabel: String get() = str(defaultLabelRes)


    companion object {
        private val byKey: Map<String, PanelTile> = entries.associateBy { it.key }

        /** Default ordered list of all Thor quick-toggle keys. */
        val defaultOrder: List<String> = entries.map { it.key }

        /** Set of all registered tile keys. */
        val allKeys: Set<String> = entries.mapTo(LinkedHashSet()) { it.key }

        /** Set of tile keys enabled by default on a fresh install. */
        val defaultEnabledKeys: Set<String> =
            entries.filter { it.defaultOn }.mapTo(LinkedHashSet()) { it.key }

        /** Set of tile keys disabled by default on a fresh install. */
        val defaultDisabledKeys: Set<String> =
            entries.filterNot { it.defaultOn }.mapTo(LinkedHashSet()) { it.key }

        fun fromKey(key: String?): PanelTile? = key?.let(byKey::get)
    }
}
