package fi.voima.thor.power.games

import fi.voima.thor.R
import fi.voima.thor.core.settings.ButtonLook
import fi.voima.thor.core.str
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings

/** The banner shown when a game's own settings come or go: what it says, and whether a game change shows one. */
object Banner {
    const val SHOW_MS = 2_500L

    /**
     * The banner for the game in front changing from [before] to [after], or null for none. A game with its own
     * settings coming to the front names itself and what applies; leaving one says what applies again.
     */
    fun text(before: String?, after: String?, s: PowerSettings, screenHz: Int?, name: (String) -> String): String? {
        if (!s.perGame || !s.banner || before == after) return null
        val own = after?.let { s.games[it] }
        if (own != null) return gameLine(own, s, screenHz, name(own.pkg))
        if (before == null || s.games[before] == null) return null
        return str(R.string.back_to_x, modeText(GameMode.Of(s.mode), s.frameShare, s, screenHz))
    }

    private fun gameLine(g: GameSettings, s: PowerSettings, screenHz: Int?, name: String): String = buildList {
        add(name)
        add(modeText(g.mode ?: GameMode.Of(s.mode), g.share ?: s.frameShare, s, screenHz))
        g.fan?.let { add(str(R.string.fan_x, fanName(it))) }
        g.buttons?.let { add(str(R.string.x_buttons, buttonsName(it))) }
    }.joinToString(" · ")

    fun modeText(mode: GameMode, share: FrameShare, s: PowerSettings, screenHz: Int?): String = when (mode) {
        GameMode.Stock -> str(R.string.stock)
        is GameMode.Setup -> s.setups.firstOrNull { it.id == mode.id }?.name ?: modeName(PowerMode.CUSTOM)
        is GameMode.Of ->
            if (mode.mode == PowerMode.AUTO) {
                val t = FrameTarget.resolve(share, screenHz)
                str(R.string.auto_x, t.label)
            } else {
                modeName(mode.mode)
            }
    }

    fun modeName(mode: PowerMode): String = when (mode) {
        PowerMode.AUTO -> str(R.string.auto)
        PowerMode.MAX -> str(R.string.max)
        PowerMode.BALANCED -> str(R.string.balanced)
        PowerMode.BATTERY_SAVER -> str(R.string.battery_saver)
        PowerMode.UNDERCLOCK_SMALL -> str(R.string.small_underclock)
        PowerMode.UNDERCLOCK_MEDIUM -> str(R.string.medium_underclock)
        PowerMode.UNDERCLOCK_LARGE -> str(R.string.large_underclock)
        PowerMode.CUSTOM -> str(R.string.custom)
    }

    fun shareName(share: FrameShare): String = FrameTarget.name(share)

    fun buttonsName(style: ControllerStyle): String = when (style) {
        ControllerStyle.XBOX -> ButtonLook.XBOX.label
        ControllerStyle.ODIN -> ButtonLook.NINTENDO.label
        ControllerStyle.DISABLED -> str(R.string.off)
    }

    fun fanName(mode: FanMode): String = when (mode) {
        FanMode.OFF -> str(R.string.off)
        FanMode.AUTO -> str(R.string.auto)
        FanMode.PERFORMANCE -> str(R.string.performance)
        FanMode.BALANCED -> str(R.string.balanced)
        FanMode.QUIET -> str(R.string.quiet)
        FanMode.CUSTOM -> str(R.string.custom)
        FanMode.STOCK -> str(R.string.thors_own)
    }
}
