package fi.voima.thor.power.facade

import fi.voima.thor.core.DeviceProfile
import fi.voima.thor.core.Feature
import fi.voima.thor.core.ThorModel
import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.auto.FrameOffer
import fi.voima.thor.power.auto.ResolvedTarget
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.engine.GpuTaker
import fi.voima.thor.power.engine.AutoTier
import fi.voima.thor.power.engine.Desired
import fi.voima.thor.power.engine.Source
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings

/** Why power can't run at all. */
enum class Blocked {
    NOT_THOR,

    /** A Thor Lite, or a Thor with LineageOS: no limit, curve or guard here was measured on one, so its clocks and fan stay the firmware's. */
    LITE,
    STANDALONE,
    SETUP,
}

enum class Grant { USAGE_ACCESS, OVERLAY }

data class Grants(val usageAccess: Boolean = false, val overlay: Boolean = false) {
    fun has(g: Grant) = when (g) {
        Grant.USAGE_ACCESS -> usageAccess
        Grant.OVERLAY -> overlay
    }
}

object PowerGate {
    fun check(model: ThorModel?, standalone: Boolean, setupDone: Boolean): Blocked? = when {
        model == null -> Blocked.NOT_THOR
        !DeviceProfile.of(model).has(Feature.POWER) -> Blocked.LITE
        standalone -> Blocked.STANDALONE
        !setupDone -> Blocked.SETUP
        else -> null
    }
}

/** Power's state snapshot: everything the Power pages, Home, the wizard, the panel and the tile show. */
data class PowerState(
    /** Null when power may run. */
    val blocked: Blocked?,
    /** Every setting, the per-game entries and the saved setups. */
    val settings: PowerSettings,
    val helper: HelperStatus,
    /** What power holds now; null while it doesn't run. */
    val desired: Desired?,
    /** The mode in effect: the game's own when it has one, else the global mode. */
    val modeInEffect: GameMode,
    /** Why: global, a game's own, Stock or asleep. Null while power doesn't run. */
    val source: Source?,
    val game: String?,
    val screenHz: Int?,
    val offers: List<FrameOffer>,
    /** The frame target running: the session's, else what the global (or game's) share resolves to now. */
    val frameTarget: ResolvedTarget,
    val auto: AutoStatus?,
    val tables: Tables?,
    val fanPercent: Int?,
    val grants: Grants,
    val problem: String?,
    /** The curve the Auto fan profile runs now; null while Auto isn't driving the fan. */
    val autoFan: AutoTier? = null,
    /** How another app controls the GPU, while power leaves it alone; null when power has it. */
    val gpuTaker: GpuTaker? = null,
) {
    val helperUp: Boolean get() = helper is HelperStatus.Up
    val managing: Boolean get() = blocked == null && settings.manage

    /** The fan mode in effect: the game's own when it has one, else the global one. Null while the vendor runs the fan. */
    val fanInEffect: FanMode?
        get() = if (managing) game?.takeIf { settings.perGame }?.let { settings.games[it]?.fan } ?: settings.fanMode else null
}
