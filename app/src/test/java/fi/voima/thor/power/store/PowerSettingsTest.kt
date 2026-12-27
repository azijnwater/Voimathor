package fi.voima.thor.power.store

import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerSettingsTest {
    @Test fun defaultsMatchSectionThree() {
        val d = PowerSettings()
        assertTrue(d.manage)
        assertEquals(PowerMode.AUTO, d.mode)
        assertEquals(FrameShare.MATCH, d.frameShare)
        assertEquals(Priority.EFFICIENT, d.priority)
        assertTrue(d.park)
        assertEquals(0, d.wattLimit)
        assertEquals(Limits(), d.customLimits)
        assertEquals(CustomGovernor.BALANCED, d.customGovernor)
        assertNull(d.selectedSetup)
        assertFalse(d.lowerClocksAsleep)
        assertNull(d.fanMode)
        assertEquals(FanStyle.CURVE, d.fanStyle)
        assertEquals(PowerSettings.DEFAULT_CURVE, d.fanCurve)
        assertEquals(0, d.fanShift)
        assertEquals(78, d.holdTempC)
        assertFalse(d.perGame)
        assertTrue(d.banner)
        assertFalse(d.overlay)
        assertEquals(
            setOf(OverlayElement.FPS, OverlayElement.GPU_LOAD, OverlayElement.GPU_TEMP, OverlayElement.CPU_LOAD, OverlayElement.CPU_TEMP, OverlayElement.POWER),
            d.overlayElements,
        )
        assertEquals(OverlayLayout.ONE_LINE, d.overlayLayout)
        assertEquals(100, d.overlaySize)
        assertEquals(85, d.overlayOpacity)
        assertNull(d.overlayPosition)
        assertFalse(d.quickMenu)
        assertEquals(emptyList<Int>(), d.shortcut)
        assertEquals(QuickMenuScope.THIS_GAME, d.quickMenuScope)
        assertEquals(d, d.normalized())
    }

    @Test fun curveIsCleanedToItsLimits() {
        fun clean(vararg p: Pair<Int, Int>) = PowerSettings(fanCurve = p.map { FanPoint(it.first, it.second) }).normalized().fanCurve
        assertEquals(listOf(FanPoint(20, 0), FanPoint(95, 100)), clean(10 to 5, 120 to 130))
        // Zero-RPM points survive: 0 stays off, 10..19 % rises to the 20 % stall floor.
        assertEquals(listOf(FanPoint(45, 0), FanPoint(50, 20), FanPoint(70, 60)), clean(45 to 0, 50 to 12, 70 to 60))
        assertEquals(listOf(FanPoint(40, 45), FanPoint(60, 60)), clean(60 to 58, 40 to 47))
        assertEquals("a repeated temperature is kept once", listOf(FanPoint(40, 40), FanPoint(60, 60)), clean(40 to 40, 40 to 80, 60 to 60))
        assertEquals("fewer than 2 points gives the default", PowerSettings.DEFAULT_CURVE, clean(50 to 50))
        assertEquals(PowerSettings.DEFAULT_CURVE, clean(50 to 50, 50 to 60))
        val nine = (0 until 9).map { 30 + it * 5 to 50 }
        assertEquals(8, clean(*nine.toTypedArray()).size)
        assertEquals(65, clean(*nine.toTypedArray()).last().tempC)
    }

    @Test fun curvePointSpeedsAreOffOrTwentyToHundred() {
        assertEquals(0, PowerSettings.pointPercent(0))
        assertEquals(0, PowerSettings.pointPercent(7))
        assertEquals(20, PowerSettings.pointPercent(10))
        assertEquals(20, PowerSettings.pointPercent(19))
        assertEquals(55, PowerSettings.pointPercent(56))
        assertEquals(100, PowerSettings.pointPercent(140))
        // The editor's - and + step through off: 25 -> 20 -> off -> 20.
        assertEquals(20, PowerSettings.pointStepDown(25))
        assertEquals(0, PowerSettings.pointStepDown(20))
        assertEquals(0, PowerSettings.pointStepDown(0))
        assertEquals(20, PowerSettings.pointStepUp(0))
        assertEquals(25, PowerSettings.pointStepUp(20))
        assertEquals(100, PowerSettings.pointStepUp(100))
        assertEquals(0, PowerSettings.pointPercent(Double.NaN))
        assertEquals(0, PowerSettings.pointPercent(Double.POSITIVE_INFINITY))
        assertEquals(0, PowerSettings.pointPercent(Double.NEGATIVE_INFINITY))
    }

    @Test fun stepsAndRangesAreKept() {
        fun n(s: PowerSettings) = s.normalized()
        assertEquals(30, n(PowerSettings(fanShift = 44)).fanShift)
        assertEquals(-30, n(PowerSettings(fanShift = -31)).fanShift)
        assertEquals(10, n(PowerSettings(fanShift = 8)).fanShift)
        assertEquals(-5, n(PowerSettings(fanShift = -6)).fanShift)
        assertEquals(60, n(PowerSettings(holdTempC = 10)).holdTempC)
        assertEquals(88, n(PowerSettings(holdTempC = 95)).holdTempC)
        assertEquals(80, n(PowerSettings(overlaySize = 50)).overlaySize)
        assertEquals(150, n(PowerSettings(overlaySize = 170)).overlaySize)
        assertEquals(110, n(PowerSettings(overlaySize = 114)).overlaySize)
        assertEquals(40, n(PowerSettings(overlayOpacity = 10)).overlayOpacity)
        assertEquals(100, n(PowerSettings(overlayOpacity = 101)).overlayOpacity)
        assertEquals(75, n(PowerSettings(overlayOpacity = 73)).overlayOpacity)
    }

    @Test fun shortcutIsOneToThreeKnownButtons() {
        fun n(vararg c: Int) = PowerSettings(shortcut = c.toList()).normalized().shortcut
        assertEquals(listOf(314, 315), n(314, 315))
        assertEquals(listOf(314, 315, 304), n(314, 315, 304))
        assertEquals(emptyList<Int>(), n(314, 315, 304, 305))
        assertEquals(listOf(158), n(158, 158))
        assertEquals("an unknown code is no shortcut", emptyList<Int>(), n(314, 30))
        assertEquals(emptyList<Int>(), n())
    }

    @Test fun allDefaultGameEntryIsRemoved() {
        val games = mapOf(
            "a.b" to GameSettings("a.b"),
            "c.d" to GameSettings("c.d", fan = FanMode.PERFORMANCE),
            "g.h" to GameSettings("g.h", fan = FanMode.OFF),
        )
        assertEquals(mapOf("c.d" to GameSettings("c.d", fan = FanMode.PERFORMANCE)), PowerSettings(games = games).normalized().games)
    }

    @Test fun missingSetupDropsTheSelectionAndGameBinding() {
        val setup = SavedSetup("s1", "Quiet", mapOf(0 to 1_000_000), 492_000)
        val s = PowerSettings(
            setups = listOf(setup),
            selectedSetup = "gone",
            games = mapOf(
                "a.b" to GameSettings("a.b", mode = GameMode.Setup("gone")),
                "c.d" to GameSettings("c.d", mode = GameMode.Setup("s1")),
            ),
        ).normalized()
        assertNull(s.selectedSetup)
        assertEquals(setOf("c.d"), s.games.keys)
        assertEquals("s1", PowerSettings(setups = listOf(setup), selectedSetup = "s1").normalized().selectedSetup)
    }

    @Test fun limitsSnapToRealTableValues() {
        val policies = listOf(
            CpuPolicy(0, listOf(0, 1, 2), listOf(300_000, 1_000_000, 2_016_000), listOf("walt")),
            CpuPolicy(7, listOf(7), listOf(600_000, 3_187_200), listOf("walt")),
        )
        val gpu = GpuTable("/gpu", listOf(680_000_000L, 492_000_000L, 295_000_000L))
        val snapped = Limits(mapOf(0 to 9_999_999, 7 to 100, 3 to 1_500_000), 500_000).snappedTo(policies, gpu)
        assertEquals(Limits(mapOf(0 to 2_016_000, 7 to 600_000), 492_000), snapped)
        assertEquals(Limits(gpuKhz = 1), Limits(gpuKhz = 1).snappedTo(emptyList(), null))
    }

}
