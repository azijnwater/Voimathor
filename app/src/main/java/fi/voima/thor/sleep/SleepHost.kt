package fi.voima.thor.sleep

import fi.voima.thor.core.Thor
import fi.voima.thor.core.Conflict
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.core.settings.VoimaSettings
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Builds sleep's parts and runs them. Cycle steps run in order on one thread; the lid rules, the battery
 * session and the screen events run first on a second thread, so a long step never delays a lid timer or a false-wake
 * re-sleep. Settings come from [SleepControl], which calls [settingsChanged] while sleep may run.
 */
class SleepHost(
    context: Context,
    private val shell: RootExec = RootClient.shared,
    private val devices: InputDevices = InputDevices(),
) : SleepRuntime, SleepChecks {
    private val app = context.applicationContext
    private val power = app.getSystemService(PowerManager::class.java)
    private val wakeLock = AndroidWakeLock(app)
    private val elapsed = { SystemClock.elapsedRealtime() }

    private val cycleThread = HandlerThread("voima-sleep").apply { start() }
    private val lidThread = HandlerThread("voima-sleep-lid").apply { start() }
    private val cycleHandler = Handler(cycleThread.looper)
    private val lidHandler = Handler(lidThread.looper)
    internal val cycleLooper: Looper get() = cycleThread.looper
    internal val lidLooper: Looper get() = lidThread.looper
    /** Test seam: each screen event as each thread handles it. */
    @Volatile internal var trace: ((String) -> Unit)? = null

    val log = ActivityLog(PrefsLogStore.open(app), System::currentTimeMillis)
    val store = SleepSettingsStore.open(app)
    val record = CycleRecord(PrefsCycleStore.open(app))
    private val battery = AndroidBattery(app)
    val sessions = BatterySessions(PrefsSessionStore.open(app), battery)

    private val wakes = WakeReader(app, shell) { freezer.top().getOrNull() }

    private val device = object : SleepDevice {
        override fun screenOn() = power.isInteractive
        override fun pluggedIn() = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } ?: false
    }
    private val settings = { store.value }
    private val switches = SleepSwitches.android(app, shell)
    private val separation = chargingSeparationSwitch(app, shell)
    private val lid = LidGuard(
        settings, record, separation, SleepKey.root(shell), HandlerScheduler(lidHandler), log, Pause.REAL,
        onSeparationRestored = { fi.voima.thor.power.charge.ChargeLimiter.get(app).onLidSeparationRestored() },
        onReleased = { if (power.isInteractive) wake(System.currentTimeMillis(), sessions.realWake()) },
    )
    private val lidMemory = LidMemory.open(app)
    private val basicSyncStates = BasicSyncStates()
    private val keyMapperStates = KeyMapperStates()
    private val broadcaster = AndroidBroadcaster(app)
    private val link = BasicSyncLink(broadcaster, basicSyncStates, elapsed, Pause.REAL)
    val apps = SleepApps(
        settings, AndroidPackages(app), broadcaster, link, LocalHealthProbe(),
        BasicSyncRun(link, AndroidNetwork(app), wakeLock, elapsed, Pause.REAL), PrefsSyncModeStore.open(app),
        ScreenWatch(device, lid::isFalseWake, ::falseWake), log, elapsed, Pause.REAL,
        VpnAndKeys(AndroidPackages(app), broadcaster, RootTailscaleProbe(shell), keyMapperStates, elapsed, Pause.REAL),
    )
    private val vpn = TailscaleVpn(app)
    /** For the panel's tile. Tailscale's service alone doesn't mean that it is connected: it may still be starting, or need a login. */
    private val tailscale = TailscaleSwitch(broadcaster, { if (vpn.up()) RootTailscaleProbe(shell).connected() else false }, elapsed, Pause.REAL)
    private val steps = object : SleepSteps by CoreSteps(SleepConditions(settings, { BatteryReading.read(app) }), lid, apps) {
        override fun onFalseWake() = falseWake()
    }
    private val timer: DelayTimer = AndroidDelayTimer(app, cycleHandler, wakeLock) { onCycle { cycle.delayDue() } }
    private val emptyBattery = EmptyBattery(
        settings, { BatteryReading.read(app) },
        AndroidDelayTimer(app, cycleHandler, wakeLock, SleepAlarmReceiver.BATTERY) { onCycle { cycle.batteryCheckDue() } },
    ) {
        // The time it lies there turned off isn't sleep.
        sessions.realWake()?.let { slept -> sessions.wokenBy(slept, WokenBy(WakeCause.TURNED_OFF)) }
        shell.exec("svc power shutdown").isSuccess
    }
    private val deepDoze = DeepDoze(RootDoze(shell))
    private val freezer = RootFreezer(app, shell)
    private val gameFreeze = GameFreeze(freezer, Pause.REAL)
    private val retry = HandlerScheduler(cycleHandler).let { timers ->
        object : Scheduler by timers {
            override fun after(ms: Long, task: () -> Unit) = timers.after(ms) { step(task) }
        }
    }
    val cycle: SleepCycle = SleepCycle(settings, device, switches, record, timer, log, Pause.REAL, steps, deepDoze, gameFreeze, AppsFreeze(freezer, Pause.REAL), emptyBattery, retry)
    val control = SleepControl(store, this, this)

    // Owned by the caller's thread, under this object's lock.
    private var running = false
    private var lidRunning = false
    private var lidFailed = false
    private var pageOpen = false
    private var screenReceiverOn = false
    private var basicSyncReceiver: Cancel? = null
    private var keyMapperReceiver: Cancel? = null
    @Volatile private var cachedCapabilities: Capabilities? = null
    private val capabilitiesEpoch = AtomicInteger()

    // Touched only on the lid thread.
    private var lidReader: InputEventThread? = null
    private var powerReader: InputEventThread? = null
    private var displays: DisplayWatcher? = null

    // ---- Running --------------------------------------------------------------------------------------------------

    /** Safe to call repeatedly. Also retries lid features stopped by a reader failure. */
    @Synchronized fun start() {
        lidFailed = false
        val mayRun = mayRun()
        // Before the cycle starts, because a sync it begins with leaves BasicSync stopped.
        onCycle { apps.settleSyncMode(store.value, record, mayRun) }
        reconcile()
    }

    @Synchronized override fun settingsChanged(before: SleepSettings, after: SleepSettings) {
        if (before.lidStayAsleep != after.lidStayAsleep || before.lidCharge != after.lidCharge) lidFailed = false
        onLid { lid.settingsChanged() }
        val mayRun = mayRun()
        onCycle { apps.settingsChanged(before, after, record, mayRun) }
        if (before.deepDoze && !after.deepDoze) onCycle { cycle.deepDozeSwitchedOff() }
        if (before.pauseGame && !after.pauseGame) onCycle { cycle.pauseGameSwitchedOff() }
        if (!after.pausedApps.containsAll(before.pausedApps)) onCycle { cycle.pausedAppsChanged() }
        reconcile()
    }

    override fun pendingRestore(): List<Item> = record.state.pending

    @Synchronized fun pageShown() {
        capabilitiesEpoch.incrementAndGet()
        cachedCapabilities = null
        apps.pageShown()
        pageOpen = true
        reconcile()
    }

    @Synchronized fun pageHidden() {
        capabilitiesEpoch.incrementAndGet()
        cachedCapabilities = null
        pageOpen = false
        reconcile()
    }

    /** "Dismiss": on the cycle thread, so it never interleaves with a wake's restore. */
    fun forgetPendingRestore() = onCycle { cycle.forgetPendingRestore() }

    /** Replaces all sleep settings at once (e.g. config import) and reconciles live listeners. */
    @Synchronized fun replaceSettings(next: SleepSettings) {
        val before = store.value
        store.update { next }
        val after = store.value
        if (before != after) settingsChanged(before, after)
    }

    /** Resets all sleep settings, logs, battery history, cycle record, sync mode, and lid memory. */
    @Synchronized fun reset() {
        val before = store.value
        store.reset()
        settingsChanged(before, store.value)
        // Wait for any queued lid/cycle stop handback to run before clearing stored records.
        val handbackDone = java.util.concurrent.CountDownLatch(1)
        onLid {
            onCycle {
                try {
                    cycle.forgetPendingRestore()
                } finally {
                    handbackDone.countDown()
                }
            }
        }
        runCatching { handbackDone.await(3, java.util.concurrent.TimeUnit.SECONDS) }
        log.clear()
        sessions.reset()
        capabilitiesEpoch.incrementAndGet()
        cachedCapabilities = null
        lidMemory.closed = null
        for (file in SLEEP_PREFS_FILES) {
            if (file != SleepSettingsStore.FILE) {
                app.getSharedPreferences(file, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    /**
     * An exact alarm of sleep fired. If the process was gone, [start] has settled the cycle first. Returns at once: the
     * step can run for minutes (a sync), so a wake lock, not the broadcast, keeps the Thor awake until the step starts.
     */
    fun alarmFired(action: String? = SleepAlarmReceiver.ACTION) {
        start()
        val bridge = wakeLock.hold(STEP_LOCK_MS)
        lidHandler.post {
            cycleHandler.post {
                bridge.cancel()
                step { if (action == SleepAlarmReceiver.BATTERY) cycle.batteryCheckDue() else cycle.delayDue() }
            }
        }
    }

    private fun reconcile() {
        val s = store.value
        val run = mayRun() && s.enabled
        if (run && !running) {
            running = true
            registerScreenReceiver()
            val awake = power.isInteractive
            onLid {
                // A session left by a previous process ends at the first sight of the screen on.
                if (awake) sessions.realWake() else sessions.screenOff()
                onCycle { cycle.start() }
            }
        } else if (!run && running) {
            running = false
            unregisterScreenReceiver()
            onLid {
                sessions.abandon()
                onCycle { cycle.stop() }
            }
        }

        val lidNode = devices.lid()?.takeIf { File(it.path).canRead() }
        val wantLid = run && (s.lidStayAsleep || s.lidCharge) && lidNode != null && !lidFailed
        if (wantLid && !lidRunning) onLid { startLid(lidNode!!) }
        // A separation entry held by a previous process's lid is given back when this one's lid won't run.
        if (!wantLid && (lidRunning || record.state.separationHeld)) onLid { stopLid() }
        lidRunning = wantLid
        val wantPower = wantLid && s.lidStayAsleep
        onLid { powerReader(wantPower) }

        // BasicSync is asked for its state before it gets its mode back.
        val wantBasicSync = (run && s.basicSync) || pageOpen || Item.BASICSYNC in record.changes || apps.syncModeCaptured
        if (wantBasicSync && basicSyncReceiver == null) basicSyncReceiver = BasicSyncReceiver.register(app, basicSyncStates)
        if (!wantBasicSync) basicSyncReceiver = basicSyncReceiver?.let { it.cancel(); null }

        // Key Mapper reports only changes, so its receiver stays up from the moment the option is on.
        val wantKeyMapper = (run && s.keyMapper) || pageOpen
        if (wantKeyMapper && keyMapperReceiver == null) keyMapperReceiver = KeyMapperReceiver.register(app, keyMapperStates)
        if (!wantKeyMapper) keyMapperReceiver = keyMapperReceiver?.let { it.cancel(); keyMapperStates.clear(); null }
    }

    fun mayRun(): Boolean = onboardingDone() && !standaloneInstalled()

    // ---- Screen and power events ----------------------------------------------------------------------------------

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                // isInteractive is the truth: a broadcast that disagrees with it is stale.
                Intent.ACTION_SCREEN_OFF -> if (!power.isInteractive) screenOff()
                Intent.ACTION_SCREEN_ON -> if (power.isInteractive) screenOn()
                Intent.ACTION_POWER_CONNECTED -> {
                    sessions.powerConnected()
                    onCycle { cycle.powerConnected() }
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    sessions.powerDisconnected()
                    onCycle { cycle.powerDisconnected() }
                }
            }
        }
    }

    private fun screenOff() {
        // Held until the cycle's step has its own: the Thor could fall asleep between the two threads.
        val bridge = wakeLock.hold(STEP_LOCK_MS)
        lidHandler.post {
            guarded(::screenOffOnLid)
            cycleHandler.post { bridge.cancel() }
        }
    }

    private fun screenOffOnLid() {
        trace?.invoke("lid screenOff")
        lid.screenOff()
        sessions.screenOff()
        onCycle {
            trace?.invoke("cycle screenOff")
            cycle.screenOff()
        }
    }

    private fun screenOn(at: Long = System.currentTimeMillis()) = onLid {
        trace?.invoke("lid screenOn")
        lid.screenOn()
        wake(at, if (lid.isFalseWake()) null.also { falseWake() } else sessions.realWake())
    }

    /** [slept] is the end of the sleep that is over, or null when none is. */
    private fun wake(at: Long, slept: Long?) = onCycle {
        trace?.invoke("cycle screenOn")
        cycle.screenOn()
        // After giving back: this waits on root, and a paused game must not wait for it.
        if (slept != null) wakes.read(at)?.let { sessions.wokenBy(slept, it) }
    }

    /** Whichever thread sees a false wake first sends the Thor back to sleep; the session counts it once. */
    private fun falseWake() {
        if (sessions.falseWake()) lid.onFalseWake()
    }

    private fun registerScreenReceiver() {
        if (screenReceiverOn) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            // Android tells apps one by one that the screen is on: a paused app must not come before the one that thaws it.
            priority = SCREEN_PRIORITY
        }
        app.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        screenReceiverOn = true
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverOn) return
        runCatching { app.unregisterReceiver(screenReceiver) }
        screenReceiverOn = false
    }

    // ---- Lid (lid thread) -----------------------------------------------------------------------------------------

    private fun startLid(node: InputNode) {
        val awake = power.isInteractive
        val closed = LidStart.probe(node.path, shell, awake, lidMemory.closed)
        lidMemory.closed = closed
        val watcher = DisplayWatcher(app, lidHandler) { lid.displayChanged(it) }
        lid.start(closed, watcher.docked(), awake)
        watcher.start()
        displays = watcher
        lidReader = InputEventThread(node.path, devices.open, { e ->
            e.lidClosed?.let { c -> onLid { lidMemory.closed = c; lid.lidChanged(c) } }
        }, { reason -> onLid { lidReaderFailed(reason) } }).also { it.start() }
    }

    private fun stopLid() {
        lidReader?.stop()
        lidReader = null
        powerReader(false)
        displays?.stop()
        displays = null
        lid.stop()
    }

    private fun lidReaderFailed(reason: String) {
        if (lidReader == null) return
        lidReader?.stop()
        lidReader = null
        powerReader(false)
        displays?.stop()
        displays = null
        synchronized(this) {
            lidFailed = true
            lidRunning = false
        }
        lid.readerFailed(reason)
    }

    private fun powerReader(want: Boolean) {
        if (want && powerReader == null && lidReader != null) {
            val node = devices.powerButton() ?: return
            powerReader = InputEventThread(node.path, devices.open, { e ->
                if (e.powerPressed) onLid { lid.powerPressed() }
            }, { reason -> onLid { log.write(LogKind.LID, listOf("Power button: $reason")) } }).also { it.start() }
        }
        if (!want) {
            powerReader?.stop()
            powerReader = null
        }
    }

    // ---- Threads --------------------------------------------------------------------------------------------------

    private fun onLid(block: () -> Unit) {
        lidHandler.post { guarded(block) }
    }

    /** A cycle step, holding a partial wake lock (cap [STEP_LOCK_MS]; syncs hold their own). */
    private fun onCycle(block: () -> Unit) {
        cycleHandler.post { step(block) }
    }

    private fun step(block: () -> Unit) {
        val lock = wakeLock.hold(STEP_LOCK_MS)
        try {
            guarded(block)
        } finally {
            lock.cancel()
        }
    }

    /** A failing step is logged, never allowed to take the app process down. */
    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            runCatching { log.write(LogKind.SYSTEM, listOf("Sleep step failed: ${e.javaClass.simpleName}: ${e.message}")) }
        }
    }

    // ---- Checks ---------------------------------------------------------------------------------------------------

    override fun onboardingDone() = VoimaSettings.get(app).value.onboardingDone
    override fun standaloneInstalled() = Conflict.SLEEP.installed(app)
    override fun lidSensorFound() = devices.lid()?.let { File(it.path).canRead() } == true
    override fun exactAlarmsAllowed() = app.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    override fun syncthingBlocker() = apps.syncthingBlocker()
    override fun basicSyncBlocker() = apps.basicSyncBlocker()
    override fun syncBlocker(s: SleepSettings) = apps.syncBlocker(s)
    override fun tailscaleBlocker() = apps.tailscaleBlocker()
    override fun keyMapperBlocker() = apps.keyMapperBlocker()

    // ---- The panel's Tailscale tile --------------------------------------------------------------------------------

    fun tailscaleInstalled(): Boolean = apps.tailscaleBlocker() == null
    fun tailscaleConnected(): Boolean? = tailscale.connected()

    /** Whether Tailscale ended up as asked. */
    fun connectTailscale(on: Boolean): Boolean {
        // A reconnect that a wake still owes would undo the player's choice. Not through onCycle: that wake may be running.
        if (!on) record.remove(Item.TAILSCALE)
        val done = tailscale.send(on) && tailscale.confirm(on)
        // Sleep that began before Tailscale was down still found it connected.
        if (!on && done) record.remove(Item.TAILSCALE)
        return done
    }

    // ---- Status (off the main thread) -----------------------------------------------------------------------------

    fun capabilities(): Capabilities {
        val lidNode = devices.lid()
        val root = shell.exec("echo 1").getOrNull()?.trim() == "1"
        return Capabilities(
            root = root,
            lid = lidNode,
            lidReadable = lidNode?.let { File(it.path).canRead() } == true,
            isThor = Thor.supported(),
            powerButton = devices.powerButton(),
            docked = DisplayWatcher(app, lidHandler) {}.docked(),
            batterySaverControl = shell.readFlag("settings get global low_power") != null,
            chargingSeparationControl = separation != null && root,
        )
    }

    fun canPause(pkg: String) = freezer.isRealApp(pkg) && freezer.uid(pkg) != null

    fun switchStates() = SwitchStates(
        switches.wifi.read(), switches.bluetooth.read(), switches.batterySaver.read(), separation?.read(), switches.location?.read(),
        switches.wifiScan?.read(), switches.bluetoothScan?.read(),
    )

    /** Diagnostics: the app in front and whether it is frozen now. */
    private fun gameNow(): String {
        val pkg = freezer.top().getOrNull() ?: return "none or unknown"
        if (!freezer.isRealApp(pkg)) return "$pkg (not a game)"
        val uid = freezer.uid(pkg) ?: return "$pkg, uid unknown"
        val pids = freezer.pids(uid).orEmpty()
        val frozen = freezer.frozen(uid, pids)?.count { it.value }
        return "$pkg, ${pids.size} processes, ${frozen ?: "unknown"} frozen"
    }

    /**
     * Cached for the duration of a page visit; invalidated on [pageShown] and [pageHidden]. Without root it is asked again
     * at every poll, because root can answer a moment after the page opens.
     */
    private fun pageCapabilities(): Capabilities {
        cachedCapabilities?.let { return it }
        val epoch = capabilitiesEpoch.get()
        val fresh = capabilities()
        synchronized(this) {
            if (fresh.root && pageOpen && capabilitiesEpoch.get() == epoch) cachedCapabilities = fresh
        }
        return fresh
    }

    /** Blocks for up to about 2 s while BasicSync is asked for its state. */
    fun status(): SleepStatus = SleepStatus(
        capabilities = pageCapabilities(),
        switches = SwitchStates(wifi = null, bluetooth = null, batterySaver = null, chargingSeparation = separation?.read()),
        apps = apps.status(store.value),
        battery = sessions.view(),
        log = log.groups(),
        lastLogAt = log.lastAt(),
        pendingRestore = record.state.pending.takeIf { it.isNotEmpty() }?.let(Item::shown),
    )

    /** Live battery reading with cached session history; for the Battery sub-page. */
    fun batteryView(): BatteryView = sessions.view()

    /** In-memory activity log; for the Activity sub-page. */
    fun activityLog(): List<LogGroup> = log.groups()

    /** [logLimit] keeps the newest activity log groups only, and [nameOnlyPickedApps] hides the others; for the bug report. */
    fun diagnostics(logLimit: Int = Int.MAX_VALUE, nameOnlyPickedApps: Boolean = false): String {
        val groups = log.groups()
        return Diagnostics.text(
            DiagnosticsData(
                appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                android = "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                model = "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
                settings = store.value,
                capabilities = capabilities(),
                switches = switchStates(),
                doze = deepDoze.now(),
                game = gameNow(),
                apps = apps.status(store.value),
                record = record.state,
                battery = battery.read(),
                sessions = sessions.history(),
                log = groups.take(logLimit),
                logOmitted = (groups.size - logLimit).coerceAtLeast(0),
                nameOnlyPickedApps = nameOnlyPickedApps,
            ),
        )
    }

    /** Stops the threads: a host replaced in [VoimaSleep] (tests only), or a test's own. */
    internal fun shutdown() {
        cycleThread.quitSafely()
        lidThread.quitSafely()
    }

    companion object {
        const val STEP_LOCK_MS = 30_000L
        private const val SCREEN_PRIORITY = 998

        internal val SLEEP_PREFS_FILES = listOf(
            SleepSettingsStore.FILE,
            "voima_sleep_log",
            "voima_sleep_sync",
            "voima_sleep_battery",
            "voima_sleep_cycle",
            "voima_sleep_lid",
        )
    }
}

/**
 * The delay before sleep: under a minute, wait on the cycle thread holding a partial wake lock; from a minute on, an exact
 * alarm that fires in doze and reaches [SleepAlarmReceiver].
 */
class AndroidDelayTimer(
    context: Context,
    private val handler: Handler,
    private val wakeLock: WakeLock,
    private val action: String = SleepAlarmReceiver.ACTION,
    private val due: () -> Unit,
) : DelayTimer {
    private val app = context.applicationContext
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private var lock: Cancel? = null
    private val tick = Runnable {
        val held = lock
        lock = null
        due()
        // [due] posts its step to this handler, and the step holds a lock of its own.
        handler.post { held?.cancel() }
    }

    private val alarm: PendingIntent
        get() = PendingIntent.getBroadcast(
            app, 0, Intent(app, SleepAlarmReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    override fun schedule(ms: Long, kind: DelayKind) {
        cancel()
        when (kind) {
            DelayKind.WAIT -> {
                lock = wakeLock.hold(ms + LOCK_SLACK_MS)
                handler.postDelayed(tick, ms)
            }
            DelayKind.ALARM -> {
                val at = SystemClock.elapsedRealtime() + ms
                // The page refuses a long delay without the permission; if it was taken away since, an inexact alarm
                // still ends the delay, only later.
                runCatching { alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarm) }
                    .onFailure { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarm) }
            }
        }
    }

    override fun cancel() {
        handler.removeCallbacks(tick)
        release()
        alarms.cancel(alarm)
    }

    private fun release() {
        lock?.cancel()
        lock = null
    }

    private companion object {
        const val LOCK_SLACK_MS = 5_000L
    }
}

/** The exact alarms of the delay and of [EmptyBattery] (not exported). */
class SleepAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION || intent.action == BATTERY) VoimaSleep.alarmFired(context, intent.action)
    }

    companion object {
        const val ACTION = "fi.voima.thor.sleep.DELAY_DUE"
        const val BATTERY = "fi.voima.thor.sleep.BATTERY_CHECK"
    }
}
