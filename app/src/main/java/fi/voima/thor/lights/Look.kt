package fi.voima.thor.lights

import fi.voima.thor.core.str
import androidx.annotation.StringRes
import fi.voima.thor.R
import kotlin.math.abs
import kotlin.math.roundToInt

data class Rgb(val r: Int, val g: Int, val b: Int) {
    fun scaled(factor: Double) = Rgb(scale(r, factor), scale(g, factor), scale(b, factor))

    /** `#ffRRGGBB`, the form the stick-light colour key holds. */
    val argb: String get() = "#ff%02X%02X%02X".format(r, g, b)

    /** `#RRGGBB`, upper case, the form lights' own store keeps. */
    val hex: String get() = "#%02X%02X%02X".format(r, g, b)

    companion object {
        val OFF = Rgb(0, 0, 0)

        fun of(color: Int) = Rgb((color shr 16) and 0xff, (color shr 8) and 0xff, color and 0xff)

        /** `#RRGGBB` or `#AARRGGBB` (the alpha is dropped), any case; null when it doesn't parse. */
        fun parse(text: String?): Rgb? {
            val digits = text?.trim()?.removePrefix("#") ?: return null
            if (digits.length != 6 && digits.length != 8) return null
            for (i in 0 until digits.length) {
                val c = digits[i]
                if (c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F') return null
            }
            return digits.takeLast(6).toIntOrNull(16)?.let(::of)
        }

        /** What a player types: `RRGGBB` or `RGB`, with or without `#`, any case; null for anything else. */
        fun typed(text: String): Rgb? {
            val digits = text.trim().removePrefix("#")
            return when (digits.length) {
                6 -> parse(digits)
                3 -> parse(digits.map { "$it$it" }.joinToString(""))
                else -> null
            }
        }

        /** [from] at t = 0 to [to] at t = 1. */
        fun blend(from: Rgb, to: Rgb, t: Double): Rgb {
            val k = t.coerceIn(0.0, 1.0)
            fun mix(a: Int, b: Int) = (a + (b - a) * k).roundToInt()
            return Rgb(mix(from.r, to.r), mix(from.g, to.g), mix(from.b, to.b))
        }

        /** Hue in degrees, saturation and value 0 to 1. */
        fun hsv(hue: Double, saturation: Double, value: Double): Rgb {
            if (!hue.isFinite() || !saturation.isFinite() || !value.isFinite()) return OFF
            val h = ((hue % 360) + 360) % 360 / 60
            val s = saturation.coerceIn(0.0, 1.0)
            val v = value.coerceIn(0.0, 1.0)
            val c = v * s
            val x = c * (1 - abs(h % 2 - 1))
            val r: Double
            val g: Double
            val b: Double
            when (h.toInt()) {
                0 -> { r = c; g = x; b = 0.0 }
                1 -> { r = x; g = c; b = 0.0 }
                2 -> { r = 0.0; g = c; b = x }
                3 -> { r = 0.0; g = x; b = c }
                4 -> { r = x; g = 0.0; b = c }
                else -> { r = c; g = 0.0; b = x }
            }
            val m = v - c
            fun byte(f: Double) = ((f + m) * 255).roundToInt()
            return Rgb(byte(r), byte(g), byte(b))
        }

        private fun scale(v: Int, f: Double) = (v * f.coerceIn(0.0, 1.0)).roundToInt()
    }
}

/** The two colours the sticks show, left and right. */
data class StickPair(val left: Rgb, val right: Rgb) {
    /** `#ffRRGGBB,#ffRRGGBB`, the colour key's value. */
    val keyValue: String get() = "${left.argb},${right.argb}"

    companion object {
        fun both(c: Rgb) = StickPair(c, c)

        /** The colour key's value; null when it isn't two colours. */
        fun parse(keyValue: String?): StickPair? {
            val parts = keyValue?.split(',') ?: return null
            if (parts.size != 2) return null
            return StickPair(Rgb.parse(parts[0]) ?: return null, Rgb.parse(parts[1]) ?: return null)
        }
    }
}

/** Which sticks light up. [key] is the switch key's value, left then right. */
enum class Sticks(val key: String, @StringRes private val labelRes: Int) {
    BOTH(Hardware.STICKS_ON, R.string.both_sticks),
    LEFT("1,0", R.string.left_2),
    RIGHT("0,1", R.string.right),
    OFF(Hardware.STICKS_OFF, R.string.off);

    val label: String get() = str(labelRes)
    val left: Boolean get() = this == BOTH || this == LEFT
    val right: Boolean get() = this == BOTH || this == RIGHT

    companion object {
        /** A stick is off only when its part of the switch key reads `0`. */
        fun of(key: String?): Sticks {
            val left = key?.substringBefore(',')?.trim() != "0"
            val right = key?.substringAfter(',')?.trim() != "0"
            return if (left && right) BOTH else if (left) LEFT else if (right) RIGHT else OFF
        }
    }
}

enum class Effect(@StringRes private val labelRes: Int) {
    STATIC(R.string.t_static), BREATHE(R.string.breathe), CYCLE(R.string.cycle), BATTERY(R.string.battery), TEMPERATURE(R.string.temperature),
    /** The colours of the picture on the screen, each stick from its own side. */
    SCREEN(R.string.screen_colors);

    val label: String get() = str(labelRes)


    /** Effects whose colours the player picks; the Colour rows show only for these. */
    val usesColours: Boolean get() = this == STATIC || this == BREATHE
    val usesSpeed: Boolean get() = this == BREATHE || this == CYCLE
}

enum class Speed(@StringRes private val labelRes: Int) {
    SLOW(R.string.slow), MEDIUM(R.string.medium), FAST(R.string.fast);

    val label: String get() = str(labelRes)
}

enum class ChargingRule(@StringRes private val labelRes: Int) {
    KEEP(R.string.keep_the_look), BEAT(R.string.show_the_battery_colour);

    val label: String get() = str(labelRes)
}

enum class InGameLights(@StringRes private val labelRes: Int) {
    KEEP(R.string.keep_as_is),
    PAUSE(R.string.pause_animation),
    DIM(R.string.dim),
    OFF(R.string.turn_off);

    val label: String get() = str(labelRes)
}

/** A spot on the screen as percentages 0 to 100 from top-left. */
data class ScreenSpot(val x: Int, val y: Int) {
    val clamped: ScreenSpot get() = ScreenSpot(x.coerceIn(0, 100), y.coerceIn(0, 100))
    val encoded: String get() = "$x,$y"

    companion object {
        val LEFT = ScreenSpot(22, 50)
        val RIGHT = ScreenSpot(78, 50)

        fun parse(text: String?): ScreenSpot? {
            val parts = text?.trim()?.split(',') ?: return null
            if (parts.size != 2) return null
            val x = parts[0].trim().toIntOrNull() ?: return null
            val y = parts[1].trim().toIntOrNull() ?: return null
            return ScreenSpot(x.coerceIn(0, 100), y.coerceIn(0, 100))
        }
    }
}

/** Where Screen finds its colours: each stick on its own side, at the most striking thing there, or at a spot the player picks. */
enum class ScreenArea(@StringRes private val labelRes: Int) {
    AUTO(R.string.auto), DYNAMIC(R.string.dynamic), CUSTOM(R.string.custom);

    val label: String get() = str(labelRes)

    companion object {
        /** Kept as two switches: a build from before Dynamic reads only [custom] and shows Auto instead. */
        fun of(custom: Boolean, dynamic: Boolean) = if (custom) CUSTOM else if (dynamic) DYNAMIC else AUTO
    }
}

/** What the sticks show. With [same], the left colour goes on both sticks and [right] is only kept. */
data class Look(
    val effect: Effect = Effect.STATIC,
    val same: Boolean = true,
    val left: Rgb = THOR_BLUE,
    val right: Rgb = THOR_BLUE,
    val speed: Speed = Speed.MEDIUM,
    val whileCharging: ChargingRule = ChargingRule.KEEP,
    val screenArea: ScreenArea = ScreenArea.AUTO,
    val leftSpot: ScreenSpot = ScreenSpot.LEFT,
    val rightSpot: ScreenSpot = ScreenSpot.RIGHT,
) {
    /** The colours Static and Breathe put on the sticks. */
    val colours: StickPair get() = StickPair(left, if (same) left else right)

    /**
     * The look with every field that changes nothing on the sticks set to one value, so two looks that show the same
     * compare equal: the right colour while Same, the speed where it isn't used, and the colours where they aren't used.
     */
    fun cleaned(): Look {
        val d = Look()
        return copy(
            same = if (effect.usesColours) same else d.same,
            left = if (effect.usesColours) left else d.left,
            right = if (effect.usesColours && !same) right else d.right,
            speed = if (effect.usesSpeed) speed else d.speed,
            screenArea = if (effect == Effect.SCREEN) screenArea else d.screenArea,
            leftSpot = if (effect == Effect.SCREEN && screenArea == ScreenArea.CUSTOM) leftSpot else d.leftSpot,
            rightSpot = if (effect == Effect.SCREEN && screenArea == ScreenArea.CUSTOM) rightSpot else d.rightSpot,
        )
    }

    fun shows(other: Look) = cleaned() == other.cleaned()

    /**
     * Picking [preset]: its look, but the colours this look has where the preset's effect doesn't use colours, so a
     * pick of Rainbow and back to Static still has the owner's colours.
     */
    fun picking(preset: Look): Look =
        (if (preset.effect.usesColours) preset else preset.copy(same = same, left = left, right = right)).let {
            if (preset.effect == Effect.SCREEN) it else it.copy(screenArea = screenArea, leftSpot = leftSpot, rightSpot = rightSpot)
        }

    companion object {
        val THOR_BLUE = Rgb(0x3F, 0x6B, 0xFF)

        /** Static with the device's colours: Same when they are equal, Each stick when they differ. */
        fun staticOf(colours: StickPair) = Look(same = colours.left == colours.right, left = colours.left, right = colours.right)
    }
}

data class Preset(val id: String, internal val storedName: String, val look: Look, @StringRes private val builtInName: Int = 0) {
    val builtIn: Boolean get() = builtInName != 0

    /** The app names the built-ins and the colours it moved over, in its language now; the player named the rest. */
    val name: String get() = when {
        builtIn -> str(builtInName)
        storedName == Presets.MY_COLOURS -> str(R.string.my_colours)
        else -> storedName
    }

    fun renamed(name: String) = copy(storedName = name)
}

object Presets {
    const val MAX_OWN = 12
    /** Stored like this in every language. */
    const val MY_COLOURS = "My colours"

    private fun builtIn(id: String, @StringRes name: Int, look: Look) = Preset("builtin:$id", "", look, name)
    private fun static(hex: String) = Rgb.parse(hex)!!.let { Look(left = it, right = it) }

    val BUILT_INS: List<Preset> = listOf(
        builtIn("thor_blue", R.string.thor_blue, static("#3F6BFF")),
        builtIn("ice", R.string.ice, static("#00E6FF")),
        builtIn("ember", R.string.ember, Look(same = false, left = Rgb.parse("#FF5A00")!!, right = Rgb.parse("#FF1E00")!!)),
        builtIn("white", R.string.white, static("#FFFFFF")),
        builtIn("breathe", R.string.breathe, static("#3F6BFF").copy(effect = Effect.BREATHE)),
        builtIn("rainbow", R.string.rainbow, Look(effect = Effect.CYCLE)),
        builtIn("battery", R.string.battery, Look(effect = Effect.BATTERY)),
        builtIn("temperature", R.string.temperature, Look(effect = Effect.TEMPERATURE)),
    )

    /** The owner's presets first, in the order saved, then the built-ins. */
    fun all(own: List<Preset>): List<Preset> = own + BUILT_INS

    /** The first preset showing [look]; null is Custom. */
    fun selected(own: List<Preset>, look: Look): Preset? = all(own).firstOrNull { it.look.shows(look) }

    /** "Preset N" with the lowest N no owner preset is named. */
    fun nextName(own: List<Preset>): String {
        val names = own.mapTo(HashSet()) { it.name }
        return generateSequence(1) { it + 1 }.map { "Preset $it" }.first { it !in names }
    }
}
