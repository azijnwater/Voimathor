package fi.voima.thor.panel.service

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.controls.AndroidRefreshRateSettingsIo
import fi.voima.thor.panel.controls.ThorSystemControls

/**
 * Hears what something other than the panel changes on the Thor. It listens only while the panel is open: opening reads
 * everything anyway.
 */
internal class OutsideChanges(private val context: Context, private val heard: Heard) {
    /** Called on the main thread. */
    interface Heard {
        fun thorSettings()
        fun stockLights()
        fun refreshRate()
        fun fanSpeed()
        fun screenCast()
        fun connectivity()
        fun microphone()
        fun volume()
        fun vpn()
    }

    private val main = Handler(Looper.getMainLooper())
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private var listening = false

    private val answers: Map<Uri, () -> Unit> = buildMap {
        ThorSystemControls.WATCHED_KEYS.forEach { put(Settings.System.getUriFor(it), heard::thorSettings) }
        ThorSystemControls.STOCK_LIGHTS_KEYS.forEach { put(Settings.System.getUriFor(it), heard::stockLights) }
        put(Settings.System.getUriFor(AndroidRefreshRateSettingsIo.KEY_MIN_REFRESH_RATE), heard::refreshRate)
        put(Settings.System.getUriFor(AndroidRefreshRateSettingsIo.KEY_PEAK_REFRESH_RATE), heard::refreshRate)
        put(Settings.System.getUriFor(PanelRuntime.KEY_FAN_SPEED), heard::fanSpeed)
        put(Settings.System.getUriFor(ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL), heard::volume)
    }

    private val settings = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            answers[uri]?.invoke()
        }
    }

    // Casting adds a display and ends with it.
    private val screens = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = heard.screenCast()
        override fun onDisplayRemoved(displayId: Int) = heard.screenCast()
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Thor.TOP_DISPLAY) heard.refreshRate()
        }
    }

    // Tells at once about a VPN that is up already.
    private val vpns = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = heard.vpn()
        override fun onLost(network: Network) = heard.vpn()
    }

    private val broadcasts = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            // The last one again, for registering.
            if (isInitialStickyBroadcast) return
            when (intent.action) {
                WIFI_DISPLAY_CHANGED -> heard.screenCast()
                AudioManager.ACTION_MICROPHONE_MUTE_CHANGED -> heard.microphone()
                VOLUME_CHANGED, OUTPUT_CHANGED -> {
                    val stream = intent.getIntExtra(EXTRA_VOLUME_STREAM, -1)
                    if (stream == -1 || stream == AudioManager.STREAM_MUSIC) heard.volume()
                }
                else -> if (!isHalfway(intent)) heard.connectivity()
            }
        }
    }

    fun start(catchUp: Boolean = true) {
        if (listening) return
        listening = true
        answers.keys.forEach { context.contentResolver.registerContentObserver(it, false, settings) }
        displays.registerDisplayListener(screens, main)
        context.registerReceiver(broadcasts, IntentFilter().apply { ACTIONS.forEach(::addAction) }, Context.RECEIVER_NOT_EXPORTED)
        // Android refuses an app's hundredth request. The panel opens without it.
        runCatching { networks.registerNetworkCallback(ANY_VPN, vpns, main) }
        if (catchUp) {
            // What changed while the panel was closed, when opening did not already queue a full refresh.
            heard.thorSettings()
            heard.connectivity()
            heard.refreshRate()
        }
    }

    fun stop() {
        if (!listening) return
        listening = false
        context.contentResolver.unregisterContentObserver(settings)
        displays.unregisterDisplayListener(screens)
        context.unregisterReceiver(broadcasts)
        runCatching { networks.unregisterNetworkCallback(vpns) }
    }

    companion object {
        /**
         * Wi-Fi or Bluetooth is still turning on or off. Android calls both "off" then, which would switch a tile that was
         * just turned on off for a moment. Another broadcast follows with how it ended.
         */
        internal fun isHalfway(intent: Intent): Boolean = when (intent.action) {
            WifiManager.WIFI_STATE_CHANGED_ACTION ->
                intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1) in setOf(WifiManager.WIFI_STATE_ENABLING, WifiManager.WIFI_STATE_DISABLING)
            BluetoothAdapter.ACTION_STATE_CHANGED ->
                intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) in setOf(BluetoothAdapter.STATE_TURNING_ON, BluetoothAdapter.STATE_TURNING_OFF)
            else -> false
        }

        /** `DisplayManager.ACTION_WIFI_DISPLAY_STATUS_CHANGED`, which the SDK leaves out. It also tells about connecting. */
        private const val WIFI_DISPLAY_CHANGED = "android.hardware.display.action.WIFI_DISPLAY_STATUS_CHANGED"
        private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"

        /**
         * `AudioManager.STREAM_DEVICES_CHANGED_ACTION`, which the SDK leaves out. Each output has a volume of its own, and
         * Android doesn't announce a volume change when another one comes into use.
         */
        private const val OUTPUT_CHANGED = "android.media.STREAM_DEVICES_CHANGED_ACTION"

        /** In both of them. */
        private const val EXTRA_VOLUME_STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE"

        private val ANY_VPN: NetworkRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        private val ACTIONS = listOf(
            WIFI_DISPLAY_CHANGED, VOLUME_CHANGED, OUTPUT_CHANGED, AudioManager.ACTION_MICROPHONE_MUTE_CHANGED, WifiManager.WIFI_STATE_CHANGED_ACTION,
            BluetoothAdapter.ACTION_STATE_CHANGED, NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED, Intent.ACTION_AIRPLANE_MODE_CHANGED,
        )
    }
}
