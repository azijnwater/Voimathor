package fi.voima.thor.dual

import android.content.Context
import android.content.Intent
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.service.ThorPanelService

/**
 * Starts and controls Voimathor's bottom-screen panel service ([ThorPanelService]) and runtime ([PanelRuntime]).
 */
object Assistant {
    /** Starts the panel privileged bridge, host delegates, foreground service, and Instant Replay. */
    fun start(context: Context) {
        if (!Thor.supported()) return
        val app = context.applicationContext
        val runtime = PanelRuntime.get(app)
        runtime.prefs.writeAsync {
            runtime.bridge.initialize(runtime.takesOverStock)
        }
        // The panel's Mute, Night light, Performance overlay, Close game, FPS target, Wireless debugging, and Sleep tiles need their host before it draws.
        HostPanelTiles.install(app)
        ShortcutActions.install(app)
        // The Lights tile and dialog, and the Mode page's stick-light slider, go through lights.
        fi.voima.thor.lights.LightsPanel.install(app)
        startPanelService(app, ThorPanelService.ACTION_START)
        fi.voima.thor.replay.Replay.get(app).start()
        ControllerShortcuts.get(app)
        fi.voima.thor.power.charge.ChargeLimiter.get(app).start()
        Thread({
            placeReplayTile(app)
        }, "voima-tiles").start()
    }

    /** Direct-Boot startup before first unlock: starts only the Direct-Boot-aware panel foreground service. */
    fun startDirectBoot(context: Context) {
        startPanelService(context.applicationContext, ThorPanelService.ACTION_START)
    }

    /**
     * Migrates existing saved orders once so Instant Replay sits next to Screenshot instead of at the end.
     * After that, wherever the user puts it stays.
     */
    /** For an order that already has Instant Replay where it belongs. */
    internal fun keepReplayTile(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(REPLAY_PLACED, true).apply()

    internal fun placeReplayTile(context: Context) {
        val prefs = context.getSharedPreferences("voima_assistant", Context.MODE_PRIVATE)
        if (prefs.getBoolean(REPLAY_PLACED, false)) return
        val runtime = PanelRuntime.get(context)
        val current = runtime.getTileOrderState()
        val reordered = replayNextToScreenshot(current.order)
        runtime.prefs.putString(PanelPrefs.KEY_QUICK_TILE_ORDER, reordered.joinToString(","))
        prefs.edit().putBoolean(REPLAY_PLACED, true).apply()
    }

    internal fun replayNextToScreenshot(order: List<String>): List<String> {
        val replay = PanelTile.INSTANT_REPLAY.key
        val rest = order - replay
        val at = rest.indexOf(PanelTile.SCREENSHOT.key)
        return if (at < 0) rest + replay else rest.toMutableList().apply { add(at + 1, replay) }
    }

    private const val REPLAY_PLACED = "replayTilePlaced"
    internal const val PREFS_NAME = "voima_assistant"

    fun clearMigrationFlags(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    fun toggle(context: Context) = startPanelService(context, ThorPanelService.ACTION_TOGGLE_OVERLAY)

    fun show(context: Context) = startPanelService(context, ThorPanelService.ACTION_SHOW_OVERLAY)

    fun showSettings(context: Context) = startPanelService(context, ThorPanelService.ACTION_SHOW_SETTINGS)

    /** Off a Thor the panel service never starts. */
    private fun startPanelService(context: Context, action: String) {
        if (!Thor.supported()) return
        val intent = Intent(context, ThorPanelService::class.java).setAction(action)
        context.startForegroundService(intent)
    }
}
