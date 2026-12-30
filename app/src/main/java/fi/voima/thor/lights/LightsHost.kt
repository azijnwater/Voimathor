package fi.voima.thor.lights

import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VendorFirmware
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.core.About
import fi.voima.thor.power.store.PowerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Builds lights' parts on Android: the screen and battery receivers and the observers. */
class LightsHost(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())
    private val pm = app.getSystemService(PowerManager::class.java)
    private val client = HelperClient.of(app)
    private val device = AndroidLightsDevice()

    val core = LightsCore(
        store = LightsStore.open(app),
        device = device,
        helper = ClientLightsHelper(client),
        root = { key, value -> RootClient.shared.exec(putCommand(key, value)).isSuccess },
        loop = ExecutorLightsLoop(),
        now = SystemClock::elapsedRealtime,
        supported = Thor.supported() && VendorFirmware.of(app).hasLights(),
        setupDone = { VoimaSettings.get(app).value.onboardingDone },
        runOf = { pkg -> RootClient.shared.run("pidof ${RootClient.quote(pkg)}")?.trim()?.ifEmpty { null } },
    )

    init {
        // Before anything can write the store: the page, the wizard's step and start() all come through this host.
        core.moveOver(app.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))?.let { Log.i(TAG, it.log) }
    }

    private var listening = false

    fun start() {
        listen()
        core.start()
    }

    fun startForSetup() {
        listen()
        core.startForSetup()
    }

    /** The lights diagnostics text. Reads the device and asks the helper; call it off the main thread. */
    fun diagnosticsText(hidePresetNames: Boolean = false): String = LightsDiagnostics.text(
        LightsDiagnosticsData(
            about = About(
                appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                android = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                model = "${Build.MANUFACTURER} ${Build.MODEL}",
                soc = Build.SOC_MODEL,
            ),
            state = core.state.value,
            now = device.read(),
            player = playerStats(),
            elapsedNow = SystemClock.elapsedRealtime(),
            ledger = core.store.ledger,
            problems = core.problems.all(),
            hidePresetNames = hidePresetNames,
        ),
    )

    /** Null while no helper is connected. */
    fun playerStats(): PlayerStats? = if (client.connected()) client.lightsStats().getOrNull() else null

    /** Once, at the first start, and only on a supported device: nothing listens before. */
    @Synchronized private fun listen() {
        if (listening || !core.state.value.supported) return
        listening = true
        scope.launch { client.status(HelperOwner.LIGHTS).collect { core.helperChanged(it) } }
        val screen = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        app.registerReceiver(screenReceiver, screen, Context.RECEIVER_NOT_EXPORTED)
        core.setScreen(pm.isInteractive)
        // The sticky broadcast comes back at once with the current level.
        app.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::battery)
        for (key in listOf(LightSettings.KEY_ENABLED, LightSettings.KEY_BRIGHTNESS, ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE)) {
            app.contentResolver.registerContentObserver(Settings.System.getUriFor(key), false, observer(key))
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = core.setScreen(pm.isInteractive)
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = battery(intent)
    }

    private fun battery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        if (level < 0) return
        core.setBattery(level * 100 / scale, intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
    }

    private fun observer(key: String) = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = core.keyChanged(key)
    }

    private inner class AndroidLightsDevice : LightsDevice {
        private val colourObserver = observer(LightSettings.KEY_COLOR)

        override fun read() = Hardware(
            sticks = system(LightSettings.KEY_ENABLED),
            colour = system(LightSettings.KEY_COLOR),
            brightness = system(LightSettings.KEY_BRIGHTNESS),
            bottomOnly = system(ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE)?.trim() == "${ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY}",
        )

        override fun watchColour(on: Boolean, begun: () -> Unit) {
            main.post {
                val resolver = app.contentResolver
                if (on) {
                    resolver.registerContentObserver(Settings.System.getUriFor(LightSettings.KEY_COLOR), false, colourObserver)
                    begun()
                } else {
                    resolver.unregisterContentObserver(colourObserver)
                }
            }
        }

        private fun system(key: String): String? = runCatching { Settings.System.getString(app.contentResolver, key) }.getOrNull()
    }

    companion object {
        private const val TAG = "VoimaLights"

        /** One `settings` call; only for hand-back and the shared values while no helper runs. */
        internal fun putCommand(key: String, value: String?): String =
            if (value == null) "settings delete system ${RootClient.quote(key)}"
            else "settings put system ${RootClient.quote(key)} ${RootClient.quote(value)}"
    }
}

/** [LightsHelper] on the app's shared [HelperClient], with lights as the owner. */
class ClientLightsHelper(private val client: HelperClient) : LightsHelper {
    override fun start() = client.start(HelperOwner.LIGHTS)
    override fun stop() {
        client.stop(HelperOwner.LIGHTS)
    }
    override fun connected() = client.connected()
    override fun look(look: Look, startMs: Long, beat: Boolean) = client.lightsLook(look, startMs, beat)
    override fun inputs(batteryPercent: Int, charging: Boolean, brightness: String?, sticks: String?, bottomOnly: Boolean) =
        client.lightsInputs(batteryPercent, charging, brightness, sticks, bottomOnly)
    override fun stopPlaying() = client.lightsStop()
    override fun put(key: String, value: String?) = client.lightsPut(key, value)
    override fun ledger(ledger: LightsLedger) = client.lightsLedger(ledger)
    override fun preview(pair: StickPair?) = client.lightsPreview(pair)
}
