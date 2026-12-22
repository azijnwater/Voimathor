package fi.voima.thor.power.facade

import fi.voima.thor.core.Conflict
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.view.Display
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.root.WatchdogPolicy
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.auto.AutoIo
import fi.voima.thor.power.auto.AutoMemory
import fi.voima.thor.power.auto.AutoRunner
import fi.voima.thor.power.auto.EngineHost
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.auto.HelperAutoIo
import fi.voima.thor.power.auto.MainDisplay
import fi.voima.thor.power.auto.PrefsMemoryStorage
import fi.voima.thor.power.auto.RefreshReader
import fi.voima.thor.power.device.CoreTimes
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.FrameRead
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
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Auto's helper reads, keeping the last shown rate (an overlay's when one was read) so the sample can show it. */
class RecordingAutoIo(private val io: AutoIo) : AutoIo by io {
    @Volatile private var last: Pair<String, Double>? = null

    /** The last rate measured for [pkg]. Null until the first read after a switch, so the last game's rate never shows. */
    fun fps(pkg: String?): Double? = last?.takeIf { it.first == pkg }?.second

    override fun frames(pkg: String, targetFps: Int, refreshHz: Int, probe: Boolean, overlay: String?, gpuSweep: Boolean): FrameRead? =
        io.frames(pkg, targetFps, refreshHz, probe, overlay, gpuSweep).also { last = it?.let { r -> pkg to (r.overlay?.fps ?: r.window.fps) } }

    override fun framesStop() {
        last = null
        io.framesStop()
    }
}

/** Builds power's parts on Android and wires them together. Everything that decides lives in the parts. */
class PowerHost(context: Context, private val client: HelperClient = HelperClient.of(context)) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pm = app.getSystemService(PowerManager::class.java)
    private val bm = app.getSystemService(BatteryManager::class.java)
    private val displays = app.getSystemService(DisplayManager::class.java)
    private val elapsed = { SystemClock.elapsedRealtime() }

    private data class BatterySticky(val percent: Int?, val voltageMv: Int?, val plugged: Boolean, val tempC: Double?)

    @Volatile private var cachedBattery: BatterySticky? = null
    @Volatile private var cachedThermalStatus: Int = runCatching { pm.currentThermalStatus }.getOrDefault(0)
    private val vendorFanModeFlow = MutableStateFlow<Int?>(null)
    private val screenOnFlow = MutableStateFlow(false)
    @Volatile private var cachedPerfMode: Int? = null

    private val store = PowerStore.open(app)
    private val helperStatus = client.status(HelperOwner.POWER)
    private val loop = ExecutorLoop()

    private val refresh = RefreshReader {
        RefreshRates(system(PowerPlans.REFRESH_PEAK), system(PowerPlans.REFRESH_MIN))
    }
    @Volatile private var cachedModesHz: List<Float>? = null
    private val mainDisplay = object : MainDisplay {
        override fun modesHz(): List<Float> = cachedModesHz
            ?: displays.getDisplay(MAIN_DISPLAY)?.supportedModes?.map { it.refreshRate }?.also { cachedModesHz = it }.orEmpty()
        override fun currentHz() = displays.getDisplay(MAIN_DISPLAY)?.refreshRate
    }
    @Volatile private var cachedHz: Int? = null
    @Volatile private var cachedHzAt: Long = 0L
    @Volatile private var cachedDocked: Boolean? = null

    private fun screenHz(): Int? {
        val now = elapsed()
        val cached = cachedHz
        if (cached != null && now - cachedHzAt < SCREEN_HZ_CACHE_MS) return cached
        return FrameTarget.screenHz(refresh.read(), mainDisplay.modesHz(), mainDisplay.currentHz()).also {
            cachedHz = it
            cachedHzAt = now
        }
    }

    private val autoIo = RecordingAutoIo(HelperAutoIo(client))
    private var autoRunning: () -> Boolean = { false }
    private var foreground: () -> String? = { null }

    private val sampler = Sampler(
        paths = { SamplePaths.resolve(RealSysFs) },
        helper = { paths ->
            readViaDaemon(paths) ?: if (helperStatus.value is HelperStatus.Up) client.read(paths).getOrNull() else null
        },
        direct = ::readDirect,
        battery = ::battery,
        thermal = { cachedThermalStatus },
        fps = { autoIo.fps(foreground()).takeIf { autoRunning() } },
        now = elapsed,
        docked = ::docked,
        nativeCore = ::samplePowerNative,
    )

    /** A public presentation display other than the Thor's two built-in screens: an external monitor or TV. */
    private fun docked(): Boolean {
        cachedDocked?.let { return it }
        return computeDocked().also { cachedDocked = it }
    }

    private fun computeDocked(): Boolean = runCatching {
        displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).any {
            it.displayId != Thor.TOP_DISPLAY && it.displayId != Thor.BOTTOM_DISPLAY &&
                it.flags and Display.FLAG_PRIVATE == 0
        }
    }.getOrDefault(false)

    private val engine = PowerEngine(
        store, HelperPort(client, scope, ::readViaDaemon), RealSysFs, sampler, loop, AndroidPowerWakeLock(pm),
        vendorFanMode = { vendorFanModeFlow.value ?: system(FanPlans.KEY_MODE)?.trim()?.toIntOrNull() },
        vendorPerfMode = { cachedPerfMode ?: system(PowerPlans.PERF_MODE)?.trim()?.toIntOrNull() },
        now = SystemClock::elapsedRealtime,
        log = { Log.i(FAN_TAG, it) },
    )
    private val autoMemory = AutoMemory(PrefsMemoryStorage(app))
    private val auto = AutoRunner(EngineHost(engine), autoIo, { store.value }, refresh, mainDisplay, autoMemory, elapsed)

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

    /** Banner texts for the notice banner, when a game with its own settings comes or goes. */
    val banners: SharedFlow<String> = _banners.asSharedFlow()

    val sample = sampler.sample
    val sampleWithRpm = sampler.sampleWithRpm

    private val _capturing = MutableStateFlow(false)

    /** True while the helper waits for the next button chord for the quick-menu shortcut. */
    val capturing: StateFlow<Boolean> = _capturing.asStateFlow()

    private val env = object : PowerEnv {
        override fun blocked() = PowerGate.check(
            model = Thor.model(),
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
        foreground = { game.value }
        engine.addTickListener { detect() }
        engine.addStopListener { forgetGame() }
        auto.attach()
        core = PowerCore(
            store, EngineControlOf(engine), env, helperStatus, auto.status, game, tables, sampler.live, scope, ::firstStart,
            reads = deviceFacts,
        )
        scope.launch {
            client.pushes.filter { it is HelperPush.Chord }.collect {
                onChordPush((it as HelperPush.Chord).codes)
            }
        }
        scope.launch {
            systemIntFlow(FanPlans.KEY_MODE).collect {
                vendorFanModeFlow.value = it
                engine.vendorFanChanged()
            }
        }
        scope.launch {
            systemIntFlow(PowerPlans.PERF_MODE).collect {
                cachedPerfMode = it
            }
        }
        scope.launch {
            core.state.map { it.modeInEffect }.distinctUntilChanged().drop(1).collect {
                PanelEvents.record("Power", "mode in effect: ${PowerDiagnostics.modeName(it)}")
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var delegate: PanelDelegate? = null
    /** Whether power may run here; the panel delegate also waits for Manage power. Main thread only. */
    private var surfacesOn = false
    /** Setup is showing the panel: it shows Voimathor's modes as they will run once setup is done. Main thread only. */
    private var setupPreview = false
    private var overlaysStarted = false
    /** The overlays' main-thread scope, one for the process; [PowerOverlays.stop] cancels its jobs. */
    private val overlayScope = MainScope()

    init {
        scope.launch {
            core.state.map { it.managing to it.settings.manage }.distinctUntilChanged().collect { main.post(::syncDelegate) }
        }
    }

    /**
     * Starts power, then (on the main thread) the surfaces that follow it: the overlay windows while power may run, and
     * the bottom-screen panel's delegate while it also manages, removed again when it can't or doesn't. Enables the Quick Settings tile once setup is
     * finished.
     */
    fun start(): Boolean {
        val ok = core.start()
        if (VoimaSettings.get(app).value.onboardingDone && !Thor.isLite()) enableTile()
        main.post { surfaces(ok) }
        return ok
    }

    /** Resets power settings, learned Auto memory, and stops active overlays / engine management. */
    fun reset() {
        cancelCapture(notifyHelper = true)
        autoMemory.clear()
        core.reset()
        main.post { surfaces(false) }
    }

    private fun surfaces(on: Boolean) {
        surfacesOn = on
        syncDelegate()
        if (on) {
            if (!overlaysStarted) overlays.start(overlayScope)
            overlaysStarted = true
        } else {
            if (overlaysStarted) overlays.stop()
            overlaysStarted = false
        }
    }

    /**
     * While setup shows the panel ([on]), its Performance and Fan tiles show and set Voimathor's modes, as they will
     * once setup starts power; with Manage power off they stay the Thor's own, as they will be then too.
     */
    fun setupPreview(on: Boolean) {
        main.post {
            setupPreview = on
            syncDelegate()
        }
    }

    /**
     * The panel's Performance and Fan tiles use Voimathor's modes only while power manages. Otherwise the Thor's own
     * modes apply, so the panel goes back to showing and setting those.
     */
    private fun syncDelegate() {
        val st = core.state.value
        val want = (surfacesOn && st.managing) || (setupPreview && st.settings.manage)
        if (want && delegate == null) delegate = panelDelegate().also { it.install() }
        if (!want) {
            delegate?.uninstall()
            delegate = null
        }
    }

    private fun enableTile() {
        val component = ComponentName(app, PowerTileService::class.java)
        val pm = app.packageManager
        if (pm.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return
        runCatching { pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP) }
    }

    /** One request for a chord. A failure or timeout ends only its own, so a late one leaves a newer request waiting. */
    private class CaptureAttempt { var timeout: Job? = null }

    private val captureLock = Any()
    private var attempt: CaptureAttempt? = null

    /** Ends [only], or whichever attempt waits when null. False when that one no longer waits. */
    private fun endCapture(only: CaptureAttempt? = null, tellHelper: Boolean): Boolean = synchronized(captureLock) {
        val waiting = attempt ?: return false
        if (only != null && only !== waiting) return false
        attempt = null
        waiting.timeout?.cancel()
        _capturing.value = false
        // Posted under the lock, so it can't overtake the start of a newer attempt.
        if (tellHelper) loop.post { client.capture(false) }
        true
    }

    internal fun cancelCapture(notifyHelper: Boolean) {
        endCapture(tellHelper = notifyHelper && helperStatus.value is HelperStatus.Up)
    }

    internal fun onChordPush(codes: List<Int>) {
        if (endCapture(tellHelper = false)) core.setShortcut(codes)
    }

    /** Asks the helper for the next chord, saved as the shortcut when it comes. False when the helper isn't running. */
    fun captureShortcut(): Boolean {
        if (helperStatus.value !is HelperStatus.Up) return false
        synchronized(captureLock) {
            attempt?.timeout?.cancel()
            val mine = CaptureAttempt()
            attempt = mine
            _capturing.value = true
            loop.post { if (client.capture(true).isFailure) endCapture(mine, tellHelper = false) }
            mine.timeout = scope.launch {
                delay(CAPTURE_WAIT_MS)
                endCapture(mine, tellHelper = true)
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

    fun panelDelegate(): PanelDelegate = PanelDelegate(core, vendorFanModeFlow, scope)

    /** The Device health readings: read once on collection, the live rows again every 2 s. */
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
                if (it is HelperStatus.Up) {
                    loop.post {
                        readTables()
                        saveWritesBaseline()
                    }
                } else {
                    cancelCapture(notifyHelper = false)
                }
            }
        }
        app.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
            cachedBattery = parseBatteryIntent(it)
        }
        runCatching {
            cachedThermalStatus = pm.currentThermalStatus
            pm.addThermalStatusListener(thermalListener)
        }
        displays.registerDisplayListener(displayListener, main)
    }

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        cachedThermalStatus = status
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            cachedBattery = parseBatteryIntent(intent)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) { cachedDocked = null; cachedHzAt = 0L; cachedModesHz = null }
        override fun onDisplayRemoved(displayId: Int) { cachedDocked = null; cachedHzAt = 0L; cachedModesHz = null }
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == MAIN_DISPLAY) {
                cachedHzAt = 0L
                cachedModesHz = null
                if (overlaysStarted) overlays.onDisplayChanged()
            }
            cachedDocked = null
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val on = intent.action == Intent.ACTION_SCREEN_ON
            if (on != pm.isInteractive) return
            screenOnFlow.value = on
            engine.setScreen(on)
        }
    }

    init {
        // Pages can request readings before setup allows the power engine to start.
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        app.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        screenOnFlow.value = pm.isInteractive
        scope.launch {
            sampler.needsTimer(screenOnFlow).collect { want -> loop.post { sampleTimer(want) } }
        }
    }

    // ---- On the power loop ----------------------------------------------------------------------------------------

    private fun detect() {
        val before = game.value
        val after = detector.tick()
        if (after == before) return
        game.value = after
        engine.setGame(after)
        // Never the package: the report must not say which app is open.
        PanelEvents.record("Game", if (after != null) "a game started" else "game ended")
        VoimaPower.onForegroundGameChanged?.invoke(app, after != null)
        VoimaPower.onForegroundAppChanged?.invoke(app, after)
        Banner.text(before, after, store.value, screenHz(), facts::label)?.let { _banners.tryEmit(it) }
    }

    private fun forgetGame() {
        detector.screenOff()
        if (game.value == null) return
        game.value = null
        engine.setGame(null)
        PanelEvents.record("Game", "game ended")
        VoimaPower.onForegroundGameChanged?.invoke(app, false)
        VoimaPower.onForegroundAppChanged?.invoke(app, null)
    }

    private fun saveWritesBaseline() {
        if (store.writesBaselineKb == null) deviceReader.lifetimeWriteKb()?.let { store.writesBaselineKb = it }
    }

    private fun readTables() {
        tables.value = mergeTables(tables.value, Tables.read(RealSysFs))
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

    /** Fast-path batch read via the native C++ daemon when connected and all paths are allowlisted. */
    private fun readViaDaemon(paths: List<String>): List<String>? {
        if (paths.isEmpty()) return emptyList()
        if (!paths.all(WatchdogPolicy::isAllowedReadPath)) return null
        val daemon = PanelRuntime.daemonIfConnected() ?: return null
        val batch = daemon.readFilesBatch(paths) ?: return null
        if (batch.size != paths.size) return null
        return batch.map { it.orEmpty() }
    }

    /** Background in-game core sample via the native C++ daemon's binary `SAMPLE_POWER` op. */
    private fun samplePowerNative(p: SamplePaths): NativeCoreReading? {
        val daemon = PanelRuntime.daemonIfConnected() ?: return null
        val res = daemon.samplePower(
            gpuBusyPath = p.gpuDir?.let { "$it/gpu_busy_percentage" },
            cpuZonePaths = p.cpuZones,
            gpuZonePaths = p.gpuZones,
            battZonePaths = p.batteryZones,
            skinZonePaths = p.skinZones,
            fanDutyPath = FanNodes.DUTY,
            readProcStat = true,
        ) ?: return null
        val stat = if (res.cores.isEmpty()) {
            null
        } else {
            HashMap<Int, CoreTimes>(res.cores.size).apply {
                for (c in res.cores) put(c.cpuId, CoreTimes(c.busyJiffies, c.totalJiffies))
            }
        }
        val sample = PowerSample(
            gpuBusy = res.gpuBusy,
            cpuC = res.cpuC,
            gpuC = res.gpuC,
            fanPercent = res.fanDuty?.let { FanNodes.percent(it, p.fanPeriod) },
            batteryC = res.batteryC,
            skinC = res.skinC,
        )
        return NativeCoreReading(sample, stat)
    }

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

    private fun parseBatteryIntent(sticky: Intent): BatterySticky {
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        val tempTenths = sticky.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return BatterySticky(
            percent = if (level >= 0) level * 100 / scale else null,
            voltageMv = sticky.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0).takeIf { it > 0 },
            plugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            tempC = tempTenths.takeIf { it in -200..1500 }?.let { it / 10.0 },
        )
    }

    private fun battery(): BatteryNow? {
        val info = cachedBattery ?: app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.let(::parseBatteryIntent)?.also { cachedBattery = it } ?: return null
        val needUi = sampler.hasCollectors
        val current = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Int.MIN_VALUE }
        // CHARGE_COUNTER is only shown in UI/overlay; skip the extra health HAL Binder IPC during background gameplay.
        val charge = if (needUi) bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 } else null
        return BatteryNow(
            percent = info.percent,
            currentUa = current,
            voltageMv = info.voltageMv,
            plugged = info.plugged,
            chargeUah = charge?.toLong(),
            tempC = info.tempC,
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
        private const val FAN_TAG = "VoimaFan"
        private const val SAMPLE_MS = 1_000L
        private const val SCREEN_HZ_CACHE_MS = 3_000L
        private const val DEVICE_LIVE_MS = 2_000L
        private const val ROOT_COMMAND_MAX = 250
        /** The helper's own capture window is 3 s from the first press; give up waiting well after it. */
        private const val CAPTURE_WAIT_MS = 10_000L

        private fun rootOnly(path: String) = path.startsWith(FanNodes.DIR) || "/kgsl" in path

        fun standaloneInstalled(context: Context): Boolean = Conflict.POWER.installed(context)

        /** Preserves already-discovered CPU policies, GPU table, and possible cores when a re-read is partial. */
        internal fun mergeTables(current: Tables?, fresh: Tables): Tables {
            if (current == null) return fresh
            val policies = if (fresh.policies.size >= current.policies.size) fresh.policies else current.policies
            val gpu = fresh.gpu ?: current.gpu
            val possible = if (fresh.possible.size >= current.possible.size) fresh.possible else current.possible
            return Tables(policies, gpu, possible)
        }
    }
}

private class AndroidPowerWakeLock(pm: PowerManager) : WakeLock {
    private val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voima:power-fan").apply { setReferenceCounted(false) }

    override fun acquire(timeoutMs: Long) = lock.acquire(timeoutMs)

    override fun release() {
        if (lock.isHeld) lock.release()
    }
}
