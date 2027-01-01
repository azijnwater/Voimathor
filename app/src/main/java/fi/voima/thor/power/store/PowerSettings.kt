package fi.voima.thor.power.store

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.gyro.GyroConfig
import kotlin.math.roundToInt

/** The frame target: a fixed rate, 120 / [divisor] fps, whatever the screen runs at (FrameTarget). */
enum class FrameShare(val divisor: Int) { MATCH(1), HALF(2), THIRD(3), QUARTER(4) }

enum class Priority { EFFICIENT, BALANCED, SMOOTH }

enum class FanStyle { CURVE, HOLD }

enum class OverlayElement { FPS, FPS_TREND, GPU_LOAD, GPU_CLOCK, GPU_TEMP, CPU_LOAD, CPU_CLOCK, CPU_TEMP, RAM, POWER, TIME_LEFT, AUTO, TIMER }

enum class OverlayLayout { ONE_LINE, BLOCK }


data class FanPoint(val tempC: Int, val percent: Int)

/** Overlay position in px of the top screen. */
data class OverlayPosition(val x: Int, val y: Int)

/** A saved setup: a name and real table limits (kHz per policy id, GPU kHz). */
data class SavedSetup(val id: String, val name: String, val cpuKhz: Map<Int, Int>, val gpuKhz: Int?) {
    val limits: Limits get() = Limits(cpuKhz, gpuKhz)
}

/** A game's mode: one of the five, a saved setup, or Stock (don't tune). Null in [GameSettings] means Default. */
sealed interface GameMode : java.io.Serializable {
    data class Of(val mode: PowerMode) : GameMode
    data class Setup(val id: String) : GameMode
    data object Stock : GameMode
}

/** A game's own settings. Every null field is Default. */
data class GameSettings(
    val pkg: String,
    val mode: GameMode? = null,
    /** Also Off, which only the panel offers. */
    val fan: FanMode? = null,
    val share: FrameShare? = null,
    val park: Boolean? = null,
    val priority: Priority? = null,
    val overlay: Boolean? = null,
    /** Like [PowerSettings.wattLimit]: 0 is Off for this game. */
    val wattLimit: Int? = null,
    /** Nintendo or Xbox. Never Off: the game would have no gamepad. */
    val buttons: ControllerStyle? = null,
    /** One steady speed from the panel's slider, with [fan] on Custom. Null then is the curve of Power > Fan. */
    val fanSpeed: Int? = null,
    /** Gyro aiming on the right stick; null is Off. */
    val gyro: GyroConfig? = null,
) : java.io.Serializable {
    val isDefault: Boolean get() = this == GameSettings(pkg)

    fun normalized(setupIds: Set<String>): GameSettings = copy(
        mode = mode.takeUnless { it is GameMode.Setup && it.id !in setupIds },
        fanSpeed = fanSpeed.takeIf { fan == FanMode.CUSTOM }?.coerceIn(PowerSettings.CURVE_SPEEDS),
        wattLimit = wattLimit?.let(PowerSettings::cleanWattLimit),
        buttons = buttons.takeUnless { it == ControllerStyle.DISABLED },
        gyro = gyro?.takeIf { it.active }?.normalized(),
    )
}

/** Every power setting, as stored in `voima_power`. Build through [normalized] to stay inside the rules. */
data class PowerSettings(
    val manage: Boolean = true,
    val mode: PowerMode = PowerMode.AUTO,
    /** The modes the player wants to see, in the app and on the panel. */
    val modesShown: Set<PowerMode> = PowerMode.PLAIN,
    /** Max holds the GPU at its top clock instead of [fi.voima.thor.power.device.ModeCaps.MAX_GPU_KHZ]. */
    val maxGpuTop: Boolean = false,
    val frameShare: FrameShare = FrameShare.MATCH,
    val priority: Priority = Priority.EFFICIENT,
    val park: Boolean = true,
    /** The most watts Auto may let the Thor draw, one of [WATT_LIMITS]; 0 is Off. */
    val wattLimit: Int = 0,
    val customLimits: Limits = Limits(),
    val customGovernor: CustomGovernor = CustomGovernor.BALANCED,
    val selectedSetup: String? = null,
    val lowerClocksAsleep: Boolean = false,
    /** Null: not managed, the vendor's own. */
    val fanMode: FanMode? = null,
    val fanStyle: FanStyle = FanStyle.CURVE,
    val fanCurve: List<FanPoint> = DEFAULT_CURVE,
    val fanShift: Int = 0,
    val holdTempC: Int = 78,
    /** Keeps Li-Po battery thermal guard active on Custom curves (default On). */
    val fanBatteryGuard: Boolean = true,
    /** The panel's fan slider: Custom runs a flat curve at [fanSlider] while [fanSliderOn]. */
    val fanSlider: Int = 50,
    val fanSliderOn: Boolean = false,
    /** True once the player has used the fan slider; hides the Custom row on the panel until then. */
    val fanSliderUsed: Boolean = false,
    /** Whether "Thor's own" shows in fan menus; always shown while it is the mode in effect. */
    val showThorsOwnFan: Boolean = true,
    val perGame: Boolean = false,
    val banner: Boolean = true,
    val overlay: Boolean = false,
    val overlayElements: Set<OverlayElement> = DEFAULT_ELEMENTS,
    val overlayLayout: OverlayLayout = OverlayLayout.ONE_LINE,
    val overlaySize: Int = 100,
    val overlayOpacity: Int = 85,
    /** Null: the default spot, top-left, 24 dp in. */
    val overlayPosition: OverlayPosition? = null,
    val quickMenu: Boolean = false,
    /** Key codes held together; empty for none. */
    val shortcut: List<Int> = emptyList(),
    val games: Map<String, GameSettings> = emptyMap(),
    val setups: List<SavedSetup> = emptyList(),
) {
    /** True when the player has a custom fan speed or curve set, so the Custom row should show. */
    val hasCustomFan: Boolean
        get() = fanSliderUsed || fanSliderOn || fanMode == FanMode.CUSTOM ||
            games.values.any { it.fan == FanMode.CUSTOM || it.fanSpeed != null }

    /** Max runs somewhere: for everything, or for a game. */
    val usesMax: Boolean get() = mode == PowerMode.MAX || games.values.any { it.mode == GameMode.Of(PowerMode.MAX) }

    /** The modes a menu offers, in the order of [PowerMode]: the ones shown, [current] always, and Custom when [custom] says so. */
    fun offeredModes(current: PowerMode?, custom: Boolean): List<PowerMode> =
        PowerMode.entries.filter { it == current || it in modesShown || (it == PowerMode.CUSTOM && custom) }

    /** True when the player has custom limits, a saved profile, or Custom active, so Custom shows in power menus. */
    val hasCustomPower: Boolean
        get() = mode == PowerMode.CUSTOM || customLimits.cpuKhz.isNotEmpty() || customLimits.gpuKhz != null ||
            setups.isNotEmpty() || games.values.any { it.mode == GameMode.Of(PowerMode.CUSTOM) || it.mode is GameMode.Setup }

    fun normalized(): PowerSettings {
        val ids = setups.map { it.id }.toSet()
        return copy(
            selectedSetup = selectedSetup?.takeIf { it in ids },
            wattLimit = cleanWattLimit(wattLimit),
            modesShown = modesShown.filter { it in PowerMode.PICKABLE }.toSet().ifEmpty { PowerMode.PLAIN },
            fanCurve = cleanCurve(fanCurve),
            fanShift = (stepped(fanShift.toDouble(), 5)).coerceIn(-30, 30),
            holdTempC = holdTempC.coerceIn(60, 88),
            fanSlider = fanSlider.coerceIn(PowerSettings.CURVE_SPEEDS),
            overlayElements = overlayElements.sorted().toSet(),
            overlaySize = stepped(overlaySize.toDouble(), 10).coerceIn(80, 150),
            overlayOpacity = stepped(overlayOpacity.toDouble(), 5).coerceIn(40, 100),
            shortcut = cleanShortcut(shortcut),
            games = games.values.map { it.normalized(ids) }.filterNot { it.isDefault }.associateBy { it.pkg }.toSortedMap(),
        )
    }

    companion object {
        /** Where Custom starts: Balanced in steps of 5 %. A player's curve ends at 95 °C, so the steep end sits there; cutting the preset would lose it. */
        val DEFAULT_CURVE = listOf(
            FanPoint(52, 20),
            FanPoint(68, 30),
            FanPoint(80, 35),
            FanPoint(88, 40),
            FanPoint(94, 45),
            FanPoint(95, 70),
        )
        val DEFAULT_ELEMENTS = setOf(
            OverlayElement.FPS, OverlayElement.GPU_LOAD, OverlayElement.GPU_TEMP,
            OverlayElement.CPU_LOAD, OverlayElement.CPU_TEMP, OverlayElement.POWER,
        )

        const val CURVE_MIN_POINTS = 2
        const val CURVE_MAX_POINTS = 8
        val CURVE_TEMPS = 20..95
        val CURVE_SPEEDS = 20..100
        const val SHORTCUT_MAX = 3
        val WATT_LIMITS = 4..15

        fun cleanWattLimit(watts: Int): Int = if (watts <= 0) 0 else watts.coerceIn(WATT_LIMITS)

        /**
         * A curve point's speed: 0 (Zero-RPM, fan off) or 20..100 % in steps of 5. Under 10 % snaps to off, 10..19 %
         * to the 20 % stall floor.
         */
        fun pointPercent(percent: Number): Int {
            val p = stepped(percent.toDouble(), 5)
            return when {
                p < 10 -> 0
                p < CURVE_SPEEDS.first -> CURVE_SPEEDS.first
                else -> p.coerceAtMost(CURVE_SPEEDS.last)
            }
        }

        /** One 5 % step down from [percent]; below the 20 % floor is off. */
        fun pointStepDown(percent: Int): Int = if (percent <= CURVE_SPEEDS.first) 0 else pointPercent(percent - 5)

        /** One 5 % step up from [percent]; off goes straight to the 20 % floor. */
        fun pointStepUp(percent: Int): Int = if (percent <= 0) CURVE_SPEEDS.first else pointPercent(percent + 5)

        /**
         * Temperatures clamped to 20..95 °C, speeds by [pointPercent], sorted, a repeated temperature kept once (the
         * first), at most 8 points. Fewer than 2 points left gives the default curve.
         */
        fun cleanCurve(points: List<FanPoint>): List<FanPoint> {
            val clean = points
                .map { FanPoint(it.tempC.coerceIn(CURVE_TEMPS), pointPercent(it.percent)) }
                .distinctBy { it.tempC }
                .sortedBy { it.tempC }
                .take(CURVE_MAX_POINTS)
            return if (clean.size < CURVE_MIN_POINTS) DEFAULT_CURVE else clean
        }

        /** 1 to 3 distinct known buttons, else none. */
        fun cleanShortcut(codes: List<Int>): List<Int> {
            val clean = codes.distinct()
            return if (clean.size in 1..SHORTCUT_MAX && clean.all { it in ShortcutButtons.CODES }) clean else emptyList()
        }

        internal fun stepped(value: Double, step: Int): Int {
            if (!value.isFinite() || step <= 0) return 0
            return (value / step).roundToInt() * step
        }
    }
}

/** Gamepad button names and key codes for shortcuts. */
object ShortcutButtons {
    val BY_NAME: Map<String, Int> = linkedMapOf(
        "BTN_SOUTH" to 304, "BTN_EAST" to 305, "BTN_NORTH" to 307, "BTN_WEST" to 308,
        "BTN_TL" to 310, "BTN_TR" to 311, "BTN_TL2" to 312, "BTN_TR2" to 313,
        "BTN_SELECT" to 314, "BTN_START" to 315, "BTN_MODE" to 316, "BTN_THUMBL" to 317, "BTN_THUMBR" to 318,
        "KEY_BACK" to 158,
    )
    val CODES: Set<Int> = BY_NAME.values.toSet()

    /** What the row shows for each code. */
    val LABELS: Map<Int, String> get() = mapOf(
        304 to "A", 305 to "B", 307 to "X", 308 to "Y", 310 to "L1", 311 to "R1", 312 to "L2", 313 to "R2",
        314 to "Select", 315 to "Start", 316 to str(R.string.home), 317 to "L3", 318 to "R3", 158 to str(R.string.back),
    )

    /** "Select + Start", or "None". */
    fun label(codes: List<Int>): String = codes.joinToString(" + ") { LABELS[it] ?: "$it" }.ifEmpty { str(R.string.none) }
}

/**
 * Custom or setup limits moved onto the real tables: each cluster's value to its nearest real frequency (so never
 * above its top or below its bottom), the GPU to its nearest level's clock. Policies not in [policies] are dropped;
 * with no GPU table the GPU value is kept as it is.
 */
fun Limits.snappedTo(policies: List<CpuPolicy>, gpu: GpuTable?): Limits = Limits(
    cpuKhz = policies.mapNotNull { p -> cpuKhz[p.id]?.let { p.id to p.nearest(it) } }.toMap(),
    gpuKhz = gpuKhz?.let { khz -> gpu?.let { it.khz(it.level(khz)) } ?: khz },
)
