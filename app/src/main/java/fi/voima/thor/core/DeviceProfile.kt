package fi.voima.thor.core

import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelTile

/** The parts of Voimathor a device can have. A part that isn't in [DeviceProfile.features] never starts and has no page. */
enum class Feature { POWER, SLEEP, LIGHTS, REPLAY, CAPTURE, SOUND, RECENTS, SHORTCUTS, KEYBOARD, MAKER_BUTTON, STOCK_TAKEOVER, REFRESH_RATE }

/**
 * What Voimathor may do to the hardware. [closed] is neither read nor written, [readOnly] never written. Both are
 * pieces of a path, a settings key or a property, looked for in every path and root command ([HardwareGate]).
 */
data class HardwareRules(val closed: Set<String> = emptySet(), val readOnly: Set<String> = emptySet()) {
    val open: Boolean get() = closed.isEmpty() && readOnly.isEmpty()

    companion object {
        /** Clocks and cores, also through the maker's own switch. */
        val POWER = setOf(
            "/sys/devices/system/cpu", "/cpufreq", "/kgsl", "/devfreq", "/sys/kernel/gpu", "/sys/module/msm_performance",
            "/proc/sys/walt", "performance_mode",
        )
        val FAN_NODES = setOf("gpio5_pwm2")
        val FAN = FAN_NODES + setOf("fan_mode", "fan_speed", "/cooling_device")
        val CHARGING = setOf(
            "qcom-battery", "/power_supply", "charging_separation", "charge_limit", "charging_limit", "limit_capacity_charge",
        )
        val BACKLIGHT_POWER = setOf("bl_power", "/backlight/")
        val LIGHTS = setOf("/leds/", "sn3112", "joystick_light", "/dev/i2c")

        /** For a device nobody measured: no service of the firmware is stopped, and no driver file is written at all, whatever its name. */
        val NOTHING = HardwareRules(
            closed = FAN_NODES,
            readOnly = POWER + FAN + CHARGING + BACKLIGHT_POWER + LIGHTS + setOf("/sys/", "/proc/sys", "/dev/block", "ctl.stop", "ctl.start"),
        )
    }
}

/** Everything that differs between the devices Voimathor runs on. [THOR] holds the values measured on a QCS8550 Thor. */
data class DeviceProfile(
    val bottomDisplay: Int,
    /** SurfaceFlinger's ports, the way to a screen when Android doesn't give its physical id. */
    val topPort: Int,
    val bottomPort: Int,
    /** The bottom screen in landscape, until Android says its size. */
    val bottomWidth: Int,
    val bottomHeight: Int,
    /** The maker's own bottom panel. */
    val stockAssistant: String,
    val mappingPackage: String,
    /** The maker's apps that are never closed. */
    val makerPackages: Set<String>,
    /** The CPU's thermal zone, or null to look it up by [cpuZoneType]. */
    val cpuZone: String?,
    /** The type the CPU's zone has. Null takes the first CPU zone there is. */
    val cpuZoneType: String?,
    /** The lid's input device by name. Without it the one with SW_LID is used. */
    val lidSwitch: String,
    val hasFanReading: Boolean,
    /** Root has to say it is root before it gets anything else ([fi.voima.thor.core.root.ProbedTransport]). */
    val proveRoot: Boolean,
    val features: Set<Feature>,
    val hardware: HardwareRules,
    /** The maker's `Settings.System` keys that may be written; null leaves that to [VendorFirmware]'s check of each. */
    val vendorKeys: Set<String>? = null,
    /** The panel's tiles; null offers every one the firmware has. */
    val tiles: Set<PanelTile>? = null,
    /** The panel's parts that would show nothing here, or change what is left to the maker. */
    val missingParts: Set<PanelPart> = emptySet(),
    /** Tiles and shortcuts that can't work here. */
    val missingTiles: Set<PanelTile> = emptySet(),
    val missingActions: Set<ShortcutAction> = emptySet(),
) {
    fun has(feature: Feature) = feature in features

    companion object {
        val THOR = DeviceProfile(
            bottomDisplay = 4,
            topPort = 131,
            bottomPort = 132,
            bottomWidth = 1240,
            bottomHeight = 1080,
            stockAssistant = "com.odin.dualscreen.assistant",
            mappingPackage = "com.odin.mapping",
            makerPackages = setOf("com.odin.dualscreen.assistant", "com.odin.gameassistant", "com.odin.mapping", "com.odin.settings"),
            cpuZone = "/sys/devices/virtual/thermal/thermal_zone48",
            cpuZoneType = null,
            lidSwitch = "hall_switch",
            hasFanReading = true,
            proveRoot = false,
            features = Feature.entries.toSet(),
            hardware = HardwareRules(),
        )

        /**
         * A Thor with LineageOS ([Thor.isLineageThor]), from a player's work. Its bottom screen is display 1. No driver
         * file and none of AYN's keys is written: fan, clocks and lights go through that system's own services.
         */
        val LINEAGE = THOR.copy(
            bottomDisplay = 1,
            cpuZone = null,
            hasFanReading = false,
            proveRoot = true,
            features = setOf(Feature.KEYBOARD, Feature.RECENTS, Feature.CAPTURE, Feature.SOUND, Feature.SHORTCUTS, Feature.REFRESH_RATE),
            hardware = HardwareRules.NOTHING,
            vendorKeys = emptySet(),
            missingParts = setOf(PanelPart.FAN),
            // The touch lock needs the AYN button as its sure way out, and here a root shell listens for it.
            missingTiles = setOf(PanelTile.TOUCH_LOCK, PanelTile.MANAGE_SLEEP, PanelTile.ULTRA_BLACK),
            missingActions = setOf(
                ShortcutAction.SWITCH_CONTROLS, ShortcutAction.ULTRA_BLACK, ShortcutAction.MANAGE_SLEEP,
                ShortcutAction.SAVE_CLIP, ShortcutAction.QUICK_MENU, ShortcutAction.OVERLAY,
            ),
        )

        /** The Lite numbers its zones and ports differently; power, fan and charging stay with AYN's firmware. */
        val LITE = THOR.copy(
            topPort = 129,
            bottomPort = 130,
            cpuZone = null,
            hasFanReading = false,
            proveRoot = true,
            features = THOR.features - Feature.POWER,
            hardware = HardwareRules(
                closed = HardwareRules.FAN_NODES,
                readOnly = HardwareRules.POWER + HardwareRules.FAN + HardwareRules.CHARGING,
            ),
        )

        /**
         * Retroid Pocket Duo, from a player's device reports. Panel, button, shortcuts, recents/swap, screenshots,
         * keyboard, sound, refresh rate, gyro aiming and opt-in lid sleep run. Power, fan, charging, backlight power,
         * stick lights, Instant Replay (Android 16) and stock takeover stay closed: Retroid's own panel is never
         * stopped, frozen or restarted.
         */
        val DUO = DeviceProfile(
            bottomDisplay = 2,
            topPort = 146,
            bottomPort = 147,
            bottomWidth = 1280,
            bottomHeight = 960,
            stockAssistant = "com.retroidpocket.dualscreen.assistant",
            mappingPackage = "com.rp.mapping",
            makerPackages = setOf(
                "com.retroidpocket.dualscreen.assistant", "com.retroidpocket.gamelauncher",
                "com.rp.gameassistant", "com.rp.mapping", "com.rp.settings",
            ),
            cpuZone = null,
            cpuZoneType = "cpuss-0",
            lidSwitch = "hall_switch",
            hasFanReading = false,
            proveRoot = true,
            features = setOf(
                Feature.MAKER_BUTTON, Feature.SHORTCUTS, Feature.RECENTS, Feature.CAPTURE,
                Feature.KEYBOARD, Feature.SOUND, Feature.REFRESH_RATE, Feature.SLEEP,
            ),
            hardware = HardwareRules.NOTHING,
            vendorKeys = setOf("dual_screen_brightness_level", "secondary_screen_volume_level"),
            tiles = setOf(
                PanelTile.WIFI, PanelTile.BLUETOOTH, PanelTile.AIRPLANE_MODE, PanelTile.DO_NOT_DISTURB,
                PanelTile.VIBRATION, PanelTile.NIGHT_LIGHT, PanelTile.MUTE, PanelTile.EXTRA_DIM,
                PanelTile.THEME_MODE, PanelTile.REFRESH_RATE, PanelTile.SCREENSHOT,
                PanelTile.SWAP_SCREENS, PanelTile.MINIMIZE, PanelTile.CLEAR_ALL_TASKS,
                PanelTile.KEYBOARD, PanelTile.SLEEP, PanelTile.MANAGE_SLEEP,
                PanelTile.TAILSCALE, PanelTile.WIRELESS_DEBUGGING,
            ),
            missingParts = setOf(PanelPart.FAN, PanelPart.SCREENS),
        )

        /** Nothing starts on a device there is no build for ([Thor.supported]). Should a writer still be called there, it refuses. */
        val UNKNOWN = THOR.copy(
            cpuZone = null,
            hasFanReading = false,
            proveRoot = true,
            hardware = HardwareRules.NOTHING,
        )

        fun of(model: ThorModel?): DeviceProfile = when (model) {
            ThorModel.THOR -> THOR
            ThorModel.LITE -> LITE
            ThorModel.DUO -> DUO
            null -> UNKNOWN
        }
    }
}

/**
 * The last check before Voimathor changes hardware. The writers ask it themselves, so a page, a tile, a backup or an
 * old setting can't get past it.
 */
object HardwareGate {
    fun mayRead(path: String, rules: HardwareRules = Thor.profile.hardware): Boolean = rules.closed.none { it in path }

    fun mayWrite(path: String, rules: HardwareRules = Thor.profile.hardware): Boolean =
        rules.open || (mayRead(path, rules) && rules.readOnly.none { it in path })

    /** [command] is a shell command or a whole script. */
    fun mayRun(command: String, rules: HardwareRules = Thor.profile.hardware): Boolean = when {
        rules.open -> true
        !mayRead(command, rules) -> false
        else -> rules.readOnly.none { it in command } || !changesSomething(command)
    }

    private fun changesSomething(command: String): Boolean {
        val rest = HARMLESS_REDIRECT.replace(command, " ")
        return '>' in rest || CHANGING.containsMatchIn(rest)
    }

    private val HARMLESS_REDIRECT = Regex("""[0-9&]?>>?\s*(/dev/null\b|&[0-9])""")
    private val CHANGING = Regex(
        """\b(chmod|chown|tee|dd|cp|mv|rm|ln|mount|umount|truncate|setprop|resetprop)\b|\bsed\s+-i|\bsettings\s+(put|delete|reset)\b|\bcontent\s+(insert|update|delete|call)\b""",
    )
}
