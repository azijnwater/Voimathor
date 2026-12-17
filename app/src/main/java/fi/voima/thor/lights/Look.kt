package fi.voima.thor.lights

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
            return digits.takeLast(6).toIntOrNull(16)?.let(::of)
        }

        /** [from] at t = 0 to [to] at t = 1. */
        fun blend(from: Rgb, to: Rgb, t: Double): Rgb {
            val k = t.coerceIn(0.0, 1.0)
            fun mix(a: Int, b: Int) = (a + (b - a) * k).roundToInt()
            return Rgb(mix(from.r, to.r), mix(from.g, to.g), mix(from.b, to.b))
        }

        /** Hue in degrees, saturation and value 0 to 1. */
        fun hsv(hue: Double, saturation: Double, value: Double): Rgb {
            val h = ((hue % 360) + 360) % 360 / 60
            val s = saturation.coerceIn(0.0, 1.0)
            val v = value.coerceIn(0.0, 1.0)
            val c = v * s
            val x = c * (1 - abs(h % 2 - 1))
            val (r, g, b) = when (h.toInt()) {
                0 -> Triple(c, x, 0.0)
                1 -> Triple(x, c, 0.0)
                2 -> Triple(0.0, c, x)
                3 -> Triple(0.0, x, c)
                4 -> Triple(x, 0.0, c)
                else -> Triple(c, 0.0, x)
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

enum class Effect(val label: String) {
    STATIC("Static"), BREATHE("Breathe"), CYCLE("Cycle"), BATTERY("Battery"), TEMPERATURE("Temperature");

    /** Section 3: the Colour rows show, and the colours count, only for these. */
    val usesColours: Boolean get() = this == STATIC || this == BREATHE
    val usesSpeed: Boolean get() = this == BREATHE || this == CYCLE
}

enum class Speed(val label: String) { SLOW("Slow"), MEDIUM("Medium"), FAST("Fast") }

enum class ChargingRule(val label: String) { KEEP("Keep the look"), BEAT("Show the battery colour") }

enum class InGameLights(val label: String) {
    KEEP("Keep as is"),
    PAUSE("Pause animation"),
    DIM("Dim"),
    OFF("Turn off"),
}

/** Section 4: what the sticks show. With [same], the left colour goes on both sticks and [right] is only kept. */
data class Look(
    val effect: Effect = Effect.STATIC,
    val same: Boolean = true,
    val left: Rgb = THOR_BLUE,
    val right: Rgb = THOR_BLUE,
    val speed: Speed = Speed.MEDIUM,
    val whileCharging: ChargingRule = ChargingRule.KEEP,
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
        )
    }

    fun shows(other: Look) = cleaned() == other.cleaned()

    /**
     * Picking [preset]: its look, but the colours this look has where the preset's effect doesn't use colours, so a
     * pick of Rainbow and back to Static still has the owner's colours.
     */
    fun picking(preset: Look): Look =
        if (preset.effect.usesColours) preset else preset.copy(same = same, left = left, right = right)

    companion object {
        val THOR_BLUE = Rgb(0x3F, 0x6B, 0xFF)

        /** Static with the device's colours: Same when they are equal, Each stick when they differ. */
        fun staticOf(colours: StickPair) = Look(same = colours.left == colours.right, left = colours.left, right = colours.right)
    }
}

data class Preset(val id: String, val name: String, val look: Look, val builtIn: Boolean = false)

object Presets {
    const val MAX_OWN = 12
    const val MY_COLOURS = "My colours"

    private fun builtIn(id: String, name: String, look: Look) = Preset("builtin:$id", name, look, builtIn = true)
    private fun static(hex: String) = Rgb.parse(hex)!!.let { Look(left = it, right = it) }

    val BUILT_INS: List<Preset> = listOf(
        builtIn("thor_blue", "Thor blue", static("#3F6BFF")),
        builtIn("ice", "Ice", static("#00E6FF")),
        builtIn("ember", "Ember", Look(same = false, left = Rgb.parse("#FF5A00")!!, right = Rgb.parse("#FF1E00")!!)),
        builtIn("white", "White", static("#FFFFFF")),
        builtIn("breathe", "Breathe", static("#3F6BFF").copy(effect = Effect.BREATHE)),
        builtIn("rainbow", "Rainbow", Look(effect = Effect.CYCLE)),
        builtIn("battery", "Battery", Look(effect = Effect.BATTERY)),
        builtIn("temperature", "Temperature", Look(effect = Effect.TEMPERATURE)),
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
