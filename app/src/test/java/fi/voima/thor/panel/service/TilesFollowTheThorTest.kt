package fi.voima.thor.panel.service

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Looper
import android.os.Parcelable
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.dual.HostPanelTiles
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.model.MinimizeTarget
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.root.ScreenRecordState
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.power.charge.ChargeCap
import fi.voima.thor.power.charge.ChargeLimiter
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** With the panel open, something other than the panel changes the Thor: the tile has to change with it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TilesFollowTheThorTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(app)

    private sealed interface Follows {
        /** [before] and [after] put the Thor in two states the tile shows differently, from outside the panel. */
        class Outside(val before: () -> Unit, val after: () -> Unit) : Follows

        /** The tile only does something: it has no state. */
        data object NoState : Follows

        /** Can't be changed from outside here. [why] says what holds the state and what checks it. */
        class Elsewhere(val why: String) : Follows
    }

    /** A new tile doesn't compile until it says here how it follows. */
    private fun follows(tile: PanelTile): Follows = when (tile) {
        PanelTile.FOCUS_LOCK -> system("screen_focus_lock", "0", "1")
        PanelTile.PERFORMANCE_MODE -> system("performance_mode", "0", "1")
        PanelTile.FAN_CONTROL -> system("fan_mode", "4", "0")
        PanelTile.CONTROLLER_STYLE -> system("temp_abxy_layout_mode", "1", "0")
        PanelTile.CHARGING_SEPARATION -> system("is_charging_separation", "0", "1")
        PanelTile.VIBRATION -> system("vibrate_on", "1", "0")
        PanelTile.AMBIENT_LIGHT -> system("joystick_light_enabled", "1,1", "0,0")
        PanelTile.FORCE_LANDSCAPE -> system("force_landscape", "1", "0")
        PanelTile.REFRESH_RATE -> system("peak_refresh_rate", "60.0", "120.0")
        PanelTile.TRIGGER_MODE -> system("trigger_input_mode", "2", "0")
        PanelTile.CHARGE_LIMIT_80 -> system("percent_80_charge_limit", "0", "1")
        PanelTile.GAMEPAD_MOUSE_MODE -> system("global_gamepad_to_mouse_mode", "0", "1")
        PanelTile.KEY_MAPPER -> system("key_adapter_enable", "1", "0")
        PanelTile.KEEP_SCREEN_ON -> system("keep_screen_on", "0", "1")
        PanelTile.PREVENT_ACCIDENTAL_HOME -> system("prevent_press_home_accidentally", "1", "0")
        PanelTile.WIFI -> outside(::wifi)
        PanelTile.BLUETOOTH -> outside(::bluetooth)
        PanelTile.DO_NOT_DISTURB -> outside { on ->
            app.getSystemService(NotificationManager::class.java).setInterruptionFilter(
                if (on) NotificationManager.INTERRUPTION_FILTER_NONE else NotificationManager.INTERRUPTION_FILTER_ALL,
            )
            app.sendBroadcast(Intent(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED))
        }
        PanelTile.AIRPLANE_MODE -> outside { on ->
            Settings.Global.putInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, if (on) 1 else 0)
            app.sendBroadcast(Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED))
        }
        PanelTile.MIC_MUTE -> outside { on ->
            app.getSystemService(AudioManager::class.java).isMicrophoneMute = on
            app.sendBroadcast(Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED))
        }
        PanelTile.MUTE -> outside { on ->
            app.getSystemService(AudioManager::class.java).adjustStreamVolume(
                AudioManager.STREAM_MUSIC, if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0,
            )
            app.sendBroadcast(Intent("android.media.STREAM_MUTE_CHANGED_ACTION"))
        }
        PanelTile.NIGHT_LIGHT -> outside { on -> Settings.Secure.putInt(app.contentResolver, "night_display_activated", if (on) 1 else 0) }
        PanelTile.WIRELESS_DEBUGGING -> outside { on -> Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", if (on) 1 else 0) }
        PanelTile.MANAGE_SLEEP -> outside { on -> VoimaSleep.setEnabled(app, on) }
        PanelTile.THEME_MODE -> outside { dark -> runtime.themeId = if (dark) PanelThemeId.STOCK_DARK else PanelThemeId.STOCK_LIGHT }
        PanelTile.SCREENSHOT -> outside { on -> runtime.screenshotTargetMode = if (on) 1 else 0 }
        PanelTile.MINIMIZE -> outside { on -> runtime.minimizeTarget = if (on) MinimizeTarget.BOTTOM else MinimizeTarget.TOP }
        PanelTile.SCREEN_RECORD -> outside { on -> runtime.updateRecordingState(ScreenRecordState(recording = on)) }
        PanelTile.DISPLAYS_OFF -> outside(runtime::onDisplaysOffChanged)
        PanelTile.SCREEN_CAST -> Follows.Elsewhere("the root worker tells; castingIsHeardOnlyWhileThePanelIsOpen checks the signal")
        PanelTile.ULTRA_BLACK -> Follows.Elsewhere("a file of the display driver, read on a timer; ThorSystemControlsTest reads it")
        PanelTile.EXTRA_DIM -> outside(runtime.controls::setExtraDim)
        PanelTile.TOUCH_LOCK -> Follows.Elsewhere("an open panel lifts it, so its property says nothing; ThorSystemControlsTest")
        PanelTile.INSTANT_REPLAY -> Follows.Elsewhere("Voimathor's own replay state")
        PanelTile.PERF_OVERLAY -> Follows.Elsewhere("Voimathor's own power state; PowerCoreTest")
        PanelTile.FPS_TARGET -> Follows.Elsewhere("Voimathor's own power state, which follows the screen's rate; ScreenRateTest")
        PanelTile.CLOSE_GAME -> Follows.Elsewhere("asks for a second press; CloseGameTileTest")
        PanelTile.TAILSCALE -> Follows.Elsewhere("offered only with Tailscale installed; TailscaleTileTest")
        PanelTile.CLEAR_MEMORY, PanelTile.SWAP_SCREENS, PanelTile.CLEAR_ALL_TASKS, PanelTile.SLEEP, PanelTile.KEYBOARD -> Follows.NoState
    }

    private fun outside(set: (Boolean) -> Unit) = Follows.Outside({ set(false) }, { set(true) })

    /** Robolectric reads a number back only when it was written as one. */
    private fun put(key: String, value: String) {
        val resolver = app.contentResolver
        when {
            value.toIntOrNull() != null -> Settings.System.putInt(resolver, key, value.toInt())
            value.toFloatOrNull() != null -> Settings.System.putFloat(resolver, key, value.toFloat())
            else -> Settings.System.putString(resolver, key, value)
        }
    }

    private fun system(key: String, before: String, after: String) = Follows.Outside({ put(key, before) }, { put(key, after) })

    private fun wifi(on: Boolean) {
        app.getSystemService(WifiManager::class.java).isWifiEnabled = on
        wifiSays(if (on) WifiManager.WIFI_STATE_ENABLED else WifiManager.WIFI_STATE_DISABLED)
    }

    private fun wifiSays(state: Int) =
        app.sendBroadcast(Intent(WifiManager.WIFI_STATE_CHANGED_ACTION).putExtra(WifiManager.EXTRA_WIFI_STATE, state))

    private fun bluetooth(on: Boolean) {
        val state = if (on) BluetoothAdapter.STATE_ON else BluetoothAdapter.STATE_OFF
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setState(state)
        app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, state))
    }

    @Before fun open() {
        RootClient.shared.transport = RootTransport { command ->
            if ("launch_panel_worker" in command) throw IllegalStateException("no worker in this test")
            null
        }
        HostTilesContract.delegate = null
        HostPanelTiles.install(app)
        runtime.prefs.updateTiles(runtime.computeSupportedTileKeys()) { it.copy(disabled = emptySet()) }
        runtime.onOverlayVisibilityChanged(true)
        settle()
    }

    @After fun close() {
        runtime.onOverlayVisibilityChanged(false)
        HostTilesContract.delegate = null
        RootClient.shared.transport = BinderTransport
    }

    /** Lets the main thread hear a change and the panel's own queue read it. */
    private fun settle() = repeat(2) {
        shadowOf(Looper.getMainLooper()).idle()
        val read = CountDownLatch(1)
        runtime.prefs.writeAsync { read.countDown() }
        assertTrue(read.await(20, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** What the tile shows, once it has shown the same for a moment: host tiles go through a thread of their own. */
    private fun shows(tile: PanelTile): Pair<String, Boolean>? {
        settle()
        return runtime.uiState.value.quickTiles.firstOrNull { it.tile == tile }?.let { it.label to it.active }
    }

    private fun until(what: String, done: () -> Boolean) = waitUntil(what, seconds = 5, done = done)

    @Test fun everyTileFollowsAChangeFromOutsideBothWays() {
        val behind = mutableListOf<String>()
        for (tile in PanelTile.entries) {
            val change = follows(tile) as? Follows.Outside ?: continue
            change.before()
            val first = shows(tile)
            if (first == null) {
                behind += "${tile.key}: not on the panel"
                continue
            }
            change.after()
            if (runCatching { until(tile.key) { shows(tile) != first } }.isFailure) behind += "${tile.key}: stays at $first"
            change.before()
            if (runCatching { until(tile.key) { shows(tile) == first } }.isFailure) behind += "${tile.key}: doesn't go back to $first"
        }
        assertEquals(emptyList<String>(), behind)
    }

    @Test fun theChargeLimitTileAnswersEachTapBeforeTheThorHasWrittenIt() {
        put("is_charging_separation", "0")
        put("percent_80_charge_limit", "1")
        val limiter = ChargeLimiter.get(app)
        limiter.start()
        assertEquals(ChargeCap.P80, limiter.cap.value)
        assertEquals(true, shows(PanelTile.CHARGE_LIMIT_80)?.second)
        val written = CountDownLatch(1)
        runtime.prefs.writeAsync { written.await(20, TimeUnit.SECONDS) }
        try {
            limiter.toggleFromTile()
            assertEquals(ChargeCap.OFF, limiter.cap.value)
            val offAtOnce = !runtime.controls.state.value.chargeLimit80
            limiter.toggleFromTile()
            assertEquals("the second tap", ChargeCap.P80, limiter.cap.value)
            assertTrue("the tile went off at once", offAtOnce)
        } finally {
            written.countDown()
        }
        assertEquals(true, shows(PanelTile.CHARGE_LIMIT_80)?.second)
        assertEquals(ChargeCap.P80, limiter.cap.value)
    }

    @Test fun theChoiceInsideATilesMenuFollowsToo() {
        put("fan_mode", "6")
        put("fan_speed", "40")
        settle()
        assertEquals(40, runtime.uiState.value.customFanSpeed)
        put("fan_speed", "70")
        put("trigger_input_mode", "1")
        settle()
        assertEquals(70, runtime.uiState.value.customFanSpeed)
        assertEquals(1, runtime.uiState.value.triggerMode.value)
    }

    /** Each output has a volume of its own, and Android doesn't call the change to another one a volume change. */
    @Test fun theVolumeSliderFollowsTheOutputInUse() {
        fun volumeIs(step: Int) = app.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
        fun outputChanged(stream: Int) = app.sendBroadcast(
            Intent("android.media.STREAM_DEVICES_CHANGED_ACTION").putExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", stream),
        )
        volumeIs(12)
        app.sendBroadcast(Intent("android.media.VOLUME_CHANGED_ACTION"))
        settle()
        assertEquals(80, runtime.uiState.value.topVolume)

        volumeIs(4)
        outputChanged(AudioManager.STREAM_ALARM)
        settle()
        assertEquals("another stream", 80, runtime.uiState.value.topVolume)
        outputChanged(AudioManager.STREAM_MUSIC)
        settle()
        assertEquals(27, runtime.uiState.value.topVolume)
    }

    @Test fun wifiStaysOnWhileAndroidIsStillTurningItOn() {
        wifi(true)
        val on = shows(PanelTile.WIFI)
        assertEquals(true, on?.second)
        app.getSystemService(WifiManager::class.java).isWifiEnabled = false
        wifiSays(WifiManager.WIFI_STATE_ENABLING)
        assertEquals(on, shows(PanelTile.WIFI))
        wifiSays(WifiManager.WIFI_STATE_DISABLED)
        assertEquals(false, shows(PanelTile.WIFI)?.second)
    }

    @Test fun aClosedPanelReadsNothingAndCatchesUpWhenItOpens() {
        put("keep_screen_on", "0")
        assertEquals(false, shows(PanelTile.KEEP_SCREEN_ON)?.second)
        runtime.onOverlayVisibilityChanged(false)
        val observers = { shadowOf(app.contentResolver).getContentObservers(Settings.System.getUriFor("keep_screen_on")).size }
        assertEquals(0, observers())
        put("keep_screen_on", "1")
        assertEquals("nothing listens", false, shows(PanelTile.KEEP_SCREEN_ON)?.second)
        runtime.onOverlayVisibilityChanged(true)
        assertEquals(true, shows(PanelTile.KEEP_SCREEN_ON)?.second)
        assertEquals(1, observers())
    }

    @Test fun castingIsHeardOnlyWhileThePanelIsOpen() {
        val heard = mutableListOf<String>()
        val changes = OutsideChanges(app, object : OutsideChanges.Heard {
            override fun thorSettings() = Unit
            override fun stockLights() = Unit
            override fun refreshRate() = Unit
            override fun fanSpeed() = Unit
            override fun screenCast() { heard += "cast" }
            override fun connectivity() = Unit
            override fun microphone() = Unit
            override fun volume() = Unit
            override fun vpn() = Unit
        })
        // Android's own MediaRouter hears it too and wants the status.
        val nothing = Class.forName("android.hardware.display.WifiDisplayStatus").getConstructor().newInstance() as Parcelable
        val status = Intent("android.hardware.display.action.WIFI_DISPLAY_STATUS_CHANGED")
            .putExtra("android.hardware.display.extra.WIFI_DISPLAY_STATUS", nothing)
        changes.start()
        app.sendBroadcast(status)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("cast"), heard)
        changes.stop()
        app.sendBroadcast(status)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("cast"), heard)
    }
}
