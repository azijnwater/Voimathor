package fi.voima.thor.power.overlay

import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.MemInfo
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.facade.BatteryNow
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.SamplePaths
import fi.voima.thor.power.facade.Sampler
import fi.voima.thor.power.facade.UsbInput
import fi.voima.thor.power.store.OverlayElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OverlayContentTest {
    @Test fun trendAveragesTheLast30Seconds() {
        val fps = List(70) { 10.0 } + List(30) { 60.0 }
        assertEquals(60.0, OverlayMath.average(fps)!!, 1e-9)
        assertNull(OverlayMath.average(emptyList()))
    }

    @Test fun onePercentLowIsTheLowestSecondInTheLast100() {
        val fps = listOf(5.0) + List(99) { 60.0 } + listOf(41.0)
        assertEquals(41.0, OverlayMath.onePercentLow(fps)!!, 1e-9)
        assertEquals(5.0, OverlayMath.onePercentLow(fps.dropLast(1))!!, 1e-9)
        assertNull(OverlayMath.onePercentLow(emptyList()))
    }

    @Test fun lineIsTheLast30Points() {
        val fps = List(45) { it.toDouble() }
        assertEquals(List(30) { (it + 15).toDouble() }, OverlayMath.line(fps))
    }

    @Test fun timeLeftIsChargeTimesVoltageOverTheDraw() {
        // 4,000,000 µAh at 4.0 V = 16 Wh; at 8 W that is 2 h.
        assertEquals(120, OverlayMath.minutesLeft(4_000_000, 4_000, 8.0, charging = false))
        assertEquals("2:00", OverlayMath.hoursMinutes(120))
        assertEquals("0:07", OverlayMath.hoursMinutes(7))
        assertEquals(195, OverlayMath.minutesLeft(5_200_000, 3_900, 6.24, false))
    }

    @Test fun timeLeftHidesWhileChargingOrUnderHalfAWatt() {
        assertNull(OverlayMath.minutesLeft(4_000_000, 4_000, 8.0, charging = true))
        assertNull(OverlayMath.minutesLeft(4_000_000, 4_000, 0.49, false))
        assertEquals(1920, OverlayMath.minutesLeft(4_000_000, 4_000, 0.5, false))
        assertNull(OverlayMath.minutesLeft(null, 4_000, 8.0, false))
        assertNull(OverlayMath.minutesLeft(4_000_000, null, 8.0, false))
        assertNull(OverlayMath.minutesLeft(4_000_000, 4_000, null, false))
    }

    @Test fun temperaturesTurnAmberAt75AndRedAt85() {
        assertEquals(Tone.NORMAL, OverlayMath.tempTone(74))
        assertEquals(Tone.WARN, OverlayMath.tempTone(75))
        assertEquals(Tone.WARN, OverlayMath.tempTone(84))
        assertEquals(Tone.HOT, OverlayMath.tempTone(85))
        assertEquals(Tone.NORMAL, OverlayMath.tempTone(null))
    }

    @Test fun fpsTurnsAmberUnderTheTarget() {
        assertEquals(Tone.NORMAL, OverlayMath.fpsTone(59.5, 60))
        assertEquals(Tone.WARN, OverlayMath.fpsTone(58.9, 60))
        assertEquals(Tone.NORMAL, OverlayMath.fpsTone(30.0, null))
        assertEquals(Tone.NORMAL, OverlayMath.fpsTone(null, 60))
    }

    @Test fun autoTexts() {
        assertEquals("60 · GPU 492 MHz", OverlayMath.autoText(autoStatus()))
        assertEquals("Cooling", OverlayMath.autoText(autoStatus(cooling = true, notRendering = true)))
        assertEquals("No new frames", OverlayMath.autoText(autoStatus(notRendering = true)))
        assertEquals("--", OverlayMath.autoText(null))
    }

    @Test fun timerAndWatts() {
        assertEquals("0:05", OverlayMath.timer(5_400))
        assertEquals("12:34", OverlayMath.timer((12 * 60 + 34) * 1000L))
        assertEquals("1:02:03", OverlayMath.timer((3600 + 123) * 1000L))
        assertEquals("8.4 W", OverlayMath.watts(8.42, false))
        assertEquals("+12.0 W", OverlayMath.watts(12.0, true))
    }

    @Test fun loadsAreWeightedByClock() {
        assertEquals(40, OverlayMath.gpuLoad(80, 340, 680))
        assertEquals(80, OverlayMath.gpuLoad(80, null, 680))
        val policies = listOf(
            CpuPolicy(0, listOf(0, 1), listOf(300_000, 2_000_000), emptyList()),
            CpuPolicy(7, listOf(7), listOf(600_000, 3_000_000), emptyList()),
        )
        // cpu0 100 % at half clock = 50, cpu1 0, cpu7 60 % at full clock = 60: average 36.7.
        assertEquals(37, OverlayMath.cpuLoad(mapOf(0 to 100, 1 to 0, 7 to 60), policies, mapOf(0 to 1000, 7 to 3000)))
        assertNull(OverlayMath.cpuLoad(emptyMap(), policies, emptyMap()))
    }

    @Test fun cellsFollowSectionTensOrderAndTexts() {
        val sample = PowerSample(
            cpuMhz = mapOf(0 to 1804, 7 to 2995), gpuMhz = 492, gpuBusy = 50, cpuC = 76, gpuC = 86,
            watts = 8.0, fps = 57.0, coreBusy = mapOf(0 to 50), ram = MemInfo(16L * 1024 * 1024, 10L * 1024 * 1024),
            chargeUah = 4_000_000, voltageMv = 4_000,
        )
        val tables = Tables(emptyList(), GpuTable("/gpu", listOf(984_000_000L, 492_000_000L)), emptyList())
        val input = OverlayInput(sample, autoStatus(), tables, listOf(60.0, 40.0, 57.0), averageDrawW = 8.0, sinceMs = 65_000)
        val cells = OverlayContent.cells(OverlayElement.entries.reversed().toSet(), input)
        assertEquals(OverlayElement.entries.toList(), cells.map { it.element })
        val byElement = cells.associateBy { it.element }
        fun v(e: OverlayElement) = byElement.getValue(e).value
        assertEquals("57", v(OverlayElement.FPS))
        assertEquals(Tone.WARN, byElement.getValue(OverlayElement.FPS).tone)
        assertEquals("52", v(OverlayElement.FPS_TREND))
        assertEquals("40", byElement.getValue(OverlayElement.FPS_TREND).trend!!.low)
        assertEquals("25%", v(OverlayElement.GPU_LOAD))
        assertEquals("492 MHz", v(OverlayElement.GPU_CLOCK))
        assertEquals("86°C", v(OverlayElement.GPU_TEMP))
        assertEquals(Tone.HOT, byElement.getValue(OverlayElement.GPU_TEMP).tone)
        assertEquals("50%", v(OverlayElement.CPU_LOAD))
        assertEquals("2995 MHz", v(OverlayElement.CPU_CLOCK))
        assertEquals(Tone.WARN, byElement.getValue(OverlayElement.CPU_TEMP).tone)
        assertEquals("6.0/16.0 GB", v(OverlayElement.RAM))
        assertEquals("8.0 W", v(OverlayElement.POWER))
        assertEquals("2:00", v(OverlayElement.TIME_LEFT))
        assertEquals("60 · GPU 492 MHz", v(OverlayElement.AUTO))
        assertEquals("1:05", v(OverlayElement.TIMER))
    }

    @Test fun timeLeftCellIsLeftOutWhileCharging() {
        val input = OverlayInput(PowerSample(watts = 10.0, charging = true, chargeUah = 4_000_000, voltageMv = 4_000), null, null, emptyList(), 8.0, null)
        assertEquals(emptyList<OverlayCell>(), OverlayContent.cells(setOf(OverlayElement.TIME_LEFT), input))
    }

    @Test fun trackerKeeps100SecondsOfFpsAnd2MinutesOfDraw() {
        val t = OverlayTracker()
        t.onGame(GAME, 0)
        repeat(130) { i -> t.onSample(PowerSample(fps = i.toDouble(), watts = if (i < 10) 100.0 else 5.0), i * 1000L) }
        val input = t.input(PowerSample(), null, null, 130_000)
        assertEquals(100, input.fps.size)
        assertEquals(30.0, input.fps.first(), 1e-9)
        // Samples from 9 s on are inside the last 2 minutes: one at 100 W, 120 at 5 W.
        assertEquals((100.0 + 120 * 5.0) / 121, input.averageDrawW!!, 1e-9)
        assertEquals(130_000L, input.sinceMs)
    }

    @Test fun onAWeakChargerTheAverageIsWhatTheBatteryGives() {
        val t = OverlayTracker()
        t.onSample(PowerSample(watts = 9.2, plugged = true, batteryPartW = 3.2), 1000)
        t.onSample(PowerSample(watts = null, plugged = true, batteryPartW = 3.4), 2000)
        assertEquals(3.3, t.input(PowerSample(), null, null, 2000).averageDrawW!!, 1e-9)
    }

    @Test fun trackerResetsOnANewGameAndForgetsDrawWhileCharging() {
        val t = OverlayTracker()
        t.onGame(GAME, 0)
        t.onSample(PowerSample(fps = 60.0, watts = 7.0), 1000)
        t.onGame("other", 5000)
        t.onSample(PowerSample(watts = 9.0, charging = true), 6000)
        val input = t.input(PowerSample(), null, null, 9000)
        assertEquals(emptyList<Double>(), input.fps)
        assertNull(input.averageDrawW)
        assertEquals(4000L, input.sinceMs)
        t.onGame(null, 10_000)
        assertNull(t.input(PowerSample(), null, null, 11_000).sinceMs)
    }

    @Test fun nonFiniteFpsAndWattsDoNotThrowOrPoisonTracker() {
        assertNull(OverlayMath.minutesLeft(4_000_000, 4_000, Double.NaN, charging = false))
        assertNull(OverlayMath.minutesLeft(4_000_000, 4_000, Double.POSITIVE_INFINITY, charging = false))
        assertEquals("--", OverlayMath.watts(Double.NaN, charging = false))

        val t = OverlayTracker()
        t.onGame(GAME, 0)
        t.onSample(PowerSample(fps = 60.0, watts = 8.0), 1_000)
        t.onSample(PowerSample(fps = Double.NaN, watts = Double.NaN), 2_000)
        t.onSample(PowerSample(fps = Double.POSITIVE_INFINITY, watts = Double.NEGATIVE_INFINITY), 3_000)

        val input = t.input(
            PowerSample(fps = Double.NaN, watts = Double.NaN, chargeUah = 4_000_000, voltageMv = 4_000),
            null, null, 4_000,
        )
        assertEquals(listOf(60.0), input.fps)
        assertEquals(8.0, input.averageDrawW!!, 1e-9)

        val cells = OverlayContent.cells(setOf(OverlayElement.FPS, OverlayElement.POWER, OverlayElement.TIME_LEFT), input)
            .associateBy { it.element }
        assertEquals("--", cells.getValue(OverlayElement.FPS).value)
        assertEquals("--", cells.getValue(OverlayElement.POWER).value)
        assertEquals("2:00", cells.getValue(OverlayElement.TIME_LEFT).value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun timeLeftIsLeftOutOnlyWhileTheBatteryIsNotUsed() = runTest {
        val fs = FakeThor.fs()
        val paths = SamplePaths.resolve(fs)
        fs.files[UsbInput.CURRENT] = "1600000"
        fs.files[UsbInput.VOLTAGE] = "5000000"
        var battery = BatteryNow(80, 0, 4_000, plugged = true, chargeUah = 4_000_000)
        val sampler = Sampler(
            paths = { paths },
            helper = { p -> p.map { fs.read(it).orEmpty() } },
            direct = { p -> p.map { "" } },
            battery = { battery },
            thermal = { 0 },
            fps = { null },
            now = { 0L },
            freshMs = 0,
            needChargeUah = { true },
        )
        val overlay = launch(UnconfinedTestDispatcher(testScheduler)) { sampler.sample.collect {} }
        fun left(): String? {
            val input = OverlayInput(sampler.take(), null, null, emptyList(), averageDrawW = 8.0, sinceMs = null)
            return OverlayContent.cells(setOf(OverlayElement.TIME_LEFT), input).singleOrNull()?.value
        }
        battery = battery.copy(currentUa = -2_000_000)
        assertEquals("a charger too weak for the load", "2:00", left())
        battery = battery.copy(currentUa = 0, plugged = false)
        assertEquals("unplugged, whatever the current reads", "2:00", left())
        battery = battery.copy(plugged = true)
        assertNull("direct power", left())
        overlay.cancel()
    }
}
