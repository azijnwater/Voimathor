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

/** One change the overlay windows make, applied through the facade's setters. */
sealed interface PowerWrite {
    data class Mode(val mode: PowerMode) : PowerWrite
    data class Share(val share: FrameShare) : PowerWrite
    data class SetPriority(val priority: Priority) : PowerWrite
    data class Park(val on: Boolean) : PowerWrite
    data class Fan(val mode: FanMode) : PowerWrite
    data class FanSpeed(val percent: Int, val save: Boolean) : PowerWrite
    data class Overlay(val on: Boolean) : PowerWrite
    data class Game(val settings: GameSettings, val save: Boolean = true) : PowerWrite
    data class Position(val position: OverlayPosition) : PowerWrite
}

fun interface PowerWrites {
    fun apply(write: PowerWrite)
}

enum class QuickRowId { MODE, TARGET, PRIORITY, PARK, FAN, OVERLAY }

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
 * What a choice during a game does: while Per-game settings are on it is saved for that game and the general settings stay
 * as they are, so leaving the game brings them back. The quick menu, and the panel's mode, fan and frame target tiles, all
 * go by this. The first choice of each list, "Use global", always shows in a game and takes the game's own choice away.
 * Without a game ([game] null) or with Per-game settings off, the general settings show and change.
 */
object QuickMenu {
    private val MODES = PowerMode.entries
    private val FANS = FanMode.PROFILES

    /** [game]'s own entry, while Per-game settings are on: off, the globals are in effect. */
    fun own(s: PowerSettings, game: String?): GameSettings? = if (s.perGame && game != null) s.games[game] else null

    /** Writes what [change] makes of [game]'s entry. */
    private fun gameWrites(s: PowerSettings, game: String, save: Boolean = true, change: GameSettings.() -> GameSettings): List<PowerWrite> =
        listOf(PowerWrite.Game((s.games[game] ?: GameSettings(game)).change(), save))

    /** The mode in effect for [game] (null: none in front): its [own] when it has one, else the global. */
    fun scopedMode(s: PowerSettings, game: String?): GameMode = own(s, game)?.mode ?: GameMode.Of(s.mode)

    /** The frame target for [game], by the same rule as [scopedMode]. */
    fun scopedShare(s: PowerSettings, game: String?): FrameShare = own(s, game)?.share ?: s.frameShare

    /** The fan mode for [game]. Null: the vendor's. */
    fun scopedFan(s: PowerSettings, game: String?): FanMode? = own(s, game)?.fan ?: s.fanMode

    /** The one steady speed that Custom runs at for [game], or null when it runs the curve. */
    fun scopedFanSpeed(s: PowerSettings, game: String?): Int? = own(s, game)?.fanSpeed ?: s.fanSlider.takeIf { s.fanSliderOn }

    /** Sets [mode] for [game] when Per-game settings are on, or with null has it follow the global mode again. Otherwise sets the global mode. */
    fun modeWrites(s: PowerSettings, game: String?, mode: PowerMode?): List<PowerWrite> = when {
        game != null && s.perGame -> gameWrites(s, game) { copy(mode = mode?.let { GameMode.Of(it) }) }
        else -> listOfNotNull(mode?.let { PowerWrite.Mode(it) })
    }

    /** Sets the frame target, as [modeWrites]. */
    fun shareWrites(s: PowerSettings, game: String?, share: FrameShare?): List<PowerWrite> = when {
        game != null && s.perGame -> gameWrites(s, game) { copy(share = share) }
        else -> listOfNotNull(share?.let { PowerWrite.Share(it) })
    }

    /** Sets the fan mode, as [modeWrites]. */
    fun fanWrites(s: PowerSettings, game: String?, fan: FanMode?): List<PowerWrite> = when {
        game != null && s.perGame -> gameWrites(s, game) { copy(fan = fan, fanSpeed = null) }
        else -> listOfNotNull(fan?.let { PowerWrite.Fan(it) })
    }

    /** One steady fan speed, from the panel's slider. A drag's steps don't [save]. */
    fun fanSpeedWrites(s: PowerSettings, game: String?, percent: Int, save: Boolean = true): List<PowerWrite> = when {
        game != null && s.perGame -> gameWrites(s, game, save) { copy(fan = FanMode.CUSTOM, fanSpeed = percent) }
        else -> listOf(PowerWrite.FanSpeed(percent, save))
    }

    /** The overlay for [game]. A game that has no choice of its own for it follows the general one, here and with the panel's tile. */
    fun scopedOverlay(s: PowerSettings, game: String?): Boolean = own(s, game)?.overlay ?: s.overlay

    /** The panel's overlay tile: the general overlay, or the game's own when it has one, as the other would change nothing there. */
    fun overlayTileWrites(s: PowerSettings, game: String?, on: Boolean): List<PowerWrite> =
        if (game != null && own(s, game)?.overlay != null) gameWrites(s, game) { copy(overlay = on) } else listOf(PowerWrite.Overlay(on))

    /** "Use global (Balanced)", for a choice that follows the general setting. */
    fun useGlobal(general: String): String = str(R.string.use_global_x, general)

    /** The name of the general fan mode, the vendor's included. */
    fun globalFanName(s: PowerSettings): String = s.fanMode?.let(Banner::fanName) ?: str(R.string.thors_own)

    /** A row of [values], with following the general setting, named [general], as its first choice. */
    private fun <T : Any> row(
        id: QuickRowId, label: String, general: String, values: List<T>, own: T?, name: (T) -> String, writes: (T?) -> List<PowerWrite>,
    ) = QuickRow(
        id, label,
        listOf(QuickChoice(useGlobal(general), writes(null))) + values.map { QuickChoice(name(it), writes(it)) },
        if (own == null) 0 else (values.indexOf(own) + 1).takeIf { it > 0 },
    )

    /** A row of general [values] when Per-game settings are off. */
    private fun <T : Any> globalRow(
        id: QuickRowId, label: String, values: List<T>, current: T?, name: (T) -> String, writes: (T) -> List<PowerWrite>,
    ) = QuickRow(
        id, label,
        values.map { QuickChoice(name(it), writes(it)) },
        current?.let { values.indexOf(it).takeIf { i -> i >= 0 } },
    )

    private fun modeChoices(s: PowerSettings, current: GameMode?): List<PowerMode> {
        val showCustom = s.hasCustomPower || current == GameMode.Of(PowerMode.CUSTOM) || current is GameMode.Setup
        return MODES.filter { showCustom || it != PowerMode.CUSTOM }
    }

    private fun fanChoices(s: PowerSettings, current: FanMode?): List<FanMode> {
        val base = FanMode.PANEL_MENU.filter { mode ->
            when (mode) {
                FanMode.CUSTOM -> s.hasCustomFan || current == FanMode.CUSTOM
                FanMode.STOCK -> s.showThorsOwnFan || current == FanMode.STOCK
                else -> true
            }
        }
        return base + listOfNotNull(current?.takeIf { it !in base })
    }

    fun rows(s: PowerSettings, game: String, screenHz: Int?): List<QuickRow> {
        if (!s.perGame) return globalRows(s, screenHz)
        val own = own(s, game)
        fun write(change: GameSettings.() -> GameSettings) = gameWrites(s, game, change = change)

        val mode = row(
            QuickRowId.MODE, str(R.string.mode), Banner.modeName(s.mode),
            modeChoices(s, own?.mode).map { GameMode.Of(it) } + listOfNotNull(own?.mode as? GameMode.Setup) + GameMode.Stock,
            own?.mode, { modeLabel(it, s) }, { write { copy(mode = it) } },
        )
        val fan = row(
            QuickRowId.FAN, str(R.string.fan), globalFanName(s),
            fanChoices(s, own?.fan),
            own?.fan, Banner::fanName, { fanWrites(s, game, it) },
        )
        val overlay = row(
            QuickRowId.OVERLAY, str(R.string.overlay), shown(s.overlay), listOf(false, true), own?.overlay, ::shown, { write { copy(overlay = it) } },
        )
        if (scopedMode(s, game) != GameMode.Of(PowerMode.AUTO)) return listOf(mode, fan, overlay)

        val offers = FrameTarget.offered(screenHz ?: FrameTarget.FALLBACK_FPS).reversed()
        val target = row(
            QuickRowId.TARGET, str(R.string.target_fps), FrameTarget.resolve(s.frameShare, screenHz).label, offers.map { it.share },
            own?.share?.let { FrameTarget.resolve(it, screenHz).running }, FrameTarget::name, { shareWrites(s, game, it) },
        )
        val priority = row(
            QuickRowId.PRIORITY, str(R.string.priority), priorityName(s.priority), Priority.entries, own?.priority, ::priorityName, { write { copy(priority = it) } },
        )
        val park = row(
            QuickRowId.PARK, str(R.string.park_big_cores), onOff(s.park), listOf(true, false), own?.park, ::onOff, { write { copy(park = it) } },
        )
        return listOf(mode, target, priority, park, fan, overlay)
    }

    private fun globalRows(s: PowerSettings, screenHz: Int?): List<QuickRow> {
        val mode = globalRow(QuickRowId.MODE, str(R.string.mode), modeChoices(s, GameMode.Of(s.mode)), s.mode, Banner::modeName) { listOf(PowerWrite.Mode(it)) }
        val fan = globalRow(
            QuickRowId.FAN, str(R.string.fan), fanChoices(s, s.fanMode ?: FanMode.STOCK.takeIf { s.showThorsOwnFan }),
            s.fanMode ?: FanMode.STOCK.takeIf { s.showThorsOwnFan }, Banner::fanName, { listOf(PowerWrite.Fan(it)) },
        )
        val overlay = globalRow(QuickRowId.OVERLAY, str(R.string.overlay), listOf(false, true), s.overlay, ::shown) { listOf(PowerWrite.Overlay(it)) }
        if (s.mode != PowerMode.AUTO) return listOf(mode, fan, overlay)

        val offers = FrameTarget.offered(screenHz ?: FrameTarget.FALLBACK_FPS).reversed()
        val target = globalRow(
            QuickRowId.TARGET, str(R.string.target_fps), offers.map { it.share },
            FrameTarget.resolve(s.frameShare, screenHz).running, FrameTarget::name, { listOf(PowerWrite.Share(it)) },
        )
        val priority = globalRow(
            QuickRowId.PRIORITY, str(R.string.priority), Priority.entries, s.priority, ::priorityName, { listOf(PowerWrite.SetPriority(it)) },
        )
        val park = globalRow(
            QuickRowId.PARK, str(R.string.park_big_cores), listOf(true, false), s.park, ::onOff, { listOf(PowerWrite.Park(it)) },
        )
        return listOf(mode, target, priority, park, fan, overlay)
    }

    private fun shown(on: Boolean) = if (on) str(R.string.show) else str(R.string.hide)
    private fun onOff(on: Boolean) = if (on) str(R.string.on) else str(R.string.off)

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
