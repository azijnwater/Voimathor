package fi.voima.thor.power.facade

import fi.voima.thor.core.HardwareGate
import fi.voima.thor.core.Feature
import fi.voima.thor.core.Conflict
import android.app.AlarmManager
import android.app.PendingIntent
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
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.root.WatchdogPolicy
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.auto.AutoIo
import fi.voima.thor.power.auto.AutoMemory
import fi.voima.thor.power.auto.AutoRunner
import fi.voima.thor.power.auto.EngineHost
import fi.voima.thor.power.auto.HelperAutoIo
import fi.voima.thor.power.auto.OverlayFrames
import fi.voima.thor.power.auto.PrefsMemoryStorage
import fi.voima.thor.power.device.CoreTimes
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.RealSysFs
import fi.voima.thor.power.engine.OtherGpuApp
import fi.voima.thor.power.engine.CheckAlarm
import fi.voima.thor.power.engine.ExecutorLoop
import fi.voima.thor.power.engine.HelperPort
import fi.voima.thor.power.engine.PowerEngine
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.engine.WakeLock
import fi.voima.thor.power.games.AndroidAppFacts
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.games.ForegroundDetector
import fi.voima.thor.power.games.RateHoldCleanup
import fi.voima.thor.power.games.Neutral
import fi.voima.thor.power.games.ShellTopScreen
import fi.voima.thor.power.games.UsageStatsEvents
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.overlay.PowerOverlays
import fi.voima.thor.power.store.OverlayElement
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
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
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
        io.frames(pkg, targetFps, refreshHz, probe, overlay, gpuSweep).also { last = it?.let { r -> pkg to (r.overlay ?: r.window).shownFps } }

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
    @Volatile private var cachedThermalStatus: Int? = null
    private val vendorFanModeFlow = MutableStateFlow<Int?>(null)
    private val screenOnFlow = MutableStateFlow(false)
    @Volatile private var cachedPerfMode: Int? = null

    private val store = PowerStore.open(app)
    private val helperStatus = client.status(HelperOwner.POWER)
    private val loop = ExecutorLoop()

    private val screenRate = ScreenRate(app, elapsed)
    @Volatile private var cachedExternal: List<Int>? = null
    @Volatile private var displaysWatched = false

    private val autoIo = RecordingAutoIo(HelperAutoIo(client))
    private var framesRead: () -> Boolean = { false }
    private var foreground: () -> String? = { null }
    @Volatile private var overlayVisible = false

    private val sampler = Sampler(
        paths = { SamplePaths.resolve(RealSysFs) },
        helper = ::readBatch,
        direct = ::readDirect,
        battery = ::battery,
        // Stored only once the listener is there: it isn't while power is blocked.
        thermal = { cachedThermalStatus ?: runCatching { pm.currentThermalStatus }.getOrDefault(0) },
        fps = { autoIo.fps(foreground()).takeIf { framesRead() } },
        now = elapsed,
        docked = ::docked,
        nativeCore = ::samplePowerNative,
        needRam = { overlayVisible && OverlayElement.RAM in store.value.overlayElements },
        needChargeUah = { overlayVisible && OverlayElement.TIME_LEFT in store.value.overlayElements },
        chargeUah = ::chargeUah,
        batteryThermal = ::batteryThermal,
        nativeThermal = ::samplePowerThermalNative,
    )

    private fun fanInEffect() = core.state.value.fanInEffect

    private fun docked() = externalDisplays().isNotEmpty()

    /** The public presentation displays other than the Thor's two built-in screens: an external monitor or TV. */
    private fun externalDisplays(): List<Int> {
        cachedExternal?.let { return it }
        // Without the listener nothing would clear a stored answer.
        if (!displaysWatched) return readExternalDisplays()
        return readExternalDisplays().also { cachedExternal = it }
    }

    private fun readExternalDisplays(): List<Int> = runCatching {
        displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).filter {
            it.displayId != Thor.TOP_DISPLAY && it.displayId != Thor.BOTTOM_DISPLAY &&
                it.flags and Display.FLAG_PRIVATE == 0
        }.map { it.displayId }
    }.getOrDefault(emptyList())

    private val guardLock = AndroidPowerWakeLock(pm, "voima:fan-guard")
    private val fanAlarm = FanCheckAlarm(app)

    private val engine = PowerEngine(
        store, HelperPort(client, scope, ::readViaDaemon), RealSysFs, sampler, loop, AndroidPowerWakeLock(pm),
        vendorFanMode = { vendorFanModeFlow.value ?: system(FanPlans.KEY_MODE)?.trim()?.toIntOrNull() },
        vendorPerfMode = { cachedPerfMode ?: system(PowerPlans.PERF_MODE)?.trim()?.toIntOrNull() },
        now = SystemClock::elapsedRealtime,
        log = { Log.i(FAN_TAG, it) },
        guardLock = guardLock,
        alarm = fanAlarm,
        vendorLayout = { system(ThorSystemControls.KEY_TEMP_ABXY_LAYOUT_MODE)?.trim()?.toIntOrNull().let { ControllerStyle.fromModeValue(it ?: ControllerStyle.ODIN.modeValue) } },
        boot = { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0) },
        otherGpuApp = { runCatching { app.packageManager.getPackageInfo(OtherGpuApp.PACKAGE, 0) }.isSuccess },
    )
    private val sampleTimer = SampleTimer(loop, sampler, engineTicking = { engine.ticking.value }, periodMs = SAMPLE_MS)
    private val autoMemory = AutoMemory(PrefsMemoryStorage(app))
    private val auto = AutoRunner(
        EngineHost(engine), autoIo, { store.value }, screenRate.settings, screenRate.display, autoMemory, elapsed,
        screenHzReader = screenRate::hz,
    )
    private val overlayFrames = OverlayFrames(
        EngineHost(engine), autoIo, autoRuns = { auto.status.value != null },
        wanted = { overlayVisible && store.value.overlayElements.any { it in FRAME_ELEMENTS } }, screenHz = screenRate::hz,
    )

    private val facts = AndroidAppFacts(app)
    private val detector = ForegroundDetector(
        UsageStatsEvents(app), ShellTopScreen(::rootShell, ::externalDisplays) { Neutral.isNeutral(it, facts) }, facts, ::docked, System::currentTimeMillis,
    )
    /** The display [game] is on. */
    private val gameDisplay = MutableStateFlow(Thor.TOP_DISPLAY)
    private val game = MutableStateFlow<String?>(null)

    /** Whether a game is open on the top screen. Null while nobody looks (power off, no helper, screen off) or it can't be read. */
    @Volatile var gameOpen: Boolean? = null
        private set
    private val tables = MutableStateFlow<Tables?>(null)

    private val deviceFs = HelperFirstFs(::readBatch, RealSysFs)
    private val deviceFacts = AndroidDeviceFacts(app, deviceFs) { RootClient.shared.available() }
    private val deviceReader = DeviceReader(deviceFs, deviceFacts, ::fanInEffect, { tables.value }, { store.writesBaselineKb })

    private val _banners = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Banner texts for the notice banner, when a game with its own settings comes or goes. */
    val banners: SharedFlow<String> = _banners.asSharedFlow()

    val sample = sampler.sample
    val sampleWithRpm = sampler.sampleWithRpm

    /** Setup is at its power step: what the player picks there runs at once, not only when setup is finished. */
    @Volatile private var forSetup = false

    private val env = object : PowerEnv {
        override fun blocked() = if (Thor.isLineageThor) Blocked.LITE else PowerGate.check(
            model = Thor.model(),
            standalone = standaloneInstalled(app),
            setupDone = forSetup || VoimaSettings.get(app).value.onboardingDone,
        )
        override fun grants() = Grants(UsageStatsEvents.usageAccess(app), Settings.canDrawOverlays(app))
        override fun screenHz() = screenRate.hz()
        override fun screenOn() = pm.isInteractive
    }

    val core: PowerCore

    init {
        framesRead = { auto.status.value != null || overlayFrames.game != null }
        foreground = { game.value }
        engine.addTickListener { detect() }
        engine.addStopListener { forgetGame() }
        scope.launch {
            engine.gpuTaker.drop(1).collect { PanelEvents.record("GPU", it?.let { t -> "left to DroidDeck (${t.name.lowercase()})" } ?: "Voimathor's again") }
        }
        auto.attach()
        overlayFrames.attach()
        core = PowerCore(
            store, EngineControlOf(engine), env, helperStatus, auto.status, game, tables, sampler.live, scope, ::firstStart,
            reads = deviceFacts, autoLog = auto.log,
        )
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
        val rateCleanup = RateHoldCleanup(
            marked = { store.rateHeld },
            clear = { store.rateHeld = false },
            release = { client.releaseScreenHz().isSuccess },
        )
        scope.launch(Dispatchers.IO) {
            helperStatus.collectLatest { status ->
                if (status is HelperStatus.Up) rateCleanup.runUntilClear()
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
        if (VoimaSettings.get(app).value.onboardingDone && Thor.has(Feature.POWER)) enableTile()
        main.post { surfaces(ok) }
        return ok
    }

    fun startForSetup(): Boolean {
        forSetup = true
        return start()
    }

    /** Resets power settings, learned Auto memory, and stops active overlays / engine management. */
    fun reset() {
        forSetup = false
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

    fun onMain(block: () -> Unit) { main.post(block) }

    /** The overlay, banner and quick-menu windows; [start] starts them on the main thread while power may run. */
    val overlays: PowerOverlays by lazy {
        PowerOverlays.create(
            app, core, sample, banners,
            gameName = facts::label,
            display = gameDisplay,
            onOverlayVisibleChanged = { overlayVisible = it },
        )
    }

    fun panelDelegate(): PanelDelegate = PanelDelegate(core, vendorFanModeFlow, scope, detector::screensSwapped)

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
        displaysWatched = true
        screenRate.watch(main, core::onScreenChanged)
    }

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        cachedThermalStatus = status
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val before = cachedBattery
            val now = parseBatteryIntent(intent).also { cachedBattery = it }
            // AYN starts or stops its own fan with the charger.
            if (before != null && before.plugged != now.plugged) checkFan()
        }
    }

    /** The Thor may fall asleep again as soon as a receiver returns, so it is kept awake until the check is done. */
    private fun checkFan() {
        if (pm.isInteractive) return
        guardLock.acquire(FAN_CHECK_LOCK_MS)
        engine.checkFan()
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) { cachedExternal = null }
        override fun onDisplayRemoved(displayId: Int) { cachedExternal = null }
        override fun onDisplayChanged(displayId: Int) {
            if ((displayId == Thor.TOP_DISPLAY || displayId == gameDisplay.value) && overlaysStarted) overlays.onDisplayChanged()
            cachedExternal = null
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
        val due = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = checkFan()
        }
        app.registerReceiver(due, IntentFilter(FanCheckAlarm.ACTION), Context.RECEIVER_NOT_EXPORTED)
        screenOnFlow.value = pm.isInteractive
        scope.launch {
            sampler.needsTimer(screenOnFlow, engine.ticking).collect { want -> loop.post { sampleTimer.setRunning(want) } }
        }
    }

    // ---- On the power loop ----------------------------------------------------------------------------------------

    private fun detect() {
        val before = game.value
        val after = detector.tick()
        engine.setGameShown(detector.shown)
        gameDisplay.value = detector.display
        gameOpen = if (after != null) true else if (detector.topKnown) false else null
        if (after == before) return
        game.value = after
        engine.setGame(after)
        // Never the package: the report must not say which app is open.
        PanelEvents.record("Game", if (after != null) "a game started" else "game ended")
        VoimaPower.onForegroundGameChanged?.invoke(app, after)
        VoimaPower.onForegroundAppChanged?.invoke(app, after)
        Banner.text(before, after, store.value, screenRate.hz(), facts::label)?.let { _banners.tryEmit(it) }
    }

    private fun forgetGame() {
        detector.screenOff()
        gameOpen = null
        gameDisplay.value = Thor.TOP_DISPLAY
        if (game.value == null) return
        game.value = null
        engine.setGame(null)
        PanelEvents.record("Game", "game ended")
        VoimaPower.onForegroundGameChanged?.invoke(app, null)
        VoimaPower.onForegroundAppChanged?.invoke(app, null)
    }

    private fun saveWritesBaseline() {
        if (store.writesBaselineKb == null) deviceReader.lifetimeWriteKb()?.let { store.writesBaselineKb = it }
    }

    private fun readTables() {
        tables.value = mergeTables(tables.value, Tables.read(RealSysFs))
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

    /** Batch read via the native daemon first, falling back to the root helper when the daemon is unavailable. */
    private fun readBatch(paths: List<String>): List<String>? =
        readViaDaemon(paths) ?: if (helperStatus.value is HelperStatus.Up) client.read(paths).getOrNull() else null

    /** Background in-game core sample via the native C++ daemon's binary `SAMPLE_POWER` op. */
    private fun samplePowerNative(p: SamplePaths): NativeCoreReading? {
        val daemon = PanelRuntime.daemonIfConnected() ?: return null
        val res = daemon.samplePower(
            gpuBusyPath = p.gpuDir?.let { "$it/gpu_busy_percentage" },
            cpuZonePaths = p.cpuZones,
            gpuZonePaths = p.gpuZones,
            battZonePaths = p.batteryZones,
            skinZonePaths = p.skinZones,
            fanDutyPath = FanNodes.DUTY.takeIf { HardwareGate.mayRead(it) }.orEmpty(),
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

    /** Thermal-only screen-off sample via the native C++ daemon's binary `SAMPLE_POWER` op. */
    private fun samplePowerThermalNative(p: SamplePaths): PowerSample? {
        val daemon = PanelRuntime.daemonIfConnected() ?: return null
        val res = daemon.samplePower(
            gpuBusyPath = "",
            cpuZonePaths = p.cpuZones,
            gpuZonePaths = p.gpuZones,
            battZonePaths = p.batteryZones,
            skinZonePaths = p.skinZones,
            fanDutyPath = "",
            readProcStat = false,
        ) ?: return null
        return PowerSample(
            cpuC = res.cpuC,
            gpuC = res.gpuC,
            batteryC = res.batteryC,
            skinC = res.skinC,
        )
    }

    /** Without the helper: direct reads, then one root call for the root-only GPU and fan nodes that failed. */
    private fun readDirect(paths: List<String>): List<String> {
        val texts = paths.map { RealSysFs.read(it) }.toMutableList()
        val missing = paths.indices.filter { i -> texts[i] == null && rootOnly(paths[i]) && HardwareGate.mayRead(paths[i]) }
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

    // Only batteryReceiver's readings are stored: it isn't registered while power is blocked.
    private fun batterySticky(): BatterySticky? =
        cachedBattery ?: app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::parseBatteryIntent)

    private fun batteryThermal(): BatteryThermal? {
        // Refresh thermal status directly during screen-off checks so a missed listener callback in Doze can't leave a stale SEVERE/CRITICAL reading.
        runCatching { cachedThermalStatus = pm.currentThermalStatus }
        return batterySticky()?.let { BatteryThermal(plugged = it.plugged, tempC = it.tempC) }
    }

    private fun battery(): BatteryNow? {
        val info = batterySticky() ?: return null
        val current = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Int.MIN_VALUE }
        return BatteryNow(
            percent = info.percent,
            currentUa = current,
            voltageMv = info.voltageMv,
            plugged = info.plugged,
            tempC = info.tempC,
        )
    }

    /** `BATTERY_PROPERTY_CHARGE_COUNTER` (µAh); only queried when the overlay shows Time left. */
    private fun chargeUah(): Long? =
        bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 }?.toLong()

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
        private const val FAN_TAG = "VoimaFan"
        private const val FAN_CHECK_LOCK_MS = 10_000L
        private const val SAMPLE_MS = 1_000L
        private val FRAME_ELEMENTS = setOf(OverlayElement.FPS, OverlayElement.FPS_TREND)
        private const val DEVICE_LIVE_MS = 2_000L
        private const val ROOT_COMMAND_MAX = 250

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

/** Runs in Doze too, where Android may hold a plain alarm back for hours. */
private class FanCheckAlarm(private val app: Context) : CheckAlarm {
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val due = PendingIntent.getBroadcast(
        app, 0, Intent(ACTION).setPackage(app.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun set(delayMs: Long) {
        val at = SystemClock.elapsedRealtime() + delayMs
        runCatching { alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, due) }
            .onFailure { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, due) }
    }

    override fun cancel() = alarms.cancel(due)

    companion object {
        const val ACTION = "fi.voima.thor.power.FAN_CHECK"
    }
}

private class AndroidPowerWakeLock(pm: PowerManager, tag: String = "voima:power-fan") : WakeLock {
    private val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply { setReferenceCounted(false) }

    override fun acquire(timeoutMs: Long) = lock.acquire(timeoutMs)

    override fun release() {
        if (lock.isHeld) lock.release()
    }
}
