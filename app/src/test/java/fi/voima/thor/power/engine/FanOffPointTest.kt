package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.PowerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A custom curve that spins the fan on a cool Thor and has it at Off further up. */
@RunWith(RobolectricTestRunner::class)
class FanOffPointTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val port = FakePort()
    private val loop = FakeLoop()
    private var readings = Readings(cpuC = 40, gpuC = 38, batteryC = 30.0, skinC = 40.0)
    private val engine = PowerEngine(
        store, port, port.fs, { readings }, loop, FakeWakeLock(),
        vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() },
        now = { loop.now },
        log = {},
    )

    init {
        store.setManage(true)
        store.setFanMode(FanMode.CUSTOM)
        store.setFanCurve(listOf(FanPoint(40, 30), FanPoint(60, 0), FanPoint(80, 0)))
        port.settings["fan_mode"] = "4"
        engine.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()
    }

    /** The speed once the Thor has had these temperatures for a while. */
    private fun fanAt(chip: Int, battery: Double = 30.0): Int {
        readings = readings.copy(cpuC = chip, batteryC = battery)
        repeat(60) { loop.advance(1_000) }
        return FanNodes.percent(port.fans.last()!!, FanNodes.PERIOD_DEFAULT)
    }

    @Test fun theFanSpinsBelowThePointAtOffAndStopsThere() {
        assertEquals(30, fanAt(chip = 38))
        assertEquals(20, fanAt(chip = 50))
        assertEquals(0, fanAt(chip = 70))
    }

    @Test fun aFanTheBatteryStartedStaysOnUntilTheBatteryIsCool() {
        assertTrue(fanAt(chip = 50, battery = 41.0) > 20)
        assertEquals(20, fanAt(chip = 50, battery = 39.0))
        assertEquals("the curve is at Off, the battery isn't cool yet", 20, fanAt(chip = 70, battery = 39.0))
        assertEquals(0, fanAt(chip = 70, battery = 37.0))
    }

    @Test fun onlyAPointAtOffAfterASpinningOneStopsAWarmingFan() {
        assertTrue(FanSpeed.stopsWhileWarming(store.value.fanCurve))
        assertFalse(FanSpeed.stopsWhileWarming(FanProfiles.QUIET_CURVE))
        assertFalse(FanSpeed.stopsWhileWarming(FanProfiles.BALANCED_CURVE))
        assertFalse(FanSpeed.stopsWhileWarming(FanProfiles.OFF_CURVE))
    }
}
