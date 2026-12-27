package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val H = SleepSession.HOUR_MS
private const val DAY = 24 * H

class MemorySessionStore : SessionStore {
    var open: OpenSession? = null
    var history: List<SleepSession> = emptyList()
    override fun loadOpen() = open
    override fun saveOpen(session: OpenSession?) { open = session }
    override fun loadHistory() = history
    override fun saveHistory(sessions: List<SleepSession>) { history = sessions }
}

private class FakeBattery(var now: BatteryNow = BatteryNow(80, false, 4_000_000, 5_000_000, 5_000_000)) : BatterySource {
    var wall = 100 * DAY
    var elapsed = 1_000_000L
    var uptime = 500_000L
    override fun read() = now
    override fun wall() = wall
    override fun elapsed() = elapsed
    override fun uptime() = uptime

    /** [ms] pass, [awakeMs] of them with the CPU awake. */
    fun pass(ms: Long, awakeMs: Long = 0) { wall += ms; elapsed += ms; uptime += awakeMs }
}

private fun session(
    hours: Double,
    startPercent: Int = 80,
    endPercent: Int = 70,
    charged: Boolean = false,
    precise: Double? = null,
    mah: Double? = null,
    deepMs: Long? = null,
    endedAt: Long = 100 * DAY,
) = SleepSession(
    startedAt = endedAt - (hours * H).toLong(), endedAt = endedAt, startPercent = startPercent, endPercent = endPercent,
    durationMs = (hours * H).toLong(), charged = charged, falseWakes = 0, deepSleepMs = deepMs, drainMah = mah,
    preciseDrainPercent = precise,
)

class CapacityTest {
    @Test fun designReportedTenTimesTooSmallIsScaled() {
        val c = BatteryNow(50, false, fullUah = 5_000_000, designRawUah = 520_000).capacity
        assertTrue(c.designScaled)
        assertEquals(5_200_000L, c.designUah)
        assertEquals(5_000_000L, c.capacityUah)
        assertEquals(CapacitySource.LEARNED_FULL, c.source)
    }

    @Test fun designIsLeftAloneWhenItIsAlreadyRightOrTenTimesWouldBeWrong() {
        // Already in µAh.
        val right = BatteryNow(50, false, fullUah = 5_000_000, designRawUah = 5_200_000).capacity
        assertFalse(right.designScaled)
        assertEquals(5_200_000L, right.designUah)
        // Under 1,000,000 but 10x lands at 2x learned full: not the firmware bug.
        val small = BatteryNow(50, false, fullUah = 500_000, designRawUah = 999_000).capacity
        assertFalse(small.designScaled)
        assertEquals(999_000L, small.designUah)
        // 10x would fit but the raw value is not under 1,000,000.
        val big = BatteryNow(50, false, fullUah = 12_000_000, designRawUah = 1_100_000).capacity
        assertFalse(big.designScaled)
    }

    @Test fun capacityFallsBackFromLearnedFullToDesignToChargePerPercent() {
        assertEquals(CapacitySource.LEARNED_FULL, BatteryNow(50, false, 2_000_000, 6_000_000, 5_000_000).capacity.source)
        val tooBig = BatteryNow(50, false, 2_000_000, 6_300_000, 5_000_000).capacity
        assertEquals(CapacitySource.DESIGN to 5_000_000L, tooBig.source to tooBig.capacityUah)
        val onlyCharge = BatteryNow(50, false, 2_000_000).capacity
        assertEquals(CapacitySource.CHARGE_PER_PERCENT to 4_000_000L, onlyCharge.source to onlyCharge.capacityUah)
        assertEquals(CapacitySource.UNKNOWN, BatteryNow(null, false).capacity.source)
    }

    @Test fun healthIsShownOnlyBetweenFiftyAndOneTwentyFivePercent() {
        assertEquals(90.0, BatteryNow(50, false, fullUah = 4_500_000, designRawUah = 5_000_000).healthPercent!!, 1e-9)
        assertEquals(96.15, BatteryNow(50, false, fullUah = 5_000_000, designRawUah = 520_000).healthPercent!!, 0.01)
        assertNull(BatteryNow(50, false, fullUah = 2_000_000, designRawUah = 5_000_000).healthPercent)
        assertNull(BatteryNow(50, false, fullUah = 6_500_000, designRawUah = 5_000_000).healthPercent)
        assertNull(BatteryNow(50, false, fullUah = 4_500_000).healthPercent)
    }

    @Test fun precisePercentIsCappedAtOneHundredAndHiddenPastOneHundredFive() {
        assertEquals(42.0, BatteryNow(42, false, 2_100_000, 5_000_000).precisePercent!!, 1e-9)
        assertEquals(100.0, BatteryNow(100, false, 5_200_000, 5_000_000).precisePercent!!, 1e-9)
        assertNull(BatteryNow(100, false, 5_300_000, 5_000_000).precisePercent)
        assertNull(BatteryNow(42, false, 0, 5_000_000).precisePercent)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SessionMathTest {
    private val open = OpenSession(
        startedAt = 0, startPercent = 80, startChargeUah = 4_000_000, capacityUah = 5_000_000,
        startElapsed = 1_000, startUptime = 1_000, charged = false,
    )

    @Test fun finishedSessionHasDrainDeepSleepAndPreciseDrain() {
        val s = BatteryMath.finish(open, BatteryNow(78, false, 3_900_000), wall = 4 * H, elapsed = 1_000 + 4 * H, uptime = 1_000 + H)!!
        assertEquals(4 * H, s.durationMs)
        assertEquals(3 * H, s.deepSleepMs)
        assertEquals(100.0, s.drainMah!!, 1e-9)
        assertEquals(2.0, s.preciseDrainPercent!!, 1e-9)
        assertEquals(0.5, s.drainPerHour!!, 1e-9)
        assertEquals(75.0, s.deepSleepPercent!!, 1e-9)
        assertTrue(s.counts)
    }

    @Test fun deepSleepIsClampedToTheSession() {
        // Uptime ran ahead of elapsed (clock oddity): deep sleep is 0, not negative.
        val s = BatteryMath.finish(open, BatteryNow(78, false), wall = H, elapsed = 1_000 + H, uptime = 1_000 + 2 * H)!!
        assertEquals(0L, s.deepSleepMs)
    }

    @Test fun aRebootInBetweenLeavesOnlyWallTime() {
        val s = BatteryMath.finish(open, BatteryNow(70, false), wall = 5 * H, elapsed = 10, uptime = 10)!!
        assertEquals(5 * H, s.durationMs)
        assertNull(s.deepSleepMs)
    }

    @Test fun chargingDropsTheMeasuredDrains() {
        val atEnd = BatteryMath.finish(open, BatteryNow(90, true, 4_500_000), 4 * H, 1_000 + 4 * H, 1_000)!!
        assertTrue(atEnd.charged)
        assertNull(atEnd.drainMah)
        assertNull(atEnd.preciseDrainPercent)
        assertFalse(atEnd.counts)
        assertEquals("It charged during this sleep, so it does not count towards the averages.", atEnd.notCountedReason)
        assertTrue(BatteryMath.finish(open.copy(charged = true), BatteryNow(78, false, 3_900_000), 4 * H, 1_000 + 4 * H, 1_000)!!.charged)
    }

    @Test fun aRisingChargeKeepsNoMahAndAnOutOfRangePreciseDrainIsDropped() {
        val rose = BatteryMath.finish(open, BatteryNow(80, false, 4_100_000), 4 * H, 1_000 + 4 * H, 1_000)!!
        assertNull(rose.drainMah)
        assertNull(rose.preciseDrainPercent)
        val tinyCapacity = BatteryMath.finish(open.copy(capacityUah = 1_000), BatteryNow(70, false, 3_000_000), 4 * H, 1_000 + 4 * H, 1_000)!!
        assertNull(tinyCapacity.preciseDrainPercent)
        assertEquals(1_000.0, tinyCapacity.drainMah!!, 1e-9)
    }

    @Test fun unreadableEndPercentSavesNothing() {
        assertNull(BatteryMath.finish(open, BatteryNow(null, false), H, 1_000 + H, 1_000))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AveragesTest {
    private val now = BatteryNow(60, false, 3_000_000, 5_000_000)

    @Test fun onlyUnchargedSessionsOfThreeHoursOrMoreCount() {
        val short = session(2.9)
        val charged = session(5.0, charged = true)
        assertNull(BatteryMath.averages(listOf(short, charged), now))
        assertEquals("Shorter than 3 hours, so it does not count towards the averages.", short.notCountedReason)
        assertEquals(1, BatteryMath.averages(listOf(short, charged, session(3.0)), now)!!.sessions)
    }

    @Test fun averageIsTotalDrainOverTotalHoursUsingPreciseDrainWhenPresent() {
        // 4 h: whole-percent drop 10 but precise 8; 6 h: whole-percent drop 6 only. (8 + 6) / 10 h.
        val a = BatteryMath.averages(listOf(session(4.0, 80, 70, precise = 8.0), session(6.0, 70, 64)), now)!!
        assertEquals(1.4, a.drainPerHour, 1e-9)
        assertEquals(1.0, a.bestPerHour, 1e-9)
        assertEquals(2.0, a.worstPerHour, 1e-9)
        assertEquals(10 * H, a.measuredMs)
    }

    @Test fun mahAndDeepSleepAverageOnlyOverSessionsThatHaveThem() {
        val a = BatteryMath.averages(
            listOf(session(4.0, mah = 200.0, deepMs = 4 * H), session(6.0, mah = null, deepMs = 3 * H), session(10.0)),
            now,
        )!!
        assertEquals(50.0, a.mahPerHour!!, 1e-9)
        // Weighted by duration: (4 + 3) h deep of (4 + 6) h.
        assertEquals(70.0, a.deepSleepPercent!!, 1e-9)
        assertNull(BatteryMath.averages(listOf(session(4.0)), now)!!.mahPerHour)
    }

    @Test fun standbyIsFromTheCurrentPercentAndFromFull() {
        val a = BatteryMath.averages(listOf(session(5.0, 80, 70)), now)!!
        assertEquals(2.0, a.drainPerHour, 1e-9)
        // Precise current percent (3,000,000 of 5,000,000) is 60.
        assertEquals(30.0, a.hoursFromNow!!, 1e-9)
        assertEquals(50.0, a.hoursFromFull!!, 1e-9)
        val flat = BatteryMath.averages(listOf(session(5.0, 70, 70)), now)!!
        assertNull(flat.hoursFromNow)
        assertNull(flat.hoursFromFull)
    }

    @Test fun pageShowsTheNewestSessionWhetherItCountsOrNot() {
        val old = session(5.0, endedAt = 99 * DAY)
        val newest = session(1.0, endedAt = 100 * DAY)
        val v = BatteryMath.view(listOf(old, newest), now)
        assertEquals(newest, v.last)
        assertEquals(1, v.averages!!.sessions)
        assertEquals(3_000L to 5_000L, v.chargeMah to v.capacityMah)
    }

    @Test fun pageShowsAtMostOneHundredPercentHealth() {
        val reading = BatteryNow(60, false, 3_000_000, fullUah = 6_354_000, designRawUah = 5_938_000)
        assertEquals(107.0, reading.healthPercent!!, 0.01)
        assertEquals(100.0, BatteryMath.view(emptyList(), reading).healthPercent!!, 0.0)
        assertEquals(90.0, BatteryMath.view(emptyList(), reading.copy(fullUah = 4_500_000, designRawUah = 5_000_000)).healthPercent!!, 1e-9)
    }

    @Test fun keepsSevenDaysAndAtMostOneHundredNewestFirst() {
        val now = 100 * DAY
        val fresh = (0 until 120).map { session(1.0, endedAt = now - it * 60_000L) }
        val kept = BatteryMath.keep(fresh.shuffled() + session(4.0, endedAt = now - 8 * DAY), now)
        assertEquals(100, kept.size)
        assertEquals(now, kept.first().endedAt)
        assertTrue(kept.zipWithNext().all { (a, b) -> a.endedAt >= b.endedAt })
        assertEquals(listOf(session(4.0, endedAt = now - 6 * DAY)), BatteryMath.keep(listOf(session(4.0, endedAt = now - 6 * DAY), session(4.0, endedAt = now - 8 * DAY)), now))
    }
}

class BatterySessionsTest {
    @Test fun sessionRunsFromScreenOffToRealWake() {
        val store = MemorySessionStore()
        val battery = FakeBattery()
        val s = BatterySessions(store, battery)
        s.screenOff()
        battery.pass(4 * H, awakeMs = H)
        battery.now = BatteryNow(76, false, 3_800_000, 5_000_000, 5_000_000)
        s.realWake()
        val saved = store.history.single()
        assertEquals(80 to 76, saved.startPercent to saved.endPercent)
        assertEquals(4 * H, saved.durationMs)
        assertEquals(3 * H, saved.deepSleepMs)
        assertEquals(200.0, saved.drainMah!!, 1e-9)
        assertEquals(4.0, saved.preciseDrainPercent!!, 1e-9)
        assertNull(store.open)
    }

    @Test fun aSessionSurvivesARestart() {
        val store = MemorySessionStore()
        val battery = FakeBattery()
        BatterySessions(store, battery).screenOff()
        battery.pass(2 * H)
        // A new process over the same store: the next screen-off (after a false wake) doesn't restart it.
        val again = BatterySessions(store, battery)
        again.screenOff()
        battery.pass(2 * H)
        again.realWake()
        assertEquals(4 * H, store.history.single().durationMs)
    }

    @Test fun falseWakesAreCountedOncePerScreenOn() {
        val store = MemorySessionStore()
        val s = BatterySessions(store, FakeBattery())
        s.screenOff()
        // The lid thread and the cycle (or a long step) both see the same screen-on.
        assertTrue(s.falseWake())
        assertFalse(s.falseWake())
        assertFalse(s.falseWake())
        s.screenOff()
        assertTrue(s.falseWake())
        assertEquals(2, store.open!!.falseWakes)
        s.realWake()
        assertEquals(2, store.history.single().falseWakes)
    }

    @Test fun powerConnectedDuringSleepMarksItCharged() {
        val store = MemorySessionStore()
        val battery = FakeBattery()
        val s = BatterySessions(store, battery)
        s.screenOff()
        s.powerConnected()
        battery.pass(5 * H)
        s.realWake()
        assertTrue(store.history.single().charged)
        assertFalse(store.history.single().counts)
    }

    @Test fun unpluggingDuringSleepStartsAMeasuredSession() {
        val store = MemorySessionStore()
        val battery = FakeBattery(BatteryNow(90, true, 4_500_000, 5_000_000, 5_000_000))
        val s = BatterySessions(store, battery)
        s.screenOff()
        battery.pass(H)
        battery.now = BatteryNow(100, false, 5_000_000, 5_000_000, 5_000_000)
        s.powerDisconnected()
        battery.pass(6 * H)
        battery.now = BatteryNow(98, false, 4_900_000, 5_000_000, 5_000_000)
        s.realWake()
        val saved = store.history.single()
        assertTrue(saved.counts)
        assertEquals(6 * H, saved.durationMs)
        assertEquals(100.0, saved.drainMah!!, 1e-9)
    }

    @Test fun pluggingInAfterThreeHoursKeepsThatPart() {
        val store = MemorySessionStore()
        val battery = FakeBattery()
        val s = BatterySessions(store, battery)
        s.screenOff()
        battery.pass(4 * H)
        battery.now = BatteryNow(76, true, 3_800_000, 5_000_000, 5_000_000)
        s.powerConnected()
        battery.pass(H)
        s.realWake()
        assertEquals(listOf(true, false), store.history.map { it.charged })
        val kept = store.history.last()
        assertTrue(kept.counts)
        assertEquals(4 * H to 200.0, kept.durationMs to kept.drainMah!!)
    }

    @Test fun chargingAtStartMarksItCharged() {
        val store = MemorySessionStore()
        val s = BatterySessions(store, FakeBattery(BatteryNow(80, true)))
        s.screenOff()
        assertTrue(store.open!!.charged)
    }

    @Test fun clearRemovesSessionsOnlyAndAbandonDropsTheOpenOne() {
        val store = MemorySessionStore()
        val battery = FakeBattery()
        val s = BatterySessions(store, battery)
        s.screenOff(); battery.pass(H); s.realWake()
        s.screenOff()
        s.clear()
        assertTrue(store.history.isEmpty())
        assertNotNull(store.open)
        s.abandon()
        assertNull(store.open)
    }
}
