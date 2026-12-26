package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.store.PowerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The fan with the lid closed or the screen off: silent while the Thor is cool, on whenever it gets hot. */
@RunWith(RobolectricTestRunner::class)
class ScreenOffFanTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val port = FakePort()
    private val loop = FakeLoop()
    private val rampLock = FakeWakeLock()
    private val guardLock = FakeWakeLock()
    private val alarm = object : CheckAlarm {
        var at: Long? = null
        override fun set(delayMs: Long) { at = loop.now + delayMs }
        override fun cancel() { at = null }
    }
    private val cool = Readings(cpuC = 42, gpuC = 40, batteryC = 27.0, skinC = 40.0)
    private var readings = cool
    private var broken = false
    private val log = mutableListOf<String>()
    private val engine = PowerEngine(
        store, port, port.fs, { if (broken) error("no reading") else readings }, loop, rampLock,
        vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() }, now = { loop.now }, log = { log += it },
        guardLock = guardLock, alarm = alarm,
    )

    init {
        store.setManage(true)
        port.settings["fan_mode"] = "4"
    }

    private fun start(mode: FanMode?, screenOn: Boolean = true) {
        if (mode != null) store.setFanMode(mode)
        engine.start(run = true, screenOn = screenOn)
        loop.runReady()
        port.up(1)
        loop.runReady()
        if (screenOn) loop.advance(1_000)
    }

    private fun screen(on: Boolean) {
        engine.setScreen(on)
        loop.runReady()
        // AYN stops the fan by itself half a second after the screen, except on the charger.
        if (!on && !readings.plugged) nodes(state = 0, duty = 0)
    }

    private fun nodes(state: Int, duty: Int) {
        port.fs.files[FanNodes.STATE] = "$state"
        port.fs.files[FanNodes.DUTY] = "$duty"
    }

    private fun nextCheck() = loop.advance(PowerEngine.CHECK_MS)
    private val percent: Int? get() = port.fans.lastOrNull()?.let { it / 500 }
    private val state: String? get() = port.fs.read(FanNodes.STATE)

    @Test fun aCoolThorStaysSilentAndNothingWakesItOnBattery() {
        start(FanMode.QUIET)
        screen(false)
        port.fans.clear()
        loop.advance(600_000)

        assertTrue(port.fans.none { (it ?: 0) > 0 })
        assertEquals("0", state)
        assertNull("no alarm", alarm.at)
        assertEquals("never kept awake for it", 0, guardLock.acquired)
    }

    @Test fun aBatteryThatGetsWarmOnTheChargerStartsTheFanInEveryMode() {
        for (mode in FanMode.entries + null) {
            store.setFanMode(mode)
            readings = cool.copy(plugged = true)
            start(mode)
            screen(false)
            loop.advance(60_000)
            assertFalse("$mode is silent while cool", (percent ?: 0) > 0)
            assertEquals("$mode wakes for the next look", true, alarm.at != null)

            readings = readings.copy(batteryC = 42.0)
            nextCheck()
            assertEquals("$mode", 55, percent)
            assertTrue("$mode stays awake while the fan runs", guardLock.held)
            readings = readings.copy(batteryC = 46.0)
            nextCheck()
            assertEquals("$mode", 100, percent)

            readings = cool
            screen(true)
        }
    }

    @Test fun aLoadWithTheScreenOffStartsTheFanOnBattery() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(skinC = 72.0)
        nextCheck()
        assertEquals(55, percent)
        assertTrue("it wakes to stop the fan again", alarm.at != null)
        assertFalse("asleep it makes no heat", guardLock.held)
    }

    @Test fun theFanStopsOnceEveryReadingIsBelowTheReleasePoint() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(batteryC = 41.0)
        nextCheck()
        assertTrue(percent!! >= 30)
        nodes(state = 1, duty = 20_000)

        readings = cool.copy(batteryC = 38.5)
        nextCheck()
        assertEquals("on until 2 degrees below", FanSpeed.MIN, percent)
        readings = cool.copy(batteryC = 37.9)
        nextCheck()
        loop.advance(FanDriver.RAMP_DURATION_MS)
        assertNull("the helper lets go", port.fans.last())
        assertEquals("0", state)
        assertFalse(rampLock.held)
        nextCheck()
        assertNull("nothing wakes it any more", alarm.at)
    }

    @Test fun afterAHotGameTheFanGoesOnUntilTheThorIsCool() {
        readings = cool.copy(cpuC = 80, skinC = 71.0)
        start(FanMode.BALANCED)
        port.fans.clear()
        screen(false)
        assertTrue("goes on", percent!! >= 40)
        readings = cool.copy(cpuC = 60, skinC = 68.5)
        nextCheck()
        assertEquals(FanSpeed.MIN, percent)
        nodes(state = 1, duty = 10_000)
        readings = cool.copy(cpuC = 50, skinC = 67.0)
        nextCheck()
        loop.advance(FanDriver.RAMP_DURATION_MS)
        assertEquals("0", state)
    }

    @Test fun customWithoutItsBatteryGuardStillHasTheFloor() {
        store.setFanMode(FanMode.CUSTOM)
        store.setFanBatteryGuard(false)
        start(null)
        screen(false)
        readings = cool.copy(batteryC = 42.5, plugged = true)
        nextCheck()
        assertFalse((percent ?: 0) > 0)
        readings = readings.copy(batteryC = 43.0)
        nextCheck()
        assertEquals(FanSpeed.BATT_WARN_PCT, percent)
    }

    @Test fun theBatterysOwnSensorCountsWhenAndroidsReadingIsOld() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(plugged = true, batteryC = 27.0, batteryZoneC = 44.0)
        nextCheck()
        assertEquals(80, percent)
    }

    @Test fun aBatteryNobodyCanReadCountsAsWarmOnTheCharger() {
        start(FanMode.QUIET)
        screen(false)
        readings = Readings(cpuC = 40, plugged = true)
        nextCheck()
        assertEquals(ScreenOffGuard.BLIND_PERCENT, percent)
    }

    @Test fun onTheChargerItNeverRunsSlowerThanAynsSmart() {
        fun smart(c: Double) = if (c <= 65) 20 + (c - 25) * 25 / 40 else 45 + (c - 65) * 55 / 40
        for (c in 50..105) {
            val ours = ScreenOffGuard { 0L }.percent(null, cool.copy(cpuC = c, plugged = true))
            assertTrue("$c: $ours", ours >= smart(c.toDouble()).toInt())
        }
    }

    @Test fun aChipStillWarmFromUseDoesNotStartTheFanOnTheCharger() {
        start(FanMode.QUIET)
        readings = cool.copy(cpuC = 55, plugged = true)
        port.fans.clear()
        screen(false)
        assertTrue(port.fans.none { (it ?: 0) > 0 })
        nextCheck()
        assertTrue("still warm 20 s later: something runs", percent!! >= 39)
    }

    @Test fun aChipThatCoolsAtOnceDoesNotStopAndStartTheFanOnTheCharger() {
        start(FanMode.AUTO)
        readings = cool.copy(cpuC = 50, plugged = true)
        screen(false)
        nextCheck()
        assertEquals(36, percent)
        port.fans.clear()
        repeat(60) {
            readings = readings.copy(cpuC = if (it % 4 == 3) 50 else 46)
            nextCheck()
        }
        assertTrue("never off in 20 minutes", port.fans.all { (it ?: 0) >= 10_000 })

        readings = readings.copy(cpuC = 46)
        loop.advance(ScreenOffGuard.HOLD_MS - 60_000)
        assertEquals("quiet, but on", FanSpeed.MIN, percent)
        loop.advance(120_000)
        assertNull("off once it stayed cool", port.fans.last())
    }

    @Test fun theCableComingOutEndsTheHold() {
        start(FanMode.AUTO)
        readings = cool.copy(batteryC = 41.0, plugged = true)
        screen(false)
        nextCheck()
        nodes(state = 1, duty = 20_000)
        readings = cool
        engine.checkFan()
        loop.advance(FanDriver.RAMP_DURATION_MS)
        assertEquals("0", state)
    }

    @Test fun aFailingCheckIsLoggedAndTheNextOneStillRuns() {
        start(FanMode.QUIET)
        screen(false)
        broken = true
        nextCheck()
        assertTrue(log.any { "failed" in it })
        assertTrue("it looks again, awake", alarm.at != null && guardLock.held)
        broken = false
        readings = cool.copy(batteryC = 45.0)
        nextCheck()
        assertEquals(100, percent)
    }

    @Test fun aynsFanModeIsNeverTouchedWithTheScreenOff() {
        start(null)
        screen(false)
        port.batches.clear()
        readings = cool.copy(batteryC = 44.0, plugged = true)
        nextCheck()
        readings = cool
        nextCheck()
        loop.advance(60_000)
        assertFalse(port.commands().any { "fan_mode" in it })
        assertEquals("4", port.settings["fan_mode"])
        assertFalse(store.ledger.fanDriven)
    }

    @Test fun aynsOwnFanOnTheChargerIsLeftAloneAndNeverSlowedDown() {
        start(FanMode.STOCK)
        readings = cool.copy(plugged = true)
        screen(false)
        nodes(state = 1, duty = 26_000)
        loop.advance(60_000)
        assertEquals("AYN's fan goes on", "1", state)
        assertEquals("26000", port.fs.read(FanNodes.DUTY))

        readings = readings.copy(batteryC = 40.0)
        nextCheck()
        assertEquals("our 30 % would be slower", 52, percent)
        readings = readings.copy(batteryC = 46.0)
        nextCheck()
        assertEquals(100, percent)

        readings = cool.copy(plugged = true)
        loop.advance(ScreenOffGuard.HOLD_MS + PowerEngine.CHECK_MS)
        assertNull(port.fans.last())
        loop.advance(10_000)
        assertEquals("AYN has it back", "1", state)
    }

    @Test fun theChargerGoingInAndOutWithTheScreenOff() {
        start(FanMode.QUIET)
        screen(false)
        // AYN switches to Smart and starts its fan.
        port.settings["fan_mode"] = "4"
        nodes(state = 1, duty = 15_000)
        readings = cool.copy(plugged = true)
        engine.checkFan()
        loop.advance(30_000)
        assertEquals("1", state)

        // Unplugged AYN stops it. A fan that still runs then has nobody to stop it.
        readings = cool
        engine.checkFan()
        loop.advance(FanDriver.RAMP_DURATION_MS)
        assertEquals("0", state)
    }

    @Test fun theScreenComingOnEndsTheGuardAndTheChosenModeGoesOn() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(batteryC = 44.0, plugged = true)
        nextCheck()
        assertTrue(guardLock.held)
        readings = cool
        screen(true)
        assertNull(alarm.at)
        assertFalse(guardLock.held)
        assertEquals("6", port.settings["fan_mode"])
        loop.advance(1_000)
        assertEquals("Quiet is off when cool", 0, percent)
        val fans = port.fans.size
        loop.advance(60_000)
        assertTrue(port.fans.drop(fans).all { it == 0 })
    }

    @Test fun aNewHelperOrAppGoesOnWithTheScreenOff() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(batteryC = 44.0, plugged = true)
        nextCheck()
        port.status(HelperStatus.Starting)
        loop.runReady()
        port.fans.clear()
        port.up(2)
        loop.runReady()
        assertEquals(80, percent)
    }

    @Test fun anAppThatStartsWithTheScreenOffStopsAFanNobodyNeeds() {
        nodes(state = 1, duty = 20_000)
        start(FanMode.QUIET, screenOn = false)
        loop.advance(FanDriver.RAMP_DURATION_MS)
        assertEquals("0", state)
    }

    @Test fun aHelperThatGaveUpIsAskedAgainWithTheScreenOff() {
        start(FanMode.QUIET)
        readings = cool.copy(plugged = true)
        screen(false)
        port.status(HelperStatus.NotRunning("gone"))
        loop.runReady()
        val before = port.startCount
        loop.advance(PowerEngine.CHECK_MS)
        assertEquals(before + 1, port.startCount)
        assertTrue(alarm.at != null)
    }

    @Test fun aHelperThatWasGoneWhenTheScreenWentOffGuardsOnceItIsBack() {
        start(FanMode.QUIET)
        port.status(HelperStatus.NotRunning("gone"))
        loop.runReady()
        readings = cool.copy(batteryC = 44.0, plugged = true)
        screen(false)
        val before = port.startCount
        loop.advance(PowerEngine.WAKE_MS)
        assertTrue(port.startCount >= before)
        port.up(2)
        loop.runReady()
        assertEquals(80, percent)
    }

    @Test fun shouldTheAppGoAwayWhileItIsHotAynsOwnModeCools() {
        start(FanMode.QUIET)
        screen(false)
        assertFalse("cool: the fan stays off", port.pushes.last().fanDriven)
        readings = cool.copy(batteryC = 44.0)
        nextCheck()
        assertTrue(port.pushes.last().fanDriven)
        assertEquals(4, port.pushes.last().fanBefore)
        readings = cool
        nextCheck()
        assertFalse(port.pushes.last().fanDriven)
    }

    @Test fun managePowerOffEndsTheChecks() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(batteryC = 44.0, plugged = true)
        nextCheck()
        engine.setRun(false)
        loop.runReady()
        assertNull(alarm.at)
        assertFalse(guardLock.held)
        val fans = port.fans.size
        loop.advance(600_000)
        assertEquals(fans, port.fans.size)
    }
}
