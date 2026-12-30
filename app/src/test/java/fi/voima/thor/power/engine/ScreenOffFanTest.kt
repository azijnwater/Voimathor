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

    @Test fun aFanThatGoesOnIsWatchedCloselyWhileAynSwitchesItOff() {
        readings = cool.copy(batteryC = 44.0)
        start(FanMode.QUIET)
        screen(false)
        val held = port.fans.last()
        port.fans.clear()
        loop.advance(2_000)
        assertEquals("every 100 ms for 2 s", List(20) { held }, port.fans.toList())
        loop.advance(2_000)
        assertEquals("then the helper's own looks do", 20, port.fans.size)
    }

    @Test fun theCloseWatchEndsWhenTheScreenComesBack() {
        readings = cool.copy(batteryC = 44.0)
        start(FanMode.QUIET)
        screen(false)
        loop.advance(300)
        screen(true)
        port.fans.clear()
        loop.advance(900)
        assertTrue("no more than the screen-on control sends: ${port.fans}", port.fans.size <= 1)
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

    @Test fun onTheChargerSustainedHeatStillCoolsWhileBriefWakeSpikesStayQuiet() {
        // Cool sleeping on the charger (up to 64 C single-core) never starts the fan.
        val quiet = ScreenOffGuard { 0L }
        repeat(5) {
            assertEquals(0, quiet.percent(null, cool.copy(cpuC = 60, plugged = true)))
        }
        // A single brief wake spike to 72 C does not blast the fan; cooling back down resets the streak.
        assertEquals(0, quiet.percent(null, cool.copy(cpuC = 72, plugged = true)))
        assertEquals(0, quiet.percent(null, cool.copy(cpuC = 45, plugged = true)))
        assertEquals(0, quiet.percent(null, cool.copy(cpuC = 72, plugged = true)))
        // Two consecutive warm checks (>= 65 C) do spin the fan to cool sustained charging heat.
        assertTrue(quiet.percent(null, cool.copy(cpuC = 72, plugged = true)) >= 40)
        // High chip heat (>= 80 C) cools immediately without waiting for a second check.
        assertTrue(ScreenOffGuard { 0L }.percent(null, cool.copy(cpuC = 80, plugged = true)) >= 50)
    }

    @Test fun aChipStillWarmFromUseDoesNotStartTheFanOnTheCharger() {
        start(FanMode.QUIET)
        readings = cool.copy(cpuC = 68, plugged = true)
        port.fans.clear()
        screen(false)
        assertTrue(port.fans.none { (it ?: 0) > 0 })
        // First screen-off check sees 68 C once (streak 1); second consecutive check starts the fan.
        nextCheck()
        assertTrue(port.fans.none { (it ?: 0) > 0 })
        nextCheck()
        assertTrue("still warm across two checks: something runs", percent!! >= 34)
    }

    @Test fun aChipThatCoolsAtOnceDoesNotStopAndStartTheFanOnTheCharger() {
        start(FanMode.AUTO)
        readings = cool.copy(cpuC = 65, plugged = true)
        screen(false)
        nextCheck()
        nextCheck()
        assertEquals(30, percent)
        port.fans.clear()
        repeat(20) {
            readings = readings.copy(cpuC = if (it % 4 == 3) 65 else 46)
            nextCheck()
        }
        assertTrue("never off while warmth keeps returning", port.fans.all { (it ?: 0) >= 10_000 })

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

    @Test fun aHotThorOnTheChargerStaysAwakeWhileTheHelperIsMissing() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(batteryC = 44.0, plugged = true)
        port.status(HelperStatus.Starting)
        loop.advance(PowerEngine.CHECK_MS)
        assertTrue("awake, or the next try waits", guardLock.held)
        assertTrue("and woken if it does fall asleep", alarm.at != null)
    }

    @Test fun aFanLeftRunningKeepsWakingTheThorWhileTheHelperIsMissing() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(batteryC = 44.0)
        nextCheck()
        assertEquals(80, percent)
        port.status(HelperStatus.Starting)
        loop.runReady()
        readings = cool
        loop.advance(5 * PowerEngine.WAKE_MS)
        assertTrue("nobody has stopped the fan yet", alarm.at.let { it != null && it > loop.now })
    }

    @Test fun aFanThatRanBeforeTheScreenCameOnDoesNotWakeACoolThorLater() {
        start(FanMode.QUIET)
        screen(false)
        readings = cool.copy(batteryC = 44.0)
        nextCheck()
        readings = cool
        screen(true)
        port.status(HelperStatus.Starting)
        loop.runReady()
        screen(false)
        loop.advance(PowerEngine.WAKE_MS)
        assertNull(alarm.at)
    }

    @Test fun anAppThatStartsWithTheScreenOffAsksAgainForAHelperThatNeverCame() {
        readings = cool.copy(plugged = true)
        store.setFanMode(FanMode.QUIET)
        engine.start(run = true, screenOn = false)
        loop.runReady()
        port.status(HelperStatus.Starting)
        loop.runReady()
        assertTrue("on the charger it wakes for the next try", alarm.at != null)
        assertFalse("cool: it may fall asleep", guardLock.held)

        port.status(HelperStatus.NotRunning("gone"))
        loop.runReady()
        val before = port.startCount
        loop.advance(PowerEngine.WAKE_MS)
        assertEquals(before + 1, port.startCount)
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

    /** AYN sets Smart by itself when the charger goes in. */
    @Test fun aRestartOnTheChargerKeepsTheModeThePlayerHad() {
        store.editLedger { it.fan(5) }
        readings = cool.copy(plugged = true)
        start(FanMode.QUIET, screenOn = false)
        assertEquals(5, store.ledger.fanBefore)
        port.settings["fan_mode"] = "1"
        port.up(2)
        loop.runReady()
        assertEquals("only the first connection looks", 5, store.ledger.fanBefore)
    }

    @Test fun anotherModeFoundWithTheScreenOffWasPicked() {
        store.editLedger { it.fan(5) }
        port.settings["fan_mode"] = "1"
        start(FanMode.QUIET, screenOn = false)
        assertEquals(1, store.ledger.fanBefore)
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
