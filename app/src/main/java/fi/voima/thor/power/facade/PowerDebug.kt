package fi.voima.thor.power.facade

import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.games.Banner

/** Section 12's debug receiver ops, for the receiver to call at cutover. */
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

    /** `power`: mode, manage, helper up, game in front, target, GPU level, parked, fan mode, duty. */
    fun power(core: PowerCore): String = stateLine(core.state.value)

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
            "parked=${a?.parked ?: false}",
            "fan=${s.fanMode?.name ?: "UNMANAGED"}",
            "duty=${st.fanPercent?.let { "$it%" }}",
            "problem=${st.problem}",
        ).joinToString(" ")
    }
}
