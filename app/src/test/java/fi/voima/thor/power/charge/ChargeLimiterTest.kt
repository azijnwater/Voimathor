package fi.voima.thor.power.charge

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChargeLimiterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val queue = ArrayDeque<() -> Unit>()
    private val writes = mutableListOf<Boolean>()
    private var directPower = false
    private var lidHolds = false
    private var writesFail = false
    /** Only Direct Power Supply can't be written. */
    private var switchFails = false
    /** Happens once, while the setting is being written. */
    private var duringWrite: (() -> Unit)? = null
    private var stickyBattery: Intent? = null
    private var vendor80 = false
    private var boxWrites = 0
    private var screenOn = true
    private var nowMs = 0L
    private var awakeUntilMs = 0L
    /** What the panel's helper gives back after an uninstall. */
    private val owed = mutableMapOf<String, String>()
    private var words = 0
    private var powerLevel = 0

    @Before fun resetPrefs() {
        context.getSharedPreferences(ChargeLimiter.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        queue.clear()
        writes.clear()
        directPower = false
        lidHolds = false
        writesFail = false
        switchFails = false
        stickyBattery = null
        vendor80 = false
        boxWrites = 0
        screenOn = true
        nowMs = 0L
        awakeUntilMs = 0L
        owed.clear()
        words = 0
        powerLevel = 0
    }

    private fun newLimiter(): ChargeLimiter = ChargeLimiter(
        app = context,
        enqueueWrite = { queue.addLast(it) },
        writeSeparation = { on ->
            duringWrite?.also { duringWrite = null }?.invoke()
            if (!writesFail && !switchFails) directPower = on
            writes += on
        },
        showCap = {},
        readVendor80 = { vendor80 },
        writeVendor80 = {
            vendor80 = it
            boxWrites++
        },
        readDirectPower = { directPower },
        isSeparationOn = { directPower },
        readBatterySticky = { stickyBattery },
        lidHoldsOff = { lidHolds },
        screenOn = { screenOn },
        stayAwake = { awakeUntilMs = nowMs + it },
        stayAwakeToLook = {},
        later = { _, _ -> },
        interrupted = { false },
        clockMs = { nowMs },
        replacedPowerLevel = { powerLevel },
        tellHelper = { prop, value ->
            words++
            if (!writesFail) owed[prop] = value
            !writesFail
        },
        supported = true,
    )

    private fun batteryIntent(level: Int, plugged: Boolean, status: Int? = null): Intent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
        status?.let { putExtra(BatteryManager.EXTRA_STATUS, it) }
        putExtra(BatteryManager.EXTRA_SCALE, 100)
        putExtra(BatteryManager.EXTRA_LEVEL, level)
        putExtra(BatteryManager.EXTRA_PLUGGED, if (plugged) BatteryManager.BATTERY_PLUGGED_AC else 0)
    }.also { stickyBattery = it }

    private fun drainWrites() {
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
    }

    /**
     * The battery gains a percent every 2 minutes with the screen off. A reading comes only while the processor is awake,
     * as on a Thor that sleeps. The level where charging stopped, or 100.
     */
    private fun chargedAsleepTo(limiter: ChargeLimiter, from: Int): Int {
        limiter.onBattery(batteryIntent(level = from, plugged = true))
        screenOn = false
        var level = from
        while (level < 100 && !directPower) {
            nowMs += 120_000L
            level++
            if (nowMs <= awakeUntilMs) {
                limiter.onBattery(batteryIntent(level, plugged = true))
                drainWrites()
            }
        }
        return level
    }

    @Test fun everyLimitHoldsAsleep() {
        for (cap in ChargeCap.entries - ChargeCap.OFF) {
            resetPrefs()
            val limiter = newLimiter()
            limiter.setCap(cap)
            drainWrites()
            assertEquals(cap.percent, chargedAsleepTo(limiter, from = 60))
        }
    }

    @Test fun aLimitHoldsAsleepAfterARestart() {
        newLimiter().setCap(ChargeCap.P85)
        drainWrites()
        val restarted = newLimiter()
        batteryIntent(level = 60, plugged = true)
        restarted.start()
        drainWrites()
        assertEquals(85, chargedAsleepTo(restarted, from = 60))
    }

    @Test fun chargingAgainBelowTheLimitStopsAtItAsleepToo() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        screenOn = false
        nowMs += 3_600_000L
        limiter.onBattery(batteryIntent(level = 75, plugged = true))
        drainWrites()
        assertFalse(directPower)
        assertEquals(80, chargedAsleepTo(limiter, from = 75))
    }

    @Test fun nothingKeepsTheThorAwakeWithoutAChargerALimitOrCharging() {
        val limiter = newLimiter()
        limiter.onBattery(batteryIntent(level = 60, plugged = true))
        assertEquals("no limit", 0L, awakeUntilMs)
        limiter.setCap(ChargeCap.P80)
        assertTrue(awakeUntilMs > nowMs + ChargeLimiter.SETTLE_MS)
        limiter.onBattery(batteryIntent(level = 60, plugged = false))
        assertEquals("unplugged", nowMs + ChargeLimiter.SETTLE_MS, awakeUntilMs)
        nowMs = awakeUntilMs
        limiter.onBattery(batteryIntent(level = 59, plugged = false))
        assertEquals("on battery", nowMs, awakeUntilMs)
        limiter.onBattery(batteryIntent(level = 59, plugged = true, status = BatteryManager.BATTERY_STATUS_DISCHARGING))
        assertEquals("a charger that gives nothing", nowMs, awakeUntilMs)

        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertTrue("until Direct Power Supply is on", awakeUntilMs > nowMs + ChargeLimiter.SETTLE_MS)
        drainWrites()
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals("the limit is reached", nowMs + ChargeLimiter.SETTLE_MS, awakeUntilMs)

        limiter.onBattery(batteryIntent(level = 75, plugged = true))
        assertTrue(awakeUntilMs > nowMs + ChargeLimiter.SETTLE_MS)
        limiter.setCap(ChargeCap.OFF)
        assertEquals("the limit is off", nowMs + ChargeLimiter.SETTLE_MS, awakeUntilMs)
    }

    @Test fun directPowerThatGoesOffAsleepComesBack() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        screenOn = false
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        directPower = false
        limiter.onBattery(batteryIntent(level = 81, plugged = true))
        drainWrites()
        assertTrue(directPower)
        limiter.onBattery(batteryIntent(level = 81, plugged = false))
        drainWrites()
        assertFalse("the limit still owes the release", directPower)
    }

    @Test fun directPowerTurnedOffByHandStaysOffAsleep() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        screenOn = false
        limiter.onBattery(batteryIntent(level = 81, plugged = true))
        drainWrites()
        assertFalse(directPower)
        assertEquals("nothing left to wait for", nowMs + ChargeLimiter.SETTLE_MS, awakeUntilMs)
    }

    /** Woken at the limit, turned off in the app and asleep again before the battery reported anything. */
    @Test fun directPowerTurnedOffByHandRightAfterWakingStaysOffAsleep() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        screenOn = false
        repeat(2) {
            limiter.onBattery(batteryIntent(level = 80, plugged = true))
            drainWrites()
        }
        screenOn = true
        directPower = false
        limiter.onSetByHand()
        screenOn = false
        limiter.onBattery(batteryIntent(level = 81, plugged = true))
        drainWrites()
        assertFalse("the player turned it off", directPower)
    }

    /** On by hand before the limit counted, so the limit never turned it on itself. */
    @Test fun turnedOffByHandAtTheLimitItStaysOffUntilTheBatteryIsLower() {
        val limiter = newLimiter()
        directPower = true
        batteryIntent(level = 85, plugged = true)
        limiter.setCap(ChargeCap.P80)
        directPower = false
        for (level in listOf(85, 86, 79, 76)) {
            limiter.onBattery(batteryIntent(level, plugged = true))
            drainWrites()
            assertFalse("at $level %", directPower)
        }
        limiter.onBattery(batteryIntent(level = 75, plugged = true))
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue("the limit counts again", directPower)
    }

    private fun reading(limiter: ChargeLimiter, level: Int, plugged: Boolean = true) {
        limiter.onBattery(batteryIntent(level, plugged))
        drainWrites()
    }

    /** At 85 % with a limit of 80 %, on by hand or by the limit, and then turned off. */
    private fun turnedOffAtTheLimit(byHandBefore: Boolean = true): ChargeLimiter {
        directPower = byHandBefore
        batteryIntent(level = 85, plugged = true)
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        reading(limiter, 85)
        assertTrue(directPower)
        directPower = false
        reading(limiter, 85)
        assertFalse(directPower)
        return limiter
    }

    @Test fun anotherLimitForgetsThePress() {
        for (byHandBefore in listOf(true, false)) for (next in listOf(ChargeCap.P70, ChargeCap.P85, ChargeCap.P90)) {
            resetPrefs()
            val limiter = turnedOffAtTheLimit(byHandBefore)
            limiter.setCap(next)
            drainWrites()
            for (level in 85..next.percent!!) reading(limiter, level)
            assertTrue("on by hand $byHandBefore, then $next", directPower)
        }
    }

    @Test fun anotherLimitForgetsAPressNobodyHasNoticedYet() {
        directPower = true
        batteryIntent(level = 85, plugged = true)
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        directPower = false
        limiter.setCap(ChargeCap.P70)
        drainWrites()
        assertTrue(directPower)
    }

    @Test fun offAndOnAgainByHandItStaysOnAfterUnplugging() {
        for (seen in listOf(true, false)) {
            resetPrefs()
            val limiter = turnedOffAtTheLimit()
            directPower = true
            if (seen) reading(limiter, 85)
            reading(limiter, 85, plugged = false)
            assertTrue("the player turned it on, read in between $seen", directPower)
        }
    }

    @Test fun offAndOnAgainByHandThenPausedByTheLidTheLimitStillHolds() {
        for (seen in listOf(true, false)) for (restart in listOf(true, false)) {
            resetPrefs()
            var limiter = turnedOffAtTheLimit()
            directPower = true
            if (seen) reading(limiter, 85)
            lidHolds = true
            directPower = false
            screenOn = false
            if (restart) limiter = newLimiter().also { it.start() }
            reading(limiter, 85)
            assertTrue("read in between $seen, restart $restart", directPower)
        }
    }

    /** The Thor is off while the charger goes out and in, so no reading tells of it. */
    @Test fun unpluggedWhileTheThorWasOffTheLimitHoldsAsleep() {
        turnedOffAtTheLimit()
        batteryIntent(level = 85, plugged = false)
        batteryIntent(level = 85, plugged = true)
        val restarted = newLimiter()
        restarted.start()
        drainWrites()
        assertEquals(85, chargedAsleepTo(restarted, from = 85))
    }

    @Test fun aRestartEndsAPressWhoeverHadTurnedItOn() {
        for (byHandBefore in listOf(true, false)) {
            resetPrefs()
            turnedOffAtTheLimit(byHandBefore)
            val restarted = newLimiter()
            restarted.start()
            drainWrites()
            assertTrue("on by hand before $byHandBefore", directPower)
        }
    }

    /** The tile is pressed, and the screen is off before the press is written. */
    @Test fun aPressWrittenWithTheScreenOffCounts() {
        directPower = true
        batteryIntent(level = 85, plugged = true)
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        screenOn = false
        directPower = false
        limiter.onSetByHand()
        for (level in 85..87) reading(limiter, level)
        assertFalse(directPower)
        limiter.setCap(ChargeCap.P70)
        drainWrites()
        assertTrue("until another limit is chosen", directPower)
    }

    @Test fun aPressBelowTheLimitWrittenWithTheScreenOffDoesNotLiftIt() {
        directPower = true
        batteryIntent(level = 79, plugged = true)
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        screenOn = false
        directPower = false
        limiter.onSetByHand()
        reading(limiter, 80)
        assertTrue(directPower)
    }

    @Test fun turnedOffByHandBelowTheLimitTheLimitStillHolds() {
        val limiter = newLimiter()
        directPower = true
        batteryIntent(level = 78, plugged = true)
        limiter.setCap(ChargeCap.P80)
        directPower = false
        for (level in 78..80) limiter.onBattery(batteryIntent(level, plugged = true))
        drainWrites()
        assertTrue(directPower)
    }

    @Test fun whatTheLimitReleasesIsNoPressOfThePlayer() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        limiter.setCap(ChargeCap.OFF)
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue("limit off and on again", directPower)
    }

    @Test fun directPowerThatIsOffAfterARestartComesBack() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        directPower = false
        newLimiter().start()
        drainWrites()
        assertTrue(directPower)
    }

    @Test fun turningDirectPowerOnIsTriedAgainAfterItFailed() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        writesFail = true
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        writesFail = false
        limiter.onBattery(batteryIntent(level = 81, plugged = true))
        drainWrites()
        assertTrue(directPower)
    }

    @Test fun theThorStaysAwakeUntilDirectPowerIsReallyOn() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        screenOn = false
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        writesFail = true
        drainWrites()
        writesFail = false
        nowMs += 120_000L
        assertTrue("awake for the next reading", nowMs <= awakeUntilMs)
        limiter.onBattery(batteryIntent(level = 81, plugged = true))
        drainWrites()
        assertTrue(directPower)
        limiter.onBattery(batteryIntent(level = 81, plugged = true))
        assertEquals(nowMs + ChargeLimiter.SETTLE_MS, awakeUntilMs)
    }

    @Test fun afterAFailedWriteDirectPowerSwitchedByHandKeepsNothingAwake() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        writesFail = true
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        directPower = true
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(nowMs + ChargeLimiter.SETTLE_MS, awakeUntilMs)
    }

    @Test fun theBoxInQuickSettingsIsOnExactlyAt80Percent() {
        val limiter = newLimiter()
        for (cap in listOf(ChargeCap.P80, ChargeCap.P85, ChargeCap.P80, ChargeCap.P70, ChargeCap.P80, ChargeCap.OFF)) {
            limiter.setCap(cap)
            drainWrites()
            limiter.onVendor80Changed()
            assertEquals(cap == ChargeCap.P80, vendor80)
            assertEquals(cap, limiter.cap.value)
        }
    }

    @Test fun theBoxInQuickSettingsChangesTheLimit() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P70)
        drainWrites()
        vendor80 = true
        limiter.onVendor80Changed()
        assertEquals(ChargeCap.P80, limiter.cap.value)
        drainWrites()
        assertTrue(vendor80)

        vendor80 = false
        limiter.onVendor80Changed()
        assertEquals(ChargeCap.OFF, limiter.cap.value)
    }

    /** The notice about the first press arrives after the second one. */
    @Test fun offAndOnInQuickSuccessionStaysOn() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        limiter.setCap(ChargeCap.P80)
        limiter.onVendor80Changed()
        drainWrites()
        assertEquals(ChargeCap.P80, limiter.cap.value)
        assertTrue(vendor80)
    }

    @Test fun aBoxThatGoesOffByItselfDoesNotEndTheLimit() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        vendor80 = false
        limiter.onVendor80Changed()
        assertEquals("right after Direct Power Supply went on", ChargeCap.P80, limiter.cap.value)
        nowMs += 60_000L
        screenOn = false
        limiter.onVendor80Changed()
        assertEquals("asleep", ChargeCap.P80, limiter.cap.value)
    }

    /** At 80 %, on Direct Power Supply for a second, with the box ticked. */
    private fun justReached80(): ChargeLimiter = newLimiter().also {
        it.setCap(ChargeCap.P80)
        it.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        nowMs += 1_000L
        boxWrites = 0
    }

    private fun boxGoesOff(limiter: ChargeLimiter) {
        vendor80 = false
        limiter.onVendor80Changed()
    }

    private fun readingAfter(ms: Long, limiter: ChargeLimiter) {
        nowMs += ms
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
    }

    @Test fun aBoxUntickedRightAfterASwitchIsTickedAgain() {
        val limiter = justReached80()
        boxGoesOff(limiter)
        readingAfter(1_000L, limiter)
        assertEquals("it may still be going off by itself", 0, boxWrites)
        readingAfter(60_000L, limiter)
        assertTrue(vendor80)

        nowMs += 60_000L
        boxGoesOff(limiter)
        assertEquals("unticked by the player", ChargeCap.OFF, limiter.cap.value)
    }

    @Test fun aBoxThatWentOffAsleepIsTickedAgainAwake() {
        val limiter = justReached80()
        nowMs += 60_000L
        screenOn = false
        boxGoesOff(limiter)
        readingAfter(60_000L, limiter)
        assertEquals("asleep", 0, boxWrites)
        screenOn = true
        readingAfter(60_000L, limiter)
        assertTrue(vendor80)
        assertEquals(ChargeCap.P80, limiter.cap.value)
    }

    @Test fun aBoxThatGoesOffAgainRightAwayDoesNotEndTheLimitAndIsTickedOncePerChange() {
        val limiter = justReached80()
        boxGoesOff(limiter)
        readingAfter(60_000L, limiter)
        boxGoesOff(limiter)
        assertEquals(ChargeCap.P80, limiter.cap.value)
        assertEquals(1, boxWrites)
        repeat(3) { readingAfter(60_000L, limiter) }
        assertTrue(vendor80)
        assertEquals(2, boxWrites)
    }

    @Test fun aLimitChosenWhileTheBoxIsOffCounts() {
        val limiter = justReached80()
        boxGoesOff(limiter)
        limiter.setCap(ChargeCap.P85)
        drainWrites()
        readingAfter(60_000L, limiter)
        assertFalse(vendor80)
        assertEquals(ChargeCap.P85, limiter.cap.value)
    }

    @Test fun afterARestartTheLimitAndTheBoxAgree() {
        vendor80 = true
        val limiter = newLimiter()
        limiter.start()
        drainWrites()
        assertEquals("turned on in Quick Settings before", ChargeCap.P80, limiter.cap.value)

        vendor80 = false
        newLimiter().start()
        drainWrites()
        assertTrue("set in Voimathor before", vendor80)
    }

    @Test fun queuedEngageStillRunsWhenCapLowersFromP80ToP70At80Percent() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(1, queue.size)

        // Lowering cap to P70 while plugged at 80% keeps engaged=true; the queued ENGAGE must still run.
        limiter.setCap(ChargeCap.P70)
        drainWrites()
        assertTrue("Direct Power Supply must engage when cap is lowered and limit still applies", directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun queuedEngageIsSkippedWhenCapRaisesAboveResumeThreshold() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(1, queue.size)

        // Raising cap to P90 at 80% puts 80 <= 90-5, clearing engaged before the writer runs.
        limiter.setCap(ChargeCap.P90)
        drainWrites()
        assertFalse("Queued ENGAGE must be skipped once raising the cap disengages the limiter", directPower)
        assertEquals(emptyList<Boolean>(), writes)
    }

    @Test fun aHigherLimitChargesOnAtOnceAndStopsAgainAtTheNewOne() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 82, plugged = true))
        drainWrites()
        assertTrue(directPower)

        limiter.setCap(ChargeCap.P85)
        drainWrites()
        assertFalse("82 % is below the new limit", directPower)
        limiter.onBattery(batteryIntent(level = 84, plugged = true))
        drainWrites()
        assertFalse(directPower)
        limiter.onBattery(batteryIntent(level = 85, plugged = true))
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true, false, true), writes)
    }

    @Test fun aHigherLimitThatIsAlreadyReachedKeepsDirectPowerOn() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P70)
        limiter.onBattery(batteryIntent(level = 82, plugged = true))
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun directPowerTurnedOnByHandSurvivesTheLid() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        // Off by hand, unplugged, plugged in below the limit and on by hand.
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        limiter.onBattery(batteryIntent(level = 60, plugged = true))
        directPower = true

        lidHolds = true
        directPower = false
        limiter.onBattery(batteryIntent(level = 61, plugged = true))
        lidHolds = false
        directPower = true
        limiter.onLidSeparationRestored()
        drainWrites()
        assertTrue("the player turned it on", directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun whatTheLimitTurnedOnIsReleasedWhenTheLidGivesItBackAfterUnplugging() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        lidHolds = true
        directPower = false
        limiter.onBattery(batteryIntent(level = 81, plugged = false))
        lidHolds = false
        directPower = true
        limiter.onLidSeparationRestored()
        drainWrites()
        assertFalse(directPower)
        assertEquals(listOf(true, false), writes)
    }

    /** At the limit, then closed and unplugged: the lid is to give back what the limit turned on. */
    private fun closedAndUnplugged(limiter: ChargeLimiter = newLimiter()): ChargeLimiter {
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        lidHolds = true
        directPower = false
        limiter.onBattery(batteryIntent(level = 81, plugged = false))
        drainWrites()
        return limiter
    }

    private fun lidGivesItBack(limiter: ChargeLimiter) {
        lidHolds = false
        directPower = true
        limiter.onLidSeparationRestored()
    }

    @Test fun aRestartBeforeTheLidOpensStillReleasesWhatTheLimitTurnedOn() {
        closedAndUnplugged()

        val restarted = newLimiter()
        lidGivesItBack(restarted)
        drainWrites()
        assertFalse(directPower)
        restarted.onBattery(batteryIntent(level = 5, plugged = true))
        drainWrites()
        assertFalse("an empty battery has to charge", directPower)
    }

    @Test fun aRestartWithTheLidStillClosedKeepsTheNote() {
        closedAndUnplugged()

        val restarted = newLimiter()
        restarted.start()
        restarted.onBattery(batteryIntent(level = 5, plugged = true))
        restarted.setCap(ChargeCap.P90)
        drainWrites()
        assertEquals("the lid holds it off", listOf(true), writes)
        val again = newLimiter()
        lidGivesItBack(again)
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun aRestartAfterTurningTheLimitOffWhileClosedStillReleases() {
        closedAndUnplugged().setCap(ChargeCap.OFF)

        val restarted = newLimiter()
        restarted.start()
        lidGivesItBack(restarted)
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun turningTheLimitOffWhileClosedOnTheChargerSurvivesARestart() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        lidHolds = true
        directPower = false
        limiter.setCap(ChargeCap.OFF)
        drainWrites()

        lidGivesItBack(newLimiter())
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun aRestartRightAfterTheLidGaveItBackReleasesAtTheStart() {
        closedAndUnplugged()
        lidHolds = false
        directPower = true

        newLimiter().start()
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun aRestartRightAfterTheLidGaveItBackReleasesWithTheLimitOffToo() {
        closedAndUnplugged().setCap(ChargeCap.OFF)
        lidHolds = false
        directPower = true

        newLimiter().start()
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun aRestartBeforeTheReleaseIsWrittenStillReleases() {
        lidGivesItBack(closedAndUnplugged())
        queue.clear()

        newLimiter().start()
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun aReleaseThatFailsIsTriedAgain() {
        val limiter = closedAndUnplugged()
        writesFail = true
        lidGivesItBack(limiter)
        drainWrites()
        assertTrue(directPower)

        writesFail = false
        nowMs += ChargeLimiter.RETRY_MS
        limiter.onBattery(batteryIntent(level = 20, plugged = true))
        drainWrites()
        assertFalse(directPower)
    }

    private fun holdingAt80(): ChargeLimiter = newLimiter().also {
        it.setCap(ChargeCap.P80)
        reading(it, 80)
        assertTrue(directPower)
    }

    /** Every way the limit lets go of Direct Power Supply. */
    private val lettingGo = mapOf<String, (ChargeLimiter) -> Unit>(
        "unplugged" to { reading(it, 80, plugged = false) },
        "5 % below" to { reading(it, 75) },
        "a higher limit" to { it.setCap(ChargeCap.P90) },
        "the limit off" to { it.setCap(ChargeCap.OFF) },
    )

    /** Root is gone when the limit lets go. */
    private fun failsToLetGo(letGo: (ChargeLimiter) -> Unit): ChargeLimiter = holdingAt80().also {
        writesFail = true
        letGo(it)
        drainWrites()
        assertTrue("the write failed", directPower)
        writes.clear()
    }

    @Test fun aReleaseThatFailedIsMadeUpForHoweverTheLimitLetGo() {
        for ((how, letGo) in lettingGo) for (restart in listOf(false, true)) {
            resetPrefs()
            var limiter = failsToLetGo(letGo)
            writesFail = false
            if (restart) {
                limiter = newLimiter()
                limiter.start()
            } else {
                // The screen goes off or on, or a charger goes in, which it learns with the limit off too.
                limiter.holdWithTheScreenOff()
            }
            drainWrites()
            assertFalse("$how, restart $restart", directPower)
            repeat(3) { limiter.holdWithTheScreenOff() }
            drainWrites()
            assertEquals("once", listOf(false), writes)
            assertEquals("", owedLevel)

            directPower = true
            reading(limiter, 60, plugged = false)
            limiter.holdWithTheScreenOff()
            newLimiter().start()
            drainWrites()
            assertTrue("$how, restart $restart: the player turned it on", directPower)
        }
    }

    @Test fun aReleaseThatFailedIsMadeUpForByAReading() {
        for (how in lettingGo.keys - "the limit off") {
            resetPrefs()
            val limiter = failsToLetGo(lettingGo.getValue(how))
            writesFail = false
            nowMs += ChargeLimiter.RETRY_MS
            reading(limiter, 74)
            assertFalse(how, directPower)
        }
    }

    @Test fun whileRootIsGoneARetryComesOnceAMinuteAndKeepsNothingAwake() {
        val limiter = failsToLetGo(lettingGo.getValue("5 % below"))
        screenOn = false
        nowMs = awakeUntilMs
        repeat(100) {
            reading(limiter, 74)
            nowMs += 6_000L
        }
        assertTrue("${writes.size} in 10 minutes", writes.size in 9..11)
        assertTrue(awakeUntilMs < nowMs)
    }

    @Test fun aReleaseThatFailedIsStillOwedAfterAnUninstall() {
        for ((how, letGo) in lettingGo) {
            resetPrefs()
            powerLevel = 2
            val limiter = holdingAt80()
            switchFails = true
            letGo(limiter)
            drainWrites()
            assertEquals(how, "2", owedLevel)

            // Off and on with the tile.
            directPower = false
            limiter.onSetByHand()
            directPower = true
            limiter.onSetByHand()
            drainWrites()
            assertEquals("$how: it is the player's", "", owedLevel)
        }
    }

    /** Quick Settings tells the limit nothing but that the setting changed. */
    @Test fun offAndOnInQuickSettingsAfterAFailedReleaseItIsThePlayers() {
        for ((how, letGo) in lettingGo) {
            resetPrefs()
            val limiter = failsToLetGo(letGo)
            writesFail = false
            directPower = false
            limiter.onSeparationChanged()
            directPower = true
            limiter.onSeparationChanged()
            nowMs += ChargeLimiter.RETRY_MS
            limiter.holdWithTheScreenOff()
            if (limiter.cap.value != ChargeCap.OFF) reading(limiter, 60)
            newLimiter().start()
            drainWrites()
            assertTrue(how, directPower)
            assertEquals(emptyList<Boolean>(), writes)
            assertEquals("", owedLevel)
        }
    }

    @Test fun aReleaseThatFailsWhileTheLidPausesThePlayersOwnLeavesItToThem() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        reading(limiter, 70)
        lidHolds = true
        reading(limiter, 80)
        assertTrue("the limit is reached", directPower)
        writesFail = true
        reading(limiter, 80, plugged = false)
        assertTrue("the write failed", directPower)
        writesFail = false
        lidGivesItBack(limiter)
        nowMs += ChargeLimiter.RETRY_MS
        limiter.holdWithTheScreenOff()
        reading(limiter, 60)
        assertTrue("the player turned it on", directPower)
    }

    @Test fun turningTheLimitOffAfterAReleaseThatFailedTriesItAgain() {
        val limiter = closedAndUnplugged()
        writesFail = true
        lidGivesItBack(limiter)
        drainWrites()
        assertTrue(directPower)

        writesFail = false
        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun aReleaseThatFailsAgainWithTheLimitOffIsMadeUpForAtTheNextStart() {
        val limiter = closedAndUnplugged()
        writesFail = true
        lidGivesItBack(limiter)
        drainWrites()
        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertTrue(directPower)

        writesFail = false
        newLimiter().start()
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun turnedOnByHandAfterAReleaseThatNeverWorkedSurvivesARestart() {
        val limiter = closedAndUnplugged()
        writesFail = true
        lidGivesItBack(limiter)
        limiter.setCap(ChargeCap.OFF)
        drainWrites()

        // Off and on with the tile.
        directPower = false
        limiter.onSetByHand()
        directPower = true
        limiter.onSetByHand()
        writesFail = false
        newLimiter().start()
        drainWrites()
        assertTrue("the player turned it on", directPower)
    }

    @Test fun aPressWhileTheLidHoldsItKeepsTheNote() {
        val limiter = closedAndUnplugged()
        limiter.onSetByHand()

        lidGivesItBack(limiter)
        drainWrites()
        assertFalse(directPower)
    }

    /** The lid has stored that it gives it back, and its own write comes after the limit's. */
    @Test fun unpluggedWhileTheLidIsTurningItOffIsReleasedToo() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        lidHolds = true
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        drainWrites()
        assertFalse(directPower)

        lidGivesItBack(limiter)
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun afterARestartUnpluggedWhileTheLidIsTurningItOffIsReleasedToo() {
        newLimiter().run {
            setCap(ChargeCap.P80)
            onBattery(batteryIntent(level = 80, plugged = true))
        }
        drainWrites()

        val restarted = newLimiter()
        restarted.start()
        lidHolds = true
        restarted.onBattery(batteryIntent(level = 80, plugged = false))
        drainWrites()
        lidGivesItBack(restarted)
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun turnedOnByHandBeforeTheLidClosedStaysOnWhenTheLimitIsReachedInBetween() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 60, plugged = true))
        directPower = true
        lidHolds = true
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue("the limit is reached", directPower)
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        drainWrites()
        assertFalse(directPower)

        lidGivesItBack(limiter)
        drainWrites()
        assertTrue("the player turned it on", directPower)
    }

    @Test fun aGiveBackThatFailsAtFirstIsStillReleasedLater() {
        val limiter = closedAndUnplugged()
        limiter.onLidSeparationRestored()
        drainWrites()

        lidGivesItBack(limiter)
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun chargerInAndOutWhileClosedStillReleases() {
        val limiter = closedAndUnplugged()
        limiter.onBattery(batteryIntent(level = 81, plugged = true))
        drainWrites()
        assertTrue("the limit is reached", directPower)
        limiter.onBattery(batteryIntent(level = 81, plugged = false))
        drainWrites()
        assertFalse(directPower)

        lidGivesItBack(limiter)
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun openedAtTheLimitOnTheChargerStaysOn() {
        val limiter = closedAndUnplugged()
        limiter.onBattery(batteryIntent(level = 81, plugged = true))
        drainWrites()

        lidGivesItBack(limiter)
        drainWrites()
        assertTrue("the battery stays protected", directPower)
        limiter.onBattery(batteryIntent(level = 75, plugged = true))
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun turnedOnByHandAfterTheReleaseSurvivesARestart() {
        val limiter = closedAndUnplugged()
        lidGivesItBack(limiter)
        drainWrites()
        directPower = true

        val restarted = newLimiter()
        restarted.start()
        restarted.onBattery(batteryIntent(level = 60, plugged = true))
        drainWrites()
        assertTrue("the player turned it on", directPower)
    }

    /** What is stored when the process ends before the unplugging was seen or saved. */
    @Test fun unpluggedWhileVoimathorWasGoneIsReleasedToo() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        lidHolds = true
        directPower = false
        batteryIntent(level = 30, plugged = false)

        val restarted = newLimiter()
        restarted.start()
        lidGivesItBack(restarted)
        drainWrites()
        assertFalse(directPower)
    }

    @Test fun turningTheLimitOffForgetsTheLid() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        lidHolds = true
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        lidHolds = false
        limiter.setCap(ChargeCap.OFF)
        directPower = true
        limiter.onLidSeparationRestored()
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun unpluggedWhileItIsBeingTurnedOnItGoesOffAgain() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        duringWrite = { limiter.onBattery(batteryIntent(level = 80, plugged = false)) }
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertEquals(listOf(true, false), writes)
        limiter.onBattery(batteryIntent(level = 30, plugged = true))
        drainWrites()
        assertFalse("the battery has to charge at 30 %", directPower)
    }

    @Test fun aHigherLimitChosenWhileItIsBeingTurnedOnCharges() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        duringWrite = { limiter.setCap(ChargeCap.P90) }
        limiter.onBattery(batteryIntent(level = 82, plugged = true))
        drainWrites()
        assertFalse("82 % is below the new limit", directPower)
        limiter.onBattery(batteryIntent(level = 90, plugged = true))
        drainWrites()
        assertTrue(directPower)
    }

    @Test fun queuedEngageIsSkippedWhenUnpluggedBeforeWriterExecutes() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(1, queue.size)

        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        drainWrites()
        assertFalse(directPower)
        assertEquals(emptyList<Boolean>(), writes)
    }

    @Test fun manualDirectPowerOnBeforeCapIsPreservedOnUnplugAndCapOff() {
        directPower = true
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 85, plugged = true))
        drainWrites()
        assertTrue(directPower)
        assertEquals(emptyList<Boolean>(), writes)

        limiter.onBattery(batteryIntent(level = 85, plugged = false))
        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertTrue("Manual Direct Power Supply ON must not be turned off by limiter", directPower)
        assertEquals(emptyList<Boolean>(), writes)
    }

    /** The app and the tile show the new limit, so it has to hold. */
    @Test fun aLowerCapHoldsAfterDirectPowerWasTurnedOffByHand() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue(directPower)

        // Owner manually turns Direct Power Supply off while plugged at 80%.
        directPower = false
        limiter.setCap(ChargeCap.P70)
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true, true), writes)
    }

    @Test fun queuedReleaseStillRunsWhenSetCapChangesBeforeWriterExecutes() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true), writes)

        // Drop below resume threshold -> queues RELEASE and clears state.engaged.
        limiter.onBattery(batteryIntent(level = 75, plugged = true))
        assertEquals(1, queue.size)

        // Changing cap before the async writer executes must NOT cancel the queued release.
        limiter.setCap(ChargeCap.P90)
        drainWrites()
        assertFalse("Direct Power Supply must not stay stuck on", directPower)
        assertEquals(listOf(true, false), writes)
    }

    @Test fun queuedReleaseStillRunsWhenCapTurnedOffBeforeWriterExecutes() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue(directPower)

        // Unplugging queues RELEASE and clears state.engaged.
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        assertEquals(1, queue.size)

        // Turning cap off before the writer executes; release must still run without consulting real PanelRuntime.
        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertFalse("Direct Power Supply must not stay stuck on", directPower)
        assertEquals(listOf(true, false), writes)
    }

    @Test fun queuedReleaseIsSkippedWhenSupersededByNewEngage() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue(directPower)

        // Unplug queues RELEASE (not yet executed).
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        assertEquals(1, queue.size)

        // External switch drops directPower and charger reconnects at 80% -> queues ENGAGE.
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(2, queue.size)

        drainWrites()
        assertTrue("Superseding ENGAGE must win over stale RELEASE", directPower)
        assertEquals(listOf(true, true), writes)
    }

    private val owedLevel get() = owed["sys.voima.charge_limit"].orEmpty()

    private fun ChargeLimiter.reads(level: Int, plugged: Boolean = true) {
        onBattery(batteryIntent(level, plugged))
        drainWrites()
    }

    @Test fun theHelperKnowsWhatToGiveBackWhileTheLimitHolds() {
        powerLevel = 1
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P85)
        limiter.reads(84)
        assertEquals("nothing turned on yet", "", owedLevel)
        words = 0
        limiter.reads(85)
        assertEquals("1", owedLevel)
        repeat(3) { limiter.reads(84) }
        assertEquals("told once", 1, words)
        limiter.reads(84, plugged = false)
        assertEquals("", owedLevel)

        limiter.reads(85)
        assertEquals("1", owedLevel)
        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertEquals("the limit is off", "", owedLevel)
    }

    @Test fun theHelperNeverTouchesThePlayersOwnDirectPower() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P85)
        directPower = true
        limiter.reads(90)
        assertEquals("", owedLevel)

        // The lid holds off the player's own when the limit is reached.
        directPower = false
        limiter.reads(70)
        lidHolds = true
        limiter.reads(85)
        assertTrue(directPower)
        assertEquals("", owedLevel)
    }

    @Test fun whatWentOffElsewhereIsNoLongerOwed() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P85)
        limiter.reads(85)
        assertEquals("0", owedLevel)
        directPower = false
        limiter.reads(84, plugged = false)
        assertEquals("", owedLevel)
    }

    @Test fun theHelperIsToldAgainAfterARestartAndWhenItMissedAWord() {
        powerLevel = 2
        newLimiter().run {
            setCap(ChargeCap.P85)
            reads(85)
        }
        owed.clear()
        val restarted = newLimiter()
        restarted.start()
        drainWrites()
        assertEquals("2", owedLevel)

        writesFail = true
        directPower = false
        restarted.reads(84, plugged = false)
        assertEquals("2", owedLevel)
        writesFail = false
        nowMs += ChargeLimiter.RETRY_MS
        restarted.reads(83, plugged = false)
        assertEquals("", owedLevel)
    }

    /** An update starts Voimathor anew as well. */
    @Test fun aRestartOrAnUpdateWhileTheLimitHoldsChangesNothing() {
        powerLevel = 2
        newLimiter().run {
            setCap(ChargeCap.P80)
            reads(80)
        }
        writes.clear()
        boxWrites = 0
        val restarted = newLimiter()
        restarted.start()
        restarted.reads(80)
        assertTrue(directPower)
        assertTrue(vendor80)
        assertEquals("2", owedLevel)
        assertEquals("1", owedBox)
        assertEquals(emptyList<Boolean>(), writes)
        assertEquals(0, boxWrites)

        restarted.reads(80, plugged = false)
        assertFalse(directPower)
        assertEquals("", owedLevel)
    }

    @Test fun anOddPowerLevelIsNotPutBack() {
        for (odd in listOf(-1, 100)) {
            resetPrefs()
            powerLevel = odd
            val limiter = newLimiter()
            limiter.setCap(ChargeCap.P85)
            limiter.reads(85)
            assertEquals("0", owedLevel)
        }
    }

    private val owedBox get() = owed["sys.voima.charge_box"].orEmpty()

    private fun ChargeLimiter.choose(cap: ChargeCap) {
        setCap(cap)
        drainWrites()
    }

    @Test fun theHelperUnticksOnlyTheBoxThatTheLimitTicked() {
        val limiter = newLimiter()
        limiter.choose(ChargeCap.P80)
        assertEquals("1", owedBox)
        limiter.choose(ChargeCap.P85)
        assertEquals("", owedBox)

        // The player ticks it in Quick Settings, and it comes back after it went off by itself.
        vendor80 = true
        limiter.onVendor80Changed()
        drainWrites()
        assertEquals(ChargeCap.P80, limiter.cap.value)
        assertEquals("", owedBox)
        screenOn = false
        boxGoesOff(limiter)
        screenOn = true
        limiter.reads(70)
        assertTrue(vendor80)
        assertEquals("", owedBox)

        val restarted = newLimiter()
        restarted.start()
        drainWrites()
        assertEquals("", owedBox)
    }

    @Test fun theHelperStillKnowsWhoTickedTheBoxAfterARestart() {
        newLimiter().choose(ChargeCap.P80)
        owed.clear()
        newLimiter().start()
        drainWrites()
        assertEquals("1", owedBox)
    }

    @Test fun theBoxStaysTheLimitsWhenItGoesOffAndOnAgainAtOnce() {
        val limiter = newLimiter()
        limiter.choose(ChargeCap.P80)
        limiter.setCap(ChargeCap.OFF)
        limiter.choose(ChargeCap.P80)
        assertTrue(vendor80)
        assertEquals("1", owedBox)
    }

    @Test fun aLimitFromAnOlderVersionTicksTheBoxItselfOrLeavesATickedOneToThePlayer() {
        for (ticked in listOf(false, true)) {
            resetPrefs()
            context.getSharedPreferences(ChargeLimiter.FILE, Context.MODE_PRIVATE).edit().putInt("cap", 80).commit()
            vendor80 = ticked
            repeat(2) {
                newLimiter().start()
                drainWrites()
                assertTrue(vendor80)
                assertEquals(if (ticked) "" else "1", owedBox)
            }
        }
    }

    /** The last process may have left something that it couldn't take back. */
    @Test fun withoutALimitTheHelperIsToldOnceAtAStart() {
        val limiter = newLimiter()
        limiter.start()
        repeat(3) { limiter.holdWithTheScreenOff() }
        drainWrites()
        assertEquals(mapOf("sys.voima.charge_limit" to "", "sys.voima.charge_box" to ""), owed)
        assertEquals(2, words)
    }

    /** Root is gone when the limit is turned off. The player turns it off in Quick Settings, which needs no root. */
    private fun turnedOffInQuickSettingsWithoutRoot(): ChargeLimiter = failsToLetGo { it.setCap(ChargeCap.OFF) }.also {
        directPower = false
        it.onSeparationChanged()
        drainWrites()
        assertEquals("0", owedLevel)
        writesFail = false
    }

    @Test fun aWordThatFailedIsTakenBackBeforeThePlayersOwnCounts() {
        val ways = mapOf<String, (ChargeLimiter) -> Unit>(
            "the screen or a charger" to { it.holdWithTheScreenOff() },
            "the tile" to { directPower = true; it.onSetByHand() },
            "Quick Settings" to { directPower = true; it.onSeparationChanged() },
            "a restart" to { newLimiter().start() },
        )
        for ((how, way) in ways) {
            resetPrefs()
            way(turnedOffInQuickSettingsWithoutRoot())
            drainWrites()
            assertEquals(how, "", owedLevel)
        }
    }

    @Test fun aWordAboutTheBoxThatFailedIsTakenBackToo() {
        for (restart in listOf(false, true)) {
            resetPrefs()
            val limiter = newLimiter()
            limiter.choose(ChargeCap.P80)
            assertEquals("1", owedBox)
            writesFail = true
            vendor80 = false
            nowMs += 60_000L
            limiter.onVendor80Changed()
            drainWrites()
            assertEquals(ChargeCap.OFF, limiter.cap.value)
            assertEquals("1", owedBox)

            writesFail = false
            if (restart) newLimiter().start() else limiter.holdWithTheScreenOff()
            drainWrites()
            assertEquals("restart $restart", "", owedBox)
        }
    }

    /** Readings can come every few seconds. */
    @Test fun whileRootIsGoneAReadingTellsTheHelperAtMostOnceAMinute() {
        val limiter = holdingAt80()
        writesFail = true
        directPower = false
        limiter.reads(80, plugged = false)
        words = 0
        repeat(100) {
            nowMs += 6_000L
            limiter.reads(74, plugged = false)
        }
        assertEquals("in 10 minutes", 10, words)
        writesFail = false
        nowMs += ChargeLimiter.RETRY_MS
        limiter.reads(74, plugged = false)
        assertEquals("", owedLevel)
    }

    @Test fun nothingIsOwedForWhatNeverWentOn() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P85)
        switchFails = true
        limiter.reads(85)
        assertEquals("0", owedLevel)
        nowMs += ChargeLimiter.RETRY_MS
        limiter.reads(85, plugged = false)
        assertEquals("", owedLevel)
    }

    @Test fun queuedEngageIsSkippedWhenCapTurnedOffBeforeWriterExecutes() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(1, queue.size)

        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertFalse(directPower)
        assertEquals(emptyList<Boolean>(), writes)
    }
}
