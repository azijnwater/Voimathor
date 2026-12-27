package fi.voima.thor.lights

import android.content.Context
import fi.voima.thor.core.helper.HelperStatus

/**
 * A [LightsCore] on the fakes, installed as [VoimaLights.testCore], so the Lights page renders and acts as on a Thor:
 * supported, setup finished, the helper up, the owner's colours as "My colours" and the global look.
 */
object LightsUiFakes {
    val MINE = Look(same = false, left = Rgb.parse("#00E6FF")!!, right = Rgb.parse("#3F6BFF")!!)

    class Installed(val core: LightsCore, val sys: FakeLightsSystem) {
        val settings: LightsSettings get() = core.store.value
    }

    /** Every task runs at once, on the caller's thread: the page reads the result back in the same frame. */
    private object Immediate : LightsLoop {
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            task()
            return {}
        }
    }

    fun install(context: Context, started: Boolean = true, manage: Boolean = true, setupDone: Boolean = true): Installed {
        val sys = FakeLightsSystem()
        val prefs = context.getSharedPreferences("voima_lights_ui_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = LightsStore(prefs)
        store.update { it.copy(manage = manage, look = MINE, presets = listOf(Preset("mine", Presets.MY_COLOURS, MINE))) }
        val helper = FakeLightsHelper(sys).apply { connected = true }
        // Moves with each look at it, so no brightness step has to wait for its turn on a loop that can't wait.
        var clock = 10_000L
        val core = LightsCore(
            store, FakeLightsDevice(sys), helper,
            root = { key, value -> sys.write("root", key, value); true },
            loop = Immediate, now = { clock.also { clock += LightsCore.BRIGHTNESS_GAP_MS } }, supported = true, setupDone = { setupDone },
        )
        if (started) {
            core.start()
            core.helperChanged(HelperStatus.Up(1))
        } else {
            // A helper the step's first change starts answers at once, as on the device a moment later.
            core.helperChanged(HelperStatus.Up(1))
        }
        VoimaLights.testCore = core
        return Installed(core, sys)
    }

    fun uninstall() {
        VoimaLights.testCore = null
    }
}
