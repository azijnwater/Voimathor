package fi.voima.thor.dual

import fi.voima.thor.core.Words
import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import fi.voima.thor.panel.host.PanelGameScope
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTileOption
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.HostTilesDelegate
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.TopScreen
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.power.auto.FrameGenText
import fi.voima.thor.power.auto.FrameOffer
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.UsageStatsEvents
import fi.voima.thor.power.overlay.PowerOverlays
import fi.voima.thor.power.overlay.QuickMenu
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.service.StandaloneWatch
import fi.voima.thor.sleep.Tailscale
import fi.voima.thor.sleep.VoimaSleep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.Inet4Address

/**
 * The panel tiles whose work Voimathor does ([HostTilesContract]): Mute, Night light, Performance overlay, Close game,
 * FPS target, Wireless debugging, Sleep, Manage sleep and Tailscale. Each shows its live state; Close game asks for a second press before it
 * force-stops anything.
 */
object HostPanelTiles {
    fun install(context: Context) {
        if (HostTilesContract.delegate == null) HostTilesContract.install(Delegate(context.applicationContext))
    }

    private class Delegate(private val app: Context) : HostTilesDelegate {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val audio = app.getSystemService(AudioManager::class.java)
        private val muted = MutableStateFlow(readMuted())
        private val night = MutableStateFlow(readNight())
        private val power = VoimaPower.of(app)
        /** Null while another power app is installed or on a Thor Lite (power stays off): no overlay tile then. */
        private val overlay = MutableStateFlow<Boolean?>(null)
        private val armed = MutableStateFlow<TopApp?>(null)
        private val adbWifi = MutableStateFlow(readAdbWifi())
        /** Null when [overlay] is: no FPS target tile then. */
        private val fps = MutableStateFlow<FpsTile?>(null)
        private val sleep = VoimaSleep.settings(app)
        private val otherSleepApp = MutableStateFlow(VoimaSleep.standaloneInstalled(app))
        /** Null while another sleep app is installed: Manage sleep does nothing then, so there is no tile. */
        private val manageSleep = combine(sleep, otherSleepApp) { s, other -> s.enabled.takeIf { !other } }
        /** Null while Tailscale isn't installed: no tile then. */
        private val tailscale = MutableStateFlow(TailscaleTile(connected = false).takeIf { VoimaSleep.tailscaleInstalled(app) })
        /** A look that began before a press must not end after it. */
        private val tailscaleLock = Mutex()
        private var disarm: Job? = null
        private var adbWifiJob: Job? = null
        private val closeGameMutex = Mutex()

        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

        override val tiles = combine(
            combine(muted, night, overlay, armed) { m, n, o, a -> Base(m, n, o, a) }, fps, adbWifi,
            combine(manageSleep, tailscale) { s, t -> s to t }, Words.language,
        ) { b, f, w, (s, t), _ -> look(b, f, w, s, t) }
            .stateIn(scope, SharingStarted.Eagerly, look(Base(muted.value, night.value, null, null), null, adbWifi.value, sleep.value.enabled.takeIf { !otherSleepApp.value }, tailscale.value))

        init {
            val main = Handler(Looper.getMainLooper())
            ContextCompat.registerReceiver(
                app,
                object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) {
                        muted.value = readMuted()
                        if (!muted.value) PanelRuntime.get(app).controls.topSounds()
                    }
                },
                IntentFilter().apply {
                    addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
                    addAction("android.media.VOLUME_CHANGED_ACTION")
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(NIGHT_DISPLAY_ACTIVATED),
                false,
                object : ContentObserver(main) {
                    override fun onChange(selfChange: Boolean) { night.value = readNight() }
                },
            )
            app.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(ADB_WIFI_ENABLED),
                false,
                object : ContentObserver(main) {
                    override fun onChange(selfChange: Boolean) { adbWifi.value = readAdbWifi() }
                },
            )
            StandaloneWatch.register(app, Conflict.SLEEP.pkgs) { otherSleepApp.value = VoimaSleep.standaloneInstalled(app) }
            StandaloneWatch.register(app, setOf(Tailscale.PACKAGE)) { lookAtTailscale() }
            scope.launch {
                power.state.collect { st ->
                    val shown = st.blocked != Blocked.STANDALONE && st.blocked != Blocked.LITE
                    overlay.value = QuickMenu.scopedOverlay(st.settings, st.game).takeIf { shown }
                    fps.value = if (shown) fpsTile(st) else null
                }
            }
        }

        private data class Base(val muted: Boolean, val night: Boolean, val overlay: Boolean?, val armed: TopApp?)

        private fun look(b: Base, f: FpsTile?, w: Boolean, manageSleep: Boolean?, t: TailscaleTile?) = buildMap {
            put(HostTileId.MUTE, HostTileState(active = b.muted, label = PanelTile.MUTE.defaultLabel))
            put(HostTileId.NIGHT_LIGHT, HostTileState(active = b.night, label = PanelTile.NIGHT_LIGHT.defaultLabel))
            if (b.overlay != null) put(HostTileId.PERF_OVERLAY, HostTileState(active = b.overlay, label = PanelTile.PERF_OVERLAY.defaultLabel))
            put(HostTileId.CLOSE_GAME, HostTileState(active = b.armed != null, label = closeGameLabel(PanelTile.CLOSE_GAME.defaultLabel, b.armed?.label)))
            if (f != null) {
                put(
                    HostTileId.FPS_TARGET,
                    HostTileState(
                        active = f.auto,
                        label = fpsLabel(f.fps),
                        options = listOfNotNull(f.general?.let { HostTileOption(PanelGameScope.GENERAL, QuickMenu.useGlobal(fpsLabel(it))) }) +
                            f.offers.reversed().map { HostTileOption(it.share.divisor, fpsLabel(it.fps)) },
                        selected = if (f.usesGlobal && f.general != null) PanelGameScope.GENERAL else f.running.divisor,
                        note = fpsNote(f.auto, f.gameInFront, f.frameGenNote, f.gameScoped),
                        badge = f.frameGen,
                    ),
                )
            }
            put(HostTileId.WIRELESS_DEBUGGING, HostTileState(active = w, label = PanelTile.WIRELESS_DEBUGGING.defaultLabel))
            put(HostTileId.SLEEP, HostTileState(active = false, label = PanelTile.SLEEP.defaultLabel))
            if (manageSleep != null) put(HostTileId.MANAGE_SLEEP, HostTileState(active = manageSleep, label = PanelTile.MANAGE_SLEEP.defaultLabel))
            if (t != null) {
                val label = if (t.changing && !t.connected) str(R.string.connecting) else PanelTile.TAILSCALE.defaultLabel
                put(HostTileId.TAILSCALE, HostTileState(active = t.connected, label = label))
            }
        }

        override fun press(id: HostTileId) {
            when (id) {
                HostTileId.MUTE -> {
                    val on = !readMuted()
                    PanelRuntime.get(app).controls.run { if (on) muteTop() else unmuteTop() }
                    muted.value = readMuted()
                }
                HostTileId.NIGHT_LIGHT -> scope.launch {
                    val on = !readNight()
                    if (!runCatching { Settings.Secure.putInt(app.contentResolver, NIGHT_DISPLAY_ACTIVATED, if (on) 1 else 0) }.getOrDefault(false)) {
                        RootClient.shared.run("settings put secure $NIGHT_DISPLAY_ACTIVATED ${if (on) 1 else 0}")
                    }
                    val actual = readNight()
                    night.value = actual
                    if (actual != on) {
                        messages.tryEmit(str(R.string.couldnt_change_night_light))
                    }
                }
                HostTileId.PERF_OVERLAY -> toggleOverlay()
                HostTileId.CLOSE_GAME -> {
                    // What the press answers is what the tile asked when it was made, not once root has replied.
                    val question = armed.value
                    if (question != null && SystemClock.elapsedRealtime() - question.askedAtMs < DOUBLE_TAP_MS) return
                    scope.launch { closeGame(question) }
                }
                // The panel opens the tile's menu; without a readable rate there is nothing to pick.
                HostTileId.FPS_TARGET -> messages.tryEmit(str(R.string.cannot_read_the_screens_refresh_rate))
                HostTileId.WIRELESS_DEBUGGING -> {
                    adbWifiJob?.cancel()
                    adbWifiJob = scope.launch { toggleAdbWifi() }
                }
                HostTileId.SLEEP -> scope.launch {
                    val locked = runCatching { PanelRuntime.get(app).bridge.lockScreen() }.getOrDefault(false)
                    if (!locked) {
                        val fallbackOk = RootClient.shared.exec("input keyevent 223").isSuccess
                        if (!fallbackOk) {
                            messages.tryEmit(str(R.string.couldnt_put_thor_to_sleep))
                        }
                    }
                }
                HostTileId.MANAGE_SLEEP -> VoimaSleep.setEnabled(app, !sleep.value.enabled)
                HostTileId.TAILSCALE -> {
                    val now = tailscale.value ?: return
                    // An impatient second press doesn't undo the first.
                    if (now.changing || !tailscale.compareAndSet(now, now.copy(changing = true))) return
                    scope.launch { toggleTailscale() }
                }
            }
        }

        override fun refresh() {
            muted.value = readMuted()
            night.value = readNight()
            adbWifi.value = readAdbWifi()
            lookAtTailscale()
        }

        override fun onVpnChanged() = lookAtTailscale()

        override fun onPanelHidden() {
            disarm?.cancel()
            disarm = null
            armed.value = null
            adbWifiJob?.cancel()
            adbWifiJob = null
        }

        override fun choose(id: HostTileId, option: Int) {
            if (id != HostTileId.FPS_TARGET) return
            val share = FrameShare.entries.firstOrNull { it.divisor == option }
            if (share == null && option != PanelGameScope.GENERAL) return
            val st = power.state.value
            QuickMenu.shareWrites(st.settings, st.game, share).forEach(PowerOverlays.writesTo(power)::apply)
        }

        /** Root is asked only while a VPN is up and the tile is on the panel. */
        private fun lookAtTailscale() {
            scope.launch {
                tailscaleLock.withLock {
                    val seen = when {
                        !VoimaSleep.tailscaleInstalled(app) -> null
                        PanelTile.TAILSCALE.key !in PanelRuntime.get(app).getTileOrderState().enabledKeys() -> TailscaleTile(connected = false)
                        else -> TailscaleTile(connected = VoimaSleep.tailscaleConnected(app) == true)
                    }
                    tailscale.update { if (it?.changing == true) it else seen }
                }
            }
        }

        private suspend fun toggleTailscale() {
            val message = tailscaleLock.withLock {
                val was = VoimaSleep.tailscaleConnected(app)
                if (was == null) {
                    tailscale.value = TailscaleTile(connected = false)
                    return@withLock str(R.string.tailscale_needs_root_which_is_not)
                }
                tailscale.value = TailscaleTile(was, changing = true)
                val done = VoimaSleep.connectTailscale(app, !was)
                tailscale.value = TailscaleTile(connected = was != done)
                when {
                    !done -> str(if (was) R.string.couldnt_disconnect_tailscale else R.string.tailscale_didnt_connect)
                    PanelRuntime.get(app).onScreen(PanelTile.TAILSCALE) -> null
                    else -> str(if (was) R.string.x_is_off else R.string.x_is_on, PanelTile.TAILSCALE.defaultLabel)
                }
            }
            if (message != null) messages.tryEmit(message)
        }

        private suspend fun toggleAdbWifi() {
            val on = !readAdbWifi()
            val ok = RootClient.shared.exec("settings put global $ADB_WIFI_ENABLED ${if (on) 1 else 0}").isSuccess
            if (!ok) {
                messages.tryEmit(str(R.string.wireless_debugging_needs_root_which_is_not))
                return
            }
            if (!on) {
                VoimaSleep.forgetWirelessDebugging(app)
                adbWifi.value = readAdbWifi()
                return
            }
            // adbd picks a new port each time; Android turns the setting back off when Wi-Fi is not connected.
            var port: String? = null
            for (i in 1..10) {
                delay(300)
                port = RootClient.shared.run("getprop service.adb.tls.port")?.trim()?.takeIf { it.isNotEmpty() && it != "0" }
                if (port != null || !readAdbWifi()) break
            }
            adbWifi.value = readAdbWifi()
            messages.tryEmit(
                when {
                    // On a network it doesn't know, Android turns it off, asks, and turns it on again itself.
                    !adbWifi.value && wifiAddress() != null -> str(R.string.wireless_debugging_allow)
                    !adbWifi.value -> str(R.string.wireless_debugging_needs_a_wi_fi_connection)
                    port == null -> str(R.string.wireless_debugging_on)
                    else -> {
                        val ip = wifiAddress()
                        if (ip != null) str(R.string.wireless_debugging_on_x_x, ip, port) else str(R.string.wireless_debugging_on_port_x, port)
                    }
                },
            )
        }

        private fun wifiAddress(): String? = runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            cm.allNetworks.firstNotNullOfOrNull { n ->
                if (cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return@firstNotNullOfOrNull null
                cm.getLinkProperties(n)?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
            }
        }.getOrNull()

        private fun toggleOverlay() {
            if (overlay.value == true) {
                setOverlay(false)
                return
            }
            // Turning it on the first time needs two grants only Voimathor's Power > Overlay page can ask for.
            if (!Settings.canDrawOverlays(app) || !UsageStatsEvents.usageAccess(app)) {
                messages.tryEmit(str(R.string.turn_the_overlay_on_once_in_voimathor_power))
                return
            }
            setOverlay(true)
        }

        private fun setOverlay(on: Boolean) {
            val st = power.state.value
            QuickMenu.overlayTileWrites(st.settings, st.game, on).forEach(PowerOverlays.writesTo(power)::apply)
        }

        /** Asks about the app on the top screen, or closes it when the press answered [question]. */
        private suspend fun closeGame(question: TopApp?) = closeGameMutex.withLock {
            val target = armed.value
            // Pressed before the question showed, or answered after it was gone.
            if (target != question) return
            if (target != null) {
                disarm?.cancel()
                disarm = null
                armed.value = null
                val currentPkg = TopScreen.app(app).getOrElse {
                    messages.tryEmit(str(R.string.close_game_needs_root_which_is_not_answering))
                    return
                }
                if (currentPkg != target.packageName) {
                    messages.tryEmit(str(R.string.top_app_changed_cancelled))
                    return
                }
                val ok = ShortcutActions.closePackage(app, target.packageName)
                messages.tryEmit(if (ok) str(R.string.closed_x, target.label) else str(R.string.could_not_close_x_root_is_not_answering, target.label))
                return
            }
            val pkg = TopScreen.app(app).getOrElse {
                messages.tryEmit(str(R.string.close_game_needs_root_which_is_not_answering))
                return
            }
            if (pkg == null) {
                messages.tryEmit(str(R.string.no_game_is_open_on_the_top_screen))
                return
            }
            val label = appLabel(pkg)
            armed.value = TopApp(pkg, label, SystemClock.elapsedRealtime())
            messages.tryEmit(str(R.string.close_x_tap_again_to_close, label))
            disarm?.cancel()
            disarm = scope.launch {
                delay(CONFIRM_WINDOW_MS)
                armed.value = null
            }
        }

        private fun appLabel(pkg: String): String = runCatching {
            app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)

        private fun readMuted() = audio.isStreamMute(AudioManager.STREAM_MUSIC)

        private fun readNight() = Settings.Secure.getInt(app.contentResolver, NIGHT_DISPLAY_ACTIVATED, 0) == 1

        private fun readAdbWifi() = Settings.Global.getInt(app.contentResolver, ADB_WIFI_ENABLED, 0) == 1
    }

    private data class TailscaleTile(val connected: Boolean, val changing: Boolean = false)

    private data class TopApp(val packageName: String, val label: String, val askedAtMs: Long)

    private const val NIGHT_DISPLAY_ACTIVATED = "night_display_activated"
    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    internal const val CONFIRM_WINDOW_MS = 4_000L

    /** The second half of a double tap is not an answer. */
    internal const val DOUBLE_TAP_MS = 300L

    /** Close game's label: its name, or "Close <app>?" while it waits for the confirming press. */
    internal fun closeGameLabel(title: String, armedApp: String?): String = if (armedApp == null) title else str(R.string.close_x, armedApp)

    /**
     * The frame target the FPS tile shows, the one it runs as on the screen now with its fps, the targets the screen
     * offers, and whether Auto is the mode it belongs with: the quick menu's scope rule, so with a game in front in
     * This game scope they are the game's own.
     */
    internal data class FpsTile(
        val share: FrameShare,
        val running: FrameShare,
        val fps: Int,
        val offers: List<FrameOffer>,
        val auto: Boolean,
        val gameInFront: Boolean,
        val gameScoped: Boolean = false,
        /** "FG 2x" while frame generation is on in the game in front. */
        val frameGen: String? = null,
        val frameGenNote: String? = null,
        /** The general target, while a game is in front with Per-game settings on. */
        val general: Int? = null,
        val usesGlobal: Boolean = false,
    )

    internal fun fpsTile(st: PowerState): FpsTile {
        val share = QuickMenu.scopedShare(st.settings, st.game)
        val auto = QuickMenu.scopedMode(st.settings, st.game) == GameMode.Of(PowerMode.AUTO)
        val resolved = FrameTarget.resolve(share, st.screenHz)
        val gen = st.auto?.takeIf { it.pkg == st.game }
        val gameScoped = st.game != null && st.settings.perGame
        return FpsTile(
            share, resolved.running, resolved.fps, st.offers, auto, st.game != null, gameScoped,
            gen?.frameGen?.let(FrameGenText::badge), FrameGenText.note(gen),
            if (gameScoped) FrameTarget.resolve(st.settings.frameShare, st.screenHz).fps else null,
            usesGlobal = gameScoped && QuickMenu.own(st.settings, st.game)?.share == null,
        )
    }

    /** When the target takes effect, or why it doesn't cap now, under the menu's title; null when it does now. */
    internal fun fpsNote(auto: Boolean, gameInFront: Boolean, frameGenNote: String? = null, gameScoped: Boolean = gameInFront): String? = when {
        !auto -> str(R.string.applies_in_auto_mode)
        frameGenNote != null -> frameGenNote
        gameScoped -> str(R.string.this_game)
        gameInFront -> null
        else -> str(R.string.applies_when_a_game_starts)
    }

    /** FPS target's label: the fps the target runs at now. */
    internal fun fpsLabel(fps: Int?): String = if (fps == null) "FPS" else "$fps FPS"
}
