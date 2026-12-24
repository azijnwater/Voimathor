package fi.voima.thor.panel.ui

/** Which visual companion Display 4 shows during Setup Wizard. */
enum class SetupCompanionKind {
    /** Language: hello in the language in effect, with the other languages' hellos below. */
    LANGUAGE,
    /** Welcome: warm greeting with waving little seal & minimal clamshell silhouette. */
    WELCOME,
    /** Permissions: Voima waits while the player allows them above. */
    ACCESS,
    /** The panel steps and Power and fan: the real bottom panel on Display 4. */
    LIVE_PANEL,
    /** Stick Lights: glowing dual-stick preview + seal bathed in live stick colors. */
    LIGHTS,
    /** Instant Replay: playful seal + replay save badge & green flash sparkle. */
    REPLAY,
    /** Sleep & Lid: cozy curled-up sleepy seal + floating z z + sleeping clamshell. */
    SLEEP,
    /** All Set: celebratory cheering seal! */
    FINISH,
}

/** The bottom bar's Edit in [SetupCompanionState.pointAt]. */
const val SETUP_POINTS_AT_EDIT = "edit_button"

/**
 * Immutable Display 4 companion state mirrored from Display 0's Setup Wizard via [fi.voima.thor.panel.service.PanelRuntime].
 *
 * When [active] is true and [kind] is [SetupCompanionKind.LIVE_PANEL], Display 4 renders the real 1:1
 * bottom panel. For all other kinds, Display 4 renders the calm, animated Setup Companion.
 */
data class SetupCompanionState(
    val active: Boolean = false,
    val kind: SetupCompanionKind = SetupCompanionKind.WELCOME,
    val stepIndex: Int = 0,
    val stepCount: Int = 10,
    val stickLeftArgb: Int = 0xFF00E6FF.toInt(),
    val stickRightArgb: Int = 0xFF4A8FF0.toInt(),
    val stickBrightness: Float = 1f,
    val stickLabel: String = "",
    val replayEnabled: Boolean = false,
    val replayLengthLabel: String = "30 s",
    val sleepEnabled: Boolean = false,
    /** The tiles (by key) and buttons of the live panel that this step asks the player to tap. */
    val pointAt: Set<String> = emptySet(),
)
