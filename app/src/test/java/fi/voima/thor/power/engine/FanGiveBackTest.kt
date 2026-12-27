package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.PowerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Power stops while the screen is off, as when another power app is installed: AYN gets the fan back once the screen is on. */
@RunWith(RobolectricTestRunner::class)
class FanGiveBackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val port = FakePort()
    private val loop = FakeLoop()
    private val cool = Readings(cpuC = 42, gpuC = 40, batteryC = 27.0, skinC = 40.0)
    private var readings = cool
    private val engine = PowerEngine(
        store, port, port.fs, { readings }, loop, FakeWakeLock(),
        vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() }, now = { loop.now },
    )
    private val smallMax = "${FakeThor.CPUFREQ}/policy0/scaling_max_freq"
    private val top = FakeThor.SMALL.last().toString()
    private val mode: String? get() = port.settings["fan_mode"]

    init {
        store.setManage(true)
        store.setMode(PowerMode.BATTERY_SAVER)
        store.setFanMode(FanMode.QUIET)
        port.settings["fan_mode"] = "5"
    }

    private fun quietWithTheScreenOff() {
        engine.start(run = true, screenOn = true)
        connect(1)
        loop.advance(1_000)
        assertEquals("6", mode)
        screen(false)
        port.fs.files[FanNodes.STATE] = "0"
        port.fs.files[FanNodes.DUTY] = "0"
        loop.advance(5_000)
    }

    private fun connect(n: Int) {
        loop.runReady()
        port.up(n)
        loop.runReady()
    }

    private fun run(on: Boolean) {
        engine.setRun(on)
        loop.runReady()
    }

    private fun screen(on: Boolean) {
        engine.setScreen(on)
        loop.runReady()
    }

    /** What a process that ended with the screen off leaves behind, with clocks another power app has set since. */
    private fun leftBehind() {
        store.editLedger { it.fan(5) }
        port.settings["fan_mode"] = "6"
        port.fs.files[FanNodes.STATE] = "0"
        port.fs.files[FanNodes.DUTY] = "0"
        port.fs.files[smallMax] = "1000000"
    }

    private fun assertGivenBack(to: String = "5") {
        assertEquals(to, mode)
        assertFalse(store.ledger.fanDriven)
        assertFalse("the helper isn't needed any more", port.started)
    }

    @Test fun theScreenComingOnGivesTheFanBackOnce() {
        quietWithTheScreenOff()
        run(false)
        assertEquals("any write would start it", "6", mode)
        assertNull(engine.desired.value)
        assertEquals("the clocks go back at once", top, port.fs.read(smallMax))
        screen(true)
        assertGivenBack()

        val batches = port.batches.size
        val starts = port.startCount
        screen(false)
        screen(true)
        loop.advance(600_000)
        assertEquals(batches, port.batches.size)
        assertEquals(starts, port.startCount)
    }

    @Test fun untilThenTheGuardsStillRunTheFan() {
        quietWithTheScreenOff()
        run(false)
        readings = cool.copy(batteryC = 44.0, plugged = true)
        loop.advance(PowerEngine.CHECK_MS)
        assertEquals(80 * 500, port.fans.last())
        assertTrue("AYN gets it should the app go away now", port.pushes.last().fanDriven)
        readings = cool
        screen(true)
        assertGivenBack()
    }

    @Test fun aHelperThatIsGoneByThenIsStartedForIt() {
        quietWithTheScreenOff()
        run(false)
        port.status(HelperStatus.Starting)
        screen(true)
        assertEquals("6", mode)
        connect(2)
        assertGivenBack()
    }

    @Test fun clocksThatWaitedForAHelperGoBackOnceWithTheScreenStillOff() {
        quietWithTheScreenOff()
        port.status(HelperStatus.Starting)
        run(false)
        assertFalse(port.fs.read(smallMax) == top)
        connect(2)
        assertEquals(top, port.fs.read(smallMax))
        assertEquals("any write would start it", "6", mode)

        port.fs.files[smallMax] = "1000000"
        port.status(HelperStatus.Starting)
        connect(3)
        assertEquals("another app's clocks stay", "1000000", port.fs.read(smallMax))
        screen(true)
        assertGivenBack()
    }

    @Test fun clocksGoBackWithTheNextHelperWhenOneDiesAsPowerStops() {
        quietWithTheScreenOff()
        port.connected = false
        run(false)
        port.status(HelperStatus.Starting)
        connect(2)
        assertEquals(top, port.fs.read(smallMax))
        assertEquals("6", mode)
        screen(true)
        assertGivenBack()
    }

    @Test fun aHelperThatGaveUpIsAskedAgainWhenTheScreenComesOn() {
        quietWithTheScreenOff()
        run(false)
        port.status(HelperStatus.NotRunning("gone"))
        loop.runReady()
        assertNull("power is off, so the player needn't hear of it", engine.problem.value)
        val starts = port.startCount
        screen(true)
        assertEquals(starts + 1, port.startCount)
        connect(2)
        assertGivenBack()
    }

    @Test fun powerThatMayRunAgainBeforeTheScreenIsOnGoesOn() {
        quietWithTheScreenOff()
        run(false)
        run(true)
        assertFalse("the clocks are set again", port.fs.read(smallMax) == top)
        assertEquals(5, store.ledger.fanBefore)
        screen(true)
        loop.advance(1_000)
        assertEquals("6", mode)
        assertEquals("Quiet is off when cool", 0, port.fans.last())
        run(false)
        assertGivenBack()
    }

    @Test fun aNewProcessGivesBackTheFanAndNothingElse() {
        leftBehind()
        engine.start(run = false, screenOn = true)
        connect(1)
        assertGivenBack()
        assertEquals("1000000", port.fs.read(smallMax))
    }

    @Test fun aNewProcessWithTheScreenOffGuardsUntilItIsOn() {
        leftBehind()
        engine.start(run = false, screenOn = false)
        connect(1)
        assertEquals("6", mode)
        assertEquals("1000000", port.fs.read(smallMax))
        readings = cool.copy(batteryC = 44.0, plugged = true)
        loop.advance(PowerEngine.CHECK_MS)
        assertEquals(80 * 500, port.fans.last())
        readings = cool
        screen(true)
        assertGivenBack()
    }

    @Test fun aNewProcessWhosePowerMayRunBeforeTheScreenIsOnTakesOver() {
        leftBehind()
        engine.start(run = false, screenOn = false)
        connect(1)
        engine.start(run = true, screenOn = false)
        loop.runReady()
        assertFalse(port.fs.read(smallMax) == "1000000")
        screen(true)
        loop.advance(1_000)
        assertEquals("6", mode)
        assertEquals(5, store.ledger.fanBefore)
    }

    @Test fun aModePickedInAynsPanelMeanwhileStays() {
        leftBehind()
        port.settings["fan_mode"] = "1"
        engine.start(run = false, screenOn = true)
        connect(1)
        assertGivenBack(to = "1")
    }

    private val toSmart = "settings put system fan_mode 4"
    private val toSport = "settings put system fan_mode 5"

    @Test fun aFailedGiveBackIsTriedAgainAtTheNextScreenOn() {
        quietWithTheScreenOff()
        run(false)
        port.failing += setOf(toSmart, toSport)
        screen(true)
        assertEquals("6", mode)
        assertTrue(store.ledger.fanDriven)
        port.failing.clear()
        port.fs.files[smallMax] = "1000000"

        val starts = port.startCount
        run(false)
        screen(false)
        assertEquals("not before the screen comes on", starts, port.startCount)
        screen(true)
        connect(2)
        assertGivenBack()
        assertEquals("another app's clocks stay", "1000000", port.fs.read(smallMax))

        val after = port.startCount
        screen(false)
        screen(true)
        assertEquals("one that worked isn't repeated", after, port.startCount)
    }

    @Test fun aNewProcessTriesAgainToo() {
        leftBehind()
        port.failing += setOf(toSmart, toSport)
        engine.start(run = false, screenOn = true)
        connect(1)
        assertEquals("6", mode)
        port.failing.clear()
        screen(false)
        screen(true)
        connect(2)
        assertGivenBack()
    }

    @Test fun aHelperThatDiesAsPowerLetsGoIsTriedAgain() {
        quietWithTheScreenOff()
        run(false)
        port.connected = false
        screen(true)
        assertEquals("6", mode)
        screen(false)
        screen(true)
        connect(2)
        assertGivenBack()
    }

    @Test fun theSmartOfAHalfDoneGiveBackIsNotThePlayersPick() {
        quietWithTheScreenOff()
        run(false)
        port.failing += toSport
        screen(true)
        assertEquals("4", mode)
        port.failing.clear()
        screen(false)
        screen(true)
        connect(2)
        assertGivenBack()
    }

    @Test fun aModePickedAfterAFailedGiveBackStays() {
        quietWithTheScreenOff()
        run(false)
        port.failing += setOf(toSmart, toSport)
        screen(true)
        port.failing.clear()
        port.settings["fan_mode"] = "4"
        screen(false)
        screen(true)
        connect(2)
        assertGivenBack(to = "4")
    }

    @Test fun aFanThatNeverGoesBackIsTriedAFewTimesOnly() {
        quietWithTheScreenOff()
        run(false)
        port.failing += setOf(toSmart, toSport)
        val starts = port.startCount
        screen(true)
        repeat(10) {
            screen(false)
            screen(true)
            if (port.started) connect(it + 2)
            run(false)
        }
        assertEquals(starts + 3, port.startCount)
        assertFalse(port.started)
        assertTrue("the next process tries again", store.ledger.fanDriven)
    }

    @Test fun withNothingLeftBehindNoHelperStarts() {
        engine.start(run = false, screenOn = true)
        loop.runReady()
        screen(false)
        screen(true)
        assertEquals(0, port.startCount)
    }
}
