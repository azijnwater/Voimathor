package fi.voima.thor.lights

/** Section 5: what the sticks show now and why. Only [Playing] writes colours. */
sealed interface InEffect {
    /** Section 5's line under the preview; null for the global look. */
    val line: String?

    data object SticksOff : InEffect {
        override val line = "Sticks are off"
    }

    data object ThorsOwn : InEffect {
        override val line = "Off: the Thor's own colours apply"
    }

    data class Playing(val look: Look, val beat: Boolean) : InEffect {
        override val line: String? = if (beat) "Battery colour while charging" else null
    }

    companion object {
        /** First match wins, in section 5's order. */
        fun of(sticksOn: Boolean, manage: Boolean, charging: Boolean, look: Look): InEffect = when {
            !sticksOn -> SticksOff
            !manage -> ThorsOwn
            charging && look.whileCharging == ChargingRule.BEAT -> Playing(look, beat = true)
            else -> Playing(look, beat = false)
        }
    }
}
