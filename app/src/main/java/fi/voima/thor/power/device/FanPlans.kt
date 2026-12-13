package fi.voima.thor.power.device

/** `Settings.System` `fan_mode` values. */
enum class FanMode(val value: Int) {
    OFF(0), SILENT(1), SMART(4), SPORT(5), CUSTOM(6);

    companion object {
        fun of(value: Int): FanMode? = entries.firstOrNull { it.value == value }
    }
}

/** Section 8's fan writes. */
object FanPlans {
    const val KEY_MODE = "fan_mode"
    const val KEY_QUICK_SET = "is_quick_set_performance_and_fan_enable"
    const val KEY_SPEED = "fan_speed"
    const val CUSTOM_ENTRY_PERCENT = 20

    /**
     * Sets a vendor-driven mode. The vendor ignores a write of the mode it already has, so a different mode goes
     * first: Silent before Smart (a quiet dip), Smart before anything else. Then the quick-set flag, then a read-back.
     */
    fun vendorMode(mode: FanMode): List<Step> {
        require(mode != FanMode.CUSTOM) { "Custom is entered with enterCustom" }
        val bounce = if (mode == FanMode.SMART) FanMode.SILENT else FanMode.SMART
        return listOf(
            settingsPut(KEY_MODE, bounce.value.toString()),
            settingsPut(KEY_MODE, mode.value.toString()),
            settingsPut(KEY_QUICK_SET, "1"),
            Step.ExpectOutput("settings get system $KEY_MODE", mode.value.toString()),
        )
    }

    /**
     * Manual passthrough at [entryDuty] in one command, so the fan doesn't jump before the keeper ramps it. The vendor
     * applies its own `fan_speed` when passthrough starts, so that is set to the same duty first.
     */
    fun enterCustom(entryDuty: Int): List<Step> = listOf(
        Step.Shell(
            "settings put system $KEY_SPEED $entryDuty; settings put system $KEY_MODE ${FanMode.CUSTOM.value}; " +
                "echo $entryDuty > ${FanNodes.DUTY}",
        ),
        Step.ExpectOutput("settings get system $KEY_MODE", FanMode.CUSTOM.value.toString()),
    )

    /** Where Custom starts: the duty running now (from the vendor's own mode), never under the 20 % floor. */
    fun entryDuty(current: Int?, period: Int): Int {
        val floor = FanNodes.duty(CUSTOM_ENTRY_PERCENT, period)
        return (current ?: floor).coerceIn(floor, period)
    }

    /** Run only when the screen is still off and [FanNodes.STATE] reads `1`: duty 0, then power off, then check. */
    fun switchOff(): List<Step> = listOf(
        Step.Write(FanNodes.DUTY, "0"),
        Step.Write(FanNodes.STATE, "0"),
        Step.ExpectFile(FanNodes.STATE, "0"),
    )
}
