package fi.voima.thor.sleep

import fi.voima.thor.R
import fi.voima.thor.core.str

/** What the Apps and sync page shows for one app. */
data class AppStatus(val installed: Boolean, val version: String?, val state: String?, val usable: Boolean)

data class SyncthingChoice(val packageName: String, val label: String)

data class AppsStatus(
    val syncthing: AppStatus,
    val basicSync: AppStatus,
    /** Every installed Syncthing-Fork package; the page shows the choice when there is more than one. */
    val syncthingChoices: List<SyncthingChoice>,
    val syncthingPick: String?,
    /** BasicSync is on and 3.19 or newer: "Sync before sleep and after wake" can be turned on. */
    val syncReady: Boolean,
    val tailscale: AppStatus = AppStatus(false, null, null, false),
    val keyMapper: AppStatus = AppStatus(false, null, null, false),
)

/**
 * Syncthing-Fork and BasicSync in the cycle's seams, and the sync around sleep. Every entry point
 * except [status], the blockers and [pageShown] runs on the sleep thread.
 */
class SleepApps(
    private val settings: () -> SleepSettings,
    private val packages: Packages,
    private val broadcaster: Broadcaster,
    private val link: BasicSyncLink,
    private val probe: SyncthingProbe,
    private val sync: BasicSyncRun,
    private val syncMode: SyncModeStore,
    private val screen: ScreenWatch,
    private val log: SleepLog,
    private val now: () -> Long,
    private val pause: Pause,
    private val vpnAndKeys: VpnAndKeys? = null,
) : SleepSteps {
    /** Set by [stopApps] for [waitForAppsToStop]: null when Syncthing-Fork was not stopped this cycle. */
    private var syncthingAnswered: Boolean? = null
    /** The report mark when BasicSync was sent STOP this cycle, else null. */
    private var basicSyncStopMark: Int? = null

    private fun basicSyncFacts() = packages.find(BasicSync.PACKAGE)

    private fun syncthingPackage(s: SleepSettings): String? =
        SyncthingFork.pick(SyncthingFork.PACKAGES.filter { packages.find(it) != null }, s.syncthingPackage)

    /** The sync option is in effect: Manage sleep on, BasicSync on and 3.19 or newer. */
    private fun syncEffective(s: SleepSettings): Boolean =
        s.enabled && s.basicSync && s.syncAroundSleep && (basicSyncFacts()?.versionCode ?: 0) >= BasicSync.REPORTS_COUNTS

    // ---- The cycle's seams ----------------------------------------------------------------------------------------

    override fun beforeSleepSync(log: MutableList<String>): Boolean {
        if (!syncEffective(settings())) return true
        return when (val end = sync.run(cancelled = screen::realWake)) {
            SyncEnd.CANCELLED -> false
            SyncEnd.SYNCED -> { log += "Synced before sleep"; true }
            else -> { log += syncProblem(end); true }
        }
    }

    override fun afterWake(log: MutableList<String>) {
        if (!syncEffective(settings())) return
        log += when (val end = sync.run(cancelled = { !screen.on() })) {
            SyncEnd.CANCELLED -> "Screen went off, sync cancelled"
            SyncEnd.SYNCED -> "Synced after wake"
            else -> syncProblem(end)
        }
    }

    private fun syncProblem(end: SyncEnd) = when (end) {
        SyncEnd.NO_NETWORK -> "No network, sync skipped"
        SyncEnd.NOT_STARTED -> "BasicSync did not start"
        else -> "Sync timed out"
    }

    override fun stopApps(record: CycleRecord, log: MutableList<String>) {
        syncthingAnswered = null
        basicSyncStopMark = null
        val s = settings()
        vpnAndKeys?.stop(s, record, log)
        if (s.syncthing) stopSyncthing(s, record, log)
        // With the sync option on, the before-sleep sync has already left BasicSync stopped, on purpose and unrecorded.
        if (s.basicSync && !syncEffective(s)) stopBasicSync(record, log)
    }

    private fun stopSyncthing(s: SleepSettings, record: CycleRecord, log: MutableList<String>) {
        val pkg = syncthingPackage(s) ?: return run { log += "Syncthing-Fork not installed, skipped" }
        val answered = probe.answers()
        val carried = Item.SYNCTHING in record.changes
        if (!carried) {
            val earlier = if (answered) SyncthingFork.ANSWERED else SyncthingFork.UNANSWERED
            if (!record.put(Item.SYNCTHING, Change(earlier, "${SyncthingFork.STOPPED}:$pkg"))) {
                return run { log += "Syncthing-Fork not stopped, could not save recovery record" }
            }
        }
        if (broadcaster.send(pkg, SyncthingFork.stop(pkg))) {
            syncthingAnswered = answered
            log += "Syncthing-Fork stopped"
        } else {
            if (!carried) record.remove(Item.SYNCTHING)
            log += "Syncthing-Fork could not be stopped"
        }
    }

    private fun stopBasicSync(record: CycleRecord, log: MutableList<String>) {
        val facts = basicSyncFacts() ?: return run { log += "BasicSync not installed, skipped" }
        if (facts.versionCode < BasicSync.REPORTS_STATE) {
            return sendStop(record, Change(BasicSyncMode.AUTO.wire, BasicSync.STOPPED_BLIND), log, wait = false)
        }
        when (val mode = link.await(FRESH_MS)?.mode) {
            null -> log += "BasicSync state unknown, left as it was"
            BasicSyncMode.STOPPED -> log += "BasicSync already stopped"
            else -> sendStop(record, Change(mode.wire, BasicSyncMode.STOPPED.wire), log, wait = true)
        }
    }

    private fun sendStop(record: CycleRecord, change: Change, log: MutableList<String>, wait: Boolean) {
        val carried = Item.BASICSYNC in record.changes
        if (!carried && !record.put(Item.BASICSYNC, change)) {
            return run { log += "BasicSync not stopped, could not save recovery record" }
        }
        val mark = link.states.mark()
        if (link.send(BasicSync.STOP)) {
            if (wait) basicSyncStopMark = mark
            log += "BasicSync stopped"
        } else {
            if (!carried) record.remove(Item.BASICSYNC)
            log += "BasicSync could not be stopped"
        }
    }

    /**
     * Step 7, at most [STOP_WAIT_MS] in all. Syncthing-Fork that answered before STOP is waited for until it stops
     * answering; one that didn't gets a fixed [SYNCTHING_UNANSWERED_MS]. BasicSync is waited for until it reports it
     * stopped. Returns early on a real wake.
     */
    override fun waitForAppsToStop() {
        val answered = syncthingAnswered
        val mark = basicSyncStopMark
        var syncthingDone = answered == null
        var basicSyncDone = mark == null
        val start = now()
        var nextRequest = start
        while (true) {
            if (screen.realWake()) return
            val elapsed = now() - start
            if (!syncthingDone) syncthingDone = if (answered == true) !probe.answers() else elapsed >= SYNCTHING_UNANSWERED_MS
            if (!basicSyncDone) basicSyncDone = mark?.let { link.states.since(it) }?.stoppedForSleep == true
            if (syncthingDone && basicSyncDone) return
            if (now() - start >= STOP_WAIT_MS) return
            if (!basicSyncDone && now() >= nextRequest) {
                link.send(BasicSync.REQUEST_STATE)
                nextRequest = now() + BasicSyncLink.REQUEST_EVERY_MS
            }
            pause.ms(STOP_WAIT_TICK_MS)
        }
    }

    override fun giveBack(record: CycleRecord, log: MutableList<String>) {
        if (Item.SYNCTHING in record.changes) giveBackSyncthing(record, log)
        record.changes[Item.BASICSYNC]?.let { giveBackBasicSync(record, it, log) }
        vpnAndKeys?.giveBack(record, log)
    }

    /** FOLLOW is safe whatever Syncthing-Fork's state, so this is idempotent. */
    private fun giveBackSyncthing(record: CycleRecord, log: MutableList<String>) {
        val recordedPkg = record.changes[Item.SYNCTHING]?.setTo
            ?.substringAfter(':', "")
            ?.takeIf { it.isNotEmpty() }
        val pkg = recordedPkg ?: syncthingPackage(settings())
        when {
            pkg == null -> { record.remove(Item.SYNCTHING); log += "Syncthing-Fork not installed, dropped" }
            broadcaster.send(pkg, SyncthingFork.follow(pkg)) -> {
                record.remove(Item.SYNCTHING)
                log += "Syncthing-Fork back to its run conditions"
            }
            else -> log += "Syncthing-Fork could not be given back"
        }
    }

    private fun giveBackBasicSync(record: CycleRecord, change: Change, log: MutableList<String>) {
        val facts = basicSyncFacts() ?: return run { record.remove(Item.BASICSYNC); log += "BasicSync not installed, dropped" }
        if (change.setTo == BasicSync.STOPPED_BLIND || facts.versionCode < BasicSync.REPORTS_STATE) {
            if (link.send(BasicSync.AUTO_MODE)) {
                record.remove(Item.BASICSYNC)
                log += "BasicSync switched to Auto"
            } else {
                log += "BasicSync could not be given back"
            }
            return
        }
        val earlier = BasicSyncMode.of(change.earlier)
            ?: return run { record.remove(Item.BASICSYNC); log += "BasicSync entry unreadable, dropped" }
        val current = link.await(FRESH_MS)?.mode
        when {
            current == earlier -> { record.remove(Item.BASICSYNC); log += "BasicSync already ${earlier.said}" }
            current != null && current != BasicSyncMode.STOPPED -> {
                record.remove(Item.BASICSYNC)
                log += "BasicSync changed since, left as it was"
            }
            link.send(earlier.action) && link.await(CONFIRM_MS) { it.mode == earlier } != null -> {
                record.remove(Item.BASICSYNC)
                log += "BasicSync back to ${earlier.said}"
            }
            else -> log += "BasicSync did not confirm ${earlier.said}"
        }
    }

    // ---- Settings -------------------------------------------------------------------------------------------------

    /**
     * Called on the sleep thread after any setting changed. An app switched off while it has a record is given back
     * now. The sync option taking effect captures BasicSync's mode; ending gives it back.
     */
    fun settingsChanged(before: SleepSettings, after: SleepSettings, record: CycleRecord, mayRun: Boolean = true) {
        val lines = mutableListOf<String>()
        if (before.syncthing && !after.syncthing && Item.SYNCTHING in record.changes) {
            lines += "Syncthing-Fork switched off"
            giveBackSyncthing(record, lines)
        }
        val basicSyncEntry = record.changes[Item.BASICSYNC]
        if (before.basicSync && !after.basicSync && basicSyncEntry != null) {
            lines += "BasicSync switched off"
            giveBackBasicSync(record, basicSyncEntry, lines)
        }
        vpnAndKeys?.settingsChanged(before, after, record, lines)
        if (lines.isNotEmpty()) log.write(LogKind.RECOVERY, lines)

        settleSyncMode(after, record, mayRun)
    }

    /**
     * While the sync option is in effect BasicSync stays stopped between syncs, so its mode is captured before the first one
     * and given back once that ends, whatever ended it: a setting, or another sleep app, and then [mayRun] is false. Also
     * called at every start, which makes up for a give-back that BasicSync didn't answer.
     */
    fun settleSyncMode(s: SleepSettings, record: CycleRecord, mayRun: Boolean) {
        val captured = syncMode.load()
        if (mayRun && syncEffective(s)) {
            if (captured == null) captureSyncMode(record)
        } else if (captured != null) {
            giveBackSyncMode(captured)
        }
    }

    /** BasicSync still has to get its mode back, now or later. */
    val syncModeCaptured: Boolean get() = syncMode.load() != null

    /**
     * The mode to give back later. A BasicSync entry still in the record (a pending restore) holds the mode the owner
     * had, so it moves here; otherwise BasicSync is asked now. Unknown is taken as Auto, BasicSync's normal mode.
     */
    private fun captureSyncMode(record: CycleRecord) {
        val entry = record.changes[Item.BASICSYNC]?.let { BasicSyncMode.of(it.earlier) }
        if (entry != null) record.remove(Item.BASICSYNC)
        syncMode.save(entry ?: link.await(FRESH_MS)?.mode ?: BasicSyncMode.AUTO)
    }

    /** Sends the captured mode back, but only while BasicSync is still manually stopped. It stays captured until that is done. */
    private fun giveBackSyncMode(mode: BasicSyncMode) {
        if (mode == BasicSyncMode.STOPPED) return syncMode.save(null)
        val installed = basicSyncFacts() != null
        val current = if (installed) link.await(FRESH_MS)?.mode else null
        val (line, settled) = when {
            !installed -> "BasicSync not installed, dropped" to true
            current == null -> "BasicSync state unknown, left as it was" to false
            current != BasicSyncMode.STOPPED -> "BasicSync changed since, left as it was" to true
            link.send(mode.action) -> "BasicSync back to ${mode.said}" to true
            else -> "BasicSync could not be given back" to false
        }
        if (settled) syncMode.save(null)
        log.write(LogKind.SYSTEM, listOf("Sync before sleep and after wake ended", line))
    }

    // ---- The page -------------------------------------------------------------------------------------------------

    /** Clear BasicSync's last report: the page shows nothing from before it was opened. */
    fun pageShown() = link.states.clear()

    /** Blocks for up to [PAGE_WAIT_MS] (BasicSync) and two probe timeouts (Syncthing-Fork). Not on the main thread. */
    fun status(s: SleepSettings): AppsStatus {
        val installed = SyncthingFork.PACKAGES.mapNotNull { pkg -> packages.find(pkg)?.let { pkg to it } }
        val pick = SyncthingFork.pick(installed.map { it.first }, s.syncthingPackage)
        val picked = installed.firstOrNull { it.first == pick }?.second
        val syncthing = AppStatus(
            installed = picked != null,
            version = picked?.versionName,
            state = picked?.let { if (probe.answers()) str(R.string.running) else str(R.string.stopped) },
            usable = picked != null,
        )
        val choices = installed.map { (pkg, f) -> SyncthingChoice(pkg, listOfNotNull(f.label, f.versionName).joinToString(" ")) }

        val facts = basicSyncFacts()
        val basicSync = when {
            facts == null -> AppStatus(false, null, null, false)
            facts.versionCode < BasicSync.REPORTS_STATE -> AppStatus(true, facts.versionName, OLDER_BASICSYNC, true)
            else -> when (val state = link.states.latest ?: link.await(PAGE_WAIT_MS)) {
                null -> AppStatus(true, facts.versionName, REMOTE_CONTROL, false)
                else -> AppStatus(true, facts.versionName, state.text, true)
            }
        }
        val syncReady = s.basicSync && (facts?.versionCode ?: 0) >= BasicSync.REPORTS_COUNTS
        return AppsStatus(
            syncthing, basicSync, choices, pick, syncReady,
            tailscale = vpnAndKeys?.tailscaleStatus() ?: AppStatus(false, null, null, false),
            keyMapper = vpnAndKeys?.keyMapperStatus() ?: AppStatus(false, null, null, false),
        )
    }

    /** Why the Syncthing-Fork switch can't be turned on, or null. */
    fun syncthingBlocker(): String? =
        if (SyncthingFork.PACKAGES.none { packages.find(it) != null }) str(R.string.syncthing_fork_is_not_installed) else null

    /** Why the BasicSync switch can't be turned on, or null. Blocks for up to [PAGE_WAIT_MS]. */
    fun basicSyncBlocker(): String? {
        val facts = basicSyncFacts() ?: return str(R.string.basicsync_is_not_installed)
        if (facts.versionCode < BasicSync.REPORTS_STATE) return null
        return if ((link.states.latest ?: link.await(PAGE_WAIT_MS)) == null) REMOTE_CONTROL else null
    }

    fun tailscaleBlocker(): String? = vpnAndKeys?.tailscaleBlocker()
    fun keyMapperBlocker(): String? = vpnAndKeys?.keyMapperBlocker()

    /** Why "Sync before sleep and after wake" can't be turned on, or null. */
    fun syncBlocker(s: SleepSettings): String? =
        if (s.basicSync && (basicSyncFacts()?.versionCode ?: 0) >= BasicSync.REPORTS_COUNTS) null else SYNC_NEEDS

    companion object {
        const val FRESH_MS = 1_500L
        const val CONFIRM_MS = 5_000L
        const val PAGE_WAIT_MS = 2_000L
        const val STOP_WAIT_MS = 3_000L
        const val SYNCTHING_UNANSWERED_MS = 2_000L
        const val STOP_WAIT_TICK_MS = 250L

        val OLDER_BASICSYNC: String get() = str(R.string.older_basicsync_stops_it_then_switches_to)
        val REMOTE_CONTROL: String get() = str(R.string.turn_on_allow_remote_control_in_basicsync)
        val SYNC_NEEDS: String get() = str(R.string.needs_basicsync_3_19_or_newer_switched_on)
        val SYNCTHING_TOAST: String get() = str(R.string.in_syncthing_fork_turn_on_settings)
    }
}
