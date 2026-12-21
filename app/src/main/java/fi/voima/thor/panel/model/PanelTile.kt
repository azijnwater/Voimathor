package fi.voima.thor.panel.model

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
    val defaultLabel: String,
    val defaultOn: Boolean,
    val category: TileCategory,
    val isHostTile: Boolean = false,
    val dualScreenOnly: Boolean = false,
    val supportsLongPress: Boolean = false,
) {
    FOCUS_LOCK(
        key = "focus_lock",
        defaultLabel = "Auto-lock",
        defaultOn = true,
        category = TileCategory.DISPLAY,
        dualScreenOnly = true,
        supportsLongPress = true,
    ),
    PERFORMANCE_MODE(
        key = "performance_mode",
        defaultLabel = "Performance",
        defaultOn = true,
        category = TileCategory.PERFORMANCE,
        supportsLongPress = true,
    ),
    FAN_CONTROL(
        key = "fan_control",
        defaultLabel = "Fan Control",
        defaultOn = true,
        category = TileCategory.PERFORMANCE,
        supportsLongPress = true,
    ),
    CLEAR_MEMORY(
        key = "clear_memory",
        defaultLabel = "Clean Memory",
        defaultOn = true,
        category = TileCategory.PERFORMANCE,
    ),
    CONTROLLER_STYLE(
        key = "controller_style",
        defaultLabel = "Controller Layout",
        defaultOn = true,
        category = TileCategory.CONTROLS,
        supportsLongPress = true,
    ),
    CHARGING_SEPARATION(
        key = "charging_separation",
        defaultLabel = "Direct Power Supply",
        defaultOn = true,
        category = TileCategory.POWER,
        supportsLongPress = true,
    ),
    VIBRATION(
        key = "vibration",
        defaultLabel = "System Vibration",
        defaultOn = true,
        category = TileCategory.CONTROLS,
        supportsLongPress = true,
    ),
    AMBIENT_LIGHT(
        key = "ambient_light",
        defaultLabel = "Stick Lights",
        defaultOn = true,
        category = TileCategory.POWER,
        supportsLongPress = true,
    ),
    FORCE_LANDSCAPE(
        key = "force_landscape",
        defaultLabel = "Force Landscape",
        defaultOn = true,
        category = TileCategory.DISPLAY,
    ),
    THEME_MODE(
        key = "theme_mode",
        defaultLabel = "Theme Mode",
        defaultOn = true,
        category = TileCategory.DISPLAY,
        supportsLongPress = true,
    ),
    REFRESH_RATE(
        key = "refresh_rate",
        defaultLabel = "Refresh Rate",
        defaultOn = false,
        category = TileCategory.DISPLAY,
        supportsLongPress = true,
    ),
    WIFI(
        key = "wifi",
        defaultLabel = "Wi-Fi",
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    BLUETOOTH(
        key = "bluetooth",
        defaultLabel = "Bluetooth",
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    DO_NOT_DISTURB(
        key = "do_not_disturb",
        defaultLabel = "Do Not Disturb",
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    AIRPLANE_MODE(
        key = "airplane_mode",
        defaultLabel = "Airplane Mode",
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    SCREEN_CAST(
        key = "screen_cast",
        defaultLabel = "Screen Cast",
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    MUTE(
        key = "mute",
        defaultLabel = "Media Mute",
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        isHostTile = true,
        supportsLongPress = true,
    ),
    NIGHT_LIGHT(
        key = "night_light",
        defaultLabel = "Night Light",
        defaultOn = false,
        category = TileCategory.DISPLAY,
        isHostTile = true,
        supportsLongPress = true,
    ),
    TOUCH_LOCK(
        key = "touch_lock",
        defaultLabel = "Touch Lock",
        defaultOn = false,
        category = TileCategory.DISPLAY,
        dualScreenOnly = true,
    ),
    SCREENSHOT(
        key = "screenshot",
        defaultLabel = "Screenshot",
        defaultOn = false,
        category = TileCategory.CAPTURE,
        supportsLongPress = true,
    ),
    SCREEN_RECORD(
        key = "screen_record",
        defaultLabel = "Record Screen",
        defaultOn = false,
        category = TileCategory.CAPTURE,
        supportsLongPress = true,
    ),
    INSTANT_REPLAY(
        key = "instant_replay",
        defaultLabel = "Instant Replay",
        defaultOn = true,
        category = TileCategory.CAPTURE,
        isHostTile = true,
        supportsLongPress = true,
    ),
    PERF_OVERLAY(
        key = "perf_overlay",
        defaultLabel = "Performance Overlay",
        defaultOn = false,
        category = TileCategory.PERFORMANCE,
        isHostTile = true,
        supportsLongPress = true,
    ),
    CLOSE_GAME(
        key = "close_game",
        defaultLabel = "Close Game",
        defaultOn = false,
        category = TileCategory.PERFORMANCE,
        isHostTile = true,
    ),
    FPS_TARGET(
        key = "fps_target",
        defaultLabel = "FPS Target",
        defaultOn = false,
        category = TileCategory.PERFORMANCE,
        isHostTile = true,
        supportsLongPress = true,
    ),
    WIRELESS_DEBUGGING(
        key = "wireless_debugging",
        defaultLabel = "Wireless Debugging",
        defaultOn = false,
        category = TileCategory.CONNECTIVITY,
        isHostTile = true,
        supportsLongPress = true,
    ),
    SWAP_SCREENS(
        key = "swap_screens",
        defaultLabel = "Swap Screens",
        defaultOn = false,
        category = TileCategory.DISPLAY,
    ),
    TRIGGER_MODE(
        key = "trigger_mode",
        defaultLabel = "Trigger Mode",
        defaultOn = false,
        category = TileCategory.CONTROLS,
        supportsLongPress = true,
    ),
    CHARGE_LIMIT_80(
        key = "charge_limit_80",
        defaultLabel = "Charge Limit",
        defaultOn = false,
        category = TileCategory.POWER,
        supportsLongPress = true,
    ),
    GAMEPAD_MOUSE_MODE(
        key = "gamepad_mouse_mode",
        defaultLabel = "Mouse Mode",
        defaultOn = false,
        category = TileCategory.CONTROLS,
    ),
    KEY_MAPPER(
        key = "key_mapper",
        defaultLabel = "Key Mapper",
        defaultOn = false,
        category = TileCategory.CONTROLS,
    ),
    KEEP_SCREEN_ON(
        key = "keep_screen_on",
        defaultLabel = "Keep Screen On",
        defaultOn = false,
        category = TileCategory.DISPLAY,
        supportsLongPress = true,
    ),
    PREVENT_ACCIDENTAL_HOME(
        key = "prevent_accidental_home",
        defaultLabel = "Home Lock",
        defaultOn = false,
        category = TileCategory.CONTROLS,
    ),
    CLEAR_ALL_TASKS(
        key = "clear_all_tasks",
        defaultLabel = "Clear All Tasks",
        defaultOn = false,
        category = TileCategory.PERFORMANCE,
    ),
    SLEEP(
        key = "sleep",
        defaultLabel = "Sleep Now",
        defaultOn = true,
        category = TileCategory.POWER,
        isHostTile = true,
        supportsLongPress = true,
    ),
    DISPLAYS_OFF(
        key = "displays_off",
        defaultLabel = "Turn off displays",
        defaultOn = true,
        category = TileCategory.DISPLAY,
    ),
    MIC_MUTE(
        key = "mic_mute",
        defaultLabel = "Mute Mic",
        defaultOn = true,
        category = TileCategory.CONNECTIVITY,
        supportsLongPress = true,
    ),
    ;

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
