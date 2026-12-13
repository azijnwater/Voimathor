package fi.voima.thor.power.engine

import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.ModeCaps
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings

/** What Auto wants for the game in front during its session (unit 4 produces this). */
data class AutoOutput(val pkg: String, val gpuLevel: Int, val parkBig: Boolean, val frameFps: Int?)

/** Everything the desired state depends on. */
data class PowerInputs(
    val settings: PowerSettings,
    /** Manage power on, setup finished, no other power app, running on a Thor. */
    val run: Boolean,
    /** The game in front on the top screen, or null. */
    val game: String? = null,
    /** Auto's outputs for the current session; null when no session runs. */
    val auto: AutoOutput? = null,
    /** The sleep hook fired with "Lower clocks while asleep" on, and no real wake since. */
    val asleep: Boolean = false,
)

sealed interface Tuning {
    /** The Thor's own state for CPU, GPU and cores (hand-back). */
    data object Stock : Tuning

    data class Tuned(
        val cpuKhz: Map<Int, Int>,
        val governors: Map<Int, String>,
        val gpuLevel: Int?,
        val offline: Set<Int> = emptySet(),
    ) : Tuning
}

sealed interface FanWant {
    /** Power never writes `fan_mode`. */
    data object Unmanaged : FanWant

    /** A vendor-driven mode, Off included. */
    data class Vendor(val mode: FanMode) : FanWant

    /** Power drives the duty: by the curve plus [shift], or holding [holdC] when set. */
    data class Custom(val curve: List<FanPoint>, val shift: Int, val holdC: Int?) : FanWant
}

/** Why the tuning in effect is what it is. */
enum class Source { GLOBAL, GAME, STOCK, ASLEEP }

data class Desired(
    val tuning: Tuning,
    val frameCaps: Map<String, Int>,
    val fan: FanWant,
    val source: Source,
)

/** Section 5 and 9: the state power should hold for [inputs]. Null when power shouldn't run at all. */
fun desire(inputs: PowerInputs, tables: Tables): Desired? {
    if (!inputs.run) return null
    val s = inputs.settings
    val game = inputs.game?.takeIf { s.perGame }?.let { s.games[it] }
    val mode = game?.mode ?: GameMode.Of(s.mode)
    val auto = inputs.auto?.takeIf { it.pkg == inputs.game && mode == GameMode.Of(PowerMode.AUTO) }

    val own = if (game?.mode != null) Source.GAME else Source.GLOBAL
    val (tuning, source) = when {
        inputs.asleep -> tuned(tables, PowerMode.BATTERY_SAVER, s) to Source.ASLEEP
        mode == GameMode.Stock -> Tuning.Stock to Source.STOCK
        mode is GameMode.Setup -> tuned(tables, PowerMode.CUSTOM, s, setupLimits(s, mode.id)) to own
        auto != null -> tuned(tables, PowerMode.AUTO, s).copy(
            gpuLevel = tables.gpu?.let { auto.gpuLevel.coerceIn(0, it.slowest) },
            offline = if (auto.parkBig) setOf(ThorLayout.BIG_CPU) else emptySet(),
        ) to own
        else -> tuned(tables, (mode as GameMode.Of).mode, s, globalLimits(s)) to own
    }
    val frameCaps = if (auto?.frameFps != null && !inputs.asleep) mapOf(auto.pkg to auto.frameFps) else emptyMap()
    return Desired(tuning, frameCaps, fan(game?.fan ?: s.fanMode, s), source)
}

private fun setupLimits(s: PowerSettings, id: String): Limits = s.setups.firstOrNull { it.id == id }?.limits ?: s.customLimits

private fun globalLimits(s: PowerSettings): Limits = s.selectedSetup?.let { setupLimits(s, it) } ?: s.customLimits

private fun tuned(tables: Tables, mode: PowerMode, s: PowerSettings, limits: Limits = Limits()): Tuning.Tuned {
    val caps = ModeCaps.of(mode, tables.policies, tables.gpu, limits)
    return Tuning.Tuned(caps.cpuKhz, PowerPlans.governors(mode, tables.policies, s.customGovernor), caps.gpuLevel)
}

private fun fan(mode: FanMode?, s: PowerSettings): FanWant = when (mode) {
    null -> FanWant.Unmanaged
    FanMode.CUSTOM -> when {
        s.fanSliderOn -> FanWant.Custom(listOf(FanPoint(30, s.fanSlider), FanPoint(95, s.fanSlider)), 0, null)
        s.fanStyle == FanStyle.HOLD -> FanWant.Custom(s.fanCurve, 0, s.holdTempC)
        else -> FanWant.Custom(s.fanCurve, s.fanShift, null)
    }
    else -> FanWant.Vendor(mode)
}
