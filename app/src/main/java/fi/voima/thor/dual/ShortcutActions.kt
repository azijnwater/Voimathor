package fi.voima.thor.dual

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import fi.voima.thor.R
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.ShortcutScreen
import fi.voima.thor.core.Thor
import fi.voima.thor.core.TopScreen
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.str
import fi.voima.thor.panel.controls.ThorControlState
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.controls.VolumeStep
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.root.OpenTask
import fi.voima.thor.panel.root.RecentTasks
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.recents.RootAnswer
import fi.voima.thor.replay.Replay
import fi.voima.thor.sleep.VoimaSleep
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
        if (pick.action in Thor.profile.missingActions) return
        val panel = PanelRuntime.get(app)
        val display = if (panel.controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY
        val opensBelow = pick.action == ShortcutAction.HOME_BOTTOM || pick.action == ShortcutAction.OPEN_APP && pick.screen == ShortcutScreen.BOTTOM
        if (opensBelow && panel.controls.state.value.bottomUnused) {
            panel.onRequestUnusedBottomScreen?.let { turnOn -> return turnOn { start(app, pick) } }
        }
        pick.screen?.let { screen ->
            if (HomeApps.screensOn(setOf(screen.display), panel.controls.state.value.displayMode).isEmpty()) {
                return panel.emitToast(str(R.string.x_is_off, screen.label))
            }
        }
        when (pick.action) {
            ShortcutAction.HOME -> open(app, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), display, str(R.string.home_screen))
            ShortcutAction.HOME_TOP -> openHome(app, panel, setOf(Thor.TOP_DISPLAY))
            ShortcutAction.HOME_BOTTOM -> openHome(app, panel, setOf(Thor.BOTTOM_DISPLAY))
            ShortcutAction.HOME_BOTH -> openHome(app, panel, setOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY))
            ShortcutAction.BACK -> worker.execute {
                if (HelperClient.of(app).key(KeyEvent.KEYCODE_BACK).isFailure) RootClient.shared.exec("input keyevent ${KeyEvent.KEYCODE_BACK}")
            }
            ShortcutAction.RECENT_APPS -> panel.openRecents()
            ShortcutAction.CLOSE_APP -> worker.execute { closeApp(app, TopScreen.activeApp(app)) }
            ShortcutAction.CLOSE_TOP_APP -> worker.execute { closeApp(app, TopScreen.app(app, Thor.TOP_DISPLAY)) }
            ShortcutAction.CLOSE_BOTTOM_APP -> worker.execute { closeApp(app, TopScreen.app(app, Thor.BOTTOM_DISPLAY)) }
            ShortcutAction.CLEAR_ALL_TASKS -> panel.runClearAllTasks()
            ShortcutAction.OPEN_APP -> pick.app?.let { pkg ->
                val start = app.packageManager.getLaunchIntentForPackage(pkg)
                if (start == null) return panel.emitToast(str(R.string.couldnt_open_x, appName(app, pkg)))
                // The panel would cover it.
                if (pick.screen == ShortcutScreen.BOTTOM) panel.onRequestDismissOverlay?.invoke(false)
                open(app, start, pick.screen?.display ?: display, appName(app, pkg))
            }
            ShortcutAction.SETTINGS -> panel.openAndroidSettings()
            ShortcutAction.QUICK_SETTINGS -> openQuickSettings(panel)
            ShortcutAction.NOTHING, ShortcutAction.LEAVE -> Unit

            ShortcutAction.PANEL -> panel.onRequestTogglePanel?.invoke()
            ShortcutAction.SWAP_SCREENS -> panel.swapScreens()
            ShortcutAction.SWITCH_CONTROLS -> worker.execute { switchControls(app, panel, pick.screen) }
            ShortcutAction.BOTTOM_SCREEN -> panel.toggleBottomScreen()
            ShortcutAction.KEYBOARD -> panel.pressTile(PanelTile.KEYBOARD)
            ShortcutAction.BRIGHTER -> brightness(panel, BRIGHTNESS_STEP, pick.screen)
            ShortcutAction.DIMMER -> brightness(panel, -BRIGHTNESS_STEP, pick.screen)
            ShortcutAction.ULTRA_BLACK ->
                if (PanelTile.ULTRA_BLACK.key in panel.computeSupportedTileKeys()) {
                    flip(panel, PanelTile.ULTRA_BLACK, ShortcutAction.ULTRA_BLACK) { ultraBlack }
                } else {
                    panel.emitToast(str(R.string.couldnt_change_ultra_black))
                }
            ShortcutAction.SCREENS_OFF -> panel.pressTile(PanelTile.DISPLAYS_OFF)
            ShortcutAction.SLEEP -> panel.pressTile(PanelTile.SLEEP)
            ShortcutAction.MANAGE_SLEEP -> if (VoimaSleep.standaloneInstalled(app)) {
                panel.emitToast(str(R.string.off_another_sleep_app_is_installed))
            } else {
                val on = !VoimaSleep.settings(app).value.enabled
                VoimaSleep.setEnabled(app, on)
                say(panel, PanelTile.MANAGE_SLEEP, on)
            }

            ShortcutAction.SAVE_CLIP -> Replay.get(app).saveFromShortcut()
            ShortcutAction.SCREENSHOT -> panel.takeScreenshot()
            ShortcutAction.RECORD -> panel.toggleRecording()

            ShortcutAction.VOLUME_UP -> stepVolume(app, panel, 1, pick.screen)
            ShortcutAction.VOLUME_DOWN -> stepVolume(app, panel, -1, pick.screen)
            ShortcutAction.MUTE -> worker.execute {
                // Android's volume bar knows only the top screen, so a message tells it for both.
                panel.emitToast(str(if (panel.controls.toggleMuteAll()) R.string.sound_off else R.string.sound_on))
            }
            ShortcutAction.MIC_MUTE -> flip(panel, PanelTile.MIC_MUTE, ShortcutAction.MIC_MUTE) { micMuted }
            ShortcutAction.PLAY_PAUSE -> media(app, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            ShortcutAction.NEXT_TRACK -> media(app, KeyEvent.KEYCODE_MEDIA_NEXT)
            ShortcutAction.PREVIOUS_TRACK -> media(app, KeyEvent.KEYCODE_MEDIA_PREVIOUS)

            ShortcutAction.QUICK_MENU -> VoimaPower.toggleQuickMenu(app, panel::emitToast)
            // There is no such tile on a Thor Lite or next to another power app, and no overlay either.
            ShortcutAction.OVERLAY -> HostTilesContract.delegate?.takeIf { HostTileId.PERF_OVERLAY in it.tiles.value }?.press(HostTileId.PERF_OVERLAY)
            ShortcutAction.POWER_MODE -> panel.nextPerformanceMode()
            ShortcutAction.FAN -> panel.nextFanMode()
            ShortcutAction.REFRESH_RATE -> panel.pressTile(PanelTile.REFRESH_RATE)
            ShortcutAction.LIGHTS -> LightsPanelContract.delegate?.toggleSticks { on -> say(panel, PanelTile.AMBIENT_LIGHT, on) }
            ShortcutAction.CLEAN_MEMORY -> panel.runCleanMemory()

            ShortcutAction.WIFI -> flip(panel, PanelTile.WIFI, ShortcutAction.WIFI) { wifiEnabled }
            ShortcutAction.BLUETOOTH -> flip(panel, PanelTile.BLUETOOTH, ShortcutAction.BLUETOOTH) { bluetoothEnabled }
            ShortcutAction.DO_NOT_DISTURB -> flip(panel, PanelTile.DO_NOT_DISTURB, ShortcutAction.DO_NOT_DISTURB) { dndEnabled }
            ShortcutAction.TAILSCALE -> HostTilesContract.delegate?.let { tiles ->
                if (HostTileId.TAILSCALE in tiles.tiles.value) tiles.press(HostTileId.TAILSCALE)
                else panel.emitToast(str(R.string.tailscale_is_not_installed))
            }
        }
    }

    internal fun refreshControlFor(controls: ThorSystemControls, action: ShortcutAction, screen: ShortcutScreen? = null) {
        when (action) {
            ShortcutAction.WIFI,
            ShortcutAction.BLUETOOTH,
            ShortcutAction.DO_NOT_DISTURB,
            -> controls.onExternalConnectivityChanged()
            ShortcutAction.ULTRA_BLACK -> controls.refreshUltraBlack()
            ShortcutAction.MIC_MUTE -> controls.onExternalMicrophoneMuteChanged()
            ShortcutAction.BRIGHTER,
            ShortcutAction.DIMMER,
            -> controls.refreshDisplayAndBrightness(bottomToo = screen == ShortcutScreen.BOTTOM)
            else -> Unit
        }
    }

    /** Reads first: with the panel closed nothing follows these. For the same reason a message says what changed. */
    private fun flip(
        panel: PanelRuntime,
        tile: PanelTile,
        action: ShortcutAction,
        read: ThorControlState.() -> Boolean,
    ) = worker.execute {
        refreshControlFor(panel.controls, action)
        val on = !(panel.askedFor(tile) ?: panel.controls.state.value.read())
        panel.pressTile(tile)
        say(panel, tile, on)
    }

    /** To [screen], or without one to the other screen. The way back to Auto is the Focus Mode tile. */
    private fun switchControls(app: Context, panel: PanelRuntime, screen: ShortcutScreen?) {
        if (panel.controls.state.value.displayMode != DisplayMode.DUAL) return panel.emitToast(str(R.string.switching_the_controls_needs_both_screens))
        val now = when (screen) {
            ShortcutScreen.TOP -> DisplayMode.FOCUS_TOP.takeIf { panel.controls.setFocusLock(it) }
            ShortcutScreen.BOTTOM -> DisplayMode.FOCUS_BOTTOM.takeIf { panel.controls.setFocusLock(it) }
            null -> panel.controls.switchFocus(inUse = { HelperClient.of(app).focusedDisplay().getOrDefault(Thor.TOP_DISPLAY) })
        }
        panel.emitToast(
            when (now) {
                DisplayMode.FOCUS_TOP -> str(R.string.controls_x, str(R.string.top_screen))
                DisplayMode.FOCUS_BOTTOM -> str(R.string.controls_x, str(R.string.bottom_screen))
                else -> str(R.string.couldnt_change_focus_mode)
            },
        )
    }

    /** A step for both screens or the one in use shows by itself. One for a picked screen says the level, as that can be the other one. */
    private fun brightness(panel: PanelRuntime, by: Int, screen: ShortcutScreen?) = worker.execute {
        refreshControlFor(panel.controls, if (by > 0) ShortcutAction.BRIGHTER else ShortcutAction.DIMMER, screen)
        panel.stepBrightness(by, screen)
        val now = panel.controls.state.value
        when (screen) {
            ShortcutScreen.TOP -> panel.emitToast(str(R.string.top_screen_x, percent(now.topBrightness)))
            ShortcutScreen.BOTTOM -> panel.emitToast(str(R.string.bottom_screen_x, percent(now.bottomBrightness)))
            null -> Unit
        }
    }

    private fun say(panel: PanelRuntime, tile: PanelTile, on: Boolean) =
        panel.emitToast(str(if (on) R.string.x_is_on else R.string.x_is_off, tile.defaultLabel))

    private fun openQuickSettings(panel: PanelRuntime) {
        if (panel.controls.state.value.displayMode == DisplayMode.BOTTOM_ONLY) {
            panel.emitToast(str(R.string.x_is_off, str(R.string.top_screen)))
            return
        }
        worker.execute {
            if (!openQuickSettingsShade { RootClient.shared.exec(it).isSuccess }) {
                panel.emitToast(str(R.string.couldnt_open_x, str(R.string.quick_settings)))
            }
        }
    }

    /** Android 13's StatusBarManagerService.expandSettingsPanel has no display parameter and always opens on Display 0 (top screen). */
    internal fun openQuickSettingsShade(exec: (String) -> Boolean): Boolean =
        exec("cmd statusbar expand-settings")

    private fun open(app: Context, intent: Intent, display: Int, name: String) {
        startOn(app, intent, display).onFailure { PanelRuntime.get(app).emitToast(str(R.string.couldnt_open_x, name)) }
    }

    private fun startOn(app: Context, intent: Intent, display: Int): Result<Unit> = runCatching {
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle())
    }

    /** For the Home button, from any thread. False when nothing opened: no app is picked for [display], it is gone or it refused. */
    internal fun openHomeApp(app: Context, panel: PanelRuntime, display: Int): Boolean {
        if (HomeApps.screensOn(setOf(display), panel.controls.state.value.displayMode).isEmpty()) return false
        val start = HomeApps.startOf(app, panel.homeApp(display), display) ?: return false
        return startOn(app, start, display).onFailure { Log.w(TAG, "home app", it) }.isSuccess
    }

    private fun openHome(app: Context, panel: PanelRuntime, wanted: Set<Int>) {
        val screens = HomeApps.screensOn(wanted, panel.controls.state.value.displayMode)
        // Only one was asked for, and that one is dark.
        if (screens.isEmpty()) {
            val screen = if (Thor.TOP_DISPLAY in wanted) R.string.top_screen else R.string.bottom_screen
            return panel.emitToast(str(R.string.x_is_off, str(screen)))
        }
        panel.recentApps.dismiss(top = Thor.TOP_DISPLAY in screens)
        // The panel would cover it, and the Home button closes the panel too.
        if (Thor.BOTTOM_DISPLAY in screens) panel.onRequestDismissOverlay?.invoke(false)
        screens.forEach { display ->
            val picked = panel.homeApp(display)
            val start = HomeApps.startOf(app, picked, display)
            if (start != null) open(app, start, display, appName(app, picked!!))
            else open(app, HomeApps.androidsOwn(app, display), display, str(R.string.home_screen))
        }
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
        val closed = closePackage(app, pkg)
        panel.emitToast(str(if (closed) R.string.closed_x else R.string.could_not_close_x_root_is_not_answering, appName(app, pkg)))
    }

    /** Removes every Recent apps task of [pkg] and force-stops it so it leaves both the screen and Recents. */
    internal fun closePackage(app: Context, pkg: String): Boolean {
        val panel = PanelRuntime.get(app)
        val root = panel.recentsRoot
        return closePackage(
            pkg = pkg,
            listTasks = root::list,
            removeTask = { id -> root.act(RecentTasks.CLOSE, id) },
            homeIfBare = panel.recentApps::homeIfBare,
            forceStop = { p -> RootClient.shared.exec("am force-stop ${RootClient.quote(p)}").isSuccess },
        )
    }

    internal fun closePackage(
        pkg: String,
        listTasks: () -> List<OpenTask>?,
        removeTask: (Int) -> RootAnswer?,
        homeIfBare: (Int) -> Unit = {},
        forceStop: (String) -> Boolean,
    ): Boolean {
        val answers = listTasks().orEmpty().filter { it.app == pkg }.mapNotNull { removeTask(it.id) }
        answers.forEach { homeIfBare(it.emptied) }
        val removed = answers.any { it.result == RecentTasks.DONE }
        val stopped = forceStop(pkg)
        return removed || stopped
    }

    fun appName(app: Context, pkg: String): String = runCatching {
        app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /**
     * Both screens' volume while it is linked, else the one of the [picked] screen or of the one in use.
     * Android's bar shows the level when the top screen changes, also together with the bottom one. It doesn't know the
     * bottom screen's own volume, so that one is said.
     */
    private fun stepVolume(app: Context, panel: PanelRuntime, by: Int, picked: ShortcutScreen?) = worker.execute {
        val only = picked.takeIf { !panel.controls.volumesLinked }
        if (only == ShortcutScreen.BOTTOM) {
            panel.controls.stepBottomVolume(by) { panel.emitToast(str(R.string.bottom_screen_x, percent(it))) }
            return@execute
        }
        val audio = app.getSystemService(AudioManager::class.java)
        // Android's step up would unmute and raise in one go, and take the top screen away from the bottom one.
        if (by > 0 && (only == ShortcutScreen.TOP || !panel.controls.endMuteAll()) && audio.isStreamMute(AudioManager.STREAM_MUSIC)) {
            panel.controls.unmuteTop()
        }
        val step = if (by > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        // Muted and turned down: a new level for both would switch the sound on.
        if (only == ShortcutScreen.TOP || audio.isStreamMute(AudioManager.STREAM_MUSIC)) return@execute volume(app, step)
        panel.controls.stepVolume(by) { screen, level ->
            when (screen) {
                VolumeStep.TOP -> volume(app, step)
                VolumeStep.BOTTOM -> panel.emitToast(str(R.string.bottom_screen_x, percent(level)))
                VolumeStep.BOTH -> volume(app, AudioManager.ADJUST_SAME)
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

    private const val TAG = "VoimaShortcuts"
    private const val BRIGHTNESS_STEP = 10
}
