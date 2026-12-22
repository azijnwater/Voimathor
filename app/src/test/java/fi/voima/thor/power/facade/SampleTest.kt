package fi.voima.thor.power.facade

import fi.voima.thor.power.device.CoreTimes
import fi.voima.thor.power.device.FakeFs
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanNodes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
        files[FanNodes.SPEED] = "3200"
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

    @Test fun cpuClockIsCappedByTheLmhLimitAndFallsBackWithoutIt() {
        fs.files["/sys/devices/system/cpu/cpu3/dcvsh_freq_limit"] = "1497600"
        fs.files["/sys/devices/system/cpu/cpu0/dcvsh_freq_limit"] = "2265600"
        val s = paths.parse(paths.paths.map { fs.read(it).orEmpty() })
        // policy3 asks for 2016 MHz but LMh holds it at 1497; policy0 runs under its cap.
        assertEquals(mapOf(0 to 1804, 3 to 1497), s.cpuMhz)
        val ui = paths.parse(paths.uiPathsNoRpm.map { fs.read(it).orEmpty() }, hasRpm = false)
        assertEquals(mapOf(0 to 1804, 3 to 1497), ui.cpuMhz)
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

    @Test fun onDirectPowerTheDrawIsTheUsbInput() {
        fs.files[UsbInput.CURRENT] = "1800000"
        fs.files[UsbInput.VOLTAGE] = "5000000"
        var battery = BatteryNow(100, 0, 4_400, plugged = true)
        val sampler = Sampler(
            paths = { paths },
            helper = { p -> p.map { fs.read(it).orEmpty() } },
            direct = { p -> p.map { "" } },
            battery = { battery },
            thermal = { 0 },
            fps = { null },
            now = { 0L },
            freshMs = 0,
        )
        assertEquals(9.0, sampler.read().drawW!!, 1e-9)
        // Charging the battery: the USB input includes the charge power, so the draw stays unknown.
        battery = BatteryNow(80, 1_500_000, 4_200, plugged = true)
        assertNull(sampler.read().drawW)
        // On battery the draw is the battery's.
        battery = BatteryNow(80, -2_000_000, 4_000, plugged = false)
        assertEquals(8.0, sampler.read().drawW!!, 1e-9)
        // Bypass with an unreadable USB node keeps the battery's reading.
        fs.files.remove(UsbInput.CURRENT)
        battery = BatteryNow(100, 0, 4_400, plugged = true)
        assertEquals(0.0, sampler.read().drawW!!, 1e-9)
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

    @Test fun samplerUsesNativeCoreInBackgroundAndSkipsHelper() {
        var now = 0L
        var nativeCalls = 0
        var helperCalls = 0
        var nativeAvailable = true
        val sampler = Sampler(
            paths = { paths },
            helper = { p -> helperCalls++; p.map { fs.read(it).orEmpty() } },
            direct = { p -> p.map { "" } },
            battery = { BatteryNow(77, -1_000_000, 4_000, false) },
            thermal = { 1 },
            fps = { null },
            now = { now },
            nativeCore = {
                nativeCalls++
                if (!nativeAvailable) {
                    null
                } else {
                    val tick = nativeCalls.toLong()
                    NativeCoreReading(
                        sample = PowerSample(gpuBusy = 42, cpuC = 58, gpuC = 47, fanPercent = 50, skinC = 36.5),
                        stat = mapOf(0 to CoreTimes(busy = tick * 50, total = tick * 100)),
                    )
                }
            },
        )

        val s1 = sampler.take()
        assertEquals(1, nativeCalls)
        assertEquals(0, helperCalls)
        assertEquals(58, s1.cpuC)
        assertEquals(42, s1.gpuBusy)
        assertEquals(36.5, s1.skinC!!, 1e-6)
        assertTrue(s1.coreBusy.isEmpty())

        now += 1_000
        val s2 = sampler.take()
        assertEquals(2, nativeCalls)
        assertEquals(0, helperCalls)
        assertEquals(mapOf(0 to 50), s2.coreBusy)

        // When nativeCore returns null, Sampler falls back to helper seamlessly.
        now += 1_000
        nativeAvailable = false
        val s3 = sampler.take()
        assertEquals(3, nativeCalls)
        assertEquals(1, helperCalls)
        assertEquals(55, s3.cpuC)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun timerSleepsWithTheScreenEvenWhenFanAndOverlayStaySubscribed() = runTest {
        val sampler = Sampler(
            paths = { paths }, helper = { null }, direct = { emptyList() },
            battery = { null }, thermal = { 0 }, fps = { null }, now = { 0L },
        )
        val screen = MutableStateFlow(false)
        val changes = mutableListOf<Boolean>()
        backgroundScope.launch { sampler.needsTimer(screen).collect { changes.add(it) } }
        val overlay = backgroundScope.launch { sampler.sample.collect {} }
        runCurrent()
        assertEquals(listOf(false), changes)
        screen.value = true
        runCurrent()
        val fan = backgroundScope.launch { sampler.sampleWithRpm.collect {} }
        runCurrent()
        assertEquals(listOf(false, true), changes)
        screen.value = false
        runCurrent()
        assertEquals(false, changes.last())
        overlay.cancel()
        runCurrent()
        screen.value = true
        runCurrent()
        assertEquals(true, changes.last())
        fan.cancel()
        runCurrent()
        assertEquals(listOf(false, true, false, true, false), changes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun samplerSkipsNativeCoreWhenUiIsCollecting() = runTest {
        var now = 0L
        var nativeCalls = 0
        var helperCalls = 0
        val sampler = Sampler(
            paths = { paths },
            helper = { p -> helperCalls++; p.map { fs.read(it).orEmpty() } },
            direct = { p -> p.map { "" } },
            battery = { BatteryNow(80, -1_000_000, 4_000, false) },
            thermal = { 0 },
            fps = { null },
            now = { now },
            nativeCore = { nativeCalls++; NativeCoreReading(PowerSample(cpuC = 99), null) },
        )

        val job = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sample.collect {} }
        try {
            val s = sampler.take()
            assertEquals(0, nativeCalls)
            assertEquals(1, helperCalls)
            assertEquals(mapOf(0 to 1804, 3 to 2016), s.cpuMhz)
            assertEquals(492, s.gpuMhz)
        } finally {
            job.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun samplerReadsFanTachometerOnlyWhileRpmCollectorIsActive() = runTest {
        var now = 0L
        val requestedBatches = mutableListOf<List<String>>()
        val sampler = Sampler(
            paths = { paths },
            helper = { p ->
                requestedBatches += p
                p.map { fs.read(it).orEmpty() }
            },
            direct = { p -> p.map { "" } },
            battery = { BatteryNow(80, -1_000_000, 4_000, false) },
            thermal = { 0 },
            fps = { null },
            now = { now },
        )

        // Non-RPM UI collector (Home, Performance, Device, in-game overlay): never requests FanNodes.SPEED.
        val uiJob = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sample.collect {} }
        try {
            val s1 = sampler.take()
            assertEquals(paths.uiPathsNoRpm, requestedBatches.last())
            assertFalse(FanNodes.SPEED in requestedBatches.last())
            assertNull(s1.fanRpm)

            // Entering FanPage (collecting sampleWithRpm) requests FanNodes.SPEED immediately.
            now += 1_000
            val rpmJob = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sampleWithRpm.collect {} }
            try {
                val s2 = sampler.take()
                assertEquals(paths.paths, requestedBatches.last())
                assertTrue(FanNodes.SPEED in requestedBatches.last())
                assertEquals(3200, s2.fanRpm)

                // Within RPM_POLL_MS (5 s), tachometer is NOT re-read and cached RPM is preserved.
                now += 1_000
                val s3 = sampler.take()
                assertEquals(paths.uiPathsNoRpm, requestedBatches.last())
                assertEquals(3200, s3.fanRpm)

                // After RPM_POLL_MS, tachometer is read again.
                now += Sampler.RPM_POLL_MS
                val s4 = sampler.take()
                assertTrue(FanNodes.SPEED in requestedBatches.last())
                assertEquals(3200, s4.fanRpm)
            } finally {
                rpmJob.cancel()
            }

            // Leaving FanPage while another UI collector remains stops tachometer reads again.
            now += Sampler.RPM_POLL_MS + 1_000
            val s5 = sampler.take()
            assertEquals(paths.uiPathsNoRpm, requestedBatches.last())
            assertFalse(FanNodes.SPEED in requestedBatches.last())
            assertNull(s5.fanRpm)
        } finally {
            uiJob.cancel()
        }
    }

    @Test fun parseRejectsCorruptThermalSentinelsAndMalformedGpuBusy() {
        fs.files["/sys/class/thermal/thermal_zone0/temp"] = "9999999"
        fs.files["/sys/class/thermal/thermal_zone1/temp"] = "72"
        fs.files["/sys/class/thermal/thermal_zone2/temp"] = "-273000"
        fs.files["/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage"] = "-15 %"
        val s = paths.parse(paths.paths.map { fs.read(it).orEmpty() })
        assertEquals(72, s.cpuC)
        assertNull(s.gpuC)
        assertNull(s.gpuBusy)
        assertEquals(Int.MAX_VALUE, SamplePaths.parseLeadingInt("999999999999999"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun uiCollectorUpgradesFreshBackgroundSampleImmediately() = runTest {
        var now = 0L
        var calls = 0
        val sampler = Sampler(
            paths = { paths },
            helper = { p -> calls++; p.map { fs.read(it).orEmpty() } },
            direct = { p -> p.map { "" } },
            battery = { BatteryNow(80, -1_000_000, 4_000, false) },
            thermal = { 0 },
            fps = { null },
            now = { now },
        )
        // Background tick reads corePaths only (no CPU/GPU clocks).
        val bg = sampler.take()
        assertTrue(bg.cpuMhz.isEmpty())
        assertNull(bg.gpuMhz)
        assertEquals(1, calls)

        // 100 ms later (< freshMs), UI opens: must not reuse the incomplete background sample.
        now += 100
        val uiJob = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sample.collect {} }
        try {
            val ui = sampler.take()
            assertEquals(2, calls)
            assertEquals(mapOf(0 to 1804, 3 to 2016), ui.cpuMhz)
            assertEquals(492, ui.gpuMhz)
        } finally {
            uiJob.cancel()
        }
    }

    @Test fun incompleteEarlyBootSamplePathsBacksOffThenRecoversWhenSysfsPopulates() {
        var now = 0L
        var resolves = 0
        // Policies present, but thermal zones and GPU dir not yet populated on early boot.
        val partialPaths = SamplePaths(listOf(0, 3), gpuDir = null, cpuZones = emptyList(), gpuZones = emptyList())
        val sampler = Sampler(
            paths = { if (++resolves == 1) partialPaths else paths },
            helper = { p -> p.map { fs.read(it).orEmpty() } },
            direct = { p -> p.map { "" } },
            battery = { BatteryNow(80, -1_000_000, 4_000, false) },
            thermal = { 0 },
            fps = { null },
            now = { now },
        )
        // First tick gets partial paths (no cpuC yet).
        val first = sampler.take()
        assertNull(first.cpuC)
        assertEquals(1, resolves)

        // Within RESOLVE_RETRY_MS, steady 1 s ticks must not re-scan sysfs.
        for (i in 1..5) {
            now += 1_000L
            sampler.take()
        }
        assertEquals("must not re-resolve inside retry interval", 1, resolves)

        // Once RESOLVE_RETRY_MS elapses, retries, gets complete paths, and stops retrying.
        now = Sampler.RESOLVE_RETRY_MS
        val recovered = sampler.take()
        assertEquals(55, recovered.cpuC)
        assertEquals(43, recovered.gpuBusy)
        assertEquals(2, resolves)

        now += Sampler.RESOLVE_RETRY_MS * 2
        assertEquals(55, sampler.take().cpuC)
        assertEquals("complete SamplePaths must not re-resolve again", 2, resolves)
    }

    @Test fun aPartialRescanKeepsWorkingSensorsAndReadsFreshTemperatures() {
        var now = 0L
        val sampler = Sampler(
            paths = { if (now == 0L) paths.copy(gpuDir = null) else paths.copy(cpuZones = emptyList()) },
            helper = { files -> files.map { fs.read(it).orEmpty() } },
            direct = { files -> files.map { "" } },
            battery = { null },
            thermal = { 0 },
            fps = { null },
            now = { now },
        )
        assertEquals(55, sampler.take().cpuC)
        fs.files["/sys/class/thermal/thermal_zone1/temp"] = "62000"
        now = Sampler.RESOLVE_RETRY_MS
        val after = sampler.take()
        assertEquals(43, after.gpuBusy)
        assertEquals(62, after.cpuC)
    }

    @Test fun permanentlyEmptySamplePathsStopsRetryingAfterBoundedAttempts() {
        var now = 0L
        var resolves = 0
        val emptyPaths = SamplePaths(emptyList(), null, emptyList(), emptyList())
        val sampler = Sampler(
            paths = { resolves++; emptyPaths },
            helper = { p -> p.map { "" } },
            direct = { p -> p.map { "" } },
            battery = { BatteryNow(80, -1_000_000, 4_000, false) },
            thermal = { 0 },
            fps = { null },
            now = { now },
        )
        // Simulate 2 minutes of 1 s ticks on a device with no readable sysfs paths.
        for (sec in 0..120) {
            now = sec * 1_000L
            sampler.take()
        }
        assertEquals("must cap retries when no paths can ever be found", Sampler.MAX_RESOLVE_ATTEMPTS, resolves)
    }
}
