package fi.voima.thor.power.facade

import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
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
            "CUSTOM" -> PowerMode.CUSTOM
            else -> return "profile: expected AUTO, MAX, BALANCED, SAVER or CUSTOM, got $arg"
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

    /** `power`: mode, manage, helper up, game in front, target, GPU level, parked, fan mode, duty. `power <on|off>` switches Manage power first. */
    fun power(core: PowerCore, arg: String? = null): String {
        if (arg == "on" || arg == "off") core.setManage(arg == "on")
        return stateLine(core.state.value)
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
