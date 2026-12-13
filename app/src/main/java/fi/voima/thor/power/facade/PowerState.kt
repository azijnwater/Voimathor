package fi.voima.thor.power.facade

import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.auto.FrameOffer
import fi.voima.thor.power.auto.ResolvedTarget
import fi.voima.thor.power.engine.Desired
import fi.voima.thor.power.engine.Source
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings

/** Why power can't run at all. */
enum class Blocked { NOT_THOR, STANDALONE, SETUP }

enum class Grant { USAGE_ACCESS, OVERLAY }

data class Grants(val usageAccess: Boolean = false, val overlay: Boolean = false) {
    fun has(g: Grant) = when (g) {
        Grant.USAGE_ACCESS -> usageAccess
        Grant.OVERLAY -> overlay
    }
}

object PowerGate {
    const val MODEL_PREFIX = "AYN Thor"
    const val SOC = "QCS8550"

    fun isThor(model: String?, soc: String?): Boolean = model?.startsWith(MODEL_PREFIX) == true && soc == SOC

    fun check(thor: Boolean, standalone: Boolean, setupDone: Boolean): Blocked? = when {
        !thor -> Blocked.NOT_THOR
        standalone -> Blocked.STANDALONE
        !setupDone -> Blocked.SETUP
        else -> null
    }
}

/** Section 17's state snapshot: everything the Power pages, Home, the wizard, the panel and the tile show. */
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
) {
    val helperUp: Boolean get() = helper is HelperStatus.Up
    val managing: Boolean get() = blocked == null && settings.manage
}
