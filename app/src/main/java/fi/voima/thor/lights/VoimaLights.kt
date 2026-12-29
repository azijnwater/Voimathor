package fi.voima.thor.lights

import fi.voima.thor.core.Thor
import fi.voima.thor.core.Feature
import android.content.Context
import kotlinx.coroutines.flow.StateFlow

/**
 * What the app calls. The Lights page, the wizard's step, the panel, `VoimaService`, `VoimaApp`,
 * `MainActivity` and the debug receiver use this object; the state, setters and presets are on [of].
 */
object VoimaLights {
    @Volatile private var instance: LightsHost? = null
    @Volatile private var instanceApp: Context? = null

    private fun host(context: Context): LightsHost {
        val app = context.applicationContext
        instance?.takeIf { instanceApp === app }?.let { return it }
        return synchronized(this) {
            instance?.takeIf { instanceApp === app } ?: LightsHost(app).also {
                instance = it
                instanceApp = app
            }
        }
    }

    /** The state, setters and presets. */
    fun of(context: Context): LightsCore = testCore ?: host(context).core

    /** Tests: a core on fakes in place of the device's, so the page renders as on a Thor. Null puts it back. */
    @androidx.annotation.VisibleForTesting
    @Volatile var testCore: LightsCore? = null

    /** Safe to call repeatedly. Before setup is finished only a pending hand-back runs; off a Thor, nothing. */
    fun start(context: Context) {
        if (testCore == null && !Thor.has(Feature.LIGHTS)) return
        testCore?.start() ?: host(context).start()
    }

    /** Runs lights before setup is finished, for the wizard's Lights step. */
    fun startForSetup(context: Context) {
        if (testCore == null && !Thor.has(Feature.LIGHTS)) return
        testCore?.startForSetup() ?: host(context).startForSetup()
    }

    fun state(context: Context): StateFlow<LightsState> = of(context).state

    /** Tells the stick lights which game is in front, or null. */
    fun setGame(context: Context, pkg: String?) = of(context).setGame(pkg)

    /** Triggers a brief green confirmation flash when Instant Replay saves a clip. */
    fun onReplaySaved(context: Context) = of(context).onReplaySaved()

    /** The lights diagnostics text. Reads the device and asks the helper; call it off the main thread. */
    fun diagnosticsText(context: Context, hidePresetNames: Boolean = false): String = host(context).diagnosticsText(hidePresetNames)

    /**
     * The debug receiver ops: `lights` prints the state line; `preset <name>` picks a preset by name (any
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

    /** Resets live lights state if initialized, or clears `voima_lights` directly. */
    fun reset(context: Context) {
        val fake = testCore
        if (fake != null) {
            fake.reset()
            return
        }
        val app = context.applicationContext
        val live = instance?.takeIf { instanceApp === app }
        if (live != null) {
            live.core.reset()
            return
        }
        app.getSharedPreferences(LightsStore.FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
