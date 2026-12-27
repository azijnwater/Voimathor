package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SYNCTHING = "com.github.catfriend1.syncthingfork"
private const val SYNCTHING_DEBUG = "com.github.catfriend1.syncthingfork.debug"
private const val SYNCTHING_OLD = "com.github.catfriend1.syncthingandroid"

private val FINISHED = BasicSyncState(
    BasicSyncMode.STARTED, RunState.RUNNING, emptyList(),
    Count.entries.associateWith { 0 } + mapOf(Count.FOLDERS_IDLE to 2, Count.DEVICES_CONNECTED to 1),
)

private class MemorySyncMode : SyncModeStore {
    var mode: BasicSyncMode? = null
    override fun load() = mode
    override fun save(mode: BasicSyncMode?) { this.mode = mode }
}

private class Toggle(var on: Boolean?, private val store: MemoryStore, private val item: Item) : Switch {
    val sets = mutableListOf<Boolean>()
    override fun read() = on
    override fun set(on: Boolean): Boolean {
        assertTrue("$item changed before it was recorded", item in store.state.changes)
        sets += on
        this.on = on
        return true
    }
}

/**
 * A fake Thor with both apps. Time only moves when something pauses; [at] runs a task once time reaches it.
 * The fake BasicSync answers state requests (when [remoteControl] is on) and reports each mode change.
 */
private class AppsRig(
    var settings: SleepSettings = SleepSettings(enabled = true, wifiOff = true, syncthing = true, basicSync = true),
    basicSyncVersion: Long? = 0x031300,
    syncthingPackages: List<String> = listOf(SYNCTHING),
) : SleepDevice {
    var time = 0L
    var screen = false
    var plugged = false
    private val tasks = mutableListOf<Pair<Long, () -> Unit>>()
    fun at(t: Long, task: () -> Unit) { tasks += t to task }

    val pause = Pause { ms ->
        time += ms
        tasks.filter { it.first <= time }.forEach { tasks.remove(it); it.second() }
    }

    val installed = mutableMapOf<String, PackageFacts>().apply {
        syncthingPackages.forEachIndexed { i, p -> put(p, PackageFacts("Syncthing-Fork", "1.2.$i", 1)) }
        basicSyncVersion?.let { put(BasicSync.PACKAGE, PackageFacts("BasicSync", "3.x", it)) }
    }

    val store = MemoryStore()
    val record = CycleRecord(store)
    val sent = mutableListOf<Pair<String, String>>()
    val sentAt = mutableListOf<Long>()
    val log = mutableListOf<Pair<LogKind, List<String>>>()

    // Syncthing-Fork
    var syncthingUp = true
    var syncthingStopsAfterMs: Long? = 0
    var syncthingRecordedAtStop: Boolean? = null

    // BasicSync
    var remoteControl = true
    var mode: BasicSyncMode? = BasicSyncMode.AUTO
    var run: RunState? = RunState.RUNNING
    var obeys = true
    var stopTakesMs = 0L
    var syncTakesMs = 2_000L
    var startedAt = 0L
    var finishedState: BasicSyncState = FINISHED
    var basicSyncRecordedAtStop: Boolean? = null

    var network = true
    var falseWake = false
    var falseWakeCalls = 0
    var locksHeld = 0
    var locksReleased = 0
    val syncMode = MemorySyncMode()
    val states = BasicSyncStates()

    fun current(): BasicSyncState = when {
        mode == BasicSyncMode.STARTED && time - startedAt >= syncTakesMs -> finishedState
        mode == BasicSyncMode.STARTED ->
            BasicSyncState(mode, RunState.RUNNING, emptyList(), FINISHED.counts + (Count.FOLDERS_SYNCING to 1))
        else -> BasicSyncState(mode, run)
    }

    private fun report() { if (remoteControl) states.heard(current()) }

    private val broadcaster = Broadcaster { pkg, action ->
        sent += pkg to action
        sentAt += time
        when {
            pkg != BasicSync.PACKAGE -> if (action.endsWith(".STOP")) {
                syncthingRecordedAtStop = Item.SYNCTHING in store.state.changes
                syncthingStopsAfterMs?.let { at(time + it) { syncthingUp = false } }
            } else if (action.endsWith(".FOLLOW")) syncthingUp = true
            action == BasicSync.REQUEST_STATE -> report()
            !obeys -> Unit
            action == BasicSync.STOP -> {
                basicSyncRecordedAtStop = Item.BASICSYNC in store.state.changes
                mode = BasicSyncMode.STOPPED
                run = RunState.STOPPING
                report()
                at(time + stopTakesMs) { run = RunState.NOT_RUNNING; report() }
            }
            action == BasicSync.START -> { mode = BasicSyncMode.STARTED; run = RunState.RUNNING; startedAt = time; report() }
            action == BasicSync.AUTO_MODE -> { mode = BasicSyncMode.AUTO; run = RunState.RUNNING; report() }
        }
        true
    }

    val link = BasicSyncLink(broadcaster, states, { time }, pause)
    val apps = SleepApps(
        settings = { settings },
        packages = { installed[it] },
        broadcaster = broadcaster,
        link = link,
        probe = { syncthingUp },
        sync = BasicSyncRun(link, { network }, { locksHeld++; Cancel { locksReleased++ } }, { time }, pause),
        syncMode = syncMode,
        screen = ScreenWatch(this, { falseWake }, { falseWakeCalls++ }),
        log = { kind, steps -> log += kind to steps },
        now = { time },
        pause = pause,
    )

    // A cycle around the apps, for the sync's place in it.
    val wifi = Toggle(true, store, Item.WIFI)
    val cycle = SleepCycle(
        { settings }, this, SleepSwitches(wifi, Toggle(false, store, Item.BLUETOOTH), Toggle(false, store, Item.BATTERY_SAVER)),
        record, object : DelayTimer {
            override fun schedule(ms: Long, kind: DelayKind) {}
            override fun cancel() {}
        },
        { kind, steps -> log += kind to steps }, pause, apps,
    )

    init {
        // Started awake, so nothing runs before a test sets up.
        screen = true
        cycle.start()
        screen = false
    }

    override fun screenOn() = screen
    override fun pluggedIn() = plugged

    fun sleep() { screen = false; cycle.screenOff() }
    fun wake() { screen = true; cycle.screenOn() }

    fun stopApps(): List<String> = mutableListOf<String>().also { apps.stopApps(record, it) }
    fun giveBack(): List<String> = mutableListOf<String>().also { apps.giveBack(record, it) }
    fun basicSyncSent() = sent.filter { it.first == BasicSync.PACKAGE }.map { it.second.substringAfterLast('.') }
        .filter { it != "REQUEST_STATE" }
    fun lines() = log.flatMap { it.second }
}

class SyncthingForkTest {
    @Test fun packagePreferenceStoredPickAndFallback() {
        val all = SyncthingFork.PACKAGES
        assertEquals(all[0], SyncthingFork.pick(all.reversed(), null))
        assertEquals(SYNCTHING_OLD, SyncthingFork.pick(listOf(SYNCTHING_OLD, all[3]), null))
        assertEquals("stored pick wins while installed", SYNCTHING_OLD, SyncthingFork.pick(all, SYNCTHING_OLD))
        assertEquals("a pick that is gone falls back", SYNCTHING_DEBUG, SyncthingFork.pick(listOf(SYNCTHING_DEBUG), SYNCTHING))
        assertNull(SyncthingFork.pick(emptyList(), SYNCTHING))
    }

    @Test fun stopIsRecordedBeforeItIsSentAndFollowAtWakeClearsIt() {
        val r = AppsRig(SleepSettings(enabled = true, syncthing = true, syncthingPackage = SYNCTHING_OLD),
            syncthingPackages = listOf(SYNCTHING, SYNCTHING_OLD))
        assertEquals(listOf("Syncthing-Fork stopped"), r.stopApps())
        assertEquals(true, r.syncthingRecordedAtStop)
        assertEquals(SYNCTHING_OLD to "$SYNCTHING_OLD.action.STOP", r.sent.single())
        assertEquals(Change(SyncthingFork.ANSWERED, "${SyncthingFork.STOPPED}:$SYNCTHING_OLD"), r.store.state.changes[Item.SYNCTHING])

        assertEquals(listOf("Syncthing-Fork back to its run conditions"), r.giveBack())
        assertEquals(SYNCTHING_OLD to "$SYNCTHING_OLD.action.FOLLOW", r.sent.last())
        assertTrue(r.store.state.changes.isEmpty())
    }

    @Test fun nothingIsStoppedWhenTheRecordCannotBeSaved() {
        val r = AppsRig()
        r.store.allowSave = false
        assertEquals(
            listOf("Syncthing-Fork not stopped, could not save recovery record", "BasicSync not stopped, could not save recovery record"),
            r.stopApps(),
        )
        assertTrue(r.syncthingUp)
        assertTrue(r.basicSyncSent().isEmpty())
    }

    @Test fun unansweredSyncthingIsStillStoppedAndRecordedAsUnreachable() {
        val r = AppsRig(SleepSettings(enabled = true, syncthing = true))
        r.syncthingUp = false
        r.stopApps()
        assertEquals(Change(SyncthingFork.UNANSWERED, "${SyncthingFork.STOPPED}:$SYNCTHING"), r.store.state.changes[Item.SYNCTHING])
    }

    @Test fun followGoesToStoppedPackageEvenIfSelectionChangesMidRecovery() {
        val r = AppsRig(
            SleepSettings(enabled = true, syncthing = true, syncthingPackage = SYNCTHING_OLD),
            syncthingPackages = listOf(SYNCTHING, SYNCTHING_OLD),
        )
        r.stopApps()
        // Change selected package mid-recovery before FOLLOW runs.
        r.settings = r.settings.copy(syncthingPackage = SYNCTHING)
        r.giveBack()
        assertEquals(SYNCTHING_OLD to "$SYNCTHING_OLD.action.FOLLOW", r.sent.last())
        assertTrue(r.store.state.changes.isEmpty())
    }

    @Test fun stopWaitFollowsAnAnsweringSyncthingUntilItGoesQuiet() {
        val r = AppsRig(SleepSettings(enabled = true, syncthing = true))
        r.syncthingStopsAfterMs = 1_100
        r.stopApps()
        r.apps.waitForAppsToStop()
        assertEquals(1_250L, r.time)
    }

    @Test fun stopWaitIsCappedAtThreeSecondsInAll() {
        val r = AppsRig()
        r.syncthingStopsAfterMs = null
        r.obeys = false
        r.stopApps()
        val start = r.time
        r.apps.waitForAppsToStop()
        assertEquals(3_000L, r.time - start)
    }

    @Test fun stopWaitForAnUnansweredSyncthingIsAFixedTwoSeconds() {
        val r = AppsRig(SleepSettings(enabled = true, syncthing = true))
        r.syncthingUp = false
        r.stopApps()
        r.apps.waitForAppsToStop()
        assertEquals(2_000L, r.time)
    }

    @Test fun stopWaitReturnsOnARealWakeButNotAFalseOne() {
        val r = AppsRig(SleepSettings(enabled = true, syncthing = true))
        r.syncthingStopsAfterMs = null
        r.stopApps()
        r.falseWake = true
        r.at(500) { r.screen = true }
        r.at(1_000) { r.falseWake = false }
        r.apps.waitForAppsToStop()
        assertEquals("the lid is asked once to send it back", 1, r.falseWakeCalls)
        assertEquals(1_000L, r.time)
    }

    @Test fun switchingSyncthingOffWithARecordGivesItBackNow() {
        val r = AppsRig(SleepSettings(enabled = true, syncthing = true))
        r.stopApps()
        r.apps.settingsChanged(r.settings, r.settings.copy(syncthing = false), r.record)
        assertEquals("$SYNCTHING.action.FOLLOW", r.sent.last().second)
        assertTrue(r.store.state.changes.isEmpty())
        assertEquals(LogKind.RECOVERY to listOf("Syncthing-Fork switched off", "Syncthing-Fork back to its run conditions"), r.log.last())
    }

    @Test fun onlyTheLocalHostIsTrustedOverHttps() {
        assertTrue(LocalHealthProbe.isLocal("127.0.0.1"))
        for (h in listOf("localhost", "127.0.0.2", "example.com", "", null)) assertFalse(h.toString(), LocalHealthProbe.isLocal(h))
    }
}

class BasicSyncTest {
    private fun rig(version: Long = 0x031300) = AppsRig(SleepSettings(enabled = true, basicSync = true), basicSyncVersion = version)

    @Test fun stopsOnlyFromAutoOrManuallyStartedAndRecordsTheEarlierMode() {
        for (earlier in listOf(BasicSyncMode.AUTO, BasicSyncMode.STARTED)) {
            val r = rig()
            r.mode = earlier
            assertEquals(listOf("BasicSync stopped"), r.stopApps())
            assertEquals(true, r.basicSyncRecordedAtStop)
            assertEquals(Change(earlier.wire, "MANUAL_MODE_STOPPED"), r.store.state.changes[Item.BASICSYNC])
        }
        val r = rig()
        r.mode = BasicSyncMode.STOPPED
        assertEquals(listOf("BasicSync already stopped"), r.stopApps())
        assertTrue(r.basicSyncSent().isEmpty())
        assertTrue(r.store.state.changes.isEmpty())
    }

    @Test fun unknownStateIsLeftAloneAndLogged() {
        val r = rig()
        r.remoteControl = false
        assertEquals(listOf("BasicSync state unknown, left as it was"), r.stopApps())
        assertTrue(r.basicSyncSent().isEmpty())
        assertTrue(r.store.state.changes.isEmpty())
        assertEquals("asks for a fresh state for up to 1.5 s", 1_500L, r.time)
    }

    @Test fun olderVersionIsStoppedBlindlyAndSwitchedToAutoWithoutConfirmation() {
        val r = rig(version = 0x031100)
        r.remoteControl = false
        r.mode = BasicSyncMode.STARTED
        r.stopApps()
        assertEquals(listOf("STOP"), r.basicSyncSent())
        assertEquals(Change("AUTO_MODE", BasicSync.STOPPED_BLIND), r.store.state.changes[Item.BASICSYNC])
        r.apps.waitForAppsToStop()
        assertEquals("nothing to wait for", 0L, r.time)

        assertEquals(listOf("BasicSync switched to Auto"), r.giveBack())
        assertEquals(listOf("STOP", "AUTO_MODE"), r.basicSyncSent())
        assertTrue(r.store.state.changes.isEmpty())
        assertEquals(0L, r.time)
    }

    @Test fun wakeSendsTheRecordedModeAndConfirmsIt() {
        for ((earlier, action) in listOf(BasicSyncMode.AUTO to "AUTO_MODE", BasicSyncMode.STARTED to "START")) {
            val r = rig()
            r.mode = earlier
            r.stopApps()
            r.apps.waitForAppsToStop()
            assertEquals(listOf("BasicSync back to ${earlier.said}"), r.giveBack())
            assertEquals(action, r.basicSyncSent().last())
            assertTrue(r.store.state.changes.isEmpty())
        }
    }

    @Test fun anUnconfirmedRestoreStaysPendingAndTheNextOneFinishesIt() {
        val r = rig()
        r.stopApps()
        r.obeys = false
        val start = r.time
        assertEquals(listOf("BasicSync did not confirm Auto"), r.giveBack())
        assertTrue(Item.BASICSYNC in r.store.state.changes)
        assertTrue("fresh state up to 1.5 s, then 5 s of confirming", r.time - start <= 6_500)

        r.obeys = true
        assertEquals(listOf("BasicSync back to Auto"), r.giveBack())
        assertTrue(r.store.state.changes.isEmpty())
        assertTrue("a second give-back has nothing to do", r.giveBack().isEmpty())
    }

    @Test fun aModeTheOwnerChangedIsLeftAlone() {
        val r = rig()
        r.stopApps()
        r.mode = BasicSyncMode.STARTED
        assertEquals(listOf("BasicSync changed since, left as it was"), r.giveBack())
        assertEquals(listOf("STOP"), r.basicSyncSent())
        assertTrue(r.store.state.changes.isEmpty())
    }

    @Test fun stopWaitEndsWhenItReportsManuallyStoppedAndNotRunning() {
        val r = rig()
        r.stopTakesMs = 1_600
        r.stopApps()
        val start = r.time
        r.apps.waitForAppsToStop()
        assertEquals("STOPPING doesn't count; NOT_RUNNING at 1.6 s does", 1_750L, r.time - start)

        assertFalse(BasicSyncState(BasicSyncMode.STOPPED, RunState.STOPPING).stoppedForSleep)
        assertFalse(BasicSyncState(BasicSyncMode.AUTO, RunState.NOT_RUNNING).stoppedForSleep)
        assertTrue(BasicSyncState(BasicSyncMode.STOPPED, RunState.PAUSED).stoppedForSleep)
        assertTrue(BasicSyncState(BasicSyncMode.STOPPED, RunState.NOT_RUNNING).stoppedForSleep)
    }

    @Test fun stopWaitAsksForStateEverySecond() {
        val r = rig()
        r.stopApps()
        r.remoteControl = false
        r.apps.waitForAppsToStop()
        val requests = r.sent.zip(r.sentAt).filter { it.first.second == BasicSync.REQUEST_STATE && it.second >= 100 }
        assertEquals("STOP went out at 0.1 s", listOf(100L, 1_100L, 2_100L), requests.map { it.second })
    }

    @Test fun switchingBasicSyncOffWithARecordGivesItBackNow() {
        val r = rig()
        r.stopApps()
        r.apps.settingsChanged(r.settings, r.settings.copy(basicSync = false), r.record)
        assertEquals(listOf("STOP", "AUTO_MODE"), r.basicSyncSent())
        assertTrue(r.store.state.changes.isEmpty())
        assertEquals(LogKind.RECOVERY to listOf("BasicSync switched off", "BasicSync back to Auto"), r.log.last())
    }

    @Test fun stateComesFromTheBroadcastExtras() {
        val extras = mapOf(
            "mode" to "MANUAL_MODE_STOPPED", "run_state" to "NOT_RUNNING", "blocked_reasons" to arrayOf("x"),
            "folders_idle_count" to 3, "devices_pending_count" to 0,
        )
        val s = BasicSyncState.fromExtras { extras[it] }
        assertEquals(BasicSyncMode.STOPPED, s.mode)
        assertEquals(RunState.NOT_RUNNING, s.run)
        assertEquals(listOf("x"), s.blockedReasons)
        assertEquals(mapOf(Count.FOLDERS_IDLE to 3, Count.DEVICES_PENDING to 0), s.counts)
        val odd = BasicSyncState.fromExtras { if (it == "mode") "SOMETHING_NEW" else null }
        assertNull(odd.mode)
        assertNull(odd.blockedReasons)
    }
}

class SyncAroundSleepTest {
    private fun rig() = AppsRig(SleepSettings(enabled = true, wifiOff = true, basicSync = true, syncAroundSleep = true))

    @Test fun completionRuleNeedsEveryPartKnownAndIdle() {
        assertTrue(FINISHED.finished)
        val spoilers = listOf(
            FINISHED.copy(run = RunState.STARTING),
            FINISHED.copy(run = null),
            FINISHED.copy(blockedReasons = listOf("Not on Wi-Fi")),
            FINISHED.copy(blockedReasons = null),
        ) + listOf(
            Count.FOLDERS_ERRORED, Count.FOLDERS_SCANNING, Count.FOLDERS_SYNCING, Count.FOLDERS_CLEANING,
            Count.FOLDERS_STARTING, Count.DEVICES_SYNCING, Count.DEVICES_PENDING,
        ).map { FINISHED.copy(counts = FINISHED.counts + (it to 1)) } + listOf(
            FINISHED.copy(counts = FINISHED.counts + (Count.FOLDERS_IDLE to 0)),
            FINISHED.copy(counts = FINISHED.counts + (Count.DEVICES_CONNECTED to 0)),
        ) + Count.entries.map { FINISHED.copy(counts = FINISHED.counts - it) }
        spoilers.forEach { assertFalse(it.toString(), it.finished) }
    }

    @Test fun finishedMustHoldForThreeSecondsAndUnknownBreaksTheRun() {
        // Each poll asks at t and reads at t + 1 s. BasicSync reports finished from 2 s, first read at 3 s.
        val steady = rig()
        val lines = mutableListOf<String>()
        assertTrue(steady.apps.beforeSleepSync(lines))
        assertEquals(listOf("Synced before sleep"), lines)
        assertEquals("finished read at 3, 4, 5 and 6 s", 6_000L, steady.time)
        assertEquals(listOf("START", "STOP"), steady.basicSyncSent())

        // BasicSync doesn't answer the 5 s request: that poll is unknown and the 3 s start again from 7 s.
        val gap = rig()
        gap.at(4_500) { gap.remoteControl = false }
        gap.at(5_500) { gap.remoteControl = true }
        assertTrue(gap.apps.beforeSleepSync(mutableListOf()))
        assertEquals(10_000L, gap.time)
    }

    @Test fun noValidatedNetworkWithinAMinuteSkipsTheSync() {
        val r = rig()
        r.network = false
        val lines = mutableListOf<String>()
        assertTrue(r.apps.beforeSleepSync(lines))
        assertEquals(listOf("No network, sync skipped"), lines)
        assertEquals(60_000L, r.time)
        assertEquals("left stopped, never started", listOf("STOP"), r.basicSyncSent())
    }

    @Test fun aSyncThatNeverFinishesStopsAfterTenMinutes() {
        val r = rig()
        r.syncTakesMs = Long.MAX_VALUE
        val lines = mutableListOf<String>()
        assertTrue(r.apps.beforeSleepSync(lines))
        assertEquals(listOf("Sync timed out"), lines)
        assertEquals(10 * 60_000L, r.time)
        assertEquals(listOf("START", "STOP"), r.basicSyncSent())
        assertEquals("one wake lock, released", 1 to 1, r.locksHeld to r.locksReleased)
    }

    @Test fun aBasicSyncThatNeverStartsIsReported() {
        val r = rig()
        r.obeys = false
        r.mode = BasicSyncMode.STOPPED
        r.run = RunState.NOT_RUNNING
        val lines = mutableListOf<String>()
        r.apps.beforeSleepSync(lines)
        assertEquals(listOf("BasicSync did not start"), lines)
        assertEquals(30_000L, r.time)
    }

    @Test fun beforeSleepSyncLeavesBasicSyncStoppedWithNoRecord() {
        val r = rig()
        r.sleep()
        assertEquals(listOf("START", "STOP"), r.basicSyncSent())
        assertEquals(BasicSyncMode.STOPPED, r.mode)
        assertEquals(setOf(Item.WIFI), r.store.state.changes.keys)
        assertEquals(LogKind.SLEEP to listOf("Synced before sleep", "Wi-Fi turned off"), r.log.last())
    }

    @Test fun aRealWakeDuringTheBeforeSleepSyncAbandonsTheCycle() {
        val r = rig()
        r.syncTakesMs = 60_000
        r.at(10_000) { r.screen = true }
        r.sleep()
        assertEquals(listOf("START", "STOP"), r.basicSyncSent())
        assertTrue("Wi-Fi never touched", r.wifi.sets.isEmpty())
        assertEquals(LogKind.SLEEP to listOf("Woke during the sync, sleep abandoned"), r.log.last())
        assertTrue(r.time in 10_000L..11_000L)
        assertFalse("abandoned cycle must not stay active", r.store.state.active)

        // The wake event that follows must not run an after-wake sync or log a spurious wake entry.
        val logCount = r.log.size
        r.sent.clear()
        r.wake()
        assertEquals(emptyList<String>(), r.basicSyncSent())
        assertEquals(logCount, r.log.size)
    }

    @Test fun afterWakeSyncRunsOnceTheRadiosAreBackAndLeavesBasicSyncStopped() {
        val r = rig()
        r.sleep()
        r.sent.clear()
        r.wake()
        assertEquals(listOf("START", "STOP"), r.basicSyncSent())
        assertEquals(BasicSyncMode.STOPPED, r.mode)
        assertEquals(LogKind.WAKE to listOf("Wi-Fi back on"), r.log[r.log.size - 2])
        assertEquals(LogKind.WAKE to listOf("Synced after wake"), r.log.last())
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun aScreenOffDuringTheAfterWakeSyncCancelsItAndSleepStarts() {
        val r = rig()
        r.sleep()
        r.syncTakesMs = 60_000
        r.at(r.time + 5_000) { r.screen = false; r.syncTakesMs = 2_000 }
        r.wake()
        val lines = r.lines()
        assertTrue(lines.contains("Screen went off, sync cancelled"))
        assertEquals("the new cycle's before-sleep sync then ran", LogKind.SLEEP to listOf("Synced before sleep", "Wi-Fi turned off"), r.log.last())
        assertEquals(false, r.wifi.on)
        assertTrue(r.store.state.active)
    }

    @Test fun noAfterWakeSyncWhenNoCycleRan() {
        val r = rig()
        r.screen = true
        r.cycle.screenOn()
        assertTrue(r.basicSyncSent().isEmpty())
    }

    @Test fun turningTheOptionOnCapturesTheModeAndOffGivesItBackOnlyIfStillStopped() {
        val off = SleepSettings(enabled = true, basicSync = true)
        val on = off.copy(syncAroundSleep = true)
        for ((ownerChanged, expected) in listOf(false to "AUTO_MODE", true to null)) {
            val r = rig()
            r.mode = BasicSyncMode.AUTO
            r.apps.settingsChanged(off, on, r.record)
            assertEquals(BasicSyncMode.AUTO, r.syncMode.mode)
            r.sleep()
            r.wake()
            assertEquals(BasicSyncMode.STOPPED, r.mode)
            if (ownerChanged) r.mode = BasicSyncMode.STARTED
            r.sent.clear()
            r.apps.settingsChanged(on, off, r.record)
            assertEquals(listOfNotNull(expected), r.basicSyncSent())
            assertNull(r.syncMode.mode)
        }
    }

    @Test fun manageSleepOffEndsTheSyncModeToo() {
        val r = rig()
        r.syncMode.mode = BasicSyncMode.STARTED
        r.mode = BasicSyncMode.STOPPED
        r.apps.settingsChanged(r.settings, r.settings.copy(enabled = false), r.record)
        assertEquals(listOf("START"), r.basicSyncSent())
        assertEquals(LogKind.SYSTEM to listOf("Sync before sleep and after wake ended", "BasicSync back to manually started"), r.log.last())
    }

    @Test fun aModeBasicSyncDoesNotAnswerForIsKeptAndGivenBackLater() {
        val r = rig()
        r.syncMode.mode = BasicSyncMode.AUTO
        r.mode = BasicSyncMode.STOPPED
        r.remoteControl = false
        val off = r.settings.copy(syncAroundSleep = false)
        r.apps.settingsChanged(r.settings, off, r.record)
        assertTrue(r.basicSyncSent().isEmpty())
        assertEquals(BasicSyncMode.AUTO, r.syncMode.mode)

        r.remoteControl = true
        r.apps.settingsChanged(off, off.copy(pauseGame = true), r.record)
        assertEquals(listOf("AUTO_MODE"), r.basicSyncSent())
        assertNull(r.syncMode.mode)
    }

    @Test fun aPendingBasicSyncEntryBecomesTheCapturedMode() {
        val r = rig()
        r.record.put(Item.BASICSYNC, Change("MANUAL_MODE_STARTED", "MANUAL_MODE_STOPPED"))
        r.mode = BasicSyncMode.STOPPED
        r.apps.settingsChanged(r.settings.copy(syncAroundSleep = false), r.settings, r.record)
        assertEquals(BasicSyncMode.STARTED, r.syncMode.mode)
        assertTrue(r.store.state.changes.isEmpty())
    }

    @Test fun withTheOptionOnTheStopStepLeavesBasicSyncToTheSync() {
        val r = rig()
        assertEquals(emptyList<String>(), r.stopApps())
        assertTrue(r.basicSyncSent().isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppsPageTest {
    @Test fun stateTextsAndUsability() {
        val r = AppsRig(SleepSettings(basicSync = true), syncthingPackages = listOf(SYNCTHING, SYNCTHING_OLD))
        r.apps.pageShown()
        var s = r.apps.status(r.settings)
        assertEquals(AppStatus(true, "1.2.0", "Running", true), s.syncthing)
        assertEquals(AppStatus(true, "3.x", "Auto, running", true), s.basicSync)
        assertEquals(listOf(SyncthingChoice(SYNCTHING, "Syncthing-Fork 1.2.0"), SyncthingChoice(SYNCTHING_OLD, "Syncthing-Fork 1.2.1")), s.syncthingChoices)
        assertEquals(SYNCTHING, s.syncthingPick)
        assertTrue(s.syncReady)

        r.syncthingUp = false
        r.mode = BasicSyncMode.STOPPED
        r.run = RunState.NOT_RUNNING
        r.apps.pageShown()
        s = r.apps.status(r.settings)
        assertEquals("Stopped", s.syncthing.state)
        assertEquals("Manual, stopped", s.basicSync.state)

        r.remoteControl = false
        r.apps.pageShown()
        s = r.apps.status(r.settings)
        assertEquals(AppStatus(true, "3.x", SleepApps.REMOTE_CONTROL, false), s.basicSync)
        assertEquals(SleepApps.REMOTE_CONTROL, r.apps.basicSyncBlocker())
    }

    @Test fun olderAndMissingApps() {
        val r = AppsRig(SleepSettings(basicSync = true), basicSyncVersion = 0x031200, syncthingPackages = emptyList())
        var s = r.apps.status(r.settings)
        assertEquals(AppStatus(false, null, null, false), s.syncthing)
        assertFalse("3.18 reports state but not the counts", s.syncReady)
        assertEquals(SleepApps.SYNC_NEEDS, r.apps.syncBlocker(r.settings))
        assertEquals("Syncthing-Fork is not installed.", r.apps.syncthingBlocker())

        val old = AppsRig(SleepSettings(basicSync = true), basicSyncVersion = 0x031100)
        old.remoteControl = false
        s = old.apps.status(old.settings)
        assertEquals(AppStatus(true, "3.x", SleepApps.OLDER_BASICSYNC, true), s.basicSync)
        assertNull(old.apps.basicSyncBlocker())

        val none = AppsRig(basicSyncVersion = null)
        assertEquals(AppStatus(false, null, null, false), none.apps.status(none.settings).basicSync)
    }

    @Test fun syncNeedsBasicSyncOnAndNew() {
        val r = AppsRig(SleepSettings(basicSync = false))
        assertEquals(SleepApps.SYNC_NEEDS, r.apps.syncBlocker(r.settings))
        assertNull(r.apps.syncBlocker(r.settings.copy(basicSync = true)))
    }
}
