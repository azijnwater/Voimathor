package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeSwitch(var on: Boolean?, private val store: MemoryStore, private val item: Item) : Switch {
    var failSets = 0
    val sets = mutableListOf<Boolean>()
    /** What happens elsewhere while the switch takes its time. */
    var meanwhile: (() -> Unit)? = null
    override fun read() = on
    override fun set(on: Boolean): Boolean {
        sets += on
        meanwhile?.also { meanwhile = null }?.invoke()
        // The record must hold this thing before sleep changes it (restores are exempt: the entry is still there).
        assertTrue("$item changed before it was recorded", item in store.state.changes)
        if (failSets > 0) { failSets--; return false }
        this.on = on
        return true
    }
}

class MemoryStore(var allowSave: Boolean = true) : CycleStore {
    var state = CycleState()
    override fun load() = state
    override fun save(state: CycleState): Boolean {
        if (!allowSave) return false
        this.state = state
        return true
    }
}

private class FakeTimer : DelayTimer {
    val scheduled = mutableListOf<Pair<Long, DelayKind>>()
    var cancels = 0
    override fun schedule(ms: Long, kind: DelayKind) { scheduled += ms to kind }
    override fun cancel() { cancels++ }
}

private class Rig(
    var settings: SleepSettings = SleepSettings(enabled = true, wifiOff = true, bluetoothOff = true),
    val store: MemoryStore = MemoryStore(),
    wifiOn: Boolean? = true,
    bluetoothOn: Boolean? = true,
    saverOn: Boolean? = false,
    scanning: Boolean = false,
) : SleepDevice {
    var screen = true
    var plugged = false
    val wifi = FakeSwitch(wifiOn, store, Item.WIFI)
    val bluetooth = FakeSwitch(bluetoothOn, store, Item.BLUETOOTH)
    val saver = FakeSwitch(saverOn, store, Item.BATTERY_SAVER)
    val theme = FakeSwitch(true, store, Item.SAVER_THEME)
    val wifiScan = FakeSwitch(scanning, store, Item.WIFI_SCAN)
    val bluetoothScan = FakeSwitch(false, store, Item.BLUETOOTH_SCAN)
    val timer = FakeTimer()
    val log = mutableListOf<Pair<LogKind, List<String>>>()
    var paused = 0L
    var conditionFailures = emptyList<String>()
    var recheckIn: Long? = null
    var falseWake = false
    var syncsBeforeSleep = 0
    var sleepHooks = 0
    var wakeHooks = 0
    lateinit var cycle: SleepCycle

    init { restart() }

    override fun screenOn() = screen
    override fun pluggedIn() = plugged

    /** A new process over the same persisted record and the same device. */
    fun restart(): SleepCycle {
        val steps = object : SleepSteps {
            override fun conditionFailures() = conditionFailures
            override fun recheckInMs() = recheckIn
            override fun isFalseWake() = falseWake
            override fun beforeSleepSync(log: MutableList<String>) = true.also { syncsBeforeSleep++ }
        }
        cycle = SleepCycle(
            { settings }, this, SleepSwitches(wifi, bluetooth, saver, null, wifiScan, bluetoothScan, theme), CycleRecord(store), timer,
            { kind, steps -> log += kind to steps }, { paused += it }, steps,
        )
        cycle.onSleepStarted = { sleepHooks++ }
        cycle.onRealWake = { wakeHooks++ }
        return cycle
    }

    fun sleep() { screen = false; cycle.screenOff() }
    fun wake() { screen = true; cycle.screenOn() }
    fun lastLog() = log.last()
}

class SleepCycleTest {
    @Test fun delayZeroTurnsThingsOffAtOnceAndWakeGivesThemBack() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        assertEquals(false, r.wifi.on)
        assertEquals(false, r.bluetooth.on)
        assertTrue(r.timer.scheduled.isEmpty())
        assertEquals(setOf(Item.WIFI, Item.BLUETOOTH), r.store.state.changes.keys)
        assertEquals(LogKind.SLEEP, r.lastLog().first)

        r.wake()
        assertEquals(true, r.wifi.on)
        assertEquals(true, r.bluetooth.on)
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.WAKE to listOf("Bluetooth back on", "Wi-Fi back on"), r.lastLog())
    }

    @Test fun shortDelayWaitsAndLongDelayUsesTheAlarm() {
        for ((ms, kind) in listOf(3_000L to DelayKind.WAIT, 30_000L to DelayKind.WAIT, 60_000L to DelayKind.ALARM)) {
            val r = Rig(SleepSettings(enabled = true, wifiOff = true, delayMs = ms))
            r.cycle.start()
            r.sleep()
            assertEquals(listOf(ms to kind), r.timer.scheduled)
            assertEquals("nothing changes during the delay", true, r.wifi.on)
            r.cycle.delayDue()
            assertEquals(false, r.wifi.on)
        }
    }

    @Test fun realWakeDuringTheDelayCancelsItAndNothingChanges() {
        val r = Rig(SleepSettings(enabled = true, wifiOff = true, delayMs = 10_000))
        r.cycle.start()
        r.sleep()
        r.wake()
        assertEquals(1, r.timer.cancels)
        r.cycle.delayDue()
        assertEquals(true, r.wifi.on)
        assertTrue(r.wifi.sets.isEmpty())
        assertEquals(0, r.sleepHooks)
        assertEquals(1, r.wakeHooks)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun thingsAlreadyAsWantedAreNotRecordedOrGivenBack() {
        val r = Rig(wifiOn = false, bluetoothOn = false)
        r.cycle.start()
        r.sleep()
        r.wake()
        assertEquals(false, r.wifi.on)
        assertEquals(false, r.bluetooth.on)
        assertTrue(r.wifi.sets.isEmpty() && r.bluetooth.sets.isEmpty())
        assertTrue(r.store.state.changes.isEmpty())
    }

    @Test fun anUnconfirmedChangeThatNeverLandedIsDroppedAtWake() {
        val r = Rig()
        r.wifi.failSets = 1
        r.cycle.start()
        r.sleep()
        assertEquals(true, r.wifi.on)
        assertEquals(setOf(Item.WIFI, Item.BLUETOOTH), r.store.state.changes.keys)
        assertTrue("Wi-Fi could not be turned off" in r.lastLog().second)
        r.wake()
        assertEquals("Wi-Fi is still on, so it isn't set again", listOf(false), r.wifi.sets)
        assertTrue("Wi-Fi already on" in r.lastLog().second)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun anUnconfirmedChangeThatLandsLateIsGivenBackAtWake() {
        val r = Rig(SleepSettings(enabled = true, wifiOff = true))
        r.wifi.failSets = 1
        r.cycle.start()
        r.sleep()
        // The root call timed out, but the radio went off afterwards.
        r.wifi.on = false
        r.wake()
        assertEquals(true, r.wifi.on)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun restoreRetriesThenLeavesAPendingRestoreThatTheNextWakeRetries() {
        val r = Rig(SleepSettings(enabled = true, wifiOff = true))
        r.cycle.start()
        r.sleep()
        r.wifi.failSets = 3
        r.wake()
        assertEquals(listOf(false, true, true, true), r.wifi.sets)
        assertEquals(2 * SleepCycle.RESTORE_GAP_MS, r.paused)
        assertEquals(listOf(Item.WIFI), r.cycle.state.pending)
        assertTrue("Not given back: Wi-Fi" in r.lastLog().second)

        r.sleep()
        assertEquals("pending entry keeps the earlier state", Change(Change.ON, Change.OFF), r.store.state.changes[Item.WIFI])
        r.wake()
        assertEquals(true, r.wifi.on)
        assertTrue(r.cycle.state.pending.isEmpty())
    }

    @Test fun somethingTheOwnerChangedDuringSleepIsLeftAlone() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        r.wifi.on = true // turned back on by hand before the wake restore
        r.bluetooth.on = null // unreadable: still given back
        r.wake()
        assertEquals(listOf(false), r.wifi.sets)
        assertEquals(listOf(false, true), r.bluetooth.sets)
        assertTrue(r.store.state.changes.isEmpty())
    }

    @Test fun restoreIsIdempotent() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        r.wifi.on = true // a crash after Wi-Fi was given back but before its entry was removed
        r.wake()
        r.wake()
        assertEquals(listOf(false), r.wifi.sets)
        assertEquals(listOf(false, true), r.bluetooth.sets)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun restartWithARecordAndTheScreenOnRestoresAndLogsRecovery() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        r.screen = true // the process died; the Thor woke while it was gone
        r.restart().start()
        assertEquals(true, r.wifi.on)
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.RECOVERY, r.lastLog().first)
        assertEquals(1, r.wakeHooks)
    }

    @Test fun restartWithARecordAndTheScreenOffWaitsForTheWake() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        val sets = r.wifi.sets.size
        r.restart().start()
        r.cycle.screenOff()
        assertEquals(sets, r.wifi.sets.size)
        assertTrue(r.timer.scheduled.isEmpty())
        assertEquals("the new process lowers the clocks again", 2, r.sleepHooks)
        r.wake()
        assertEquals(true, r.wifi.on)
        assertEquals(1, r.wakeHooks)
    }

    @Test fun restartWithNoRecordAndTheScreenOffCountsTheDelayFromNow() {
        val r = Rig(SleepSettings(enabled = true, wifiOff = true, delayMs = 120_000))
        r.screen = false
        r.cycle.start()
        assertEquals(listOf(120_000L to DelayKind.ALARM), r.timer.scheduled)
    }

    @Test fun afterARebootThingsAlreadyBackAreDropped() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        r.wifi.on = true
        r.bluetooth.on = true
        r.screen = true
        r.restart().start()
        assertEquals(1, r.wifi.sets.size)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun manageSleepOffRestoresARecordNowAndCancelsADelay() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        r.screen = true
        r.cycle.stop()
        assertEquals(true, r.wifi.on)
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.RECOVERY, r.lastLog().first)

        val d = Rig(SleepSettings(enabled = true, wifiOff = true, delayMs = 5_000))
        d.cycle.start()
        d.sleep()
        d.cycle.stop()
        d.cycle.delayDue()
        assertEquals(1, d.timer.cancels)
        assertTrue(d.wifi.sets.isEmpty())
        d.cycle.screenOff()
        assertTrue("stopped: screen events do nothing", d.wifi.sets.isEmpty())
    }

    @Test fun batterySaverFollowsThePowerCable() {
        val r = Rig(SleepSettings(enabled = true, batterySaverOn = true))
        r.plugged = true
        r.cycle.start()
        r.sleep()
        assertEquals(false, r.saver.on)
        assertTrue("Battery Saver not turned on: charging" in r.lastLog().second)

        r.plugged = false
        r.cycle.powerDisconnected()
        assertEquals(true, r.saver.on)
        assertEquals(Change(Change.OFF, Change.ON), r.store.state.changes[Item.BATTERY_SAVER])

        r.plugged = true
        r.cycle.powerConnected()
        assertEquals(false, r.saver.on)
        assertFalse(Item.BATTERY_SAVER in r.store.state.changes)

        r.plugged = false
        r.cycle.powerDisconnected()
        assertEquals(true, r.saver.on)
        r.wake()
        assertEquals(false, r.saver.on)
        r.cycle.powerDisconnected()
        assertEquals("awake: unplugging changes nothing", false, r.saver.on)
    }

    @Test fun batterySaverGoesOnAfterUnpluggingDuringAFalseWake() {
        val r = Rig(SleepSettings(enabled = true, batterySaverOn = true))
        r.plugged = true
        r.cycle.start()
        r.sleep()
        r.falseWake = true
        r.wake()
        r.plugged = false
        r.cycle.powerDisconnected()
        assertEquals("not while the screen is on", false, r.saver.on)
        r.sleep()
        assertEquals(true, r.saver.on)
        assertEquals(LogKind.SLEEP to listOf("Back to sleep", "Dark theme with Battery Saver turned off", "Battery Saver turned on"), r.lastLog())
        val entries = r.log.size
        r.wake()
        r.sleep()
        assertEquals("on already", entries, r.log.size)

        r.falseWake = false
        r.wake()
        assertEquals(false, r.saver.on)
        assertEquals(true, r.theme.on)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun aFalseWakeOnTheChargerLeavesBatterySaverOff() {
        val r = Rig(SleepSettings(enabled = true, batterySaverOn = true))
        r.plugged = true
        r.cycle.start()
        r.sleep()
        r.falseWake = true
        r.wake()
        r.sleep()
        assertTrue(r.saver.sets.isEmpty() && r.theme.sets.isEmpty())
    }

    @Test fun aBatterySaverOfThePlayersOwnIsLeftAloneAfterAFalseWake() {
        val r = Rig(SleepSettings(enabled = true, batterySaverOn = true), saverOn = true)
        r.cycle.start()
        r.sleep()
        r.falseWake = true
        r.wake()
        r.sleep()
        r.falseWake = false
        r.wake()
        assertTrue(r.saver.sets.isEmpty() && r.theme.sets.isEmpty())
        assertEquals(true, r.saver.on)
    }

    @Test fun batterySaverOnWhenUnpluggedAtSleep() {
        val r = Rig(SleepSettings(enabled = true, batterySaverOn = true))
        r.cycle.start()
        r.sleep()
        assertEquals(true, r.saver.on)
        r.wake()
        assertEquals(false, r.saver.on)
    }

    @Test fun sleepHeldBackByTheChargerStartsOnUnplugging() {
        val r = Rig()
        r.conditionFailures = listOf("Charging")
        r.cycle.start()
        r.sleep()
        assertEquals(true, r.wifi.on)
        r.conditionFailures = emptyList()
        r.cycle.powerDisconnected()
        assertEquals(false, r.wifi.on)
        r.wake()
        assertEquals(true, r.wifi.on)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun sleepHeldBackByTheTimeIsCheckedAgainLaterAndLoggedOnce() {
        val r = Rig()
        r.conditionFailures = listOf("Outside 23:00 to 07:00")
        r.recheckIn = 1_800_000
        r.cycle.start()
        r.sleep()
        r.cycle.delayDue()
        assertEquals(List(2) { 1_800_000L to DelayKind.ALARM }, r.timer.scheduled)
        assertEquals(1, r.log.size)
        r.conditionFailures = emptyList()
        r.cycle.delayDue()
        assertEquals(false, r.wifi.on)
    }

    @Test fun wakingWhileSleepIsHeldBackCancelsTheNextCheck() {
        val r = Rig()
        r.conditionFailures = listOf("Outside 23:00 to 07:00")
        r.recheckIn = 1_800_000
        r.cycle.start()
        r.sleep()
        r.wake()
        assertEquals(1, r.timer.cancels)
        assertEquals("the skip is logged, the wake isn't", 1, r.log.size)
        r.conditionFailures = emptyList()
        r.cycle.delayDue()
        r.cycle.powerDisconnected()
        assertEquals(true, r.wifi.on)
    }

    @Test fun aDelayThatEndsDuringAFalseWakeStartsAgainAtTheNextScreenOff() {
        val r = Rig(SleepSettings(enabled = true, wifiOff = true, delayMs = 10_000))
        r.cycle.start()
        r.sleep()
        // The lid is closed; a button press turns the screen on just as the delay ends.
        r.falseWake = true
        r.screen = true
        r.cycle.delayDue()
        r.cycle.screenOn()
        r.sleep()
        assertEquals(listOf(10_000L to DelayKind.WAIT, 10_000L to DelayKind.WAIT), r.timer.scheduled)
        r.cycle.delayDue()
        assertEquals(false, r.wifi.on)
    }

    @Test fun turningSleepOffDuringACycleEndsItForTheWakeHook() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        assertEquals(1, r.sleepHooks)
        r.screen = true
        r.cycle.stop()
        assertEquals("the lower-clocks profile lifts", 1, r.wakeHooks)
        assertEquals(true, r.wifi.on)

        r.cycle.start()
        r.cycle.stop()
        assertEquals("no cycle, no hook", 1, r.wakeHooks)
    }

    @Test fun hooksFireOnlyWhenTheCycleStartsAndOnEveryRealWake() {
        val r = Rig()
        r.cycle.start()
        r.conditionFailures = listOf("Charging")
        r.sleep()
        assertEquals(0, r.sleepHooks)
        assertTrue(r.wifi.sets.isEmpty())
        assertEquals(LogKind.SLEEP to listOf("Sleep skipped", "Charging"), r.lastLog())
        r.wake()
        assertEquals(1, r.wakeHooks)

        r.conditionFailures = emptyList()
        r.sleep()
        assertEquals(1, r.sleepHooks)
        r.falseWake = true
        r.wake()
        assertEquals("false wake: no hook", 1, r.wakeHooks)
        assertEquals("false wake: nothing given back", false, r.wifi.on)
        r.sleep()
        assertEquals("already active: nothing applied twice", 1, r.sleepHooks)
        r.falseWake = false
        r.wake()
        assertEquals(2, r.wakeHooks)
        assertEquals(true, r.wifi.on)
    }

    /** Going to sleep, and the screen comes on while Wi-Fi is being turned off. */
    private fun wokeWhileTurningOff(closed: Boolean) = Rig().apply {
        cycle.start()
        wifi.meanwhile = { screen = true; falseWake = closed }
        sleep()
        assertEquals("the rest waits", true, bluetooth.on)
        assertEquals(LogKind.SLEEP to listOf("Wi-Fi turned off", "Woke before everything was changed"), lastLog())
    }

    @Test fun aFalseWakeWhileThingsAreSwitchedOffStillEndsWithEverythingOff() {
        val r = wokeWhileTurningOff(closed = true)
        r.cycle.screenOn()
        r.sleep()
        assertEquals(false, r.wifi.on)
        assertEquals(false, r.bluetooth.on)
        assertEquals("still the same sleep", 1, r.sleepHooks)

        r.falseWake = false
        r.wake()
        assertEquals(true, r.wifi.on)
        assertEquals(true, r.bluetooth.on)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun theScreenOnAndOffAgainWhileThingsAreSwitchedOffStillEndsWithEverythingOff() {
        val r = wokeWhileTurningOff(closed = false)
        r.screen = false
        r.cycle.screenOn() // both events waited behind the switches, and the screen is off by now
        r.cycle.screenOff()
        assertEquals(false, r.bluetooth.on)
        r.wake()
        assertEquals(true, r.wifi.on)
        assertEquals(true, r.bluetooth.on)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun aSecondFalseWakeWhileTheRestIsSwitchedOffIsMadeUpForToo() {
        val r = wokeWhileTurningOff(closed = true)
        r.settings = r.settings.copy(batterySaverOn = true)
        r.cycle.screenOn()
        r.theme.meanwhile = { r.screen = true }
        r.sleep()
        assertEquals("cut short again", true, r.bluetooth.on)
        r.cycle.screenOn()
        r.sleep()
        assertEquals(false, r.bluetooth.on)
        assertEquals(true, r.saver.on)
    }

    @Test fun aRealWakeWhileThingsAreSwitchedOffGivesBackWhatWasChanged() {
        val r = wokeWhileTurningOff(closed = false)
        r.cycle.screenOn()
        assertEquals(true, r.wifi.on)
        assertTrue(r.bluetooth.sets.isEmpty())
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun aProcessThatEndedWhileThingsWereSwitchedOffIsMadeUpForByTheNext() {
        val store = MemoryStore().apply { state = CycleState(active = true, changes = mapOf(Item.WIFI to Change(Change.ON, Change.OFF))) }
        val r = Rig(store = store, wifiOn = false)
        r.screen = false
        r.cycle.start()
        assertEquals(false, r.bluetooth.on)
        r.wake()
        assertEquals(true, r.wifi.on)
        assertEquals(true, r.bluetooth.on)
        assertEquals(CycleState(), r.store.state)
    }

    /** Asleep, then a wake during which the lid closes while Bluetooth comes back on. */
    private fun closedWhileGivingBack() = Rig().apply {
        cycle.start()
        sleep()
        bluetooth.meanwhile = { falseWake = true }
        wake()
        assertEquals("Wi-Fi stays off", listOf(false), wifi.sets)
        assertEquals(setOf(Item.WIFI), store.state.changes.keys)
        assertEquals(LogKind.WAKE to listOf("Bluetooth back on", "Lid closed again, the rest stays off"), lastLog())
    }

    @Test fun noSyncBeforeSleepWhileSleepItselfLeftWifiOff() {
        val r = closedWhileGivingBack()
        assertEquals("the first sleep syncs", 1, r.syncsBeforeSleep)
        r.sleep()
        assertEquals("no network to sync over", 1, r.syncsBeforeSleep)
        assertEquals(false, r.bluetooth.on)
        r.falseWake = false
        r.wake()
        r.sleep()
        assertEquals("Wi-Fi came back, so it syncs again", 2, r.syncsBeforeSleep)
    }

    @Test fun syncsBeforeSleepWhenThePlayerTurnedWifiOnAgain() {
        val r = closedWhileGivingBack()
        r.wifi.on = true
        r.sleep()
        assertEquals(2, r.syncsBeforeSleep)
    }

    @Test fun whatStayedOffComesBackAfterASleepThatWasSkipped() {
        val r = closedWhileGivingBack()
        r.conditionFailures = listOf("Charging")
        r.sleep()
        r.falseWake = false
        r.wake()
        assertEquals(true, r.wifi.on)
        assertEquals(true, r.bluetooth.on)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun whatStayedOffComesBackAfterARestart() {
        val awake = closedWhileGivingBack()
        awake.restart().start()
        val asleep = closedWhileGivingBack()
        asleep.screen = false
        asleep.falseWake = false
        asleep.restart().start()
        assertEquals("the sleep goes on", false, asleep.bluetooth.on)
        asleep.wake()
        for (r in listOf(awake, asleep)) {
            assertEquals(true, r.wifi.on)
            assertEquals(true, r.bluetooth.on)
            assertEquals(CycleState(), r.store.state)
        }
    }

    @Test fun turningSleepOffGivesEverythingBackWhateverTheLidSays() {
        val r = closedWhileGivingBack()
        r.cycle.stop()
        assertEquals(true, r.wifi.on)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun broadcastsThatDisagreeWithTheScreenAreIgnored() {
        val r = Rig()
        r.cycle.start()
        r.cycle.screenOff() // screen is still on
        assertTrue(r.wifi.sets.isEmpty())
        r.sleep()
        r.cycle.screenOn() // screen is still off
        assertEquals(false, r.wifi.on)
    }

    @Test fun dismissForgetsAPendingRestore() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        r.wifi.failSets = 3
        r.wake()
        r.cycle.forgetPendingRestore()
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.RECOVERY, r.lastLog().first)
    }

    @Test fun unreadableStateIsLeftAlone() {
        val r = Rig(wifiOn = null)
        r.cycle.start()
        r.sleep()
        assertTrue(r.wifi.sets.isEmpty())
        assertFalse(Item.WIFI in r.store.state.changes)
        assertNull(r.wifi.on)
    }

    @Test fun failedDurableSaveSkipsSystemChangesAndKeepsRecordConsistent() {
        val store = MemoryStore(allowSave = false)
        val r = Rig(store = store, wifiOn = true, bluetoothOn = true)
        r.cycle.start()
        r.sleep()
        assertTrue("Wi-Fi must not be changed when recovery record cannot be saved", r.wifi.sets.isEmpty())
        assertTrue("Bluetooth must not be changed when recovery record cannot be saved", r.bluetooth.sets.isEmpty())
        assertEquals(CycleState(), r.store.state)
    }
}

class CycleStoreCodecTest {
    @Test fun recordSurvivesEncoding() {
        val state = CycleState(
            active = true,
            changes = mapOf(Item.WIFI to Change(Change.ON, Change.OFF), Item.BASICSYNC to Change("auto", "stopped")),
        )
        assertEquals(state, PrefsCycleStore.decode(PrefsCycleStore.encode(state)))
        assertEquals(CycleState(), PrefsCycleStore.decode(null))
        assertEquals(
            CycleState(changes = mapOf(Item.WIFI to Change(Change.ON, Change.OFF))),
            PrefsCycleStore.decode("garbage\nNOPE on off\nWIFI on off"),
        )
    }
}

class RootSwitchTest {
    @Test fun setWaitsForTheChangeToShow() {
        var on = false
        var polls = 0
        val commands = mutableListOf<String>()
        val s = RootSwitch({ commands += it; Result.success(null) }, { polls++; if (polls >= 3) on = true; on }, { "cmd x $it" }, {})
        assertTrue(s.set(true))
        assertEquals(listOf("cmd x true"), commands)
    }

    @Test fun setFailsWhenTheCommandFailsOrNeverShows() {
        assertFalse(RootSwitch({ Result.failure(IllegalStateException()) }, { true }, { "c" }, {}).set(true))
        var waited = 0L
        assertFalse(RootSwitch({ Result.success(null) }, { false }, { "c" }, { waited += it }).set(true))
        assertEquals(RootSwitch.CONFIRM_MS, waited)
    }

    @Test fun batterySaverConfirmsThroughTheLowPowerSetting() {
        val shell = fi.voima.thor.core.root.RootExec {
            Result.success(if (it == "settings get global low_power") "1" else null)
        }
        assertTrue(RootSwitch(shell, { false }, { "cmd power set-mode 1" }, {}, confirm = { shell.readFlag("settings get global low_power") }).set(true))
    }

    @Test fun aRadiosScanningGoesOffWithItAndOnlyWhatWasOnComesBack() {
        val r = Rig(scanning = true)
        r.cycle.start()
        r.sleep()
        assertEquals(listOf("Wi-Fi turned off", "Bluetooth turned off"), r.log.last().second)
        assertEquals(setOf(Item.WIFI_SCAN, Item.WIFI, Item.BLUETOOTH), r.store.state.changes.keys)
        r.screen = true
        r.cycle.screenOn()
        assertEquals(true, r.wifiScan.on)
        assertEquals(false, r.bluetoothScan.on)
        assertEquals(emptyList<Boolean>(), r.bluetoothScan.sets)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun batterySaverNeverChangesTheTheme() {
        val r = Rig(SleepSettings(enabled = true, batterySaverOn = true, locationOff = false))
        r.cycle.start()
        r.sleep()
        assertEquals(listOf("Dark theme with Battery Saver turned off", "Battery Saver turned on"), r.log.last().second)
        r.wake()
        assertEquals("the theme may follow Battery Saver only once that is off", listOf("Battery Saver back off", "Dark theme with Battery Saver back on"), r.log.last().second)

        // Battery Saver was on already, and so is its theme.
        r.saver.on = true
        r.theme.sets.clear()
        r.sleep()
        assertEquals(emptyList<Boolean>(), r.theme.sets)
    }

    @Test fun aSettingThatWasNeverSetIsOffAndAMissingReplyIsUnknown() {
        fun read(reply: String?) = fi.voima.thor.core.root.RootExec { Result.success(reply) }.readSetting("x")
        assertEquals(listOf(true, false, false, null), listOf(read("=1\n"), read("=0"), read("=null"), read(null)))
    }
}
