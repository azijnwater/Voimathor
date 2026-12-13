package fi.voima.thor.power.facade

import fi.voima.thor.core.Conflict
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.content.pm.PackageManager
import android.provider.Settings
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.power.auto.AutoIo
import fi.voima.thor.power.auto.AutoMemory
import fi.voima.thor.power.auto.AutoRunner
import fi.voima.thor.power.auto.EngineHost
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.auto.HelperAutoIo
import fi.voima.thor.power.auto.MainDisplay
import fi.voima.thor.power.auto.PrefsMemoryStorage
import fi.voima.thor.power.auto.RefreshReader
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.RealSysFs
import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.engine.ExecutorLoop
import fi.voima.thor.power.engine.HelperPort
import fi.voima.thor.power.engine.PowerEngine
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.engine.WakeLock
import fi.voima.thor.power.games.AndroidAppFacts
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.games.ForegroundDetector
import fi.voima.thor.power.games.ShellTopScreen
import fi.voima.thor.power.games.UsageStatsEvents
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.overlay.PowerOverlays
import fi.voima.thor.power.store.PowerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Auto's helper reads, keeping the last frame window so the sample can show the game's fps. */
class RecordingAutoIo(private val io: AutoIo) : AutoIo by io {
    @Volatile var lastFps: Double? = null
        private set

    override fun frames(pkg: String, targetFps: Int, refreshHz: Int): FrameWindow? =
        io.frames(pkg, targetFps, refreshHz).also { lastFps = it?.fps }

    override fun framesStop() {
        lastFps = null
        io.framesStop()
    }
}

/** Builds power's parts on Android and wires them together. Everything that decides lives in the parts. */
class PowerHost(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pm = app.getSystemService(PowerManager::class.java)
    private val displays = app.getSystemService(DisplayManager::class.java)
    private val elapsed = { SystemClock.elapsedRealtime() }

    private val store = PowerStore.open(app)
    private val client = HelperClient.of(app)
    private val helperStatus = client.status(HelperOwner.POWER)
    private val loop = ExecutorLoop()

    private val refresh = RefreshReader {
        RefreshRates(system(PowerPlans.REFRESH_PEAK), system(PowerPlans.REFRESH_MIN))
    }
    private val mainDisplay = object : MainDisplay {
        override fun modesHz() = displays.getDisplay(MAIN_DISPLAY)?.supportedModes?.map { it.refreshRate }.orEmpty()
        override fun currentHz() = displays.getDisplay(MAIN_DISPLAY)?.refreshRate
    }
    private fun screenHz() = FrameTarget.screenHz(refresh.read(), mainDisplay.modesHz(), mainDisplay.currentHz())

    private val autoIo = RecordingAutoIo(HelperAutoIo(client))
    private var autoRunning: () -> Boolean = { false }

    private val sampler = Sampler(
        paths = { SamplePaths.resolve(RealSysFs) },
        helper = { paths -> if (helperStatus.value is HelperStatus.Up) client.read(paths).getOrNull() else null },
        direct = ::readDirect,
        battery = ::battery,
        thermal = { pm.currentThermalStatus },
        fps = { autoIo.lastFps.takeIf { autoRunning() } },
        now = elapsed,
    )

    private val engine = PowerEngine(
        store, HelperPort(client, scope), RealSysFs, sampler, loop, AndroidPowerWakeLock(pm),
    )
    private val auto = AutoRunner(EngineHost(engine), autoIo, { store.value }, refresh, mainDisplay, AutoMemory(PrefsMemoryStorage(app)), elapsed)

    private val facts = AndroidAppFacts(app)
    private val detector = ForegroundDetector(UsageStatsEvents(app), ShellTopScreen(::rootShell), facts, System::currentTimeMillis)
    private val game = MutableStateFlow<String?>(null)
    private val tables = MutableStateFlow<Tables?>(null)

    private val deviceFs = HelperFirstFs(
        helper = { path -> if (helperStatus.value is HelperStatus.Up) client.read(listOf(path)).getOrNull()?.firstOrNull() else null },
        direct = RealSysFs,
    )
    private val deviceFacts = AndroidDeviceFacts(app, deviceFs) { RootClient.shared.available() }
    private val deviceReader = DeviceReader(deviceFs, deviceFacts, { store.value }, { tables.value }, { store.writesBaselineKb })

    private val _banners = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Banner texts for unit 6's banner window, when a game with its own settings comes or goes. */
    val banners: SharedFlow<String> = _banners.asSharedFlow()

    val sample = sampler.sample

    private val _capturing = MutableStateFlow(false)

    /** True while the helper waits for the next button chord for the quick-menu shortcut. */
    val capturing: StateFlow<Boolean> = _capturing.asStateFlow()

    private val env = object : PowerEnv {
        override fun blocked() = PowerGate.check(
            thor = PowerGate.isThor(Build.MODEL, Build.SOC_MODEL),
            standalone = standaloneInstalled(app),
            setupDone = VoimaSettings.get(app).value.onboardingDone,
        )
        override fun grants() = Grants(UsageStatsEvents.usageAccess(app), Settings.canDrawOverlays(app))
        override fun screenHz() = this@PowerHost.screenHz()
        override fun screenOn() = pm.isInteractive
    }

    val core: PowerCore

    init {
        autoRunning = { auto.status.value != null }
        engine.addTickListener { detect() }
        engine.addStopListener { forgetGame() }
        auto.attach()
        core = PowerCore(
            store, EngineControlOf(engine), env, helperStatus, auto.status, game, tables, sampler.live, scope, ::firstStart,
            reads = deviceFacts,
        )
        scope.launch {
            client.pushes.filter { it is HelperPush.Chord }.collect {
                core.setShortcut((it as HelperPush.Chord).codes)
                _capturing.value = false
            }
        }
        scope.launch {
            combine(sampler.collectors, auto.status) { n, a -> n > 0 || a != null }.distinctUntilChanged().collect { want ->
                loop.post { sampleTimer(want) }
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var delegate: PanelDelegate? = null
    private var overlaysStarted = false
    /** The overlays' main-thread scope, one for the process; [PowerOverlays.stop] cancels its jobs. */
    private val overlayScope = MainScope()

    /**
     * Starts power, then (on the main thread) the surfaces that follow it: the bottom-screen panel's delegate and the
     * overlay windows while power may run, removed again when it can't. Enables the Quick Settings tile once setup is
     * finished.
     */
    fun start(): Boolean {
        val ok = core.start()
        if (VoimaSettings.get(app).value.onboardingDone) enableTile()
        main.post { surfaces(ok) }
        return ok
    }

    private fun surfaces(on: Boolean) {
        if (on) {
            if (delegate == null) delegate = panelDelegate().also { it.install() }
            if (!overlaysStarted) overlays.start(overlayScope)
            overlaysStarted = true
        } else {
            delegate?.uninstall()
            delegate = null
            if (overlaysStarted) overlays.stop()
            overlaysStarted = false
        }
    }

    private fun enableTile() {
        val component = ComponentName(app, PowerTileService::class.java)
        val pm = app.packageManager
        if (pm.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return
        runCatching { pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP) }
    }

    /** Asks the helper for the next chord, saved as the shortcut when it comes. False when the helper isn't running. */
    fun captureShortcut(): Boolean {
        if (helperStatus.value !is HelperStatus.Up) return false
        _capturing.value = true
        loop.post { if (client.capture(true).isFailure) _capturing.value = false }
        scope.launch {
            delay(CAPTURE_WAIT_MS)
            if (_capturing.value) {
                _capturing.value = false
                loop.post { client.capture(false) }
            }
        }
        return true
    }

    /** The overlay, banner and quick-menu windows; [start] starts them on the main thread while power may run. */
    val overlays: PowerOverlays by lazy {
        PowerOverlays.create(
            app, core, sample, banners,
            combos = client.pushes.filter { it is HelperPush.Combo }.map { },
            watchShortcut = { codes -> loop.post { client.shortcut(codes) } },
            gameName = facts::label,
        )
    }

    fun panelDelegate(): PanelDelegate = PanelDelegate(core, systemIntFlow(FanPlans.KEY_MODE), scope)

    /** Section 13's readings: read once on collection, the live rows again every 2 s. */
    fun device(): Flow<DeviceReport> = combine(
        flow {
            var r = deviceReader.full()
            emit(r)
            while (true) {
                delay(DEVICE_LIVE_MS)
                r = deviceReader.live(r)
                emit(r)
            }
        }.flowOn(Dispatchers.IO),
        sample,
    ) { r, s -> r.withSample(s) }

    private fun firstStart() {
        loop.post { readTables() }
        loop.post { saveWritesBaseline() }
        scope.launch {
            helperStatus.collect {
                if (it is HelperStatus.Up) loop.post {
                    readTables()
                    saveWritesBaseline()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        app.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> if (!pm.isInteractive) engine.setScreen(false)
                Intent.ACTION_SCREEN_ON -> if (pm.isInteractive) engine.setScreen(true)
            }
        }
    }

    // ---- On the power loop ----------------------------------------------------------------------------------------

    private fun detect() {
        val before = game.value
        val after = detector.tick()
        if (after == before) return
        game.value = after
        engine.setGame(after)
        Banner.text(before, after, store.value, screenHz(), facts::label)?.let { _banners.tryEmit(it) }
    }

    private fun forgetGame() {
        detector.screenOff()
        if (game.value == null) return
        game.value = null
        engine.setGame(null)
    }

    private fun saveWritesBaseline() {
        if (store.writesBaselineKb == null) deviceReader.lifetimeWriteKb()?.let { store.writesBaselineKb = it }
    }

    private fun readTables() {
        val t = Tables.read(RealSysFs)
        val now = tables.value
        if (now == null || t.policies.size >= now.policies.size) tables.value = t
    }

    private var cancelSample: (() -> Unit)? = null

    private fun sampleTimer(on: Boolean) {
        cancelSample?.invoke()
        cancelSample = null
        if (on) sampleTick()
    }

    private fun sampleTick() {
        sampler.take()
        cancelSample = loop.schedule(SAMPLE_MS) { sampleTick() }
    }

    // ---- Android reads --------------------------------------------------------------------------------------------

    private fun rootShell(command: String): Result<String?> =
        if (helperStatus.value is HelperStatus.Up) client.shell(command) else RootClient.shared.exec(command)

    /** Without the helper: direct reads, then one root call for the root-only GPU and fan nodes that failed. */
    private fun readDirect(paths: List<String>): List<String> {
        val texts = paths.map { RealSysFs.read(it) }.toMutableList()
        val missing = paths.indices.filter { i -> texts[i] == null && rootOnly(paths[i]) }
        val command = "for f in ${missing.joinToString(" ") { RootClient.quote(paths[it]) }}; do echo \"$(cat \$f 2>/dev/null)\"; done | tr '\\n' '|'"
        if (missing.isNotEmpty() && command.length <= ROOT_COMMAND_MAX) {
            val out = RootClient.shared.run(command)?.split('|')
            missing.forEachIndexed { k, i -> texts[i] = out?.getOrNull(k) }
        }
        return texts.map { it.orEmpty() }
    }

    private fun battery(): BatteryNow? {
        val sticky = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        val bm = app.getSystemService(BatteryManager::class.java)
        val current = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Int.MIN_VALUE }
        val charge = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 }
        return BatteryNow(
            percent = if (level >= 0) level * 100 / scale else null,
            currentUa = current,
            voltageMv = sticky.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0).takeIf { it > 0 },
            plugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            chargeUah = charge?.toLong(),
        )
    }

    private fun system(key: String): String? = runCatching { Settings.System.getString(app.contentResolver, key) }.getOrNull()

    private fun systemIntFlow(key: String): Flow<Int?> = callbackFlow {
        val read = { system(key)?.trim()?.toIntOrNull() }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(read())
            }
        }
        app.contentResolver.registerContentObserver(Settings.System.getUriFor(key), false, observer)
        trySend(read())
        awaitClose { app.contentResolver.unregisterContentObserver(observer) }
    }

    companion object {
        private const val MAIN_DISPLAY = 0
        private const val SAMPLE_MS = 1_000L
        private const val DEVICE_LIVE_MS = 2_000L
        private const val ROOT_COMMAND_MAX = 250
        /** The helper's own capture window is 3 s from the first press; give up waiting well after it. */
        private const val CAPTURE_WAIT_MS = 10_000L

        private fun rootOnly(path: String) = path.startsWith(FanNodes.DIR) || "/kgsl" in path

        fun standaloneInstalled(context: Context): Boolean = Conflict.POWER.installed(context)
    }
}

private class AndroidPowerWakeLock(pm: PowerManager) : WakeLock {
    private val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voima:power-fan").apply { setReferenceCounted(false) }

    override fun acquire(timeoutMs: Long) = lock.acquire(timeoutMs)

    override fun release() {
        if (lock.isHeld) lock.release()
    }
}
