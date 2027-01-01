package fi.voima.thor.sleep

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import androidx.core.content.ContextCompat
import fi.voima.thor.R
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.Feature
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.core.str
import fi.voima.thor.power.charge.ChargeLimiter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Receives exact-alarm wakeups for sleep delays. */
class SleepAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_DELAY_EXPIRED) {
            VoimaSleep.host(context).onDelayAlarmFired()
        }
    }

    companion object {
        const val ACTION_DELAY_EXPIRED = "fi.voima.thor.sleep.DELAY_EXPIRED"
    }
}

/**
 * Coordinates Voimathor's sleep lifecycle on two background threads ([cycleLooper] and [lidLooper]):
 * screen/battery/dock broadcasts, delay alarms, live lid monitoring, crash recovery, and status/diagnostics.
 */
class SleepHost(private val app: Context) {
    private val settingsPrefs = app.getSharedPreferences(SleepSettings.PREFS_FILE, Context.MODE_PRIVATE)
    private val lidPrefs = app.getSharedPreferences(LID_PREFS_FILE, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(SleepSettings.load(settingsPrefs))
    val settings: StateFlow<SleepSettings> = _settings.asStateFlow()

    val record = CycleRecord(PrefsLedgerStore(app.getSharedPreferences(PrefsLedgerStore.PREFS_FILE, Context.MODE_PRIVATE)))
    internal val journal = JournalStore(app.getSharedPreferences(JournalStore.PREFS_FILE, Context.MODE_PRIVATE))
    internal val sessionStore = PrefsSessionStore.open(app)
    internal val controls = DeviceControls(app)
    internal val freezer = ProcessFreezer(app)
    internal val inputDevices = InputDevices()
    internal val clock: Clock = SystemClockSource
    internal val runner = SleepCycleRunner(app, record, controls, freezer)

    private val cycleThread = HandlerThread("voima-sleep-cycle").apply { isDaemon = true; start() }
    private val lidThread = HandlerThread("voima-sleep-lid").apply { isDaemon = true; start() }
    val cycleLooper: Looper = cycleThread.looper
    val lidLooper: Looper = lidThread.looper
    private val cycleHandler = Handler(cycleLooper)
    private val lidHandler = Handler(lidLooper)

    private val started = AtomicBoolean(false)
    @Volatile private var receiversRegistered = false
    @Volatile private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var delayPending = false
    @Volatile private var conditionHeldBack = false

    // Active sleep session tracking
    @Volatile private var activeStartWallMs = 0L
    @Volatile private var activeStartElapsedMs = 0L
    @Volatile private var activeStartUptimeMs = 0L
    @Volatile private var activeStartBattery: BatterySnapshot? = null
    @Volatile private var activeCharged = false
    @Volatile private var activeFalseWakes = 0

    private val keptAwakeBy = LinkedHashSet<KeptAwakeBy>()
    private var awakeCheckFromElapsedMs = 0L
    private var awakeCheckFromUptimeMs = 0L
    private val awakeCheck = Runnable { checkAwake() }
    private var resumedHolders = emptyList<String>()
    private val playedInThisSleep = mutableSetOf<Int>()
    private val pauseHoldersAgain = Runnable {
        rememberSound(controls.heldLocks())
        runner.pauseAgain(resumedHolders)
        resumedHolders = emptyList()
    }

    private var delayRunnable: Runnable? = null
    private var wakeRetryRunnable: Runnable? = null
    private var wakeRetryAttempts = 0

    internal val lidGuard = LidGuard(
        settings = { _settings.value },
        record = record,
        separation = controls.chargingSeparationSwitch(),
        sleepKey = controls.sleepKey(),
        clock = clock,
        log = journal,
        onFalseWake = { activeFalseWakes++ },
        onSeparationRestored = { runCatching { ChargeLimiter.get(app).onLidSeparationRestored() } },
        onRealLidOpen = {
            cycleHandler.post {
                if (record.active || record.changes.isNotEmpty()) {
                    performWake(WokenBy(WakeCause.LID))
                }
            }
        },
        limitHoldsSeparation = { ChargeLimiter.get(app).holdsDirectPower },
        onUsedDocked = { cycleHandler.post { if (record.active) handleScreenOn() } },
    )

    internal val lidMonitor = LidEventMonitor(
        devicePath = { inputDevices.lid()?.path },
        fifoFile = File(app.cacheDir, "voima_lid.fifo"),
        onLidState = { closed ->
            lidPrefs.edit().putBoolean(KEY_LID_CLOSED, closed).apply()
            lidHandler.post {
                fi.voima.thor.core.DuoDiagnostics.recordLidEvent(if (closed) "closed" else "open", Thor.profile.lidSwitch)
                lidGuard.lidChanged(closed)
                if (closed) lidHandler.postDelayed(lidGuard::checkStillOn, LID_RECHECK_MS)
            }
        },
    )

    private val screenAndBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    acquireWakeLock(15_000L)
                    lidHandler.post {
                        lidGuard.onScreenOff()
                        cycleHandler.post { handleScreenOff() }
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    lidHandler.post {
                        val falseWake = lidGuard.onScreenOn()
                        if (falseWake) {
                            lidHandler.postDelayed(lidGuard::checkStillOn, LID_RECHECK_MS)
                        } else {
                            cycleHandler.post { handleScreenOn() }
                        }
                    }
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
                    val pct = if (level >= 0) level * 100 / scale else null
                    if (plugged && record.active) activeCharged = true
                    cycleHandler.post { handleBatteryUpdate(pct, plugged) }
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    cycleHandler.post {
                        if (conditionHeldBack && !isInteractive()) {
                            journal.add(LogKind.SLEEP, "Unplugged")
                            tryEnterSleep()
                        }
                    }
                }
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = updateDockState()
        override fun onDisplayRemoved(displayId: Int) = updateDockState()
        override fun onDisplayChanged(displayId: Int) = Unit
    }

    fun start() {
        // A backup can turn sleep on where it doesn't run.
        if (!Thor.has(Feature.SLEEP)) return
        if (Conflict.SLEEP.installed(app)) {
            stopAndHandback()
            return
        }
        val s = _settings.value
        if (!s.enabled) {
            if ((record.active || record.changes.isNotEmpty()) && isInteractive()) {
                cycleHandler.post { recoverPendingChanges() }
            }
            return
        }
        if (started.compareAndSet(false, true)) {
            registerReceivers()
            lidHandler.post {
                val closed = lidPrefs.getBoolean(KEY_LID_CLOSED, false)
                lidGuard.start(closed = closed, docked = isExternalDisplayConnected(), awake = isInteractive())
                lidMonitor.start()
            }
            if ((record.active || record.changes.isNotEmpty()) && isInteractive()) {
                cycleHandler.post { recoverPendingChanges() }
            }
        }
    }

    fun stopAndHandback() {
        cancelDelay()
        cancelWakeRetries()
        unregisterReceivers()
        lidMonitor.stop()
        started.set(false)
        conditionHeldBack = false
        cycleHandler.post {
            if (record.active || record.changes.isNotEmpty()) {
                performWake(null)
            }
            lidHandler.post { lidGuard.restoreSeparationIfHeld() }
        }
    }

    fun hasSavedSettings(): Boolean = SleepSettings.hasSaved(settingsPrefs)

    fun updateSettings(transform: (SleepSettings) -> SleepSettings): SleepSettings {
        val prev = _settings.value
        val next = transform(prev).normalized()
        SleepSettings.save(settingsPrefs, next)
        _settings.value = next
        if (prev.enabled != next.enabled) {
            if (next.enabled) start() else stopAndHandback()
        } else if (next.enabled) {
            lidHandler.post { lidGuard.onSettingsChanged() }
        }
        return next
    }

    fun replaceSettings(next: SleepSettings) {
        val normalized = next.normalized()
        SleepSettings.save(settingsPrefs, normalized)
        _settings.value = normalized
        if (normalized.enabled && !Conflict.SLEEP.installed(app)) {
            start()
            lidHandler.post { lidGuard.onSettingsChanged() }
        } else {
            stopAndHandback()
        }
    }

    /** Serializes handback on background threads before wiping all sleep preference stores. */
    fun reset() {
        cancelDelay()
        cancelWakeRetries()
        unregisterReceivers()
        lidMonitor.stop()
        started.set(false)
        conditionHeldBack = false

        val done = CountDownLatch(1)
        cycleHandler.post {
            try {
                cancelAwakeCheck()
                if (record.active || record.changes.isNotEmpty()) {
                    runner.restoreRecorded(isRecovery = true)
                }
                lidGuard.restoreSeparationIfHeld()
            } finally {
                done.countDown()
            }
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runCatching { done.await(3, TimeUnit.SECONDS) }
        }
        for (file in SLEEP_PREFS_FILES) {
            app.getSharedPreferences(file, Context.MODE_PRIVATE).edit().clear().commit()
        }
        _settings.value = SleepSettings.SUGGESTED
        journal.clear()
        record.clearAll()
    }

    fun forgetPendingRestore() {
        cancelWakeRetries()
        // The lid still owes this one, and the page doesn't name it.
        (record.changes.keys - Item.CHARGING_SEPARATION).forEach(record::remove)
    }

    fun forgetWirelessDebugging() {
        record.remove(Item.WIRELESS_DEBUGGING)
    }

    fun onManualTailscaleDisconnect() {
        record.remove(Item.TAILSCALE)
    }

    fun canScheduleExactAlarms(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = app.getSystemService(AlarmManager::class.java) ?: return true
        return am.canScheduleExactAlarms()
    }

    fun onDelayAlarmFired() {
        acquireWakeLock(15_000L)
        cycleHandler.post {
            delayPending = false
            if (!isInteractive() && _settings.value.enabled && !Conflict.SLEEP.installed(app)) {
                tryEnterSleep()
            } else {
                releaseWakeLock()
            }
        }
    }

    internal fun checkConditions(s: SleepSettings, snap: BatterySnapshot, nowCal: Calendar = Calendar.getInstance()): String? =
        runner.checkConditions(s, snap, nowCal)

    // ---- Sleep & Wake ---------------------------------------------------------------------------------------

    private fun handleScreenOff() {
        val s = _settings.value
        if (!s.enabled || Conflict.SLEEP.installed(app)) {
            releaseWakeLock()
            return
        }
        cancelWakeRetries()
        conditionHeldBack = false
        if (s.delayMs <= 0L) {
            tryEnterSleep()
        } else {
            scheduleDelay(s.delayMs)
            releaseWakeLock()
        }
    }

    private fun handleScreenOn() {
        cancelDelay()
        conditionHeldBack = false
        if (record.active || record.changes.isNotEmpty()) {
            // Restore game + Wi-Fi + Doze FIRST before any slow wake-reason dumpsys call.
            performWake(wokenByOverride = null)
        }
        releaseWakeLock()
    }

    private fun handleBatteryUpdate(percent: Int?, plugged: Boolean) {
        val s = _settings.value
        if (!s.enabled || Conflict.SLEEP.installed(app)) return
        // First, as a rule can hold sleep back again after a wake with the lid closed, while this sleep goes on.
        if (record.active && s.powerOffAt > 0 && !plugged && percent != null && percent <= s.powerOffAt) {
            journal.add(LogKind.SLEEP, "Battery at $percent%, turning off")
            finishActiveSession(WokenBy(WakeCause.TURNED_OFF))
            controls.shutdown()
        } else if (conditionHeldBack && !isInteractive()) {
            tryEnterSleep()
        }
    }

    private fun tryEnterSleep() {
        try {
            if (isInteractive()) return
            val s = _settings.value
            if (!s.enabled || Conflict.SLEEP.installed(app)) return

            val snap = BatteryReader.read(app)
            val skipReason = runner.checkConditions(s, snap)
            if (skipReason != null) {
                // Every battery reading asks again. Activity keeps only 40 groups.
                if (!conditionHeldBack) journal.addAll(LogKind.SLEEP, listOf("Sleep skipped", skipReason))
                conditionHeldBack = true
                return
            }
            conditionHeldBack = false

            // After a wake with the lid closed the same sleep goes on.
            if (!record.active || activeStartBattery == null) {
                activeStartWallMs = clock.wallMs()
                activeStartElapsedMs = clock.elapsedMs()
                activeStartUptimeMs = clock.uptimeMs()
                activeStartBattery = snap
                activeCharged = snap.plugged
                activeFalseWakes = 0
                keptAwakeBy.clear()
                playedInThisSleep.clear()
                // Paused before Voimathor restarted, so nobody knows any more which of them played.
                playedInThisSleep += runner.pausedUids()
            }

            // Android can let go of a sound soon after its app is paused.
            if (s.pauseGame || s.pausedApps.isNotEmpty()) rememberSound(controls.heldLocks())
            val steps = runner.enterSleep(s)
            if (steps.isNotEmpty()) journal.addAll(LogKind.SLEEP, steps)
            runCatching { VoimaSleep.onSleepStarted?.invoke(app) }
            if (runner.pausedUids().isNotEmpty()) letHoldersFinish(controls.heldLocks())
            scheduleAwakeCheck(FIRST_AWAKE_CHECK_MS)
        } finally {
            releaseWakeLock()
        }
    }

    /** Waits in time that stands still while the Thor sleeps, so a Thor that sleeps well is never woken for it. */
    private fun scheduleAwakeCheck(delayMs: Long) {
        cycleHandler.removeCallbacks(awakeCheck)
        awakeCheckFromElapsedMs = clock.elapsedMs()
        awakeCheckFromUptimeMs = clock.uptimeMs()
        cycleHandler.postDelayed(awakeCheck, delayMs)
    }

    private fun cancelAwakeCheck() {
        cycleHandler.removeCallbacks(awakeCheck)
        cycleHandler.removeCallbacks(pauseHoldersAgain)
        resumedHolders = emptyList()
    }

    private fun checkAwake() {
        if (!record.active || isInteractive()) return
        val awakeMs = clock.uptimeMs() - awakeCheckFromUptimeMs
        val mostlyAwake = awakeMs * 2 >= clock.elapsedMs() - awakeCheckFromElapsedMs
        // On the charger the Thor may stay awake all it likes.
        if (mostlyAwake && !BatteryReader.read(app).plugged) {
            val locks = controls.heldLocks()
            val paused = runner.pausedUids()
            val holders = locks.map { KeptAwakeBy.lock(app, it, it.uid in paused) }
                .ifEmpty { controls.activeKernelSources().map(KeptAwakeBy::kernel) }
            for (h in holders.take(MAX_HOLDERS)) if (keptAwakeBy.add(h)) journal.add(LogKind.SLEEP, "Kept awake by ${h.shown}")
            letHoldersFinish(locks)
            if (runner.keepDeepDoze()) journal.add(LogKind.SLEEP, "Deep Doze on")
        }
        scheduleAwakeCheck(AWAKE_CHECK_MS)
    }

    /** Gives paused apps that hold a wake lock a moment to let go of it. One that doesn't gets another at the next check. */
    private fun letHoldersFinish(locks: List<HeldLock>) {
        rememberSound(locks)
        // An app that played would play on, and be heard with the lid closed. That goes for its own wake lock too.
        val resumed = runner.resumeHolders(locks.map { it.uid }.toSet() - playedInThisSleep)
        if (resumed.isEmpty()) return
        resumedHolders = (resumedHolders + resumed).distinct()
        cycleHandler.removeCallbacks(pauseHoldersAgain)
        cycleHandler.postDelayed(pauseHoldersAgain, HOLDERS_RUN_MS)
    }

    private fun rememberSound(locks: List<HeldLock>) {
        locks.filter { it.sound }.mapTo(playedInThisSleep) { it.uid }
    }

    private fun performWake(wokenByOverride: WokenBy?) {
        cancelAwakeCheck()
        val wasActive = record.active
        val steps = runner.restoreRecorded(isRecovery = false)
        record.setActive(false)
        if (steps.isNotEmpty()) journal.addAll(LogKind.WAKE, steps)
        if (wasActive) {
            val wokenBy = wokenByOverride ?: WakeClassifier.classify(
                lidOpenedRecently = lidGuard.recentlyOpenedLid(),
                chargerPluggedNow = BatteryReader.read(app).plugged,
                wasPluggedAtSleep = activeStartBattery?.plugged == true,
                dumpsysPowerOutput = controls.readWakeReasonDump(),
            )
            finishActiveSession(wokenBy)
            runCatching { VoimaSleep.onRealWake?.invoke(app) }
        }
        if (runner.hasPendingAsyncRetries()) {
            scheduleWakeRetries()
        }
    }

    private fun recoverPendingChanges() {
        val steps = runner.restoreRecorded(isRecovery = true)
        record.setActive(false)
        if (steps.isNotEmpty()) journal.addAll(LogKind.RECOVERY, steps)
        if (runner.hasPendingAsyncRetries()) {
            scheduleWakeRetries()
        }
    }

    private fun scheduleWakeRetries() {
        cancelWakeRetries()
        wakeRetryAttempts = 0
        val runnable = object : Runnable {
            override fun run() {
                if (!isInteractive()) return
                if (!runner.hasPendingAsyncRetries()) return
                wakeRetryAttempts++
                // Waking said already that it waits.
                val steps = runner.restoreRecorded(isRecovery = true) - "Wireless debugging waits for Wi-Fi"
                if (steps.isNotEmpty()) journal.addAll(LogKind.RECOVERY, steps)
                if (runner.hasPendingAsyncRetries() && wakeRetryAttempts < MAX_WAKE_RETRIES) {
                    cycleHandler.postDelayed(this, WAKE_RETRY_INTERVAL_MS)
                }
            }
        }
        wakeRetryRunnable = runnable
        cycleHandler.postDelayed(runnable, WAKE_RETRY_INITIAL_MS)
    }

    private fun cancelWakeRetries() {
        wakeRetryRunnable?.let { cycleHandler.removeCallbacks(it) }
        wakeRetryRunnable = null
    }

    private fun finishActiveSession(wokenBy: WokenBy?) {
        val startSnap = activeStartBattery ?: return
        val session = SessionAnalytics.finishSession(
            startedWallMs = activeStartWallMs,
            endedWallMs = clock.wallMs(),
            startedElapsedMs = activeStartElapsedMs,
            endedElapsedMs = clock.elapsedMs(),
            startedUptimeMs = activeStartUptimeMs,
            endedUptimeMs = clock.uptimeMs(),
            startSnapshot = startSnap,
            endSnapshot = BatteryReader.read(app),
            charged = activeCharged,
            falseWakes = activeFalseWakes,
            wokenBy = wokenBy,
        )
        activeStartBattery = null
        if (session != null) sessionStore.append(session.copy(keptAwakeBy = keptAwakeBy.map { it.reported }.distinct()))
    }

    private fun scheduleDelay(delayMs: Long) {
        cancelDelay()
        delayPending = true
        val am = app.getSystemService(AlarmManager::class.java)
        val triggerAt = clock.elapsedMs() + delayMs
        // Use AlarmManager for all non-zero delays so 15 s / 30 s delays still fire if the CPU suspends.
        if (am != null) {
            val ok = runCatching {
                if (canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, delayPendingIntent())
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, delayPendingIntent())
                }
            }.isSuccess
            if (ok) return
        }
        val r = Runnable {
            delayPending = false
            acquireWakeLock(15_000L)
            tryEnterSleep()
        }
        delayRunnable = r
        cycleHandler.postDelayed(r, delayMs)
    }

    private fun cancelDelay() {
        delayPending = false
        delayRunnable?.let { cycleHandler.removeCallbacks(it) }
        delayRunnable = null
        runCatching { app.getSystemService(AlarmManager::class.java)?.cancel(delayPendingIntent()) }
    }

    private fun delayPendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        app,
        ALARM_REQUEST_CODE,
        Intent(app, SleepAlarmReceiver::class.java).setAction(SleepAlarmReceiver.ACTION_DELAY_EXPIRED),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    // ---- Status & Diagnostics -------------------------------------------------------------------------------

    fun batteryView(): BatteryView =
        SessionAnalytics.buildView(BatteryReader.read(app), sessionStore.loadHistory(), clock.wallMs())

    fun switchStates(): SwitchStates = SwitchStates(
        wifi = controls.isWifiOn(),
        bluetooth = controls.isBluetoothOn(),
        location = controls.readLocationMode(),
        batterySaver = controls.isBatterySaverOn(),
        chargingSeparation = controls.chargingSeparationSwitch().read(),
        wirelessDebugging = controls.isWirelessDebuggingOn(),
    )

    fun status(): SleepStatus {
        val rootOk = controls.hasRoot()
        val lidDevice = inputDevices.lid()
        val caps = SleepCapabilities(
            root = rootOk,
            lidFound = lidDevice != null,
            isThor = Thor.supported(),
            batterySaverControl = rootOk && controls.canControlBatterySaver(),
            chargingSeparationControl = VendorFirmware.of(app).hasChargingSwitch(),
        )
        val pendingItems = record.changes.keys - Item.CHARGING_SEPARATION
        val pendingText = pendingItems.takeIf { it.isNotEmpty() && !record.active }?.let { Item.shown(it) }
        return SleepStatus(
            capabilities = caps,
            switches = switchStates(),
            tailscaleInstalled = Tailscale.isInstalled(app),
            battery = batteryView(),
            log = journal.recent(),
            pendingRestore = pendingText,
            lastLogAt = journal.lastAt(),
        )
    }

    fun summary(): String {
        if (Conflict.SLEEP.installed(app)) return str(R.string.off_another_sleep_app_is_installed)
        return if (_settings.value.enabled) str(R.string.on) else str(R.string.off)
    }

    fun diagnostics(logLimit: Int = 20, nameOnlyPickedApps: Boolean = false): String {
        val s = _settings.value
        val st = status()
        return buildString {
            append("Enabled: ").append(if (s.enabled) "yes" else "no").append('\n')
            append("Conflicting app: ").append(if (Conflict.SLEEP.installed(app)) "yes" else "no").append('\n')
            append("Root: ").append(if (st.capabilities.root) "yes" else "no").append('\n')
            append("Lid sensor: ").append(if (st.capabilities.lidFound) "found" else "not found")
                .append(" (reader=").append(if (lidMonitor.connected) "connected" else "idle").append(")\n")
            append("Delay: ").append(s.delayMs).append(" ms\n")
            append("Options: wifi=").append(s.wifiOff)
                .append(" bt=").append(s.bluetoothOff)
                .append(" loc=").append(s.locationOff)
                .append(" saver=").append(s.batterySaverOn)
                .append(" doze=").append(s.deepDoze)
                .append(" game=").append(s.pauseGame)
                .append(" tailscale=").append(s.tailscale)
                .append(" powerOffAt=").append(s.powerOffAt).append('\n')
            append("Paused apps: ").append(
                if (nameOnlyPickedApps) "${s.pausedApps.size} selected" else s.pausedApps.sorted().joinToString(", ").ifEmpty { "none" },
            ).append('\n')
            append("Pending restore: ").append(record.changes.keys.joinToString(", ") { it.key }.ifEmpty { "none" }).append('\n')
            append("Android's Doze when awake: ").append(when (controls.isDozeEnabled()) { true -> "on"; false -> "off"; null -> "unknown" })
                .append(", first window ").append(controls.readDozeWindow().getOrNull()?.let { "$it ms" } ?: "as shipped").append('\n')
            append("Frosty: ").append(if (controls.isFrostyInstalled()) "installed" else "not installed").append('\n')
            append("Suspends since the start, worked, failed, last failed device: ").append(controls.suspendStats() ?: "unknown").append('\n')
            sessionStore.loadHistory().take(REPORTED_SLEEPS).forEachIndexed { i, sleep ->
                append(if (i == 0) "Last sleep: " else "Before that: ").append(sleep.durationMs / 60_000).append(" min, ")
                    .append(sleep.startPercent).append("% -> ").append(sleep.endPercent).append('%')
                    .append(", deep sleep ").append(sleep.deepSleepMs?.let { "${it / 60_000} min" } ?: "unknown")
                    .append(if (sleep.charged) ", charged" else "")
                    .append(", wakes with the lid closed ").append(sleep.falseWakes)
                    .append(", wokenBy=").append(sleep.wokenBy?.cause?.name ?: "unknown")
                    .append(", kept awake by ").append(sleep.keptAwakeBy.joinToString(", ").ifEmpty { "nothing found" }).append('\n')
            }
            val recent = journal.recent(logLimit)
            if (recent.isNotEmpty()) {
                append("Recent log:\n")
                for (g in recent) {
                    val steps = if (nameOnlyPickedApps) g.steps.map(::scrubPackageNames) else g.steps
                    append("  [").append(g.kind.name).append("] ").append(steps.joinToString("; ")).append('\n')
                }
            }
        }
    }

    // ---- Receivers & WakeLock -------------------------------------------------------------------------------

    private fun registerReceivers() {
        if (receiversRegistered) return
        receiversRegistered = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        runCatching {
            ContextCompat.registerReceiver(app, screenAndBatteryReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        runCatching {
            app.getSystemService(DisplayManager::class.java)?.registerDisplayListener(displayListener, lidHandler)
        }
    }

    private fun unregisterReceivers() {
        if (!receiversRegistered) return
        receiversRegistered = false
        runCatching { app.unregisterReceiver(screenAndBatteryReceiver) }
        runCatching { app.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayListener) }
    }

    private fun updateDockState() {
        val docked = isExternalDisplayConnected()
        lidHandler.post { lidGuard.dockChanged(docked) }
    }

    private fun isExternalDisplayConnected(): Boolean = runCatching {
        val dm = app.getSystemService(DisplayManager::class.java) ?: return@runCatching false
        dm.displays.any { d ->
            d.displayId != Thor.TOP_DISPLAY &&
                d.displayId != Thor.BOTTOM_DISPLAY &&
                (d.flags and Display.FLAG_PRIVATE) == 0
        }
    }.getOrDefault(false)

    private fun isInteractive(): Boolean = runCatching {
        app.getSystemService(PowerManager::class.java)?.isInteractive != false
    }.getOrDefault(true)

    @Synchronized
    private fun acquireWakeLock(timeoutMs: Long) {
        val pm = app.getSystemService(PowerManager::class.java) ?: return
        val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voimathor:sleep").apply {
            setReferenceCounted(false)
            wakeLock = this
        }
        runCatching { wl.acquire(timeoutMs) }
    }

    @Synchronized
    private fun releaseWakeLock() {
        wakeLock?.let { wl -> if (wl.isHeld) runCatching { wl.release() } }
    }

    companion object {
        private const val LID_RECHECK_MS = 2_000L
        private const val FIRST_AWAKE_CHECK_MS = 3 * 60_000L
        private const val AWAKE_CHECK_MS = 15 * 60_000L
        private const val HOLDERS_RUN_MS = 5_000L
        private const val MAX_HOLDERS = 5
        private const val REPORTED_SLEEPS = 5
        const val LID_PREFS_FILE = "voima_sleep_lid"
        private const val KEY_LID_CLOSED = "closed"
        private const val ALARM_REQUEST_CODE = 4201
        private const val WAKE_RETRY_INITIAL_MS = 3_000L
        private const val WAKE_RETRY_INTERVAL_MS = 5_000L
        private const val MAX_WAKE_RETRIES = 6

        val SLEEP_PREFS_FILES: List<String> = listOf(
            SleepSettings.PREFS_FILE,
            PrefsLedgerStore.PREFS_FILE,
            PrefsSessionStore.PREFS_FILE,
            JournalStore.PREFS_FILE,
            LID_PREFS_FILE,
        )

        private fun scrubPackageNames(step: String): String =
            step.replace(Regex("""Game paused \([^)]+\)"""), "Game paused").replace(Regex("""Kept awake by .*"""), "Kept awake")
    }
}
