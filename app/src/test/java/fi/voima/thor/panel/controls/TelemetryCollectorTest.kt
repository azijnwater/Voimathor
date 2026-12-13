package fi.voima.thor.panel.controls

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TelemetryCollectorTest {

    private class FakeTelemetryDataSource : TelemetryDataSource {
        val files = mutableMapOf<String, String>()
        var fanSpeedRatio: Float = 0f
        var perGameFps: Float? = null
        var surfaceFlingerFlips: Long? = null
        var systemMemory: SystemMemoryBytes? = null
        var nowMs: Long = 0L

        override fun readFile(path: String): String? = files[path]
        override fun readFanSpeedPercentage(): Float = fanSpeedRatio
        override fun readPerGameFps(): Float? = perGameFps
        override fun readSurfaceFlingerFlips(): Long? = surfaceFlingerFlips
        override fun readSystemMemory(): SystemMemoryBytes? = systemMemory
        override fun elapsedRealtimeMs(): Long = nowMs
    }

    // --- Pure parser tests ---

    @Test
    fun `CPU thermal zone type verification and temperature parsing`() {
        assertTrue(TelemetryParsers.isCpuThermalType("cpuss-0-usr\n"))
        assertTrue(TelemetryParsers.isCpuThermalType("CPU-big"))
        assertFalse(TelemetryParsers.isCpuThermalType("battery"))
        assertFalse(TelemetryParsers.isCpuThermalType(null))

        assertEquals(54.3f, TelemetryParsers.parseCpuTempC("54321\n")!!, 0.01f)
        assertEquals(42.5f, TelemetryParsers.parseCpuTempC("42.5")!!, 0.01f)
        assertNull(TelemetryParsers.parseCpuTempC("not-a-number"))

        assertEquals(129.7f, TelemetryParsers.convertTemp(54.3f, fahrenheit = true), 0.01f)
        assertEquals(54.3f, TelemetryParsers.convertTemp(54.3f, fahrenheit = false), 0.01f)
    }

    @Test
    fun `CPU and GPU frequency parsing and formatting`() {
        val cpuHigh = TelemetryParsers.parseCpuFreqKhz("3187200\n")!!
        assertEquals(3.1872f, cpuHigh.first, 0.0001f)
        assertEquals("3.19 GHz", cpuHigh.second)

        val cpuLow = TelemetryParsers.parseCpuFreqKhz("844800")!!
        assertEquals(0.8448f, cpuLow.first, 0.0001f)
        assertEquals("844.80 MHz", cpuLow.second)

        val gpuMhz = TelemetryParsers.parseGpuFreqHz("680000000\n")!!
        assertEquals(680f, gpuMhz.first, 0.01f)
        assertEquals("680.00 MHz", gpuMhz.second)

        val gpuGhz = TelemetryParsers.parseGpuFreqHz("1000000000")!!
        assertEquals(1000f, gpuGhz.first, 0.01f)
        assertEquals("1.00 GHz", gpuGhz.second)
    }

    @Test
    fun `battery power computes watts rounded to 2 decimals and clamped to -20 to 25 W`() {
        // 2.5 A (2_500_000 uA) * 4.0 V (4_000_000 uV) = 10.00 W
        assertEquals(10.0f, TelemetryParsers.computeBatteryPowerWatts("2500000", "4000000")!!, 0.001f)
        // Charging (negative current): -3.2 A * 4.2 V = -13.44 W
        assertEquals(-13.44f, TelemetryParsers.computeBatteryPowerWatts("-3200000", "4200000")!!, 0.001f)
        // Clamped upper bound
        assertEquals(25.0f, TelemetryParsers.computeBatteryPowerWatts("10000000", "4500000")!!, 0.001f)
        // Clamped lower bound
        assertEquals(-20.0f, TelemetryParsers.computeBatteryPowerWatts("-10000000", "4500000")!!, 0.001f)
    }

    @Test
    fun `RAM parser scales proc meminfo available fraction against nominal decimal GB`() {
        val memInfo = """
            MemTotal:       11250000 kB
            MemFree:         2000000 kB
            MemAvailable:    5625000 kB
        """.trimIndent()
        // 11.52 GB raw total -> 12 GB nominal; 50% available -> 6.00 GB used of 12.0 GB
        val fallback = SystemMemoryBytes(totalBytes = 11_520_000_000L, availableBytes = 4_000_000_000L)
        val (used, total) = TelemetryParsers.parseRamUsageGb(memInfo, fallback)!!
        assertEquals(12.0f, total, 0.01f)
        assertEquals(6.0f, used, 0.01f)

        // Fallback to ActivityManager.MemoryInfo when /proc/meminfo is unavailable
        val (fbUsed, fbTotal) = TelemetryParsers.parseRamUsageGb(null, fallback)!!
        assertEquals(12.0f, fbTotal, 0.01f)
        assertTrue(fbUsed in 7.8f..7.9f)
    }

    @Test
    fun `TE clock FPS normalizer maps 118_412 Hz to 120 and 59_206 Hz to 60 without dead zones`() {
        // 120 Hz mode: 118.412 -> 120, 59.206 -> 60, 59.6 -> 60, 30 -> 30
        assertEquals(120, TelemetryParsers.normalizeTeFps(118.412f, 120f))
        assertEquals(120, TelemetryParsers.normalizeTeFps(119.5f, 120f))
        assertEquals(60, TelemetryParsers.normalizeTeFps(59.206f, 120f))
        assertEquals(60, TelemetryParsers.normalizeTeFps(59.7f, 120f))
        assertEquals(30, TelemetryParsers.normalizeTeFps(30f, 120f))
        assertEquals(110, TelemetryParsers.normalizeTeFps(110f, 120f))
        // Mid-ramp between 110 and 118.412 should be strictly between 110 and 120
        val mid120 = TelemetryParsers.normalizeTeFps(114.2f, 120f)
        assertTrue("Expected mid-ramp in 111..119, got $mid120", mid120 in 111..119)

        // 60 Hz mode: 59.206 -> 60
        assertEquals(60, TelemetryParsers.normalizeTeFps(59.206f, 60f))
        assertEquals(45, TelemetryParsers.normalizeTeFps(45f, 60f))
    }

    @Test
    fun `SurfaceFlinger parcel parser and sysfs path restriction`() {
        val parcel = "Result: Parcel(00001a2b    '....')"
        assertEquals(0x1a2bL, RootShellControlBackend.parseSurfaceFlingerParcelFlips(parcel))
        assertNull(RootShellControlBackend.parseSurfaceFlingerParcelFlips("error"))

        assertTrue(RootShellControlBackend.isAllowedSysfsOrProcPath("/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq"))
        assertTrue(RootShellControlBackend.isAllowedSysfsOrProcPath("/proc/meminfo"))
        assertFalse(RootShellControlBackend.isAllowedSysfsOrProcPath("/etc/passwd"))
        assertFalse(RootShellControlBackend.isAllowedSysfsOrProcPath("/sys/../etc/passwd"))
    }

    @Test
    fun `legacy flip FPS computes ceil delta capped at peak refresh rate`() {
        assertEquals(60, TelemetryParsers.computeLegacyFlipFps(deltaFlips = 90, deltaMs = 1500, peakRefreshRate = 120))
        assertEquals(60, TelemetryParsers.computeLegacyFlipFps(deltaFlips = 200, deltaMs = 1000, peakRefreshRate = 60))
        assertEquals(0, TelemetryParsers.computeLegacyFlipFps(deltaFlips = 0, deltaMs = 1500, peakRefreshRate = 120))
    }

    // --- Collector polling & lifecycle tests ---

    @Test
    fun `collector polls accurate FPS and hardware metrics and zeroes ring gauges on stop`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ds = FakeTelemetryDataSource().apply {
            files[TelemetryParsers.THERMAL_ZONE_48_TYPE] = "cpuss-0-usr"
            files[TelemetryParsers.THERMAL_ZONE_48_TEMP] = "61200"
            files[TelemetryParsers.CPU7_INFO_CUR_FREQ] = "2400000"
            files[TelemetryParsers.CPU7_INFO_MAX_FREQ] = "3187200"
            files[TelemetryParsers.GPU_CUR_FREQ] = "525000000"
            files[TelemetryParsers.GPU_MAX_FREQ] = "680000000"
            files[TelemetryParsers.BATTERY_CURRENT_NOW] = "1500000"
            files[TelemetryParsers.BATTERY_VOLTAGE_NOW] = "4000000"
            files[TelemetryParsers.PROC_MEMINFO] = "MemTotal: 10000000 kB\nMemAvailable: 5000000 kB\n"
            systemMemory = SystemMemoryBytes(11_520_000_000L, 5_000_000_000L)
            fanSpeedRatio = 0.65f
            perGameFps = 118.412f
        }

        val collector = TelemetryCollector(ds, scope = this, ioDispatcher = dispatcher)
        collector.start(
            accurateGameFps = { true },
            cpuFreqScalingMode = { false },
            peakRefreshRate = { 120 },
        )

        // Accurate FPS polls immediately with no initial delay.
        runCurrent()
        assertEquals(120, collector.snapshot.value.fps)
        assertEquals(0f, collector.snapshot.value.cpuCurFreqGhz, 0.001f)

        // Hardware metrics run after 500 ms initial delay.
        advanceTimeBy(500L)
        runCurrent()
        val snap = collector.snapshot.value
        assertEquals(61.2f, snap.cpuTempC, 0.01f)
        assertEquals(65, snap.fanPercent)
        assertEquals(2.4f, snap.cpuCurFreqGhz, 0.01f)
        assertEquals(525f, snap.gpuCurFreqMhz, 0.1f)
        assertEquals(6.0f, snap.powerWatts, 0.01f)
        assertEquals(6.0f, snap.ramUsedGb, 0.01f)
        assertEquals(12.0f, snap.ramTotalGb, 0.01f)

        // Stopping cancels jobs and zeroes ring gauges + FPS.
        collector.stop()
        assertFalse(collector.isRunning)
        val stopped = collector.snapshot.value
        assertEquals(0, stopped.fps)
        assertEquals(0f, stopped.cpuCurFreqGhz, 0.001f)
        assertEquals(0f, stopped.gpuCurFreqMhz, 0.001f)
        assertEquals(0f, stopped.powerWatts, 0.001f)
        assertEquals(0f, stopped.ramUsedGb, 0.001f)
    }

    @Test
    fun `accurate FPS falls back to SurfaceFlinger flips when per-game FPS is unavailable`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ds = FakeTelemetryDataSource().apply {
            perGameFps = -1f
            surfaceFlingerFlips = 100L
            nowMs = 1000L
        }

        val collector = TelemetryCollector(ds, scope = this, ioDispatcher = dispatcher)
        collector.start(
            accurateGameFps = { true },
            cpuFreqScalingMode = { false },
            peakRefreshRate = { 120 },
        )

        runCurrent()
        // First sample establishes baseline flip count.
        assertEquals(0, collector.snapshot.value.fps)

        ds.surfaceFlingerFlips = 130L
        ds.nowMs = 1500L
        advanceTimeBy(500L)
        runCurrent()
        // 30 flips in 500 ms = 60 FPS.
        assertEquals(60, collector.snapshot.value.fps)

        collector.stop()
    }
}
