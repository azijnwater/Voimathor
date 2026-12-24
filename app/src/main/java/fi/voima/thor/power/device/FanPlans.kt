package fi.voima.thor.power.device

/**
 * Fan modes. The stored integers are the shipped `fan_mode` values, so old prefs and panel ids migrate losslessly:
 * `SILENT (1)` is [QUIET], `SMART (4)` is [AUTO], `SPORT (5)` is [PERFORMANCE], `CUSTOM (6)` stays [CUSTOM].
 * [BALANCED] (8) is new. [STOCK] (7) and [OFF] (0) hand the fan to the Thor's vendor service.
 */
enum class FanMode(val value: Int) {
    OFF(0),
    QUIET(1),
    AUTO(4),
    PERFORMANCE(5),
    CUSTOM(6),
    STOCK(7),
    BALANCED(8);

    /** True when Voima drives PWM duty directly through FanDriver + FanKeeper: every mode but Thor stock. */
    val voimaDriven: Boolean get() = this != STOCK

    companion object {
        /** The owner's profile order, everywhere a fan profile is picked. */
        val PROFILES: List<FanMode> = listOf(AUTO, QUIET, BALANCED, PERFORMANCE, CUSTOM)

        /** Everything the panel's Fan menu can offer, in its order. It starts with [PROFILES]. */
        val PANEL_MENU: List<FanMode> = PROFILES + STOCK + OFF

        fun of(value: Int): FanMode? = entries.firstOrNull { it.value == value }

        /** Parses current and legacy enum names from JSON (e.g. per-game settings). */
        fun fromName(name: String): FanMode? = when (name) {
            "SILENT" -> QUIET
            "SMART" -> AUTO
            "SPORT" -> PERFORMANCE
            "LONGEVITY" -> BALANCED
            else -> entries.firstOrNull { it.name == name }
        }
    }
}

/** The settings and node writes that put the fan in each mode. */
object FanPlans {
    const val KEY_MODE = "fan_mode"
    const val KEY_QUICK_SET = "is_quick_set_performance_and_fan_enable"
    const val KEY_SPEED = "fan_speed"
    const val CUSTOM_ENTRY_PERCENT = 20

    /** Raw vendor `Settings.System fan_mode` values on the AYN Thor. */
    const val VENDOR_OFF = 0
    const val VENDOR_SILENT = 1
    const val VENDOR_SMART = 4
    const val VENDOR_SPORT = 5
    const val VENDOR_CUSTOM = 6

    /**
     * Sets a vendor-driven mode by raw vendor integer (`0` Off, `1` Silent, `4` Smart, `5` Sport).
     * The vendor ignores a write of the mode it already has, so a different mode goes first:
     * Silent before Smart (a quiet dip), Smart before anything else.
     */
    fun vendorRaw(vendorValue: Int): List<Step> {
        require(vendorValue != VENDOR_CUSTOM) { "Passthrough is entered with enterCustom" }
        val bounce = if (vendorValue == VENDOR_SMART) VENDOR_SILENT else VENDOR_SMART
        return listOf(
            settingsPut(KEY_MODE, bounce.toString()),
            settingsPut(KEY_MODE, vendorValue.toString()),
            settingsPut(KEY_QUICK_SET, "1"),
            Step.ExpectOutput("settings get system $KEY_MODE", vendorValue.toString()),
        )
    }

    /** Back to AYN's own mode from before: Smart when that is unknown or was passthrough, which needs someone to drive it. */
    fun handBack(before: Int?): List<Step> = vendorRaw(before?.takeIf { it != VENDOR_CUSTOM } ?: VENDOR_SMART)

    /**
     * Manual passthrough at [entryDuty] in one command, so the fan doesn't jump before the keeper ramps it. The vendor
     * applies its own `fan_speed` when passthrough starts, so that is set to the same duty first.
     */
    fun enterCustom(entryDuty: Int): List<Step> = listOf(
        Step.Shell(
            "settings put system $KEY_SPEED $entryDuty; settings put system $KEY_MODE $VENDOR_CUSTOM; " +
                "echo $entryDuty > ${FanNodes.DUTY}",
        ),
        Step.ExpectOutput("settings get system $KEY_MODE", VENDOR_CUSTOM.toString()),
    )

    /** Where Custom starts: the duty running now (from the vendor's own mode), never under the 20 % floor. */
    fun entryDuty(current: Int?, period: Int): Int {
        val floor = FanNodes.duty(CUSTOM_ENTRY_PERCENT, period)
        return (current ?: floor).coerceIn(floor, period)
    }

    /** One step of the screen-off spin-down ramp: keeps [FanNodes.STATE] on against the vendor's ~0.6 s switch-off. */
    fun rampStep(duty: Int): List<Step> = listOf(
        Step.Write(FanNodes.STATE, "1"),
        Step.Write(FanNodes.DUTY, duty.toString()),
    )

    /** Run only when the screen is still off and [FanNodes.STATE] reads `1`: duty 0, then power off, then check. */
    fun switchOff(): List<Step> = listOf(
        Step.Write(FanNodes.DUTY, "0"),
        Step.Write(FanNodes.STATE, "0"),
        Step.ExpectFile(FanNodes.STATE, "0"),
    )
}
