package fi.voima.thor.power.facade

import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.PowerLab
import fi.voima.thor.power.games.Banner

/** What the debug receiver's `profile` and `power` ops do. */
object PowerDebug {
    /** `profile <AUTO|MAX|BALANCED|SAVER|CUSTOM>`: sets the mode and returns the state line, or why it didn't. */
    fun profile(core: PowerCore, arg: String?): String {
        val mode = when (arg?.trim()?.uppercase()) {
            "AUTO" -> PowerMode.AUTO
            "MAX" -> PowerMode.MAX
            "BALANCED" -> PowerMode.BALANCED
            "SAVER", "BATTERY_SAVER" -> PowerMode.BATTERY_SAVER
            "SMALL", "UNDERCLOCK_SMALL" -> PowerMode.UNDERCLOCK_SMALL
            "MEDIUM", "UNDERCLOCK_MEDIUM" -> PowerMode.UNDERCLOCK_MEDIUM
            "LARGE", "UNDERCLOCK_LARGE" -> PowerMode.UNDERCLOCK_LARGE
            "CUSTOM" -> PowerMode.CUSTOM
            else -> return "profile: expected AUTO, MAX, BALANCED, SAVER, SMALL, MEDIUM, LARGE or CUSTOM, got $arg"
        }
        core.setMode(mode)
        return stateLine(core.state.value)
    }

    /** `fan <QUIET|STOCK|...>`: sets the fan mode; `fan NONE` leaves the fan unmanaged. */
    fun fan(core: PowerCore, arg: String?): String {
        val mode = FanMode.entries.firstOrNull { it.name == arg }
        if (mode == null && arg != "NONE") return "fan: expected NONE or one of ${FanMode.entries}, got $arg"
        core.setFanMode(mode)
        return stateLine(core.state.value)
    }

    /**
     * `lab <seconds> <fan> [cpu0,cpu3,cpu7,gpu in kHz] [governor]`: holds a fan, limits and a [CustomGovernor] for a measurement
     * ([PowerLab]); `-` leaves that part the player's. `FIXED 45` is written `FIXED:45`. `lab off` ends it.
     * Refused while the screen is off.
     */
    fun lab(core: PowerCore, arg: String?): String {
        val words = arg.orEmpty().trim().split(' ').filter { it.isNotEmpty() }
        if (words == listOf("off")) {
            core.lab(null, null, 0)
            return "lab=off ${stateLine(core.state.value)}"
        }
        if (!core.screenOn) return "lab: the screen is off"
        val seconds = words.getOrNull(0)?.toIntOrNull()?.takeIf { it in 1..PowerLab.MAX_S } ?: return "lab: expected 1..${PowerLab.MAX_S} seconds"
        val name = words.getOrNull(1) ?: return "lab: expected a fan"
        val fan = if (name == "-") null else PowerLab.fan(name.replaceFirst("FIXED:", "FIXED "), core.state.value.game != null)
            ?: return "lab: $name can't be read, or is slower than Quiet"
        val khz = words.getOrNull(2)?.takeIf { it != "-" }?.split(',')?.map { it.toIntOrNull() ?: return "lab: expected four clocks in kHz" }
        if (khz != null && khz.size != 4) return "lab: expected four clocks in kHz"
        val governor = words.getOrNull(3)?.takeIf { it != "-" }?.let { g ->
            CustomGovernor.entries.firstOrNull { it.name == g.uppercase() } ?: return "lab: expected a governor of ${CustomGovernor.entries}"
        }
        core.lab(fan, khz?.let { Limits(mapOf(0 to it[0], 3 to it[1], 7 to it[2]), it[3]) }, seconds, governor)
        return "lab=$seconds ${stateLine(core.state.value)}"
    }

    /** `power`: mode, manage, helper up, game in front, target, GPU level, parked, fan mode, duty. `power <on|off>` switches Manage power first. */
    fun power(core: PowerCore, arg: String? = null): String {
        if (arg == "on" || arg == "off") core.setManage(arg == "on")
        return "lab=${core.labOn} ${stateLine(core.state.value)}"
    }

    fun stateLine(st: PowerState): String {
        val s = st.settings
        val a = st.auto
        return listOf(
            "mode=${s.mode}",
            "inEffect=${st.modeInEffect}",
            "manage=${s.manage}",
            "blocked=${st.blocked}",
            "helper=${st.helperUp}",
            "game=${st.game}",
            "target=${Banner.shareName(st.frameTarget.running)}(${st.frameTarget.fps}@${st.frameTarget.screenHz})",
            "gpuLevel=${a?.gpuLevel}",
            "gpuTaker=${st.gpuTaker}",
            "parked=${a?.parked ?: false}",
            "fan=${s.fanMode?.name ?: "UNMANAGED"}",
            "duty=${st.fanPercent?.let { "$it%" }}",
            "problem=${st.problem}",
        ).joinToString(" ")
    }
}
