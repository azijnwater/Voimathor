package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.store.PowerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PowerLabTest {
    private fun curve(text: String) = (PowerLab.fan(text, gaming = false) as FanWant.Custom).curve

    @Test fun aFixedSpeedIsHeldUntilQuietIsFaster() {
        for (percent in 20..100 step 5) for (t in 20..105) {
            val asked = FanSpeed.curve(curve("FIXED $percent"), t.toDouble(), 0)
            val quiet = FanSpeed.curve(FanProfiles.QUIET_CURVE, t.toDouble(), 0)
            assertTrue("$percent at $t: $asked", asked >= maxOf(percent, quiet))
            assertTrue("$percent at $t: $asked", asked <= maxOf(percent, quiet) + 6)
        }
        assertEquals(45, FanSpeed.curve(curve("FIXED 45"), 95.0, 0))
    }

    @Test fun nothingSlowerThanQuietAndNoFanOff() {
        assertNull(PowerLab.fan("48:20,102:30", false))
        assertNull(PowerLab.fan("OFF", false))
        assertNull(PowerLab.fan("0:0", false))
        assertNull(PowerLab.fan("FIXED 10", false))
        assertNull(PowerLab.fan("nonsense", false))
        assertEquals(FanProfiles.QUIET_CURVE, curve("QUIET"))
        assertEquals(7, curve("48:20,65:32,76:48,82:65,88:80,92:90,96:100").size)
    }

    @Test fun everyCurveKeepsTheGuards() {
        for (text in listOf("FIXED 40", "QUIET", "PERFORMANCE", "48:20,65:32,76:48,96:100")) {
            val want = PowerLab.fan(text, false) as FanWant.Custom
            assertEquals(FanProfiles.BATTERY_GUARD, want.batteryGuard)
            assertEquals(FanProfiles.SKIN_GUARD, want.skinGuard)
        }
    }

    /** No tick ends it while the screen is off, and its clocks would last through the sleep. */
    @Test fun theScreenGoingOffEndsIt() {
        val store = PowerStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
        store.setManage(true)
        val port = FakePort(FakeThor.fs())
        val loop = FakeLoop()
        val engine = PowerEngine(store, port, port.fs, { Readings(cpuC = 60, gpuC = 50) }, loop, FakeWakeLock(), now = { loop.now })
        engine.start(run = true, screenOn = true); loop.runReady(); port.up(1); loop.runReady()
        fun cpu() = (engine.desired.value!!.tuning as Tuning.Tuned).cpuKhz.getValue(7)
        val top = cpu()

        engine.lab(null, Limits(mapOf(7 to 1_500_000)), seconds = 600)
        loop.runReady()
        assertTrue(cpu() < top)
        engine.setScreen(false)
        loop.runReady()
        assertEquals(top, cpu())
        engine.lab(null, Limits(mapOf(7 to 1_500_000)), seconds = 600)
        loop.runReady()
        assertEquals("nor does it start", top, cpu())
        engine.setScreen(true)
        loop.runReady()
        assertEquals(top, cpu())
    }

    @Test fun thePlayersOwnComesBackWhenTheTimeIsUp() {
        val store = PowerStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
        store.setManage(true)
        store.setFanMode(FanMode.BALANCED)
        val port = FakePort(FakeThor.fs())
        val loop = FakeLoop()
        val engine = PowerEngine(store, port, port.fs, { Readings(cpuC = 60, gpuC = 50) }, loop, FakeWakeLock(), now = { loop.now })
        engine.start(run = true, screenOn = true); loop.runReady(); port.up(1); loop.runReady()
        fun fan() = engine.desired.value!!.fan
        fun cpu() = (engine.desired.value!!.tuning as Tuning.Tuned).cpuKhz.getValue(7)
        val own = fan(); val top = cpu()

        engine.lab(PowerLab.fan("FIXED 45", false), Limits(mapOf(7 to 1_500_000)), seconds = 30, CustomGovernor.PERFORMANCE)
        loop.advance(2_000)
        assertEquals(PowerLab.fan("FIXED 45", false), fan())
        assertTrue(cpu() < top)
        assertEquals("performance", (engine.desired.value!!.tuning as Tuning.Tuned).governors[7])
        assertEquals(FanMode.BALANCED, store.value.fanMode)
        loop.advance(30_000)
        assertEquals(own, fan())
        assertEquals(top, cpu())
        assertEquals("walt", (engine.desired.value!!.tuning as Tuning.Tuned).governors[7])
    }
}
