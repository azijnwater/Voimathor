package fi.voima.thor.lights

import kotlin.math.PI
import kotlin.math.cos

/**
 * The temperature Temperature draws: [toC] read at [atMs], fading in from [fromC] over [Effects.HEAT_FADE_MS].
 * [atMs] is on the frame's clock, the time since the look started.
 */
data class Heat(val fromC: Double, val toC: Double, val atMs: Long) {
    /** The next reading at [atMs]: it fades in from the colour shown at that moment. */
    fun next(tempC: Double, atMs: Long): Heat {
        val shownC = fromC + (toC - fromC) * Effects.fade(atMs - this.atMs)
        return Heat(shownC, tempC, atMs)
    }

    companion object {
        fun steady(tempC: Double) = Heat(tempC, tempC, 0)
    }
}

/** What Battery, Temperature, Screen and the charging beat follow. */
data class Inputs(val batteryPercent: Int, val charging: Boolean, val heat: Heat, /** Null where nobody reads the screen, as in the preview. */ val glow: Glow? = null)

/** The stick light effects: one pure function, shared by the page's preview and the helper's player. */
object Effects {
    const val BEAT_MS = 4_000L
    const val LOW_BATTERY = 15
    const val HEAT_FADE_MS = 2_000L
    private const val EXAMPLE_MS = 9_000L
    private val EXAMPLE_FIRE = Rgb(255, 84, 0)
    private val EXAMPLE_SPELL = Rgb(150, 40, 255)

    /** Both sticks' colours for [look] at [elapsedMs] since it started; [beat] is the charging beat. */
    fun frame(look: Look, inputs: Inputs, elapsedMs: Long, beat: Boolean = false): StickPair {
        if (beat) return StickPair.both(Scales.battery(inputs.batteryPercent).scaled(breathe(elapsedMs, BEAT_MS)))
        return when (look.effect) {
            Effect.STATIC -> look.colours
            Effect.BREATHE -> breathe(elapsedMs, breathePeriod(look.speed)).let { f ->
                StickPair(look.colours.left.scaled(f), look.colours.right.scaled(f))
            }
            Effect.CYCLE -> StickPair.both(Rgb.hsv(360.0 * (elapsedMs % cyclePeriod(look.speed)) / cyclePeriod(look.speed), 1.0, 1.0))
            Effect.BATTERY -> {
                val c = Scales.battery(inputs.batteryPercent)
                StickPair.both(if (lowBattery(inputs)) c.scaled(breathe(elapsedMs, BEAT_MS)) else c)
            }
            Effect.TEMPERATURE -> inputs.heat.let { h ->
                StickPair.both(Rgb.blend(Scales.temperature(h.fromC), Scales.temperature(h.toC), fade(elapsedMs - h.atMs)))
            }
            Effect.SCREEN -> inputs.glow?.at(elapsedMs) ?: if (look.screenArea == ScreenArea.DYNAMIC) dynamicExample(elapsedMs) else example(elapsedMs)
        }
    }

    /** Whether the frame changes with time at [elapsedMs]; when not, one write holds until the next change. */
    fun animated(look: Look, inputs: Inputs, elapsedMs: Long, beat: Boolean = false): Boolean = beat || when (look.effect) {
        Effect.STATIC -> false
        Effect.BREATHE, Effect.CYCLE -> true
        Effect.BATTERY -> lowBattery(inputs)
        Effect.TEMPERATURE -> inputs.heat.fromC != inputs.heat.toC && elapsedMs - inputs.heat.atMs < HEAT_FADE_MS
        Effect.SCREEN -> inputs.glow?.moving(elapsedMs) ?: true
    }

    /** For the preview: sky on the left and sun on the right, drifting as in a game that moves on. */
    private fun example(elapsedMs: Long): StickPair {
        val turn = 2 * PI * (elapsedMs % EXAMPLE_MS) / EXAMPLE_MS
        return StickPair(Rgb.hsv(225 - 45 * cos(turn), 0.85, 1.0), Rgb.hsv(35 - 25 * cos(turn), 0.95, 1.0))
    }

    /** For the preview: a dim game in which something burns on the right and then a spell flies by on the left. */
    private fun dynamicExample(elapsedMs: Long): StickPair {
        val t = (elapsedMs + 1_500) % EXAMPLE_MS
        val calm = Rgb(30, 44, 74)
        fun event(from: Long, until: Long) = minOf((t - from) / 150.0, (until - t) / 1_200.0).coerceIn(0.0, 1.0)
        val burn = 0.85 + 0.15 * cos(2 * PI * t / 430) * cos(2 * PI * t / 1_100)
        return StickPair(
            Rgb.blend(calm, EXAMPLE_SPELL, event(5_200, 7_800)),
            Rgb.blend(calm, EXAMPLE_FIRE.scaled(burn), event(500, 4_400)),
        )
    }

    fun breathePeriod(speed: Speed): Long = when (speed) {
        Speed.SLOW -> 6_000
        Speed.MEDIUM -> 4_000
        Speed.FAST -> 2_000
    }

    fun cyclePeriod(speed: Speed): Long = when (speed) {
        Speed.SLOW -> 20_000
        Speed.MEDIUM -> 10_000
        Speed.FAST -> 4_000
    }

    /** `f²` with `f = 0.05 + 0.95 × (1 − cos(2πt / P)) / 2`: 0.0025 at t = 0, 1 at P/2. */
    fun breathe(elapsedMs: Long, periodMs: Long): Double {
        val f = 0.05 + 0.95 * (1 - cos(2 * PI * (elapsedMs % periodMs) / periodMs)) / 2
        return f * f
    }

    internal fun fade(sinceMs: Long): Double = (sinceMs.toDouble() / HEAT_FADE_MS).coerceIn(0.0, 1.0)

    private fun lowBattery(inputs: Inputs) = inputs.batteryPercent < LOW_BATTERY && !inputs.charging
}

/** The Battery and Temperature colour scales. */
object Scales {
    val GREEN = Rgb(0, 255, 0)
    val AMBER = Rgb(255, 190, 0)
    val RED = Rgb(255, 0, 0)
    val BLUE = Rgb(0, 80, 255)
    val ORANGE = Rgb(255, 140, 0)
    val DARK_RED = Rgb(160, 0, 0)

    /** Red at 0 %, amber at 50 %, green at 100 %, blended in between. */
    fun battery(percent: Int): Rgb {
        val p = percent.coerceIn(0, 100)
        return if (p <= 50) Rgb.blend(RED, AMBER, p / 50.0) else Rgb.blend(AMBER, GREEN, (p - 50) / 50.0)
    }

    /** Blue at 35 °C or less, orange at 55 °C, dark red at 75 °C or more, blended in between. */
    fun temperature(tempC: Double): Rgb = when {
        tempC <= 55 -> Rgb.blend(BLUE, ORANGE, (tempC - 35) / 20)
        else -> Rgb.blend(ORANGE, DARK_RED, (tempC - 55) / 20)
    }
}
