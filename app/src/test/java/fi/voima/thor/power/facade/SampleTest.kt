package fi.voima.thor.power.facade

import fi.voima.thor.power.device.FakeFs
import fi.voima.thor.power.device.FakeThor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleTest {
    private val fs: FakeFs = FakeThor.fs().apply {
        files["/sys/class/thermal/thermal_zone0/type"] = "cpu-0-0"
        files["/sys/class/thermal/thermal_zone1/type"] = "cpuss-1"
        files["/sys/class/thermal/thermal_zone2/type"] = "gpuss-0"
        files["/sys/class/thermal/thermal_zone3/type"] = "battery"
        files["/sys/class/thermal/thermal_zone0/temp"] = "51000"
        files["/sys/class/thermal/thermal_zone1/temp"] = "55300"
        files["/sys/class/thermal/thermal_zone2/temp"] = "49000"
        files["/sys/devices/system/cpu/cpufreq/policy0/scaling_cur_freq"] = "1804800"
        files["/sys/devices/system/cpu/cpufreq/policy3/scaling_cur_freq"] = "2016000"
        files["/sys/class/kgsl/kgsl-3d0/gpuclk"] = "492000000"
        files["/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage"] = "43 %"
        files["/sys/class/gpio5_pwm2/duty"] = "25000"
    }
    private val paths = SamplePaths.resolve(fs)

    @Test fun parsesOneRead() {
        val s = paths.parse(paths.paths.map { fs.read(it).orEmpty() })
        assertEquals(mapOf(0 to 1804, 3 to 2016), s.cpuMhz)
        assertEquals(492, s.gpuMhz)
        assertEquals(43, s.gpuBusy)
        assertEquals(55, s.cpuC)
        assertEquals(49, s.gpuC)
        assertEquals(50, s.fanPercent)
    }

    @Test fun unreadableFilesLeaveTheirValuesOut() {
        val s = paths.parse(paths.paths.map { "" })
        assertTrue(s.cpuMhz.isEmpty())
        assertNull(s.gpuMhz)
        assertNull(s.cpuC)
        assertNull(s.fanPercent)
    }

    @Test fun batteryWatts() {
        val (draw, inDraw) = BatteryNow(80, -1_500_000, 4_000, plugged = false).power()
        assertEquals(6.0, draw!!, 1e-9)
        assertFalse(inDraw)
        val (w, charging) = BatteryNow(80, 2_000_000, 4_200, plugged = true).power()
        assertEquals(8.4, w!!, 1e-9)
        assertTrue(charging)
        assertNull(BatteryNow(80, null, 4_000, false).power().first)
    }

    @Test fun samplerReadsThroughTheHelperOncePerSecondAndFallsBack() {
        var now = 0L
        val requests = mutableListOf<String>()
        var helperUp = true
        val sampler = Sampler(
            paths = { paths },
            helper = { p -> if (helperUp) p.map { fs.read(it).orEmpty() }.also { requests += "helper" } else null },
            direct = { p -> requests += "direct"; p.map { "" } },
            battery = { BatteryNow(77, -1_000_000, 4_000, false) },
            thermal = { 2 },
            fps = { 59.5 },
            now = { now },
        )
        val r = sampler.read()
        assertEquals(55, r.cpuC)
        assertEquals(2, r.thermalStatus)
        assertEquals(77, sampler.sample.value.batteryPercent)
        now += 500
        sampler.read()
        assertEquals(listOf("helper"), requests)
        assertEquals(59.5, sampler.sample.value.fps!!, 0.0)
        assertEquals(4.0, sampler.sample.value.watts!!, 1e-9)
        now += 600
        helperUp = false
        sampler.take()
        assertEquals(listOf("helper", "direct"), requests)
        assertNull(sampler.live.value.cpuC)
    }
}
