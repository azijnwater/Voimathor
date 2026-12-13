package fi.voima.thor.lights

import android.content.Context
import kotlinx.coroutines.flow.StateFlow

/**
 * Section 14: what the app calls. The Lights page, the wizard's step, the panel, `VoimaService`, `VoimaApp`,
 * `MainActivity` and the debug receiver use this object; the state, setters and presets are on [of].
 */
object VoimaLights {
    @Volatile private var instance: LightsHost? = null

    private fun host(context: Context): LightsHost = instance ?: synchronized(this) {
        instance ?: LightsHost(context).also { instance = it }
    }

    /** The state, setters and presets. */
    fun of(context: Context): LightsCore = testCore ?: host(context).core

    /** Tests: a core on fakes in place of the device's, so the page renders as on a Thor. Null puts it back. */
    @androidx.annotation.VisibleForTesting
    @Volatile var testCore: LightsCore? = null

    /** Safe to call repeatedly. Before setup is finished only a pending hand-back runs; off a Thor, nothing. */
    fun start(context: Context) {
        testCore?.start() ?: host(context).start()
    }

    /** Runs lights before setup is finished, for the wizard's Lights step (section 8). */
    fun startForSetup(context: Context) {
        testCore?.startForSetup() ?: host(context).startForSetup()
    }

    fun state(context: Context): StateFlow<LightsState> = of(context).state

    /** Section 15's text. Reads the device and asks the helper; call it off the main thread. */
    fun diagnosticsText(context: Context): String = host(context).diagnosticsText()

    /**
     * Section 9's debug receiver ops: `lights` prints the state line; `preset <name>` picks a preset by name (any
     * case); `effect <STATIC|BREATHE|CYCLE|BATTERY|TEMPERATURE>` sets the effect. Off the main thread.
     */
    fun debug(context: Context, op: String?, arg: String?): String {
        val core = of(context)
        val change = op?.trim()?.lowercase().orEmpty()
        when (change) {
            "" -> {}
            "preset" -> {
                val p = core.state.value.presets.firstOrNull { it.name.equals(arg?.trim(), ignoreCase = true) }
                    ?: return "lights preset: no preset named $arg; presets: ${core.state.value.presets.joinToString(", ") { it.name }}"
                core.pick(p.id)
            }
            "effect" -> core.setEffect(
                Effect.entries.firstOrNull { it.name == arg?.trim()?.uppercase() }
                    ?: return "lights effect: expected ${Effect.entries.joinToString("|")}, got $arg",
            )
            else -> return "lights: expected nothing, preset <name> or effect <EFFECT>, got $op"
        }
        core.refresh()
        // The loop applies in order; give it a moment so the line shows the change.
        Thread.sleep(DEBUG_SETTLE_MS)
        return LightsDiagnostics.stateLine(core.state.value, host(context).playerStats())
    }

    private const val DEBUG_SETTLE_MS = 300L
}
