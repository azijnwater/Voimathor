package fi.voima.thor.power.games

import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings

/** Section 9's banner when settings switch: what it says, and whether a game change shows one. */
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
        return "Back to " + modeText(GameMode.Of(s.mode), s.frameShare, s, screenHz)
    }

    private fun gameLine(g: GameSettings, s: PowerSettings, screenHz: Int?, name: String): String = buildList {
        add(name)
        add(modeText(g.mode ?: GameMode.Of(s.mode), g.share ?: s.frameShare, s, screenHz))
        g.fan?.let { add("Fan " + fanName(it)) }
    }.joinToString(" · ")

    fun modeText(mode: GameMode, share: FrameShare, s: PowerSettings, screenHz: Int?): String = when (mode) {
        GameMode.Stock -> "Stock"
        is GameMode.Setup -> s.setups.firstOrNull { it.id == mode.id }?.name ?: modeName(PowerMode.CUSTOM)
        is GameMode.Of ->
            if (mode.mode == PowerMode.AUTO) {
                val t = FrameTarget.resolve(share, screenHz)
                "Auto ${shareName(t.running)} (${t.fps})"
            } else {
                modeName(mode.mode)
            }
    }

    fun modeName(mode: PowerMode): String = when (mode) {
        PowerMode.AUTO -> "Auto"
        PowerMode.MAX -> "Max"
        PowerMode.BALANCED -> "Balanced"
        PowerMode.BATTERY_SAVER -> "Battery saver"
        PowerMode.CUSTOM -> "Custom"
    }

    fun shareName(share: FrameShare): String = when (share) {
        FrameShare.MATCH -> "Match"
        FrameShare.HALF -> "Half"
        FrameShare.THIRD -> "Third"
        FrameShare.QUARTER -> "Quarter"
    }

    fun fanName(mode: FanMode): String = when (mode) {
        FanMode.OFF -> "Off"
        FanMode.AUTO -> "Auto"
        FanMode.PERFORMANCE -> "Performance"
        FanMode.BALANCED -> "Balanced"
        FanMode.QUIET -> "Quiet"
        FanMode.CUSTOM -> "Custom"
        FanMode.STOCK -> "Thor stock"
    }
}
