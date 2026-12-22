package fi.voima.thor.lights

import fi.voima.thor.core.str
import fi.voima.thor.R

/** What the sticks show now and why. Only [Playing] writes colours. */
sealed interface InEffect {
    /** The line under the preview; null for the global look. */
    val line: String?

    data object SticksOff : InEffect {
        override val line: String? = null
    }

    data object ThorsOwn : InEffect {
        override val line: String get() = str(R.string.off_the_thors_own_colours_apply)
    }

    data class Playing(val look: Look, val beat: Boolean) : InEffect {
        override val line: String? get() = if (beat) str(R.string.battery_colour_while_charging) else null
    }

    companion object {
        /** First match wins, in the order written here. */
        fun of(sticksOn: Boolean, manage: Boolean, charging: Boolean, look: Look): InEffect = when {
            !sticksOn -> SticksOff
            !manage -> ThorsOwn
            charging && look.whileCharging == ChargingRule.BEAT -> Playing(look, beat = true)
            else -> Playing(look, beat = false)
        }
    }
}
