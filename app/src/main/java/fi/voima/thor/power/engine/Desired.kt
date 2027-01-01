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

/** What Auto wants for the game in front during its session ([fi.voima.thor.power.auto.AutoRunner] produces this). */
data class AutoOutput(val pkg: String, val gpuLevel: Int, val parkBig: Boolean, val frameFps: Int?, val holdFloor: Boolean = false, val holdForJumps: Boolean = false)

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
    /** False once Home or Voimathor itself is in front, while [game] stays a little longer. */
    val gameShown: Boolean = true,
)

sealed interface Tuning {
    /** The Thor's own state for CPU, GPU and cores (hand-back). */
    data object Stock : Tuning

    data class Tuned(
        val cpuKhz: Map<Int, Int>,
        val governors: Map<Int, String>,
        val gpuLevel: Int?,
        val offline: Set<Int> = emptySet(),
        /** As [fi.voima.thor.power.device.Caps.gpuHeldAt]. */
        val gpuHeldAt: Int? = null,
    ) : Tuning
}

sealed interface FanWant {
    /** Power never writes `fan_mode`. */
    data object Unmanaged : FanWant

    /** Thor stock: the vendor's own Smart mode ([FanMode.STOCK]). */
    data object Stock : FanWant

    /** Voima drives the PWM duty directly through FanDriver + FanKeeper, fused with [batteryGuard] and [skinGuard]. */
    sealed interface Driven : FanWant {
        val batteryGuard: List<FanPoint>
        val skinGuard: List<FanPoint>
    }

    /** A fixed curve: by [curve] + [shift], or holding [holdC] when set. */
    data class Custom(
        val curve: List<FanPoint>,
        val shift: Int,
        val holdC: Int?,
        override val batteryGuard: List<FanPoint> = emptyList(),
        override val skinGuard: List<FanPoint> = emptyList(),
    ) : Driven

    /** Auto: the driver picks Quiet, Balanced or Performance from the workload ([AutoTierChoice]). */
    data class Auto(
        val gaming: Boolean,
        override val batteryGuard: List<FanPoint> = FanProfiles.BATTERY_GUARD,
        override val skinGuard: List<FanPoint> = FanProfiles.SKIN_GUARD,
    ) : Driven
}

/** Why the tuning in effect is what it is. */
enum class Source { GLOBAL, GAME, STOCK, ASLEEP }

data class Desired(
    val tuning: Tuning,
    val frameCaps: Map<String, Int>,
    val fan: FanWant,
    val source: Source,
    /** The controller layout of the app in front; null when it has none of its own. */
    val buttons: ButtonsWant? = null,
)

/** AYN's Performance mode keeps the GPU at this or above. */
private const val AUTO_FLOOR_KHZ = 550_000

/** And its Standard mode at this or above. */
internal const val AUTO_JUMP_KHZ = 401_000

/** The state power should hold for [inputs]. Null when power shouldn't run at all. */
fun desire(inputs: PowerInputs, tables: Tables): Desired? {
    if (!inputs.run) return null
    val s = inputs.settings
    val game = inputs.game?.takeIf { s.perGame }?.let { s.games[it] }
    val mode = game?.mode ?: GameMode.Of(s.mode)
    val auto = inputs.auto?.takeIf { it.pkg == inputs.game && mode == GameMode.Of(PowerMode.AUTO) }

    val own = if (game?.mode != null) Source.GAME else Source.GLOBAL
    val (awake, awakeSource) = when {
        mode == GameMode.Stock -> Tuning.Stock to Source.STOCK
        mode is GameMode.Setup -> tuned(tables, PowerMode.CUSTOM, s, setupLimits(s, mode.id)) to own
        auto != null -> tuned(tables, PowerMode.AUTO, s).copy(
            gpuLevel = tables.gpu?.let { auto.gpuLevel.coerceIn(0, it.floor) },
            gpuHeldAt = tables.gpu?.let { g ->
                val khz = if (auto.holdFloor) AUTO_FLOOR_KHZ else AUTO_JUMP_KHZ.takeIf { auto.holdForJumps }
                khz?.let { g.level(it).coerceAtLeast(auto.gpuLevel.coerceIn(0, g.floor)) }
            },
            offline = if (auto.parkBig) setOf(ThorLayout.BIG_CPU) else emptySet(),
        ) to own
        else -> tuned(tables, (mode as GameMode.Of).mode, s, globalLimits(s)) to own
    }
    val tuning = if (inputs.asleep) asleep(tuned(tables, PowerMode.BATTERY_SAVER, s), awake) else awake
    val source = if (inputs.asleep) Source.ASLEEP else awakeSource
    val frameCaps = if (auto?.frameFps != null && !inputs.asleep) mapOf(auto.pkg to auto.frameFps) else emptyMap()
    val buttons = game?.takeIf { inputs.gameShown }?.let { g -> g.buttons?.let { ButtonsWant(g.pkg, it) } }
    // Max needs its fan, whichever way it was picked. Off is back with the next mode.
    val inMax = mode == GameMode.Of(PowerMode.MAX) && !inputs.asleep
    val fanMode = (game?.fan ?: s.fanMode).let { if (inMax && it == FanMode.OFF) FanMode.AUTO else it }
    return Desired(tuning, frameCaps, fan(fanMode, game?.fanSpeed ?: s.fanSlider.takeIf { s.fanSliderOn }, s, gaming = inputs.game != null), source, buttons)
}

/** [saver], or the limits of [awake] where those are lower: "Slow down the processor" never allows more than the Thor has awake. */
private fun asleep(saver: Tuning.Tuned, awake: Tuning): Tuning.Tuned = if (awake !is Tuning.Tuned) saver else saver.copy(
    cpuKhz = saver.cpuKhz.mapValues { (cluster, khz) -> minOf(khz, awake.cpuKhz[cluster] ?: khz) },
    gpuLevel = listOfNotNull(saver.gpuLevel, awake.gpuLevel).maxOrNull(),
)

private fun setupLimits(s: PowerSettings, id: String): Limits = s.setups.firstOrNull { it.id == id }?.limits ?: s.customLimits

private fun globalLimits(s: PowerSettings): Limits = s.selectedSetup?.let { setupLimits(s, it) } ?: s.customLimits

private fun tuned(tables: Tables, mode: PowerMode, s: PowerSettings, limits: Limits = Limits()): Tuning.Tuned {
    val caps = ModeCaps.of(mode, tables.policies, tables.gpu, limits, s.maxGpuTop)
    return Tuning.Tuned(caps.cpuKhz, PowerPlans.governors(mode, tables.policies, s.customGovernor), caps.gpuLevel, gpuHeldAt = caps.gpuHeldAt)
}

/** [speed]: the one steady speed Custom runs at, or null for its curve. */
private fun fan(mode: FanMode?, speed: Int?, s: PowerSettings, gaming: Boolean): FanWant = when (mode) {
    null -> FanWant.Unmanaged
    FanMode.STOCK -> FanWant.Stock
    FanMode.OFF -> preset(FanProfiles.OFF_CURVE)
    FanMode.AUTO -> FanWant.Auto(gaming)
    FanMode.PERFORMANCE -> preset(FanProfiles.PERFORMANCE_CURVE)
    FanMode.BALANCED -> preset(FanProfiles.BALANCED_CURVE)
    FanMode.QUIET -> preset(FanProfiles.QUIET_CURVE)
    FanMode.CUSTOM -> {
        val guard = FanProfiles.batteryGuardFor(FanMode.CUSTOM, s.fanBatteryGuard)
        val skin = FanProfiles.skinGuardFor(FanMode.CUSTOM)
        when {
            speed != null -> FanWant.Custom(listOf(FanPoint(30, speed), FanPoint(95, speed)), 0, null, guard, skin)
            s.fanStyle == FanStyle.HOLD -> FanWant.Custom(s.fanCurve, 0, s.holdTempC, guard, skin)
            else -> FanWant.Custom(s.fanCurve, s.fanShift, null, guard, skin)
        }
    }
}

private fun preset(curve: List<FanPoint>) =
    FanWant.Custom(curve, shift = 0, holdC = null, batteryGuard = FanProfiles.BATTERY_GUARD, skinGuard = FanProfiles.SKIN_GUARD)
