package fi.voima.thor.core

import android.content.Context
import android.provider.Settings
import fi.voima.thor.lights.LightSettings
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.PowerPlans
import java.io.File

/**
 * Which of AYN's own `Settings.System` switches Voimathor may use on this device. They were read off a QCS8550 Thor.
 * On the Lite a switch counts only when its firmware already holds a value of the same shape, so a key it doesn't
 * know is never created, and the power and fan switches are never used. On the Duo only the keys its profile names count.
 */
class VendorFirmware(
    private val model: ThorModel?,
    private val exists: (String) -> Boolean = { File(it).exists() },
    private val read: (String) -> String?,
) {
    private val lineage = model == ThorModel.THOR && Thor.isLineageThor
    private val profile = if (lineage) DeviceProfile.LINEAGE else DeviceProfile.of(model)

    /** The display driver makes this file, so not every Thor's firmware has it. */
    private val hasUltraBlack by lazy { exists(ThorSystemControls.NODE_ULTRA_BLACK) }

    /** True for every key off the Lite, and for every key that isn't AYN's. */
    fun has(key: String): Boolean = when {
        key !in KEYS -> true
        model != null && !HardwareGate.mayWrite(key, profile.hardware) -> false
        profile.vendorKeys != null -> key in profile.vendorKeys && read(key)?.trim()?.let { sameShape(key, it) } == true
        model != ThorModel.LITE -> true
        key in LEFT_TO_STOCK -> false
        else -> read(key)?.trim()?.let { sameShape(key, it) } == true
    }

    /** `sys.temp.disabled.touch` belongs to AYN's screen modes: used only where those exist, and on LineageOS. */
    fun hasTouchSwitch(): Boolean = lineage || has(ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE)

    fun hasLights(): Boolean = profile.has(Feature.LIGHTS) && LightSettings.SHARED.all(::has)

    fun hasChargingSwitch(): Boolean = has(ThorSystemControls.KEY_IS_CHARGING_SEPARATION)

    /** Whether the panel can offer [tile] here. */
    fun offers(tile: PanelTile): Boolean =
        if (profile.tiles?.contains(tile) == false || tile in profile.missingTiles) false
        else if (lineage && tile in LINEAGE_SERVICES) true
        else if (tile == PanelTile.ULTRA_BLACK) hasUltraBlack else TILE_KEYS[tile]?.all(::has) ?: true

    private fun sameShape(key: String, value: String): Boolean = when (key) {
        LightSettings.KEY_ENABLED -> STICKS.matches(value)
        LightSettings.KEY_COLOR -> COLOURS.matches(value)
        LightSettings.KEY_BRIGHTNESS -> value.toFloatOrNull()?.let { it in 0f..1f } == true
        ThorSystemControls.KEY_IS_CHARGING_SEPARATION -> value == "0" || value == "1"
        else -> value.toIntOrNull() != null
    }

    companion object {
        private val STICKS = Regex("[01],\\s*[01]")
        private val COLOURS = Regex("#[0-9a-fA-F]{8},\\s*#[0-9a-fA-F]{8}")

        /** No Lite has been measured, so its clocks and fan are the firmware's alone. */
        val LEFT_TO_STOCK: Set<String> = setOf(PowerPlans.PERF_MODE, FanPlans.KEY_MODE, FanPlans.KEY_SPEED)

        /** Without AYN's keys, through LineageOS's own services. */
        private val LINEAGE_SERVICES = setOf(PanelTile.PERFORMANCE_MODE, PanelTile.FAN_CONTROL, PanelTile.AMBIENT_LIGHT)

        private val TILE_KEYS: Map<PanelTile, List<String>> = mapOf(
            PanelTile.PERFORMANCE_MODE to listOf(PowerPlans.PERF_MODE),
            PanelTile.FAN_CONTROL to listOf(FanPlans.KEY_MODE),
            PanelTile.FOCUS_LOCK to listOf(
                ThorSystemControls.KEY_SCREEN_FOCUS_LOCK, ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK,
            ),
            PanelTile.TOUCH_LOCK to listOf(ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE),
            PanelTile.CONTROLLER_STYLE to listOf(
                ThorSystemControls.KEY_TEMP_ABXY_LAYOUT_MODE, ThorSystemControls.KEY_FLIP_BUTTON_LAYOUT,
                ThorSystemControls.KEY_NO_CREATE_GAMEPAD_BUTTON_LAYOUT,
            ),
            PanelTile.TRIGGER_MODE to listOf(ThorSystemControls.KEY_TRIGGER_INPUT_MODE),
            PanelTile.CHARGING_SEPARATION to listOf(ThorSystemControls.KEY_IS_CHARGING_SEPARATION),
            // Voimathor's limit works through the charging switch, not through AYN's own 80% one.
            PanelTile.CHARGE_LIMIT_80 to listOf(ThorSystemControls.KEY_IS_CHARGING_SEPARATION),
            PanelTile.AMBIENT_LIGHT to LightSettings.SHARED.toList(),
            PanelTile.FORCE_LANDSCAPE to listOf(ThorSystemControls.KEY_FORCE_LANDSCAPE),
            PanelTile.GAMEPAD_MOUSE_MODE to listOf(ThorSystemControls.KEY_GLOBAL_GAMEPAD_TO_MOUSE_MODE),
            PanelTile.KEY_MAPPER to listOf(ThorSystemControls.KEY_KEY_ADAPTER_ENABLE),
            PanelTile.KEEP_SCREEN_ON to listOf(ThorSystemControls.KEY_KEEP_SCREEN_ON),
            PanelTile.PREVENT_ACCIDENTAL_HOME to listOf(ThorSystemControls.KEY_PREVENT_PRESS_HOME_ACCIDENTALLY),
        )

        /** Every `Settings.System` key of AYN's that Voimathor writes. Android's own keys are not in it. */
        val KEYS: Set<String> = TILE_KEYS.values.flatten().toSet() + LEFT_TO_STOCK + setOf(
            ThorSystemControls.KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL,
            ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL,
            ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT,
            ThorSystemControls.KEY_PERCENT_80_CHARGE_LIMIT,
        )

        fun of(context: Context): VendorFirmware {
            val resolver = context.applicationContext.contentResolver
            return VendorFirmware(Thor.model()) { key -> runCatching { Settings.System.getString(resolver, key) }.getOrNull() }
        }
    }
}
