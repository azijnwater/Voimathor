package fi.voima.thor.power.facade

import fi.voima.thor.power.device.CoreTimes
import fi.voima.thor.power.device.FakeFs
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.ProcMeminfo
import fi.voima.thor.power.device.ProcStat
import fi.voima.thor.power.engine.FanProfiles
import fi.voima.thor.power.engine.FanWant
import fi.voima.thor.power.engine.ScreenOffGuard
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.PowerSettings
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

    /** A limit steers by this, so a part of the draw must not pass for all of it. */
    @Test fun theWholeDrawIsKnownOnBatteryAndOnDirectPowerOnly() {
        fs.files[UsbInput.CURRENT] = "1800000"
        fs.files[UsbInput.VOLTAGE] = "5000000"
        var battery: BatteryNow? = BatteryNow(80, -2_000_000, 4_000, plugged = false)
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
        assertEquals(8.0, sampler.read().wholeDrawW!!, 1e-9)
        battery = BatteryNow(100, 0, 4_400, plugged = true)
        assertEquals("direct power", 9.0, sampler.read().wholeDrawW!!, 1e-9)

        battery = BatteryNow(80, 1_500_000, 4_200, plugged = true)
        assertNull("charging", sampler.read().wholeDrawW)
        battery = BatteryNow(80, -1_000_000, 4_000, plugged = true)
        assertNull("a weak charger, with the battery giving the rest", sampler.read().wholeDrawW)
        battery = BatteryNow(80, 0, 4_000, plugged = false)
        assertNull("a Thor that runs draws something", sampler.read().wholeDrawW)
        battery = null
        assertNull(sampler.read().wholeDrawW)
        fs.files.remove(UsbInput.CURRENT)
        battery = BatteryNow(100, 0, 4_400, plugged = true)
        assertNull("direct power with an unreadable USB node", sampler.read().wholeDrawW)
    }

    @Test fun onAWeakChargerTheDrawShownHasBothParts() {
        fs.files[UsbInput.CURRENT] = "1200000"
        fs.files[UsbInput.VOLTAGE] = "5000000"
        val sampler = Sampler(
            paths = { paths },
            helper = { p -> p.map { fs.read(it).orEmpty() } },
            direct = { p -> p.map { "" } },
            battery = { BatteryNow(80, -800_000, 4_000, plugged = true) },
            thermal = { 0 },
            fps = { null },
            now = { 0L },
            freshMs = 0,
        )
        val fan = sampler.read()
        assertEquals("6 W from USB and 3.2 W from the battery", 9.2, sampler.sample.value.watts!!, 1e-9)
        assertFalse(sampler.sample.value.charging)
        assertEquals("the fan gets what it got before", 3.2, fan.drawW!!, 1e-9)
        assertTrue("and knows that it is a part", fan.drawIsPart)
        fs.files.remove(UsbInput.CURRENT)
        val unread = sampler.read()
        assertNull("the battery's part alone isn't the draw", sampler.sample.value.watts)
        assertEquals(3.2, unread.drawW!!, 1e-9)
        assertTrue(unread.drawIsPart)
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
            assertEquals(
                paths.uiPaths(hasRpm = false, hasMeminfo = false, hasFanPeriod = true, hasGpuCurFreq = true),
                requestedBatches.last(),
            )
            assertFalse(FanNodes.SPEED in requestedBatches.last())
            assertNull(s1.fanRpm)

            // Entering FanPage (collecting sampleWithRpm) requests FanNodes.SPEED immediately.
            now += 1_000
            val rpmJob = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sampleWithRpm.collect {} }
            try {
                val s2 = sampler.take()
                assertEquals(
                    paths.uiPaths(hasRpm = true, hasMeminfo = false, hasFanPeriod = false, hasGpuCurFreq = false),
                    requestedBatches.last(),
                )
                assertTrue(FanNodes.SPEED in requestedBatches.last())
                assertEquals(3200, s2.fanRpm)

                // Within RPM_POLL_MS (5 s), tachometer is NOT re-read and cached RPM is preserved.
                now += 1_000
                val s3 = sampler.take()
                assertEquals(
                    paths.uiPaths(hasRpm = false, hasMeminfo = false, hasFanPeriod = false, hasGpuCurFreq = false),
                    requestedBatches.last(),
                )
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
            assertEquals(
                paths.uiPaths(hasRpm = false, hasMeminfo = false, hasFanPeriod = false, hasGpuCurFreq = false),
                requestedBatches.last(),
            )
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
        assertNull(s.aynCpuC)
        assertEquals(72, s.shownCpuC)
        assertNull(s.gpuC)
        assertNull(s.gpuBusy)
        assertEquals(Int.MAX_VALUE, SamplePaths.parseLeadingInt("999999999999999"))
    }

    @Test fun parseExtractsAynZone48WhileKeepingHottestCoreForGuards() {
        val with48 = paths.copy(
            cpuZones = listOf(
                "/sys/class/thermal/thermal_zone0/temp",
                "/sys/class/thermal/thermal_zone48/temp",
                "/sys/class/thermal/thermal_zone1/temp",
            ),
        )
        fs.files["/sys/class/thermal/thermal_zone0/temp"] = "81000"
        fs.files["/sys/class/thermal/thermal_zone48/temp"] = "79000"
        fs.files["/sys/class/thermal/thermal_zone1/temp"] = "87000"

        val ui = with48.parse(with48.paths.map { fs.read(it).orEmpty() })
        assertEquals(87, ui.cpuC)
        assertEquals(79, ui.aynCpuC)
        assertEquals(79, ui.shownCpuC)
        assertEquals(87, ui.readings().cpuC)

        val core = with48.parseCore(with48.corePaths.map { fs.read(it).orEmpty() })
        assertEquals(87, core.cpuC)
        assertEquals(79, core.aynCpuC)
        assertEquals(79, core.shownCpuC)
        assertEquals(87, core.readings().cpuC)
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun defaultOverlaySamplingTrimsMeminfoChargeCounterFanPeriodAndGpuCurFreqOver30Ticks() = runTest {
        fs.files[ProcMeminfo.PATH] = "MemTotal:       16384000 kB\nMemAvailable:    8192000 kB\n"
        fs.files["/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq"] = "492000000"
        var now = 0L
        var overlayVisible = true
        var elements = PowerSettings.DEFAULT_ELEMENTS
        var meminfoReads = 0
        var fanPeriodReads = 0
        var gpuCurFreqReads = 0
        var chargeCounterCalls = 0
        val curFreqPath = "${paths.gpuDir}/devfreq/cur_freq"

        val sampler = Sampler(
            paths = { paths },
            helper = { req ->
                if (ProcMeminfo.PATH in req) meminfoReads++
                if (FanNodes.PERIOD in req) fanPeriodReads++
                if (curFreqPath in req) gpuCurFreqReads++
                req.map { fs.read(it).orEmpty() }
            },
            direct = { req -> req.map { "" } },
            battery = { BatteryNow(80, -1_500_000, 4_000, plugged = false) },
            thermal = { 0 },
            fps = { 60.0 },
            now = { now },
            needRam = { overlayVisible && OverlayElement.RAM in elements },
            needChargeUah = { overlayVisible && OverlayElement.TIME_LEFT in elements },
            chargeUah = { chargeCounterCalls++; 4_500_000L },
        )

        val job = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sample.collect {} }
        try {
            repeat(30) { tick ->
                now = tick * 1_000L
                val s = sampler.take()
                assertEquals(mapOf(0 to 1804, 3 to 2016), s.cpuMhz)
                assertEquals(492, s.gpuMhz)
                assertEquals(50, s.fanPercent)
                assertNull(s.ram)
                assertNull(s.chargeUah)
            }
            assertEquals("/proc/meminfo reads with default overlay", 0, meminfoReads)
            assertEquals("CHARGE_COUNTER calls with default overlay", 0, chargeCounterCalls)
            assertEquals("FanNodes.PERIOD reads over 30 ticks", 1, fanPeriodReads)
            assertEquals("devfreq/cur_freq reads over 30 ticks", 1, gpuCurFreqReads)

            // Dynamically enabling RAM and TIME_LEFT immediately re-enables both reads (even within freshMs).
            elements = PowerSettings.DEFAULT_ELEMENTS + OverlayElement.RAM
            now += 100
            val withRam = sampler.take()
            assertEquals(1, meminfoReads)
            assertEquals(0, chargeCounterCalls)
            assertEquals(16_384_000L, withRam.ram?.totalKb)
            assertNull(withRam.chargeUah)

            elements = elements + OverlayElement.TIME_LEFT
            now += 100
            val withBoth = sampler.take()
            assertEquals(2, meminfoReads)
            assertEquals(1, chargeCounterCalls)
            assertEquals(16_384_000L, withBoth.ram?.totalKb)
            assertEquals(4_500_000L, withBoth.chargeUah)

            // Hiding the overlay (e.g. an app UI page still collects sample) immediately stops both reads.
            overlayVisible = false
            now += 1_000
            val uiOnly = sampler.take()
            assertEquals(2, meminfoReads)
            assertEquals(1, chargeCounterCalls)
            assertNull(uiOnly.ram)
            assertNull(uiOnly.chargeUah)
        } finally {
            job.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun fanPeriodCachesFirstSuccessfulPrivilegedReadAndSurvivesUnprivilegedDiscovery() = runTest {
        // Simulate unprivileged SamplePaths.resolve(): FanNodes.PERIOD unreadable at discovery -> defaults to 50_000.
        val unprivPaths = paths.copy(fanPeriod = FanNodes.PERIOD_DEFAULT)
        fs.files[FanNodes.DUTY] = "30000"
        var now = 0L
        var periodReadable = false
        var periodReads = 0
        var nativeSeenPeriod: Int? = null

        val sampler = Sampler(
            paths = { unprivPaths },
            helper = { req ->
                if (FanNodes.PERIOD in req) periodReads++
                req.map { path ->
                    if (path == FanNodes.PERIOD) (if (periodReadable) "60000" else "") else fs.read(path).orEmpty()
                }
            },
            direct = { req -> req.map { "" } },
            battery = { null },
            thermal = { 0 },
            fps = { null },
            now = { now },
            nativeCore = { p ->
                nativeSeenPeriod = p.fanPeriod
                NativeCoreReading(PowerSample(fanPercent = FanNodes.percent(30_000, p.fanPeriod)), null)
            },
        )

        val job = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sample.collect {} }
        try {
            // Tick 1: privileged read of PERIOD fails/blank -> falls back to default 50_000 and does NOT cache.
            val s1 = sampler.take()
            assertEquals(1, periodReads)
            assertEquals(60, s1.fanPercent)

            // Tick 2: privileged read succeeds with 60_000 -> cached, fanPercent = 30_000 / 60_000 = 50 %.
            periodReadable = true
            now += 1_000
            val s2 = sampler.take()
            assertEquals(2, periodReads)
            assertEquals(50, s2.fanPercent)

            // Ticks 3..10: FanNodes.PERIOD is dropped from batches and cached 60_000 stays in use.
            repeat(8) {
                now += 1_000
                assertEquals(50, sampler.take().fanPercent)
            }
            assertEquals(2, periodReads)
        } finally {
            job.cancel()
        }

        // Background nativeCore also receives the cached privileged fanPeriod.
        now += 1_000
        val bg = sampler.take()
        assertEquals(60_000, nativeSeenPeriod)
        assertEquals(50, bg.fanPercent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun gpuCurFreqIsDroppedAfterGpuClkSucceedsAndReprobedIfGpuClkFails() = runTest {
        val gpuClkPath = "${paths.gpuDir}/gpuclk"
        val curFreqPath = "${paths.gpuDir}/devfreq/cur_freq"
        fs.files[gpuClkPath] = "492000000"
        fs.files[curFreqPath] = "370000000"
        var now = 0L
        var curFreqReads = 0

        val sampler = Sampler(
            paths = { paths },
            helper = { req ->
                if (curFreqPath in req) curFreqReads++
                req.map { fs.read(it).orEmpty() }
            },
            direct = { req -> req.map { "" } },
            battery = { null },
            thermal = { 0 },
            fps = { null },
            now = { now },
        )

        val job = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sample.collect {} }
        try {
            // Tick 1 probes both and confirms gpuclk.
            assertEquals(492, sampler.take().gpuMhz)
            assertEquals(1, curFreqReads)

            // Tick 2 drops devfreq/cur_freq.
            now += 1_000
            assertEquals(492, sampler.take().gpuMhz)
            assertEquals(1, curFreqReads)

            // Tick 3: gpuclk goes blank -> gpuClkConfirmed resets so next tick re-probes both.
            fs.files[gpuClkPath] = ""
            now += 1_000
            assertNull(sampler.take().gpuMhz)
            assertEquals(1, curFreqReads)

            // Tick 4: re-probes devfreq/cur_freq and recovers 370 MHz.
            now += 1_000
            assertEquals(370, sampler.take().gpuMhz)
            assertEquals(2, curFreqReads)

            // Tick 5: gpuclk works again -> confirmed once more; tick 6 drops devfreq/cur_freq again.
            fs.files[gpuClkPath] = "550000000"
            now += 1_000
            assertEquals(550, sampler.take().gpuMhz)
            assertEquals(3, curFreqReads)

            now += 1_000
            assertEquals(550, sampler.take().gpuMhz)
            assertEquals(3, curFreqReads)
        } finally {
            job.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun needsTimerSuppressesDuplicateTimerWhileEngineIsTicking() = runTest {
        val sampler = Sampler(
            paths = { paths }, helper = { null }, direct = { emptyList() },
            battery = { null }, thermal = { 0 }, fps = { null }, now = { 0L },
        )
        val screen = MutableStateFlow(true)
        val engineTicking = MutableStateFlow(false)
        val changes = mutableListOf<Boolean>()
        backgroundScope.launch { sampler.needsTimer(screen, engineTicking).collect { changes.add(it) } }
        val overlay = backgroundScope.launch { sampler.sample.collect {} }
        runCurrent()
        assertEquals(listOf(true), changes)

        engineTicking.value = true
        runCurrent()
        assertEquals(listOf(true, false), changes)

        engineTicking.value = false
        runCurrent()
        assertEquals(listOf(true, false, true), changes)

        screen.value = false
        runCurrent()
        assertEquals(listOf(true, false, true, false), changes)

        overlay.cancel()
        runCurrent()
    }

    @Test fun screenOffThermalReadSkipsNonThermalPathsBatteryCurrentAndUsbInputOnBypass() {
        val fullFs = FakeThor.fs().apply {
            files["/sys/class/thermal/thermal_zone0/type"] = "cpu-0-0"
            files["/sys/class/thermal/thermal_zone1/type"] = "cpuss-1"
            files["/sys/class/thermal/thermal_zone2/type"] = "gpuss-0"
            files["/sys/class/thermal/thermal_zone3/type"] = "battery"
            files["/sys/class/thermal/thermal_zone4/type"] = "xo-therm"
            files["/sys/class/thermal/thermal_zone0/temp"] = "42000"
            files["/sys/class/thermal/thermal_zone1/temp"] = "44000"
            files["/sys/class/thermal/thermal_zone2/temp"] = "41000"
            files["/sys/class/thermal/thermal_zone3/temp"] = "31500"
            files["/sys/class/thermal/thermal_zone4/temp"] = "38000"
            files["/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage"] = "18 %"
            files[FanNodes.DUTY] = "15000"
            files[ProcStat.PATH] = "cpu  100 0 50 850 0 0 0 0\ncpu0 50 0 25 425 0 0 0 0\n"
            files[UsbInput.CURRENT] = "1200000"
            files[UsbInput.VOLTAGE] = "5000000"
        }
        val fullPaths = SamplePaths.resolve(fullFs)
        var now = 0L
        var thermalStatus = 0
        var batteryNow = BatteryNow(percent = 100, currentUa = 0, voltageMv = 4_400, plugged = true, tempC = 31.0)
        var batterySticky: BatteryThermal? = BatteryThermal(plugged = true, tempC = 31.0)

        var helperRoundTrips = 0
        var procStatReads = 0
        var gpuBusyReads = 0
        var fanDutyReads = 0
        var usbInputRoundTrips = 0
        var batteryCurrentIpcs = 0
        var batteryThermalReads = 0

        fun resetCounters() {
            helperRoundTrips = 0
            procStatReads = 0
            gpuBusyReads = 0
            fanDutyReads = 0
            usbInputRoundTrips = 0
            batteryCurrentIpcs = 0
            batteryThermalReads = 0
        }

        val sampler = Sampler(
            paths = { fullPaths },
            helper = { req ->
                helperRoundTrips++
                if (req == UsbInput.PATHS) usbInputRoundTrips++
                if (ProcStat.PATH in req) procStatReads++
                if (req.any { it.endsWith("gpu_busy_percentage") }) gpuBusyReads++
                if (FanNodes.DUTY in req) fanDutyReads++
                req.map { fullFs.read(it).orEmpty() }
            },
            direct = { req -> req.map { "" } },
            battery = {
                batteryCurrentIpcs++
                batteryNow
            },
            thermal = { thermalStatus },
            fps = { null },
            now = { now },
            batteryThermal = {
                batteryThermalReads++
                batterySticky
            },
        )

        // BEFORE: 20 screen-off checks on bypass power using full read() (20 s apart).
        val beforeReadings = (1..20).map {
            now += 20_000L
            sampler.read()
        }
        assertEquals("before: 20 core + 20 UsbInput round-trips", 40, helperRoundTrips)
        assertEquals(20, procStatReads)
        assertEquals(20, gpuBusyReads)
        assertEquals(20, fanDutyReads)
        assertEquals(20, batteryCurrentIpcs)
        assertEquals(20, usbInputRoundTrips)
        assertEquals(0, batteryThermalReads)

        // AFTER: 20 screen-off checks on bypass power using readThermal() (20 s apart).
        resetCounters()
        val afterReadings = (1..20).map {
            now += 20_000L
            sampler.readThermal()
        }
        assertEquals("after: 20 thermal-only round-trips (-50%)", 20, helperRoundTrips)
        assertEquals(0, procStatReads)
        assertEquals(0, gpuBusyReads)
        assertEquals(0, fanDutyReads)
        assertEquals(0, batteryCurrentIpcs)
        assertEquals(0, usbInputRoundTrips)
        assertEquals(20, batteryThermalReads)

        // Every thermal and charger input is 100% identical to full read().
        val beforeLast = beforeReadings.last()
        val afterLast = afterReadings.last()
        assertEquals(beforeLast.cpuC, afterLast.cpuC)
        assertEquals(beforeLast.gpuC, afterLast.gpuC)
        assertEquals(beforeLast.batteryC, afterLast.batteryC)
        assertEquals(beforeLast.batteryZoneC, afterLast.batteryZoneC)
        assertEquals(beforeLast.skinC, afterLast.skinC)
        assertEquals(beforeLast.thermalStatus, afterLast.thermalStatus)
        assertEquals(beforeLast.plugged, afterLast.plugged)
        assertEquals(beforeLast.hotterC, afterLast.hotterC)

        // ScreenOffGuard produces 100% identical outputs across warm chip, GPU, battery, board, thermal status, and blind battery.
        val want = FanWant.Custom(FanProfiles.QUIET_CURVE, shift = 0, holdC = null)
        fun assertGuardMatches(label: String) {
            now += 20_000L
            val full = sampler.read()
            now += 20_000L
            val therm = sampler.readThermal()
            assertEquals("$label cpuC", full.cpuC, therm.cpuC)
            assertEquals("$label gpuC", full.gpuC, therm.gpuC)
            assertEquals("$label batteryC", full.batteryC, therm.batteryC)
            assertEquals("$label batteryZoneC", full.batteryZoneC, therm.batteryZoneC)
            assertEquals("$label skinC", full.skinC, therm.skinC)
            assertEquals("$label thermalStatus", full.thermalStatus, therm.thermalStatus)
            assertEquals("$label plugged", full.plugged, therm.plugged)
            assertEquals(label, ScreenOffGuard { now }.percent(want, full), ScreenOffGuard { now }.percent(want, therm))
        }
        assertGuardMatches("cool on bypass")
        fullFs.files["/sys/class/thermal/thermal_zone1/temp"] = "65000"
        assertGuardMatches("warm chip on charger")
        fullFs.files["/sys/class/thermal/thermal_zone1/temp"] = "44000"
        fullFs.files["/sys/class/thermal/thermal_zone2/temp"] = "72000"
        assertGuardMatches("warm gpu on charger")
        fullFs.files["/sys/class/thermal/thermal_zone2/temp"] = "41000"
        fullFs.files["/sys/class/thermal/thermal_zone3/temp"] = "44000"
        assertGuardMatches("warm battery zone while Android battery temp lags")
        fullFs.files["/sys/class/thermal/thermal_zone3/temp"] = "31500"
        fullFs.files["/sys/class/thermal/thermal_zone4/temp"] = "74000"
        assertGuardMatches("warm board")
        fullFs.files["/sys/class/thermal/thermal_zone4/temp"] = "38000"
        thermalStatus = 3
        assertGuardMatches("severe thermal status")
        thermalStatus = 0
        fullFs.files["/sys/class/thermal/thermal_zone3/temp"] = ""
        batteryNow = batteryNow.copy(tempC = null)
        batterySticky = BatteryThermal(plugged = true, tempC = null)
        assertGuardMatches("blind battery on charger")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun screenOffThermalReadUsesNativeThermalAndIgnoresUiOrRpmCollectors() = runTest {
        var now = 0L
        var nativeCoreCalls = 0
        var nativeThermalCalls = 0
        var nativeThermalAvailable = true
        var batteryCurrentCalls = 0
        val helperRequests = mutableListOf<List<String>>()
        val sampler = Sampler(
            paths = { paths },
            helper = { req ->
                helperRequests += req
                req.map { fs.read(it).orEmpty() }
            },
            direct = { req -> req.map { "" } },
            battery = {
                batteryCurrentCalls++
                BatteryNow(100, 0, 4_400, plugged = true, tempC = 32.0)
            },
            thermal = { 1 },
            fps = { null },
            now = { now },
            nativeCore = {
                nativeCoreCalls++
                NativeCoreReading(PowerSample(cpuC = 99), null)
            },
            batteryThermal = { BatteryThermal(plugged = true, tempC = 32.0) },
            nativeThermal = {
                nativeThermalCalls++
                if (nativeThermalAvailable) PowerSample(cpuC = 57, gpuC = 48, batteryC = 33.5, skinC = 39.0) else null
            },
        )

        // Keep both UI and RPM collectors subscribed (e.g. FanPage open when screen turns off).
        val uiJob = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sample.collect {} }
        val rpmJob = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sampleWithRpm.collect {} }
        try {
            val rNative = sampler.readThermal()
            assertEquals(1, nativeThermalCalls)
            assertEquals(0, nativeCoreCalls)
            assertEquals(0, helperRequests.size)
            assertEquals(0, batteryCurrentCalls)
            assertEquals(57, rNative.cpuC)
            assertEquals(48, rNative.gpuC)
            assertEquals(32.0, rNative.batteryC!!, 1e-6)
            assertEquals(33.5, rNative.batteryZoneC!!, 1e-6)
            assertEquals(39.0, rNative.skinC!!, 1e-6)
            assertEquals(1, rNative.thermalStatus)
            assertTrue(rNative.plugged)

            // Fallback when nativeThermal returns null still reads ONLY thermalPaths (no tach, meminfo, stat, duty, gpu_busy).
            now += 20_000L
            nativeThermalAvailable = false
            val rFallback = sampler.readThermal()
            assertEquals(2, nativeThermalCalls)
            assertEquals(1, helperRequests.size)
            assertEquals(paths.thermalPaths, helperRequests.single())
            assertFalse(FanNodes.SPEED in helperRequests.single())
            assertFalse(FanNodes.DUTY in helperRequests.single())
            assertFalse(ProcMeminfo.PATH in helperRequests.single())
            assertFalse(ProcStat.PATH in helperRequests.single())
            assertEquals(0, batteryCurrentCalls)
            assertEquals(55, rFallback.cpuC)
            assertEquals(49, rFallback.gpuC)
        } finally {
            rpmJob.cancel()
            uiJob.cancel()
        }
    }

    @Test fun screenOffThermalReadDoesNotPoisonScreenOnCacheAndResetsCpuStatBaseline() {
        var now = 0L
        var helperCalls = 0
        var cpuStatTick = 0
        fs.files[UsbInput.CURRENT] = "1800000"
        fs.files[UsbInput.VOLTAGE] = "5000000"
        val sampler = Sampler(
            paths = { paths },
            helper = { req ->
                helperCalls++
                req.map { path ->
                    if (path == ProcStat.PATH) {
                        cpuStatTick++
                        // Simulate busy deltas between reads: tick 1 -> 100/200, tick 2 -> 150/300, tick 3 -> 250/400.
                        val busy = when (cpuStatTick) {
                            1 -> 100L
                            2 -> 150L
                            else -> 250L
                        }
                        val total = when (cpuStatTick) {
                            1 -> 200L
                            2 -> 300L
                            else -> 400L
                        }
                        "cpu  $busy 0 0 ${total - busy} 0 0 0 0\ncpu0 $busy 0 0 ${total - busy} 0 0 0 0\n"
                    } else {
                        fs.read(path).orEmpty()
                    }
                }
            },
            direct = { req -> req.map { "" } },
            battery = { BatteryNow(100, 0, 4_400, plugged = true, tempC = 30.0) },
            thermal = { 0 },
            fps = { null },
            now = { now },
            batteryThermal = { BatteryThermal(plugged = true, tempC = 30.0) },
        )

        // Screen-on tick populates cache with complete sample (watts, gpuBusy, fanPercent) and stat baseline.
        val screenOn = sampler.take()
        assertEquals(9.0, screenOn.watts!!, 1e-6)
        assertEquals(43, screenOn.gpuBusy)
        assertEquals(50, screenOn.fanPercent)
        assertTrue(screenOn.coreBusy.isEmpty())
        assertEquals(1, cpuStatTick)

        // 20 s later, screen-off check runs thermal-only read.
        now = 20_000L
        fs.files["/sys/class/thermal/thermal_zone1/temp"] = "46000"
        val offReading = sampler.readThermal()
        assertEquals(51, offReading.cpuC)
        assertNull(offReading.drawW)
        assertNull(offReading.gpuBusy)
        assertNull(offReading.busiestCore)
        assertEquals("screen-off check must not read /proc/stat", 1, cpuStatTick)
        // Screen-on cache must remain untouched by the screen-off thermal read.
        assertEquals(screenOn, sampler.sample.value)
        assertEquals(screenOn, sampler.live.value)

        // Screen wakes 200 ms (< FRESH_MS = 900 ms) after the screen-off check.
        // Must take a fresh full sample rather than returning a stale/incomplete thermal-only sample,
        // and must NOT compute a bogus CPU % against the pre-sleep /proc/stat baseline.
        now = 20_200L
        val callsBeforeWake = helperCalls
        val wakeSample = sampler.take()
        assertTrue("wake after sleep must perform a fresh read", helperCalls > callsBeforeWake)
        assertEquals(9.0, wakeSample.watts!!, 1e-6)
        assertEquals(43, wakeSample.gpuBusy)
        assertEquals(50, wakeSample.fanPercent)
        assertTrue("first wake tick must start a fresh CPU delta (lastStat cleared on screen-off)", wakeSample.coreBusy.isEmpty())
        assertEquals(2, cpuStatTick)

        // Next screen-on tick 1 s later computes CPU busy cleanly from the post-wake baseline.
        now = 21_200L
        val secondWakeTick = sampler.take()
        assertEquals(mapOf(0 to 100), secondWakeTick.coreBusy)

        // Rapid screen-off then screen-on within FRESH_MS of the last screen-on sample still never exposes incomplete fields.
        now = 21_400L
        sampler.readThermal()
        now = 21_600L
        val rapidWake = sampler.take()
        assertEquals(9.0, rapidWake.watts!!, 1e-6)
        assertEquals(43, rapidWake.gpuBusy)
        assertEquals(50, rapidWake.fanPercent)
    }
}
