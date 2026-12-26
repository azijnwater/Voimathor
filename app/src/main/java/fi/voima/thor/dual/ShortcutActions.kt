package fi.voima.thor.dual

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import fi.voima.thor.R
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.Thor
import fi.voima.thor.core.TopScreen
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.str
import fi.voima.thor.panel.controls.ThorControlState
import fi.voima.thor.panel.controls.VolumeStep
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.Replay
import fi.voima.thor.ui.percent
import java.util.concurrent.Executors

/** Runs a [ShortcutPick], for the controller shortcuts and for the AYN button. */
object ShortcutActions {
    /** Root calls and binder calls wait, and one shortcut follows another in order. */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "voima-actions").apply { isDaemon = true } }

    private val main = Handler(Looper.getMainLooper())

    fun install(context: Context) {
        val app = context.applicationContext
        PanelRuntime.get(app).onShortcutAction = { run(app, it) }
    }

    /** From any thread: most actions open a window or read what the panel shows, so they start on the main one. */
    fun run(app: Context, pick: ShortcutPick) {
        if (Looper.myLooper() == Looper.getMainLooper()) start(app, pick) else main.post { start(app, pick) }
    }

    private fun start(app: Context, pick: ShortcutPick) {
        val panel = PanelRuntime.get(app)
        val display = if (panel.controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY
        when (pick.action) {
            ShortcutAction.HOME -> open(app, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), display, str(R.string.home))
            ShortcutAction.BACK -> worker.execute {
                if (HelperClient.of(app).key(KeyEvent.KEYCODE_BACK).isFailure) RootClient.shared.exec("input keyevent ${KeyEvent.KEYCODE_BACK}")
            }
            ShortcutAction.RECENT_APPS -> panel.openRecents()
            ShortcutAction.CLOSE_APP -> worker.execute { closeApp(app, TopScreen.activeApp(app)) }
            ShortcutAction.CLOSE_TOP_APP -> worker.execute { closeApp(app, TopScreen.app(app, Thor.TOP_DISPLAY)) }
            ShortcutAction.CLOSE_BOTTOM_APP -> worker.execute { closeApp(app, TopScreen.app(app, Thor.BOTTOM_DISPLAY)) }
            ShortcutAction.OPEN_APP -> pick.app?.let { pkg ->
                val start = app.packageManager.getLaunchIntentForPackage(pkg)
                if (start == null) panel.emitToast(str(R.string.couldnt_open_x, appName(app, pkg))) else open(app, start, display, appName(app, pkg))
            }
            ShortcutAction.SETTINGS -> panel.openAndroidSettings()
            ShortcutAction.NOTHING -> Unit

            ShortcutAction.PANEL -> panel.onRequestTogglePanel?.invoke()
            ShortcutAction.SWAP_SCREENS -> panel.swapScreens()
            ShortcutAction.BOTTOM_SCREEN -> panel.toggleBottomScreen()
            ShortcutAction.KEYBOARD -> panel.pressTile(PanelTile.KEYBOARD)
            ShortcutAction.BRIGHTER -> brightness(panel, BRIGHTNESS_STEP)
            ShortcutAction.DIMMER -> brightness(panel, -BRIGHTNESS_STEP)
            ShortcutAction.ULTRA_BLACK ->
                if (PanelTile.ULTRA_BLACK.key in panel.computeSupportedTileKeys()) flip(panel, PanelTile.ULTRA_BLACK) { ultraBlack }
                else panel.emitToast(str(R.string.couldnt_change_ultra_black))
            ShortcutAction.SCREENS_OFF -> panel.pressTile(PanelTile.DISPLAYS_OFF)
            ShortcutAction.SLEEP -> panel.pressTile(PanelTile.SLEEP)

            ShortcutAction.SAVE_CLIP -> Replay.get(app).saveFromShortcut()
            ShortcutAction.SCREENSHOT -> panel.takeScreenshot()
            ShortcutAction.RECORD -> panel.toggleRecording()

            ShortcutAction.VOLUME_UP -> stepVolume(app, panel, 1)
            ShortcutAction.VOLUME_DOWN -> stepVolume(app, panel, -1)
            ShortcutAction.MUTE -> volume(app, AudioManager.ADJUST_TOGGLE_MUTE)
            ShortcutAction.MIC_MUTE -> flip(panel, PanelTile.MIC_MUTE) { micMuted }
            ShortcutAction.PLAY_PAUSE -> media(app, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            ShortcutAction.NEXT_TRACK -> media(app, KeyEvent.KEYCODE_MEDIA_NEXT)
            ShortcutAction.PREVIOUS_TRACK -> media(app, KeyEvent.KEYCODE_MEDIA_PREVIOUS)

            ShortcutAction.QUICK_MENU -> VoimaPower.toggleQuickMenu(app, panel::emitToast)
            // There is no such tile on a Thor Lite or next to another power app, and no overlay either.
            ShortcutAction.OVERLAY -> HostTilesContract.delegate?.takeIf { HostTileId.PERF_OVERLAY in it.tiles.value }?.press(HostTileId.PERF_OVERLAY)
            ShortcutAction.POWER_MODE -> panel.nextPerformanceMode()
            ShortcutAction.FAN -> panel.nextFanMode()
            ShortcutAction.REFRESH_RATE -> panel.pressTile(PanelTile.REFRESH_RATE)
            ShortcutAction.LIGHTS -> LightsPanelContract.delegate?.let { lights ->
                val on = lights.state.value.sticksOn
                lights.setSticks(!on)
                say(panel, PanelTile.AMBIENT_LIGHT, !on)
            }
            ShortcutAction.CLEAN_MEMORY -> panel.runCleanMemory()

            ShortcutAction.WIFI -> flip(panel, PanelTile.WIFI) { wifiEnabled }
            ShortcutAction.BLUETOOTH -> flip(panel, PanelTile.BLUETOOTH) { bluetoothEnabled }
            ShortcutAction.DO_NOT_DISTURB -> flip(panel, PanelTile.DO_NOT_DISTURB) { dndEnabled }
        }
    }

    /** Reads first: with the panel closed nothing follows these. For the same reason a message says what changed. */
    private fun flip(panel: PanelRuntime, tile: PanelTile, read: ThorControlState.() -> Boolean) = worker.execute {
        panel.controls.refreshAll(includePrivilegedCast = false, includePrivilegedMic = tile == PanelTile.MIC_MUTE)
        val on = !panel.controls.state.value.read()
        panel.pressTile(tile)
        say(panel, tile, on)
    }

    private fun brightness(panel: PanelRuntime, by: Int) = worker.execute {
        panel.controls.refreshAll(includePrivilegedCast = false)
        panel.stepBrightness(by)
    }

    private fun say(panel: PanelRuntime, tile: PanelTile, on: Boolean) =
        panel.emitToast(str(if (on) R.string.x_is_on else R.string.x_is_off, tile.defaultLabel))

    private fun open(app: Context, intent: Intent, display: Int, name: String) {
        runCatching {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle())
        }.onFailure { PanelRuntime.get(app).emitToast(str(R.string.couldnt_open_x, name)) }
    }

    /** Without the tile's question: the player gave a button to it. */
    private fun closeApp(app: Context, open: Result<String?>) {
        val panel = PanelRuntime.get(app)
        val pkg = open.getOrElse {
            panel.emitToast(str(R.string.close_game_needs_root_which_is_not_answering))
            return
        }
        if (pkg == null) {
            panel.emitToast(str(R.string.no_app_is_open))
            return
        }
        val closed = RootClient.shared.exec("am force-stop ${RootClient.quote(pkg)}").isSuccess
        panel.emitToast(str(if (closed) R.string.closed_x else R.string.could_not_close_x_root_is_not_answering, appName(app, pkg)))
    }

    fun appName(app: Context, pkg: String): String = runCatching {
        app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /**
     * The screens' volume together while they go together on the panel, else the one of the screen in use, as [brightness] does.
     * Android's bar shows only its own volume, so a change of the bottom screen's is said.
     */
    private fun stepVolume(app: Context, panel: PanelRuntime, by: Int) = worker.execute {
        val audio = app.getSystemService(AudioManager::class.java)
        // Android's step up would unmute and raise in one go, and take the top screen away from the bottom one.
        if (by > 0 && audio.isStreamMute(AudioManager.STREAM_MUSIC)) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        }
        val step = if (by > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        // Muted and turned down: a new level for both would switch the sound on.
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) return@execute volume(app, step)
        panel.controls.stepVolume(by) { screen, level ->
            when (screen) {
                VolumeStep.TOP -> volume(app, step)
                VolumeStep.BOTTOM -> panel.emitToast(str(R.string.bottom_screen_x, percent(level)))
                VolumeStep.BOTH -> {
                    volume(app, AudioManager.ADJUST_SAME)
                    panel.emitToast(str(R.string.both_screens_x, percent(level)))
                }
            }
        }
    }

    private fun volume(app: Context, change: Int) =
        app.getSystemService(AudioManager::class.java).adjustStreamVolume(AudioManager.STREAM_MUSIC, change, AudioManager.FLAG_SHOW_UI)

    private fun media(app: Context, key: Int) {
        val audio = app.getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }

    private const val BRIGHTNESS_STEP = 10
}
