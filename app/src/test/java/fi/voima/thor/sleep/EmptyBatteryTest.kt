package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmptyBatteryTest {
    private val store = MemoryStore()
    private var settings = SleepSettings(enabled = true, powerOffAt = 5)
    private var battery = BatteryReading(50, false)
    private var screen = false
    private var falseWake = false
    private var offWorks = true
    private var whileStoppingApps: () -> Unit = {}
    private val offAt = mutableListOf<Int>()
    /** When the next look is planned, or null. */
    private var next: Long? = null
    private val log = mutableListOf<List<String>>()
    private val none = object : DelayTimer {
        override fun schedule(ms: Long, kind: DelayKind) {}
        override fun cancel() {}
    }
    private val looks = object : DelayTimer {
        override fun schedule(ms: Long, kind: DelayKind) {
            assertEquals("only an alarm fires while the Thor sleeps", DelayKind.ALARM, kind)
            next = ms
        }
        override fun cancel() { next = null }
    }

    private object Stuck : Switch {
        override fun read(): Boolean? = null
        override fun set(on: Boolean) = false
    }

    private fun cycle() = SleepCycle(
        { settings },
        object : SleepDevice {
            override fun screenOn() = screen
            override fun pluggedIn() = battery.charging
        },
        SleepSwitches(Stuck, Stuck, Stuck), CycleRecord(store), none, { _, steps -> log += steps }, {},
        object : SleepSteps {
            override fun isFalseWake() = falseWake
            override fun stopApps(record: CycleRecord, log: MutableList<String>) = whileStoppingApps()
        },
        emptyBattery = EmptyBattery({ settings }, { battery }, looks) { offAt += battery.percent!!; offWorks },
    )

    private val minute = 60_000L

    @Test fun looksLessOftenWhileThereIsPlentyLeftAndTurnsOffAtTheLevel() {
        val c = cycle()
        c.start()
        assertEquals(135 * minute, next)
        battery = BatteryReading(8, false)
        c.batteryCheckDue()
        assertEquals("never more often than this", 15 * minute, next)
        assertTrue(offAt.isEmpty())
        battery = BatteryReading(5, false)
        c.batteryCheckDue()
        assertEquals(listOf(5), offAt)
        assertEquals(null, next)
        assertEquals("Battery at 5%, turning the Thor off", log.last().first())
    }

    @Test fun offByDefaultAndNotWhileCharging() {
        settings = SleepSettings(enabled = true)
        battery = BatteryReading(1, false)
        cycle().start()
        assertEquals(null, next)
        assertTrue(offAt.isEmpty())

        store.state = CycleState()
        settings = SleepSettings(enabled = true, powerOffAt = 10)
        battery = BatteryReading(1, true)
        val c = cycle()
        c.start()
        assertEquals(null, next)
        assertTrue(offAt.isEmpty())
        battery = BatteryReading(20, false)
        c.powerDisconnected()
        assertEquals(30 * minute, next)
    }

    @Test fun aWakeEndsItAndAFalseWakeDoesNot() {
        val c = cycle()
        c.start()
        falseWake = true
        screen = true
        c.screenOn()
        assertEquals(135 * minute, next)
        falseWake = false
        c.screenOn()
        assertEquals(null, next)
        battery = BatteryReading(1, false)
        c.batteryCheckDue()
        assertTrue(offAt.isEmpty())
    }

    @Test fun aFalseWakeOnTheWayToSleepStillPlansALook() {
        settings = settings.copy(wifiOff = true)
        whileStoppingApps = { screen = true; falseWake = true }
        val c = cycle()
        c.start()
        assertEquals(null, next)
        c.screenOn()
        screen = false
        c.screenOff()
        assertEquals(135 * minute, next)
    }

    @Test fun unpluggingDuringAFalseWakePlansALook() {
        battery = BatteryReading(20, true)
        val c = cycle()
        c.start()
        assertEquals(null, next)
        falseWake = true
        screen = true
        c.screenOn()
        battery = BatteryReading(20, false)
        c.powerDisconnected()
        screen = false
        c.screenOff()
        assertEquals(45 * minute, next)
    }

    @Test fun falseWakesNeverPutOffALookThatIsPlanned() {
        val c = cycle()
        c.start()
        battery = BatteryReading(40, false)
        falseWake = true
        screen = true
        c.screenOn()
        screen = false
        c.screenOff()
        assertEquals(135 * minute, next)
    }

    @Test fun aRestartInTheNightGoesOnLookingAndAFailedShutdownIsTriedAgain() {
        store.state = CycleState(active = true)
        battery = BatteryReading(3, false)
        offWorks = false
        val c = cycle()
        c.start()
        assertTrue("only at a look, never at once", offAt.isEmpty())
        c.batteryCheckDue()
        assertEquals(listOf(3), offAt)
        assertEquals(15 * minute, next)
        offWorks = true
        c.batteryCheckDue()
        assertEquals(listOf(3, 3), offAt)
        assertEquals(null, next)
    }

    @Test fun puttingItToSleepBelowTheLevelLeavesTimeToPlugItIn() {
        battery = BatteryReading(4, false)
        val c = cycle()
        c.start()
        assertTrue(offAt.isEmpty())
        assertEquals(15 * minute, next)
        battery = BatteryReading(4, true)
        c.batteryCheckDue()
        assertTrue(offAt.isEmpty())
        assertEquals(null, next)
    }

    @Test fun theChargerIsLookedAtOnceMoreRightBeforeTurningOff() {
        var reads = 0
        val e = EmptyBattery({ settings }, { BatteryReading(4, reads++ > 0) }, looks) { offAt += 4; true }
        e.look {}
        assertTrue(offAt.isEmpty())
    }

    @Test fun anUnknownLevelNeverTurnsItOff() {
        battery = BatteryReading(null, false)
        val c = cycle()
        c.start()
        c.batteryCheckDue()
        assertTrue(offAt.isEmpty())
        assertEquals(15 * minute, next)
    }
}
