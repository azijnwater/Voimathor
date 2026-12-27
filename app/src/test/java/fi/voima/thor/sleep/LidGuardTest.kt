package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Virtual time: [advance] runs due tasks in time order, including tasks they schedule. */
class FakeClock : Scheduler {
    private class Task(val at: Long, val run: () -> Unit)

    var time = 0L
        private set
    private val tasks = mutableListOf<Task>()

    override fun now() = time
    override fun after(ms: Long, task: () -> Unit): Cancel {
        val t = Task(time + ms, task)
        tasks += t
        return Cancel { tasks.remove(t) }
    }

    fun advance(ms: Long) {
        val end = time + ms
        while (true) {
            val next = tasks.filter { it.at <= end }.minByOrNull { it.at } ?: break
            tasks.remove(next)
            time = next.at
            next.run()
        }
        time = end
    }
}

/** A switch that insists on being recorded before sleep changes it. */
private class TestSwitch(var on: Boolean?, private val store: MemoryStore, private val item: Item) : Switch {
    var failSets = 0
    val sets = mutableListOf<Boolean>()
    override fun read() = on
    override fun set(on: Boolean): Boolean {
        sets += on
        assertTrue("$item changed before it was recorded", item in store.state.changes)
        if (failSets > 0) { failSets--; return false }
        this.on = on
        return true
    }
}

private class LidRig(
    var settings: SleepSettings = SleepSettings(enabled = true, lidStayAsleep = true),
    separationOn: Boolean? = true,
    val store: MemoryStore = MemoryStore(),
) {
    val clock = FakeClock()
    val record = CycleRecord(store)
    val separation = TestSwitch(separationOn, store, Item.CHARGING_SEPARATION)
    val keys = mutableListOf<Long>()
    var keyWorks = true
    /** The lid lines that were in the log when the last key was pressed. */
    var loggedAtKey = emptyList<String>()
    val log = mutableListOf<Pair<LogKind, List<String>>>()
    val guard = LidGuard(
        { settings }, record, separation, SleepKey { keys += clock.now(); loggedAtKey = allLidLines; keyWorks }, clock,
        { kind, steps -> log += kind to steps }, {},
    )

    val allLidLines: List<String> get() = log.filter { it.first == LogKind.LID }.flatMap { it.second }
    /** Without the time of each key. */
    val lidLines get() = allLidLines.filterNot { it.startsWith("Sleep key at ") }

    /** A screen-on the host has checked against isInteractive, as the cycle sees it. */
    fun screenOn(): Boolean {
        guard.screenOn()
        return guard.isFalseWake().also { if (it) guard.onFalseWake() }
    }
}

private val CHARGE = SleepSettings(enabled = true, lidCharge = true)

class LidGuardTest {
    @Test fun closingWhileAwakeAndUndockedSleepsAfterOneAndAHalfSeconds() {
        val r = LidRig()
        r.guard.start(closed = false, docked = false, awake = true)
        r.guard.lidChanged(true)
        r.clock.advance(1_499)
        assertTrue(r.keys.isEmpty())
        r.clock.advance(1)
        assertEquals(listOf(1_500L), r.keys)
        assertEquals(listOf("Lid closed, put to sleep"), r.lidLines)
    }

    @Test fun closeToSleepIsCancelledByOpeningDockingOrSleepingFirst() {
        val actions = listOf<(LidRig) -> Unit>(
            { it.guard.lidChanged(false) },
            { it.guard.displayChanged(true) },
            { it.guard.screenOff() },
        )
        for (action in actions) {
            val r = LidRig()
            r.guard.start(closed = false, docked = false, awake = true)
            r.guard.lidChanged(true)
            r.clock.advance(1_000)
            action(r)
            r.clock.advance(10_000)
            assertTrue(r.keys.isEmpty())
        }
    }

    @Test fun closingWhileDockedDoesNothing() {
        val r = LidRig()
        r.guard.start(closed = false, docked = true, awake = true)
        r.guard.lidChanged(true)
        r.clock.advance(10_000)
        assertTrue(r.keys.isEmpty())
        r.guard.screenOff()
        assertFalse("docked: a screen-on is a real wake", r.screenOn())
    }

    @Test fun closingWithTheProtectionOffDoesNothing() {
        val r = LidRig(SleepSettings(enabled = true, lidCharge = true))
        r.guard.start(closed = false, docked = false, awake = true)
        r.guard.lidChanged(true)
        r.clock.advance(10_000)
        assertTrue(r.keys.isEmpty())
    }

    @Test fun startingClosedUndockedAndAwakeSleeps() {
        val r = LidRig()
        r.guard.start(closed = true, docked = false, awake = true)
        r.clock.advance(1_500)
        assertEquals(listOf(1_500L), r.keys)
    }

    @Test fun falseWakeSleepsAtOnceAndRechecksWithKeysSpaced() {
        val r = LidRig()
        r.guard.start(closed = true, docked = false, awake = false)
        assertTrue(r.screenOn())
        assertEquals(listOf(0L), r.keys)
        assertEquals(listOf("Woke with the lid closed, sent back to sleep"), r.lidLines)

        r.clock.advance(500) // recheck: still on, but the next key waits for 0.9 s
        assertEquals(listOf(0L), r.keys)
        r.clock.advance(400)
        assertEquals(listOf(0L, 900L), r.keys)
        assertTrue("Still awake with the lid closed, sleep key sent again" in r.lidLines)

        r.clock.advance(100)
        r.guard.screenOff()
        r.clock.advance(10_000)
        assertEquals(listOf(0L, 900L), r.keys)
    }

    @Test fun falseWakeThatWorksNeedsOneKey() {
        val r = LidRig()
        r.guard.start(closed = true, docked = false, awake = false)
        r.screenOn()
        r.clock.advance(200)
        r.guard.screenOff()
        r.clock.advance(10_000)
        assertEquals(listOf(0L), r.keys)
    }

    @Test fun sleepKeysAreAtLeastPointNineSecondsApart() {
        val r = LidRig()
        r.guard.start(closed = true, docked = false, awake = false)
        r.screenOn()
        r.clock.advance(200)
        r.guard.screenOff()
        r.clock.advance(100)
        r.screenOn() // a second false wake at 0.3 s
        assertEquals(listOf(0L), r.keys)
        r.clock.advance(600)
        assertEquals(listOf(0L, 900L), r.keys)
    }

    @Test fun aThorThatStaysOnGetsAtMostFiveKeys() {
        val r = LidRig()
        r.guard.start(closed = true, docked = false, awake = false)
        r.screenOn()
        r.clock.advance(60_000)
        assertEquals(listOf(0L, 900L, 1_800L, 2_700L, 3_600L), r.keys)
        assertEquals("Still awake with the lid closed after 5 sleep keys, giving up", r.lidLines.last())
    }

    /** The Activity page shows an entry's first line, so that has to be the reason. */
    @Test fun theReasonAndThenTheTimeAreLoggedBeforeTheKeyIsPressed() {
        val r = LidRig()
        r.guard.start(closed = false, docked = false, awake = true)
        r.guard.lidChanged(true)
        r.clock.advance(LidGuard.CLOSE_MS)
        assertEquals(1, r.keys.size)
        assertEquals("Lid closed, put to sleep", r.loggedAtKey.first())
        assertTrue(r.loggedAtKey.last().startsWith("Sleep key at "))
        assertEquals("nothing more when the key was sent", r.loggedAtKey, r.allLidLines)
    }

    @Test fun aFailedSleepKeyIsLogged() {
        val r = LidRig()
        r.keyWorks = false
        r.guard.start(closed = true, docked = false, awake = false)
        r.screenOn()
        assertEquals(listOf("Woke with the lid closed, sent back to sleep", "Sleep key failed"), r.lidLines)
    }

    @Test fun falseWakeNeedsClosedUndockedAndTheProtectionOn() {
        val open = LidRig().apply { guard.start(closed = false, docked = false, awake = false) }
        assertFalse(open.screenOn())
        val docked = LidRig().apply { guard.start(closed = true, docked = true, awake = false) }
        assertFalse(docked.screenOn())
        val optionOff = LidRig(SleepSettings(enabled = true)).apply { guard.start(closed = true, docked = false, awake = false) }
        assertFalse(optionOff.screenOn())
        val manageOff = LidRig(SleepSettings(lidStayAsleep = true)).apply { guard.start(closed = true, docked = false, awake = false) }
        assertFalse(manageOff.screenOn())
        val notStarted = LidRig()
        assertFalse(notStarted.guard.isFalseWake())
        val failed = LidRig().apply { guard.start(closed = true, docked = false, awake = false); guard.readerFailed("Lid reader stopped") }
        assertFalse(failed.screenOn())
        assertTrue(listOf(open, docked, optionOff, manageOff, failed).all { it.keys.isEmpty() })
    }

    @Test fun openingTheLidForgetsEverything() {
        val r = LidRig()
        r.guard.start(closed = true, docked = false, awake = false)
        r.screenOn()
        r.clock.advance(300)
        r.guard.lidChanged(false) // the recheck and the spaced key are dropped
        r.clock.advance(10_000)
        assertEquals(listOf(0L), r.keys)
        r.guard.screenOff()
        assertFalse("the next screen-on is a real wake", r.screenOn())
    }

    @Test fun aWaitingKeyIsDroppedWhenTheLidOpens() {
        val r = LidRig()
        r.guard.start(closed = true, docked = false, awake = false)
        r.screenOn()
        r.clock.advance(200)
        r.guard.screenOff()
        r.clock.advance(100)
        r.screenOn() // its key waits until 0.9 s
        r.clock.advance(300)
        r.guard.lidChanged(false)
        r.clock.advance(10_000)
        assertEquals(listOf(0L), r.keys)
    }

    @Test fun aWaitingKeyIsDroppedWhenTheThorIsDocked() {
        val r = LidRig()
        r.guard.start(closed = true, docked = false, awake = false)
        r.screenOn()
        r.clock.advance(200)
        r.guard.screenOff()
        r.clock.advance(100)
        r.screenOn() // its key waits until 0.9 s
        r.clock.advance(300)
        r.guard.displayChanged(true)
        r.clock.advance(10_000)
        assertEquals(listOf(0L), r.keys)
    }

    @Test fun undockingWithTheLidClosedSleepsAfterHalfASecondOfStayingUndocked() {
        val r = LidRig()
        r.guard.start(closed = true, docked = true, awake = true)
        r.guard.displayChanged(false)
        r.clock.advance(300)
        r.guard.displayChanged(true) // a flicker
        r.clock.advance(5_000)
        assertTrue(r.keys.isEmpty())

        r.guard.displayChanged(false)
        r.clock.advance(499)
        assertTrue(r.keys.isEmpty())
        r.clock.advance(1)
        assertEquals(listOf(5_800L), r.keys)
        assertEquals("Undocked with the lid closed, put to sleep", r.lidLines.first())
    }

    @Test fun undockingWhileAsleepOrWithTheLidOpenDoesNothing() {
        val asleep = LidRig().apply { guard.start(closed = true, docked = true, awake = false) }
        asleep.guard.displayChanged(false)
        val open = LidRig().apply { guard.start(closed = false, docked = true, awake = true) }
        open.guard.displayChanged(false)
        for (r in listOf(asleep, open)) {
            r.clock.advance(5_000)
            assertTrue(r.keys.isEmpty())
        }
    }

    @Test fun powerButtonSleepsOnlyWithTheLidClosedWhileAwake() {
        val docked = LidRig().apply { guard.start(closed = true, docked = true, awake = true) }
        docked.guard.powerPressed()
        assertEquals(listOf(0L), docked.keys)
        assertEquals(listOf("Power button with the lid closed, put to sleep"), docked.lidLines)
        docked.clock.advance(5_000)
        assertEquals("docked: no recheck", listOf(0L), docked.keys)

        val open = LidRig().apply { guard.start(closed = false, docked = true, awake = true) }
        open.guard.powerPressed()
        val asleep = LidRig().apply { guard.start(closed = true, docked = true, awake = false) }
        asleep.guard.powerPressed() // the press that wakes a docked Thor, seen before its screen-on
        val optionOff = LidRig(CHARGE).apply { guard.start(closed = true, docked = true, awake = true) }
        optionOff.guard.powerPressed()
        for (r in listOf(open, asleep, optionOff)) {
            r.clock.advance(5_000)
            assertTrue(r.keys.isEmpty())
        }
    }

    @Test fun turningTheProtectionOffDropsWaitingTimers() {
        val r = LidRig()
        r.guard.start(closed = false, docked = false, awake = true)
        r.guard.lidChanged(true)
        r.settings = r.settings.copy(lidStayAsleep = false)
        r.guard.settingsChanged()
        r.clock.advance(5_000)
        assertTrue(r.keys.isEmpty())
    }
}

class ChargingSeparationTest {
    private val sep = Item.CHARGING_SEPARATION

    @Test fun closingUndockedTakesSeparationAndOpeningGivesItBack() {
        val r = LidRig(CHARGE)
        r.guard.start(closed = false, docked = false, awake = true)
        r.guard.lidChanged(true)
        assertEquals(false, r.separation.on)
        assertEquals(CycleState(changes = mapOf(sep to Change(Change.ON, Change.OFF)), separationHeld = true), r.store.state)
        assertTrue("held: not a restore problem", r.store.state.pending.isEmpty())
        assertFalse("held: nothing for the cycle to do", r.store.state.exists)
        assertEquals(listOf("Direct Power Supply turned off"), r.lidLines)

        r.guard.lidChanged(false)
        assertEquals(true, r.separation.on)
        assertEquals(CycleState(), r.store.state)
        assertEquals("Direct Power Supply back on", r.lidLines.last())
        assertTrue("no screen rules without the protection", r.keys.isEmpty())
    }

    @Test fun dockingGivesItBackAndUndockingTakesItAgain() {
        val r = LidRig(CHARGE)
        r.guard.start(closed = true, docked = false, awake = true)
        assertEquals(false, r.separation.on)
        r.guard.displayChanged(true)
        assertEquals(true, r.separation.on)
        assertEquals(CycleState(), r.store.state)
        r.guard.displayChanged(false)
        assertEquals(false, r.separation.on)
        assertEquals(listOf(false, true, false), r.separation.sets)
    }

    @Test fun closingWhileDockedLeavesIt() {
        val r = LidRig(CHARGE)
        r.guard.start(closed = false, docked = true, awake = true)
        r.guard.lidChanged(true)
        assertEquals(true, r.separation.on)
        assertTrue(r.separation.sets.isEmpty())
    }

    @Test fun turningTheOptionOrManageSleepOffGivesItBack() {
        val option = LidRig(CHARGE)
        option.guard.start(closed = true, docked = false, awake = false)
        option.settings = option.settings.copy(lidCharge = false)
        option.guard.settingsChanged()
        assertEquals(true, option.separation.on)
        assertEquals(CycleState(), option.store.state)

        val manage = LidRig(CHARGE)
        manage.guard.start(closed = true, docked = false, awake = false)
        manage.settings = manage.settings.copy(enabled = false)
        manage.guard.stop()
        assertEquals(true, manage.separation.on)
        assertEquals(CycleState(), manage.store.state)
    }

    @Test fun ifTheOwnerChangedItTheEntryIsDropped() {
        val r = LidRig(CHARGE)
        r.guard.start(closed = true, docked = false, awake = true)
        r.separation.on = true // turned back on by hand while closed
        r.guard.lidChanged(false)
        assertEquals(listOf(false), r.separation.sets)
        assertEquals(CycleState(), r.store.state)
        assertEquals("Direct Power Supply already on", r.lidLines.last())
    }

    @Test fun alreadyOffOrUnreadableIsNotRecorded() {
        val off = LidRig(CHARGE, separationOn = false)
        off.guard.start(closed = true, docked = false, awake = true)
        off.guard.lidChanged(false)
        val unknown = LidRig(CHARGE, separationOn = null)
        unknown.guard.start(closed = true, docked = false, awake = true)
        assertEquals(listOf("Direct Power Supply state unknown, left as it was"), unknown.lidLines)
        for (r in listOf(off, unknown)) {
            assertTrue(r.separation.sets.isEmpty())
            assertEquals(CycleState(), r.store.state)
        }
    }

    @Test fun anUnconfirmedTakeStaysRecordedAndIsDroppedWhenItNeverLanded() {
        val r = LidRig(CHARGE)
        r.separation.failSets = 1
        r.guard.start(closed = true, docked = false, awake = true)
        assertEquals(true, r.separation.on)
        assertEquals(CycleState(changes = mapOf(Item.CHARGING_SEPARATION to Change(Change.ON, Change.OFF)), separationHeld = true), r.store.state)
        assertEquals(listOf("Direct Power Supply could not be turned off"), r.lidLines)

        r.guard.lidChanged(closed = false)
        assertEquals("still on: nothing to give back", listOf(false), r.separation.sets)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun readerFailureGivesItBackAndIsLoggedOnce() {
        val r = LidRig(CHARGE.copy(lidStayAsleep = true))
        r.guard.start(closed = true, docked = false, awake = false)
        r.guard.readerFailed("Can't read /dev/input/event3")
        r.guard.readerFailed("Can't read /dev/input/event3")
        assertEquals(true, r.separation.on)
        assertEquals(CycleState(), r.store.state)
        val failures = r.log.filter { "Can't read /dev/input/event3" in it.second }
        assertEquals(1, failures.size)
        assertEquals(
            listOf("Can't read /dev/input/event3", "Direct Power Supply back on", "Lid features stopped until the next start"),
            failures.single().second,
        )
    }

    @Test fun aRestartKeepsAHeldEntryWhileClosedAndGivesItBackOnceOpen() {
        val store = MemoryStore()
        val first = LidRig(CHARGE, store = store)
        first.guard.start(closed = true, docked = false, awake = true)

        val stillClosed = LidRig(CHARGE, separationOn = false, store = store)
        stillClosed.guard.start(closed = true, docked = false, awake = true)
        assertTrue(stillClosed.separation.sets.isEmpty())
        assertTrue(stillClosed.store.state.separationHeld)
        assertTrue(stillClosed.lidLines.isEmpty())

        val openedMeanwhile = LidRig(CHARGE, separationOn = false, store = store)
        openedMeanwhile.guard.start(closed = false, docked = false, awake = true)
        assertEquals(true, openedMeanwhile.separation.on)
        assertEquals(CycleState(), store.state)
    }

    @Test fun recordWithSeparationSurvivesEncoding() {
        val state = CycleState(true, mapOf(sep to Change(Change.ON, Change.OFF)), separationHeld = true)
        assertEquals(state, PrefsCycleStore.decode(PrefsCycleStore.encode(state)))
        assertFalse("old records without the line read as not held", PrefsCycleStore.decode("active 0\nCHARGING_SEPARATION on off").separationHeld)
    }
}

/** The lid and conditions plugged into the sleep cycle through [CoreSteps]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LidInTheCycleTest {
    private class Rig(settings: SleepSettings) : SleepDevice {
        var screen = true
        var minute = 0
        val lid = LidRig(settings)
        val wifi = TestSwitch(true, lid.store, Item.WIFI)
        val cycle = SleepCycle(
            { lid.settings }, this,
            SleepSwitches(wifi, TestSwitch(false, lid.store, Item.BLUETOOTH), TestSwitch(false, lid.store, Item.BATTERY_SAVER)),
            lid.record,
            object : DelayTimer {
                override fun schedule(ms: Long, kind: DelayKind) {}
                override fun cancel() {}
            },
            { kind, steps -> lid.log += kind to steps }, {},
            CoreSteps(SleepConditions({ lid.settings }, { BatteryReading(50, false) }, { minute }), lid.guard),
        )

        override fun screenOn() = screen
        override fun pluggedIn() = false

        fun sleep() { screen = false; lid.guard.screenOff(); cycle.screenOff() }
        fun wake() { screen = true; lid.guard.screenOn(); cycle.screenOn() }
    }

    @Test fun aFalseWakeGivesNothingBackAndSendsTheThorBackToSleep() {
        val r = Rig(SleepSettings(enabled = true, wifiOff = true, lidStayAsleep = true))
        r.cycle.start()
        r.lid.guard.start(closed = false, docked = false, awake = true)
        r.sleep()
        r.lid.guard.lidChanged(true)
        r.wake()
        assertEquals(false, r.wifi.on)
        assertEquals(listOf(0L), r.lid.keys)
        r.sleep()
        r.lid.guard.lidChanged(false)
        r.wake()
        assertEquals(true, r.wifi.on)
    }

    @Test fun aSkippedCycleNamesTheFailedCondition() {
        val r = Rig(SleepSettings(enabled = true, wifiOff = true, timeCondition = true, fromMinute = 60, untilMinute = 120))
        r.cycle.start()
        r.sleep()
        assertEquals(true, r.wifi.on)
        assertEquals(LogKind.SLEEP to listOf("Sleep skipped", "Outside 01:00 to 02:00"), r.lid.log.last())
        r.wake()
        r.minute = 90
        r.sleep()
        assertEquals(false, r.wifi.on)
    }

    @Test fun aHeldSeparationRidesThroughSleepAndWakeAndDismiss() {
        val r = Rig(SleepSettings(enabled = true, wifiOff = true, lidCharge = true))
        r.cycle.start()
        r.lid.guard.start(closed = true, docked = false, awake = true)
        r.sleep()
        r.wake() // no lid protection: a real wake, with the lid still closed
        assertEquals(true, r.wifi.on)
        assertEquals("still charging", false, r.lid.separation.on)
        assertTrue(r.cycle.state.pending.isEmpty())
        r.cycle.forgetPendingRestore()
        assertTrue(Item.CHARGING_SEPARATION in r.lid.store.state.changes)

        r.lid.settings = r.lid.settings.copy(enabled = false)
        r.cycle.stop()
        assertEquals("the cycle leaves the lid's entry to the lid", false, r.lid.separation.on)
        r.lid.guard.stop()
        assertEquals(true, r.lid.separation.on)
        assertEquals(CycleState(), r.lid.store.state)
    }

    @Test fun aSeparationThatCouldNotBeGivenBackIsPendingAndRetriedAtTheNextWake() {
        val r = Rig(SleepSettings(enabled = true, lidCharge = true))
        r.cycle.start()
        r.lid.guard.start(closed = true, docked = false, awake = true)
        r.lid.separation.failSets = SleepCycle.RESTORE_TRIES
        r.lid.guard.lidChanged(false)
        assertEquals(false, r.lid.separation.on)
        assertEquals(listOf(Item.CHARGING_SEPARATION), r.cycle.state.pending)

        r.sleep()
        assertEquals("a pending entry rides along", listOf(Item.CHARGING_SEPARATION), r.lid.store.state.changes.keys.toList())
        r.wake()
        assertEquals(true, r.lid.separation.on)
        assertEquals(CycleState(), r.lid.store.state)
        assertTrue("Direct Power Supply back on" in r.lid.log.last().second)
        assertNull(r.lid.store.state.changes[Item.CHARGING_SEPARATION])
    }
}
