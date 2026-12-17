package fi.voima.thor.panel.ui

/** Which visual companion Display 4 shows during Setup Wizard. */
enum class SetupCompanionKind {
    /** Welcome: warm greeting with waving little seal & minimal clamshell silhouette. */
    WELCOME,
    /** Panel / Pick a Look / Handy Panel Tricks: real 1:1 live bottom panel on Display 4. */
    LIVE_PANEL,
    /** Cooling & Quiet: happy breezy seal + spacious live fan curve graph. */
    COOLING,
    /** Stick Lights: glowing dual-stick preview + seal bathed in live stick colors. */
    LIGHTS,
    /** Instant Replay: playful seal + replay save badge & green flash sparkle. */
    REPLAY,
    /** Sleep & Lid: cozy curled-up sleepy seal + floating z z + sleeping clamshell. */
    SLEEP,
    /** All Set: celebratory cheering seal! */
    FINISH,
}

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
    val fanProfileName: String = "Auto",
    val fanProfileCaption: String = "Adapts to what you're playing so it stays cool without being loud.",
    val fanCurvePoints: List<Pair<Int, Int>> = emptyList(),
    val liveSocC: Int? = null,
    val liveFanPercent: Int? = null,
    val stickLeftArgb: Int = 0xFF00E6FF.toInt(),
    val stickRightArgb: Int = 0xFF4A8FF0.toInt(),
    val stickBrightness: Float = 1f,
    val stickLabel: String = "Thor's own",
    val replayEnabled: Boolean = false,
    val replayLengthLabel: String = "30 s",
    val sleepEnabled: Boolean = false,
)
