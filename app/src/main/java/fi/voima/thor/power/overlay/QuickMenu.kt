package fi.voima.thor.power.overlay

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.OverlayPosition
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.power.store.QuickMenuScope

/** One change the overlay windows make, applied through the facade's setters. */
sealed interface PowerWrite {
    data class Scope(val scope: QuickMenuScope) : PowerWrite
    data class Mode(val mode: PowerMode) : PowerWrite
    data class Share(val share: FrameShare) : PowerWrite
    data class SetPriority(val priority: Priority) : PowerWrite
    data class Park(val on: Boolean) : PowerWrite
    data class Fan(val mode: FanMode) : PowerWrite
    data class Overlay(val on: Boolean) : PowerWrite
    data class Game(val settings: GameSettings) : PowerWrite
    data object PerGameOn : PowerWrite
    data class Position(val position: OverlayPosition) : PowerWrite
}

fun interface PowerWrites {
    fun apply(write: PowerWrite)
}

enum class QuickRowId { SCOPE, MODE, TARGET, PRIORITY, PARK, FAN, OVERLAY }

/** One value a row can take and the writes that pick it. */
data class QuickChoice(val label: String, val writes: List<PowerWrite>)

/** A quick-menu row: its choices and the selected one (null when none applies, as an unmanaged fan). */
data class QuickRow(val id: QuickRowId, val label: String, val choices: List<QuickChoice>, val selected: Int?) {
    val value: String get() = selected?.let { choices[it].label } ?: str(R.string.thors_own)

    /** Left/Right: one step, stopping at the ends. From no selection, Right picks the first and Left the last. */
    fun step(delta: Int): Int? {
        if (choices.isEmpty()) return null
        val i = selected ?: return if (delta > 0) 0 else choices.lastIndex
        return (i + delta).coerceIn(0, choices.lastIndex).takeIf { it != i }
    }

    /** A: the next choice, wrapping around. */
    fun cycle(): Int? = if (choices.isEmpty()) null else ((selected ?: -1) + 1) % choices.size
}

/**
 * The quick menu as plain data. In This game scope the power rows (mode, target, priority, park) and the
 * overlay row write the game's own entry, turning per-game settings on when needed; in All games they write the
 * global settings. The fan row always writes the global fan. The bottom-screen panel's mode and frame-target tiles
 * follow the same rule through [scopedMode], [scopedShare], [modeWrites] and [shareWrites].
 */
object QuickMenu {
    private val MODES = listOf(PowerMode.AUTO, PowerMode.MAX, PowerMode.BALANCED, PowerMode.BATTERY_SAVER, PowerMode.CUSTOM)
    private val FANS = FanMode.PROFILES

    /** Whether changes go to [game]'s own entry: This game scope with a game in front. */
    private fun thisGame(s: PowerSettings, game: String?): Boolean = game != null && s.quickMenuScope == QuickMenuScope.THIS_GAME

    /** Writes [entry], turning per-game settings on when needed. */
    private fun gameWrites(s: PowerSettings, entry: GameSettings): List<PowerWrite> =
        listOf(PowerWrite.Game(entry)) + if (s.perGame) emptyList() else listOf(PowerWrite.PerGameOn)

    private fun entry(s: PowerSettings, game: String): GameSettings = s.games[game] ?: GameSettings(game)

    /** The mode shown and changed for [game] (null: none in front): its own in This game scope when it has one, else the global. */
    fun scopedMode(s: PowerSettings, game: String?): GameMode =
        game?.takeIf { thisGame(s, it) }?.let { s.games[it]?.mode } ?: GameMode.Of(s.mode)

    /** The frame target shown and changed for [game], by the same rule as [scopedMode]. */
    fun scopedShare(s: PowerSettings, game: String?): FrameShare =
        game?.takeIf { thisGame(s, it) }?.let { s.games[it]?.share } ?: s.frameShare

    /** Sets [mode] for [game] under the saved scope: its own entry in This game, else the global mode. */
    fun modeWrites(s: PowerSettings, game: String?, mode: PowerMode): List<PowerWrite> =
        if (game != null && thisGame(s, game)) gameWrites(s, entry(s, game).copy(mode = GameMode.Of(mode))) else listOf(PowerWrite.Mode(mode))

    /** Sets [share] for [game] under the saved scope, as [modeWrites]. */
    fun shareWrites(s: PowerSettings, game: String?, share: FrameShare): List<PowerWrite> =
        if (game != null && thisGame(s, game)) gameWrites(s, entry(s, game).copy(share = share)) else listOf(PowerWrite.Share(share))

    fun rows(s: PowerSettings, game: String, screenHz: Int?): List<QuickRow> {
        val thisGame = thisGame(s, game)
        val entry = entry(s, game)
        fun forGame(e: GameSettings) = gameWrites(s, e)

        val scope = QuickRow(
            QuickRowId.SCOPE, str(R.string.changes_apply_to),
            listOf(
                QuickChoice(str(R.string.this_game), listOf(PowerWrite.Scope(QuickMenuScope.THIS_GAME))),
                QuickChoice(str(R.string.all_games), listOf(PowerWrite.Scope(QuickMenuScope.ALL_GAMES))),
            ),
            if (thisGame) 0 else 1,
        )

        val mode = scopedMode(s, game)
        val modeRow: QuickRow
        if (thisGame) {
            val options = MODES.map { GameMode.Of(it) } + listOfNotNull(mode.takeIf { it is GameMode.Setup }) + GameMode.Stock
            modeRow = QuickRow(
                QuickRowId.MODE, str(R.string.mode),
                options.map { QuickChoice(modeLabel(it, s), forGame(entry.copy(mode = it))) },
                options.indexOf(mode),
            )
        } else {
            modeRow = QuickRow(
                QuickRowId.MODE, str(R.string.mode),
                MODES.map { QuickChoice(Banner.modeName(it), modeWrites(s, game, it)) },
                MODES.indexOf(s.mode),
            )
        }

        val fan = QuickRow(
            QuickRowId.FAN, str(R.string.fan),
            FANS.map { QuickChoice(Banner.fanName(it), listOf(PowerWrite.Fan(it))) },
            FANS.indexOf(s.fanMode).takeIf { it >= 0 },
        )

        val overlayOn = if (thisGame) entry.overlay ?: s.overlay else s.overlay
        val overlay = QuickRow(
            QuickRowId.OVERLAY, str(R.string.overlay),
            listOf(true, false).map { on ->
                QuickChoice(if (on) str(R.string.show) else str(R.string.hide), if (thisGame) forGame(entry.copy(overlay = on)) else listOf(PowerWrite.Overlay(on)))
            },
            if (overlayOn) 0 else 1,
        )

        if (mode != GameMode.Of(PowerMode.AUTO)) return listOf(scope, modeRow, fan, overlay)

        val share = scopedShare(s, game)
        val offers = FrameTarget.offered(screenHz ?: FrameTarget.FALLBACK_FPS)
        val running = FrameTarget.resolve(share, screenHz).running
        val target = QuickRow(
            QuickRowId.TARGET, str(R.string.target_fps),
            offers.map { o ->
                QuickChoice(o.label, shareWrites(s, game, o.share))
            },
            offers.indexOfFirst { it.share == running }.takeIf { it >= 0 },
        )

        val priorities = Priority.entries
        val priority = if (thisGame) entry.priority ?: s.priority else s.priority
        val priorityRow = QuickRow(
            QuickRowId.PRIORITY, str(R.string.priority),
            priorities.map { p ->
                QuickChoice(priorityName(p), if (thisGame) forGame(entry.copy(priority = p)) else listOf(PowerWrite.SetPriority(p)))
            },
            priorities.indexOf(priority),
        )

        val park = if (thisGame) entry.park ?: s.park else s.park
        val parkRow = QuickRow(
            QuickRowId.PARK, str(R.string.park_big_cores),
            listOf(true, false).map { on ->
                QuickChoice(if (on) str(R.string.on) else str(R.string.off), if (thisGame) forGame(entry.copy(park = on)) else listOf(PowerWrite.Park(on)))
            },
            if (park) 0 else 1,
        )

        return listOf(scope, modeRow, target, priorityRow, parkRow, fan, overlay)
    }

    private fun modeLabel(m: GameMode, s: PowerSettings): String = when (m) {
        GameMode.Stock -> str(R.string.stock)
        is GameMode.Setup -> s.setups.firstOrNull { it.id == m.id }?.name ?: Banner.modeName(PowerMode.CUSTOM)
        is GameMode.Of -> Banner.modeName(m.mode)
    }

    fun priorityName(p: Priority): String = when (p) {
        Priority.EFFICIENT -> str(R.string.efficient)
        Priority.BALANCED -> str(R.string.balanced)
        Priority.SMOOTH -> str(R.string.smooth)
    }
}
