package fi.voima.thor.panel.controls

import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.ProcMeminfo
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
        override var cpuThermalZone: String = TelemetryParsers.THERMAL_ZONE_48
        override var hasFanNodes: Boolean = true
        var perGameFps: Float? = null
        var surfaceFlingerFlips: Long? = null
        var systemMemory: SystemMemoryBytes? = null
        var nowMs: Long = 0L
        val batchCalls = mutableListOf<List<String>>()
        val singleCalls = mutableListOf<String>()
        var fanCalls = 0
        var perGameFpsCalls = 0
        var flipCalls = 0

        override fun readFile(path: String): String? {
            singleCalls += path
            return files[path]
        }

        override fun readFiles(paths: List<String>): List<String?> {
            batchCalls += paths
            return paths.map { files[it] }
        }
        /** Runs while a read is under way, as when a helper is slow and the panel closes meanwhile. */
        var duringRead: () -> Unit = {}
        override fun readFanSpeedPercentage(): Float { fanCalls++; duringRead(); return fanSpeedRatio }
        override fun readPerGameFps(): Float? { perGameFpsCalls++; duringRead(); return perGameFps }
        override fun readSurfaceFlingerFlips(): Long? { flipCalls++; return surfaceFlingerFlips }
        var systemMemoryCalls = 0
        override fun readSystemMemory(): SystemMemoryBytes? { systemMemoryCalls++; return systemMemory }
        override fun elapsedRealtimeMs(): Long = nowMs
    }

    @Test
    fun `a read that ends after the panel closed leaves no value behind`() = runTest {
        val source = FakeTelemetryDataSource().apply {
            perGameFps = 58f
            files[TelemetryParsers.CPU7_INFO_CUR_FREQ] = "1800000"
        }
        val collector = TelemetryCollector(source, this, StandardTestDispatcher(testScheduler))
        fun open(fps: Boolean, sensors: Boolean) = collector.update(fps, sensors, { true }, { false }, { 60 })

        source.duringRead = { collector.stop() }
        open(fps = true, sensors = false)
        advanceTimeBy(3_000)
        assertEquals(1, source.perGameFpsCalls)
        assertEquals(0, collector.snapshot.value.fps)
        assertEquals(emptyList<Float>(), collector.snapshot.value.frameTimesMs)

        open(fps = false, sensors = true)
        advanceTimeBy(3_000)
        assertEquals(1, source.fanCalls)
        assertEquals(0f, collector.snapshot.value.cpuCurFreqMhz, 0f)

        // Only one of the two is hidden: that one stays empty, the other goes on.
        source.duringRead = { if (source.perGameFpsCalls == 2) open(fps = false, sensors = true) }
        open(fps = true, sensors = true)
        advanceTimeBy(3_000)
        assertEquals(0, collector.snapshot.value.fps)
        assertEquals(1800f, collector.snapshot.value.cpuCurFreqMhz, 0f)
        collector.stop()
    }

    @Test
    fun `a pause keeps every reading and stops asking until polling goes on`() = runTest {
        val source = FakeTelemetryDataSource().apply {
            perGameFps = 45f
            files[TelemetryParsers.CPU7_INFO_CUR_FREQ] = "1800000"
            files[TelemetryParsers.GPU_CUR_FREQ] = "680000000"
        }
        val collector = TelemetryCollector(source, this, StandardTestDispatcher(testScheduler))
        fun open(fps: Boolean = true, sensors: Boolean = true) = collector.update(fps, sensors, { true }, { false }, { 60 })
        fun passes(ms: Long) = repeat((ms / 100).toInt()) { source.nowMs += 100; advanceTimeBy(100); runCurrent() }

        open()
        passes(3_000)
        val shown = collector.snapshot.value
        assertEquals(listOf(45f, 1800f, 680f), listOf(shown.fps.toFloat(), shown.cpuCurFreqMhz, shown.gpuCurFreqMhz))

        collector.pause()
        val asked = source.perGameFpsCalls to source.batchCalls.size
        passes(60_000)
        assertFalse(collector.isRunning)
        assertEquals(asked, source.perGameFpsCalls to source.batchCalls.size)
        assertEquals(shown, collector.snapshot.value)

        // The worker says 0 until the game's first report.
        source.perGameFps = 0f
        open()
        passes(1_500)
        assertEquals(shown.fps, collector.snapshot.value.fps)
        assertEquals(shown.frameTimesMs, collector.snapshot.value.frameTimesMs)
        source.perGameFps = 40f
        source.files[TelemetryParsers.CPU7_INFO_CUR_FREQ] = "2400000"
        passes(2_000)
        assertEquals(40, collector.snapshot.value.fps)
        assertEquals(2400f, collector.snapshot.value.cpuCurFreqMhz, 0f)

        // A screen that really stands still does get its 0.
        collector.pause()
        source.perGameFps = 0f
        open()
        passes(4_500)
        assertEquals(0, collector.snapshot.value.fps)

        // Woken on a page without the fps card, and closed while paused: nothing old is left for the next time.
        source.perGameFps = 40f
        passes(1_000)
        collector.pause()
        open(fps = false)
        assertEquals(0, collector.snapshot.value.fps)
        assertEquals(2400f, collector.snapshot.value.cpuCurFreqMhz, 0f)
        collector.pause()
        collector.stop()
        assertEquals(0f, collector.snapshot.value.cpuCurFreqMhz, 0f)
    }

    /** AYN's fan service does root work for every question, so it is asked only when the fan's own files say nothing. */
    @Test
    fun `the fan speed comes from its files and only without them from the vendor service`() = runTest {
        val source = FakeTelemetryDataSource().apply {
            fanSpeedRatio = 0.5f
            files[FanNodes.DUTY] = "44000\n"
            files[FanNodes.PERIOD] = "50000\n"
        }
        val collector = TelemetryCollector(source, this, StandardTestDispatcher(testScheduler))
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(88, collector.snapshot.value.fanPercent)
        assertEquals(0, source.fanCalls)

        source.files[FanNodes.DUTY] = "0"
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(0, collector.snapshot.value.fanPercent)
        assertEquals(0, source.fanCalls)

        source.files.remove(FanNodes.DUTY)
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(50, collector.snapshot.value.fanPercent)
        assertEquals(1, source.fanCalls)

        // Another model: the same path could be some other output.
        source.files[FanNodes.DUTY] = "44000"
        source.hasFanNodes = false
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(50, collector.snapshot.value.fanPercent)
        assertFalse(source.batchCalls.last().contains(FanNodes.DUTY))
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
    }

    @Test
    fun `CPU and GPU frequencies parse to MHz`() {
        assertEquals(3187.2f, TelemetryParsers.parseCpuFreqKhz("3187200\n")!!, 0.01f)
        assertEquals(844.8f, TelemetryParsers.parseCpuFreqKhz("844800")!!, 0.01f)
        assertEquals(680f, TelemetryParsers.parseGpuFreqHz("680000000\n")!!, 0.01f)
        assertEquals(1000f, TelemetryParsers.parseGpuFreqHz("1000000000")!!, 0.01f)
        assertNull(TelemetryParsers.parseCpuFreqKhz("-1"))
    }

    @Test
    fun `battery power computes watts rounded to 2 decimals and clamped to -20 to 25 W`() {
        // Discharging (the Thor reports negative current): 2.5 A * 4.0 V = 10.00 W drawn
        assertEquals(10.0f, TelemetryParsers.computeBatteryPowerWatts("-2500000", "4000000")!!, 0.001f)
        // Charging (positive current): 3.2 A * 4.2 V = -13.44 W, shown as Charging
        assertEquals(-13.44f, TelemetryParsers.computeBatteryPowerWatts("3200000", "4200000")!!, 0.001f)
        // Clamped upper bound
        assertEquals(25.0f, TelemetryParsers.computeBatteryPowerWatts("-10000000", "4500000")!!, 0.001f)
        // Clamped lower bound
        assertEquals(-20.0f, TelemetryParsers.computeBatteryPowerWatts("10000000", "4500000")!!, 0.001f)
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
        val (used, total) = TelemetryParsers.ramUsageGb(ProcMeminfo.parse(memInfo), fallback)!!
        assertEquals(12.0f, total, 0.01f)
        assertEquals(6.0f, used, 0.01f)

        // Fallback to ActivityManager.MemoryInfo when /proc/meminfo is unavailable
        val (fbUsed, fbTotal) = TelemetryParsers.ramUsageGb(null, fallback)!!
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
    fun `the CPU temperature comes from the zone the device names`() = runTest {
        val ds = FakeTelemetryDataSource().apply {
            cpuThermalZone = "/sys/class/thermal/thermal_zone7"
            files["/sys/class/thermal/thermal_zone7/type"] = "cpu-0-0-step"
            files["/sys/class/thermal/thermal_zone7/temp"] = "52000"
            files[TelemetryParsers.THERMAL_ZONE_48_TYPE] = "cpuss-0-usr"
            files[TelemetryParsers.THERMAL_ZONE_48_TEMP] = "61200"
        }
        val collector = TelemetryCollector(ds, scope = this, ioDispatcher = StandardTestDispatcher(testScheduler))
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(52f, collector.snapshot.value.cpuTempC, 0.01f)
    }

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
            files[TelemetryParsers.BATTERY_CURRENT_NOW] = "-1500000"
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
        assertEquals(0f, collector.snapshot.value.cpuCurFreqMhz, 0.001f)

        // Hardware metrics run after 500 ms initial delay; accurate FPS polls every 1000 ms.
        advanceTimeBy(500L)
        runCurrent()
        val snap = collector.snapshot.value
        assertEquals(listOf(1000f / 120), snap.frameTimesMs)
        assertEquals(61.2f, snap.cpuTempC, 0.01f)
        assertEquals(65, snap.fanPercent)
        assertEquals(2400f, snap.cpuCurFreqMhz, 0.5f)
        assertEquals(525f, snap.gpuCurFreqMhz, 0.1f)
        assertEquals(6.0f, snap.powerWatts, 0.01f)
        assertEquals(6.0f, snap.ramUsedGb, 0.01f)
        assertEquals(12.0f, snap.ramTotalGb, 0.01f)

        // Stopping cancels jobs and zeroes ring gauges + FPS.
        collector.stop()
        assertFalse(collector.isRunning)
        val stopped = collector.snapshot.value
        assertEquals(0, stopped.fps)
        assertTrue(stopped.frameTimesMs.isEmpty())
        assertEquals(0f, stopped.cpuCurFreqMhz, 0.001f)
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

        ds.surfaceFlingerFlips = 160L
        ds.nowMs = 2000L
        advanceTimeBy(1000L)
        runCurrent()
        // 60 flips in 1000 ms = 60 FPS.
        assertEquals(60, collector.snapshot.value.fps)

        collector.stop()
    }

    @Test
    fun `transient null thermal zone type does not permanently disable CPU temperature`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ds = FakeTelemetryDataSource().apply {
            files[TelemetryParsers.THERMAL_ZONE_48_TEMP] = "58500"
        }
        val collector = TelemetryCollector(ds, scope = this, ioDispatcher = dispatcher)

        // First poll: thermal_zone48/type returns null (daemon not yet connected).
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(0f, collector.snapshot.value.cpuTempC, 0.01f)

        // Next poll: daemon is ready and returns CPU thermal type.
        ds.files[TelemetryParsers.THERMAL_ZONE_48_TYPE] = "cpuss-0-usr"
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(58.5f, collector.snapshot.value.cpuTempC, 0.01f)
    }

    @Test
    fun `CPU gauge shows the clock under the LMh limit and the requested clock without one`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ds = FakeTelemetryDataSource().apply {
            files[TelemetryParsers.CPU7_SCALING_CUR_FREQ] = "2956800"
            files[TelemetryParsers.CPU7_SCALING_MAX_FREQ] = "3187200"
            files[TelemetryParsers.CPU7_DCVSH_FREQ_LIMIT] = "2092800"
        }
        val collector = TelemetryCollector(ds, scope = this, ioDispatcher = dispatcher)
        collector.pollHardwareMetricsOnce(useScalingFreq = true)
        assertEquals(2092.8f, collector.snapshot.value.cpuCurFreqMhz, 0.01f)
        ds.files.remove(TelemetryParsers.CPU7_DCVSH_FREQ_LIMIT)
        collector.pollHardwareMetricsOnce(useScalingFreq = true)
        assertEquals(2956.8f, collector.snapshot.value.cpuCurFreqMhz, 0.01f)
    }

    @Test
    fun `CPU gauge follows the next core while the fastest one is offline`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ds = FakeTelemetryDataSource().apply {
            files[TelemetryParsers.CPU7_INFO_CUR_FREQ] = "595200"
            files[TelemetryParsers.CPU7_ONLINE] = "1"
        }
        val collector = TelemetryCollector(ds, scope = this, ioDispatcher = dispatcher)
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(595.2f, collector.snapshot.value.cpuCurFreqMhz, 0.01f)

        // As the Thor reads with core 7 offline: no clock, an old scaling value and no limit.
        ds.files[TelemetryParsers.CPU7_ONLINE] = "0\n"
        ds.files[TelemetryParsers.CPU7_INFO_CUR_FREQ] = "<unknown>"
        ds.files[TelemetryParsers.CPU7_SCALING_CUR_FREQ] = "3187200"
        ds.files[TelemetryParsers.CPU3_INFO_CUR_FREQ] = "1171200"
        ds.files[TelemetryParsers.CPU3_SCALING_CUR_FREQ] = "2803200"
        ds.files[TelemetryParsers.CPU3_DCVSH_FREQ_LIMIT] = "2016000"
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(1171.2f, collector.snapshot.value.cpuCurFreqMhz, 0.01f)
        collector.pollHardwareMetricsOnce(useScalingFreq = true)
        assertEquals(2016f, collector.snapshot.value.cpuCurFreqMhz, 0.01f)
    }

    @Test
    fun `hardware metrics poll reads all sysfs and procfs nodes in one batched call`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ds = FakeTelemetryDataSource().apply {
            files[TelemetryParsers.THERMAL_ZONE_48_TYPE] = "cpuss-0-usr"
            files[TelemetryParsers.THERMAL_ZONE_48_TEMP] = "61200"
            files[TelemetryParsers.CPU7_INFO_CUR_FREQ] = "2400000"
            files[TelemetryParsers.CPU7_INFO_MAX_FREQ] = "3187200"
            files[TelemetryParsers.GPU_CUR_FREQ] = "525000000"
            files[TelemetryParsers.GPU_MAX_FREQ] = "680000000"
            files[TelemetryParsers.BATTERY_CURRENT_NOW] = "-1500000"
            files[TelemetryParsers.BATTERY_VOLTAGE_NOW] = "4000000"
            files[TelemetryParsers.PROC_MEMINFO] = "MemTotal: 10000000 kB\nMemAvailable: 5000000 kB\n"
            systemMemory = SystemMemoryBytes(11_520_000_000L, 5_000_000_000L)
        }
        val collector = TelemetryCollector(ds, scope = this, ioDispatcher = dispatcher)

        // First poll includes thermal_zone48/type + temp + 11 metrics in 1 batch, 0 individual reads.
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(1, ds.batchCalls.size)
        assertEquals(13, ds.batchCalls[0].size)
        assertTrue(ds.singleCalls.isEmpty())

        // Subsequent poll skips thermal_zone48/type -> 12 paths in 1 batch, 0 individual reads.
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(2, ds.batchCalls.size)
        assertEquals(12, ds.batchCalls[1].size)
        assertTrue(ds.singleCalls.isEmpty())
    }

    @Test
    fun `update polls only visible telemetry cards and preserves active card on layout change`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ds = FakeTelemetryDataSource().apply {
            files[TelemetryParsers.THERMAL_ZONE_48_TYPE] = "cpuss-0-usr"
            files[TelemetryParsers.THERMAL_ZONE_48_TEMP] = "58000"
            files[TelemetryParsers.CPU7_INFO_CUR_FREQ] = "2400000"
            files[TelemetryParsers.CPU7_INFO_MAX_FREQ] = "3187200"
            files[TelemetryParsers.GPU_CUR_FREQ] = "525000000"
            files[TelemetryParsers.GPU_MAX_FREQ] = "680000000"
            files[TelemetryParsers.BATTERY_CURRENT_NOW] = "-1500000"
            files[TelemetryParsers.BATTERY_VOLTAGE_NOW] = "4000000"
            files[TelemetryParsers.PROC_MEMINFO] = "MemTotal: 10000000 kB\nMemAvailable: 5000000 kB\n"
            systemMemory = SystemMemoryBytes(11_520_000_000L, 5_000_000_000L)
            fanSpeedRatio = 0.5f
            perGameFps = 60f
        }
        val collector = TelemetryCollector(ds, scope = this, ioDispatcher = dispatcher)

        // Readouts only: hardware polls, FPS never polls.
        collector.update(
            pollFps = false,
            pollHardware = true,
            accurateGameFps = { true },
            cpuFreqScalingMode = { false },
            peakRefreshRate = { 120 },
        )
        advanceTimeBy(2_100L)
        runCurrent()
        assertFalse(collector.isFpsRunning)
        assertTrue(collector.isHardwareRunning)
        assertEquals(0, ds.perGameFpsCalls)
        assertEquals(0, ds.flipCalls)
        assertTrue(ds.batchCalls.size >= 2)
        assertTrue(ds.fanCalls >= 2)
        assertEquals(2400f, collector.snapshot.value.cpuCurFreqMhz, 0.5f)

        // Enable FPS card alongside Readouts: both run.
        collector.update(
            pollFps = true,
            pollHardware = true,
            accurateGameFps = { true },
            cpuFreqScalingMode = { false },
            peakRefreshRate = { 120 },
        )
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(collector.isFpsRunning)
        assertTrue(collector.isHardwareRunning)
        assertTrue(ds.perGameFpsCalls >= 2)
        assertEquals(60, collector.snapshot.value.fps)
        val graphBeforeHideReadouts = collector.snapshot.value.frameTimesMs
        assertTrue(graphBeforeHideReadouts.isNotEmpty())

        // Hide Readouts while FPS stays visible: hardware stops & zeroes, FPS graph stays intact.
        val batchCountAtHide = ds.batchCalls.size
        val fanCountAtHide = ds.fanCalls
        collector.update(
            pollFps = true,
            pollHardware = false,
            accurateGameFps = { true },
            cpuFreqScalingMode = { false },
            peakRefreshRate = { 120 },
        )
        assertFalse(collector.isHardwareRunning)
        assertTrue(collector.isFpsRunning)
        assertEquals(0f, collector.snapshot.value.cpuCurFreqMhz, 0.001f)
        assertEquals(0f, collector.snapshot.value.gpuCurFreqMhz, 0.001f)
        assertEquals(graphBeforeHideReadouts, collector.snapshot.value.frameTimesMs)

        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(batchCountAtHide, ds.batchCalls.size)
        assertEquals(fanCountAtHide, ds.fanCalls)

        collector.stop()
    }

    @Test
    fun `total memory is asked for once and free memory comes from meminfo`() = runTest {
        val source = FakeTelemetryDataSource().apply {
            systemMemory = SystemMemoryBytes(11_520_000_000L, 5_000_000_000L)
            files[TelemetryParsers.PROC_MEMINFO] = "MemTotal: 1000 kB\nMemAvailable: 500 kB\n"
        }
        val collector = TelemetryCollector(source, backgroundScope, StandardTestDispatcher(testScheduler))

        repeat(5) { collector.pollHardwareMetricsOnce(useScalingFreq = false) }
        assertEquals(1, source.systemMemoryCalls)
        assertEquals(12f, collector.snapshot.value.ramTotalGb, 0.01f)
        assertEquals(6f, collector.snapshot.value.ramUsedGb, 0.01f)

        // Without meminfo Android's own free memory is the reading, so it has to be fresh.
        source.files.remove(TelemetryParsers.PROC_MEMINFO)
        source.systemMemory = SystemMemoryBytes(11_520_000_000L, 2_880_000_000L)
        collector.pollHardwareMetricsOnce(useScalingFreq = false)
        assertEquals(9f, collector.snapshot.value.ramUsedGb, 0.01f)
    }

    @Test
    fun `unreadable meminfo shows Android's own fresh memory`() = runTest {
        val invalidReadings = listOf(
            "garbage",
            "MemTotal: 1000 kB\n",
            "MemTotal: 0 kB\nMemAvailable: 0 kB\n",
            "MemTotal: 1000 kB\nMemAvailable: 1001 kB\n",
        )
        for (broken in invalidReadings) {
            val source = FakeTelemetryDataSource().apply {
                systemMemory = SystemMemoryBytes(11_520_000_000L, 5_760_000_000L)
                files[TelemetryParsers.PROC_MEMINFO] = "MemTotal: 1000 kB\nMemAvailable: 500 kB\n"
            }
            val collector = TelemetryCollector(source, backgroundScope, StandardTestDispatcher(testScheduler))
            collector.pollHardwareMetricsOnce(useScalingFreq = false)
            assertEquals(6f, collector.snapshot.value.ramUsedGb, 0.01f)

            source.files[TelemetryParsers.PROC_MEMINFO] = broken
            source.systemMemory = SystemMemoryBytes(11_520_000_000L, 2_880_000_000L)
            collector.pollHardwareMetricsOnce(useScalingFreq = false)
            assertEquals(broken, 9f, collector.snapshot.value.ramUsedGb, 0.01f)
        }
    }
}
