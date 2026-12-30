package fi.voima.thor.power.auto

import fi.voima.thor.power.device.BufferFates
import fi.voima.thor.power.device.Bursts
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.FrameProbe
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.GpuPeriodicity
import fi.voima.thor.power.device.OverlayLayer
import fi.voima.thor.power.device.Periodicity
import fi.voima.thor.power.device.TimeStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FrameGenTrackerTest {
    private val tracker = FrameGenTracker()
    private var clock = 0L

    private val pairsShown = FrameProbe(BufferFates(64, 0), Bursts(128, 64), null)
    private val collapsed = FrameProbe(BufferFates(64, 60), Bursts(128, 128), null)
    private val plain = FrameProbe(BufferFates(64, 0), Bursts(128, 128), null)

    /** One read a second for [seconds]; a probe goes with the reads the tracker asks one for. */
    private fun feed(seconds: Int, fps: Double, probe: FrameProbe, cap: Int? = null, hz: Int = 60) = repeat(seconds) {
        val due = tracker.probeDue(clock)
        tracker.onRead(FrameRead(FrameWindow(fps.toLong(), fps, 0), probe.takeIf { due }), hz, cap, clock)
        clock += 1_000
    }

    @Test fun turnsOnAtTheSecondProbeAndOffAtTheFifthWithout() {
        feed(1, 60.0, pairsShown)
        assertNull("one probe isn't enough", tracker.gen)
        feed(4, 60.0, pairsShown)
        val g = tracker.gen!!
        assertEquals(2, g.multiplier)
        assertEquals(30.0, g.realFps, 0.01)
        assertEquals(60.0, g.outputFps, 0.01)
        assertEquals(FrameGenSource.GAME_LAYER, g.source)

        feed(16, 60.0, plain)
        assertEquals("four probes without keep it on", 2, tracker.gen?.multiplier)
        feed(4, 60.0, plain)
        assertNull(tracker.gen)
    }

    /** 60 frames of 16.67 ms, each counted as 16: Auto reads 62.5 a second and half of that as rendered. */
    @Test fun theRenderedRateShownIsTheRealOne() {
        val window = TimeStats.window(mapOf(16 to 60L), TimeStats.lateLimitMs(60, 60), 60)
        repeat(5) {
            tracker.onRead(FrameRead(window, pairsShown.takeIf { tracker.probeDue(clock) }), 60, null, clock)
            clock += 1_000
        }
        assertEquals("30 rendered · FG 2x", FrameGenText.detail(tracker.gen!!))
        assertEquals("what Auto reads", 31.25, tracker.gen!!.realFps, 0.0)
    }

    @Test fun offInThisBuildItNeverProbesOrTurnsOn() {
        val off = FrameGenTracker(enabled = false)
        assertFalse(off.probeDue(0))
        repeat(8) { s -> off.onRead(FrameRead(FrameWindow(60, 60.0, 0), pairsShown), 60, null, s * 1_000L) }
        assertNull(off.gen)
        assertFalse(off.testing)
    }

    @Test fun struggling4xKeepsItOnButStartsNothing() {
        // The 2026-12-20 capture while moving with LSFG 4x: 15 real fps, most generated frames dropped, ~21 fps shown.
        val struggling = FrameProbe(BufferFates(49, 23), Bursts(110, 100), null)
        feed(60, 21.0, struggling)
        assertNull("unclear readings never turn it on", tracker.gen)
        feed(8, 60.0, FrameProbe(BufferFates(64, 0), Bursts(128, 32), null))
        assertEquals(4, tracker.gen?.multiplier)
        feed(60, 21.0, struggling)
        assertEquals("a minute of struggling keeps it on", 4, tracker.gen?.multiplier)
        // handedPerShown updates from Unclear fates so realFps stays current while struggling.
        assertEquals(21.0 * (49 + 23) / 49.0 / 4, tracker.gen!!.realFps, 0.01)
    }

    @Test fun oneOddProbeDoesNotFlipIt() {
        feed(5, 60.0, pairsShown)
        feed(4, 60.0, plain)
        feed(4, 60.0, pairsShown)
        feed(8, 60.0, plain)
        assertEquals(2, tracker.gen?.multiplier)
    }

    @Test fun looksOftenAtFirstThenEveryTwelveSecondsAndSoonAgainOnceSomethingIsSeen() {
        val idle = (0 until 37).map { tracker.probeDue(clock).also { feed(1, 60.0, plain) } }
        assertEquals(listOf(0, 4, 8, 12, 24, 36), idle.withIndex().filter { it.value }.map { it.index })
        clock += 12_000
        val seen = (0 until 11).map { tracker.probeDue(clock).also { feed(1, 60.0, pairsShown) } }
        assertEquals(listOf(0, 2, 6, 10), seen.withIndex().filter { it.value }.map { it.index })
    }

    @Test fun realRateFollowsEachRead() {
        feed(5, 30.0, collapsed, cap = 60)
        assertEquals(2, tracker.gen!!.multiplier)
        // 124 buffers for 64 shown: each shown frame stands for 1.94 handed over, so 30 shown is 29 rendered.
        assertEquals(30 * 124.0 / 64 / 2, tracker.gen!!.realFps, 0.01)
        tracker.onRead(FrameRead(FrameWindow(20, 20.0, 0)), 60, 60, clock)
        assertEquals(20 * 124.0 / 64 / 2, tracker.gen!!.realFps, 0.01)
    }

    @Test fun dropsUnderItsOwnCapAreCheckedWithoutTheCap() {
        feed(1, 28.4, collapsed, cap = 30)
        assertTrue(tracker.testing)
        assertNull(tracker.gen)
        feed(4, 28.4, collapsed, cap = null)
        assertFalse(tracker.testing)
        assertEquals(2, tracker.gen?.multiplier)
    }

    @Test fun nothingWithoutTheCapPutsItBackAndWaitsLongerEachTime() {
        feed(1, 30.0, collapsed, cap = 30)
        assertTrue(tracker.testing)
        feed(4, 60.0, plain, cap = null)
        assertFalse("a clear None ends testing at the first probe", tracker.testing)
        assertNull(tracker.gen)
        // Same drops again under the cap: no new test for a minute, until the look at t = 72 s.
        feed(67, 30.0, collapsed, cap = 30)
        assertFalse(tracker.testing)
        feed(1, 30.0, collapsed, cap = 30)
        assertTrue(tracker.testing)
        feed(4, 60.0, plain, cap = null)
        assertFalse(tracker.testing)
        // Second wait is two minutes (until t = 196 s).
        feed(119, 30.0, collapsed, cap = 30)
        assertFalse("the second wait is two minutes", tracker.testing)
        feed(1, 30.0, collapsed, cap = 30)
        assertTrue(tracker.testing)
        // Target or refresh change clears backoff so a new cap can be tested immediately.
        feed(4, 60.0, plain, cap = null)
        assertFalse(tracker.testing)
        tracker.onTargetChanged()
        feed(12, 30.0, collapsed, cap = 30)
        assertTrue(tracker.testing)
    }

    @Test fun anOverlayDrawingFasterThanTheGame() {
        val overlay = FrameProbe(BufferFates(30, 0), Bursts(64, 64), OverlayLayer("com.fg.overlay/Overlay#9", 60.0))
        feed(5, 30.0, overlay)
        val g = tracker.gen!!
        assertEquals(FrameGenSource.OVERLAY, g.source)
        assertEquals("com.fg.overlay/Overlay#9", g.overlay)
        assertEquals(30.0, g.realFps, 0.01)
        assertEquals(60.0, g.outputFps, 0.01)
    }

    private val paced = FrameProbe(null, Bursts(128, 128), null, Periodicity(2, 0.8, 9.0), GpuPeriodicity(2, 0.8, 3.0))

    @Test fun oneBadLookDoesNotStartTheCountAgainButTwoDo() {
        feed(1, 60.0, paced)
        feed(2, 60.0, plain)
        assertNull(tracker.gen)
        feed(2, 60.0, paced)
        assertEquals(2, tracker.gen?.multiplier)

        val other = FrameGenTracker()
        listOf(paced, plain, plain, paced).forEachIndexed { i, p ->
            other.onRead(FrameRead(FrameWindow(60, 60.0, 0), p), 60, 60, i * 2_000L)
        }
        assertNull(other.gen)
    }

    @Test fun steadyFrameGenerationShowsWithinFifteenSeconds() {
        // It starts just after a look, one second later each time, and one look in ten misses it.
        for (start in 13..24) for (missed in 0..2) {
            val t = FrameGenTracker()
            var looks = 0
            val on = (0 until 60).first { s ->
                val due = t.probeDue(s * 1_000L)
                val probe = if (s < start || due && looks++ == missed) plain else paced
                t.onRead(FrameRead(FrameWindow(60, 60.0, 0), probe.takeIf { due }), 60, 60, s * 1_000L)
                t.gen != null
            }
            val limit = if (missed == 0) 26 else 16
            assertTrue("started at $start, look $missed missed: ${on - start} s", on - start <= limit)
        }
    }

    @Test fun readsWithoutFramesLeaveItAlone() {
        feed(5, 60.0, pairsShown)
        tracker.onRead(null, 60, null, clock)
        assertEquals(30.0, tracker.gen!!.realFps, 0.01)
    }

    @Test fun nullReadsStillThrottleProbes() {
        assertTrue(tracker.probeDue(0))
        tracker.onRead(null, 60, null, 0)
        assertFalse("null read counts as a probe attempt so it won't hammer every second", tracker.probeDue(1_000))
        assertTrue(tracker.probeDue(FrameGenTracker.IDLE_PROBE_MS))
    }

    @Test fun plainWords() {
        val g = FrameGen(2, 29.6, 59.2, FrameGenSource.GAME_LAYER)
        assertEquals("FG 2x", FrameGenText.badge(g))
        assertEquals("30 rendered · FG 2x", FrameGenText.detail(g))
        val dropping = FrameGen(3, 40.0, 120.0, FrameGenSource.GAME_LAYER, shownFps = 80.0)
        assertEquals(33, dropping.droppedPercent)
        assertEquals("40 rendered · FG 3x · 33% dropped", FrameGenText.detail(dropping))
    }

    @Test fun cappedWellPacedFgKeepsCapOffAfterUncappedGpuConfirmation() {
        // Under Voimathor's 30 cap, 2x FG drops half its buffers -> CapCouldExplain lifts cap and requests gpuSweep.
        feed(1, 29.0, collapsed, cap = 30)
        assertTrue(tracker.testing)
        assertTrue(tracker.gpuSweepDue())
        assertNull(tracker.gen)

        // Uncapped: game runs cleanly at 60 fps (0 drops, 0 bursts), Tier 1 + Tier 2 confirm 2x FG.
        val pacedConfirmed = FrameProbe(
            BufferFates(64, 0),
            Bursts(128, 128),
            null,
            periodicity = Periodicity(2, 0.78, 8.0),
            gpuPeriodicity = GpuPeriodicity(2, 0.81, 2.0),
        )
        feed(4, 60.0, pacedConfirmed, cap = null)
        assertFalse(tracker.testing)
        assertEquals(2, tracker.gen?.multiplier)
        assertEquals(30.0, tracker.gen!!.realFps, 0.01)
        assertNull("cap stays off for 2x FG handing over 60 fps above a 30 target", AutoRunner.cap(30, tracker))
    }

    @Test fun cappedNativeGameRefutedByGpuPutsCapBack() {
        feed(1, 30.0, collapsed, cap = 30)
        assertTrue(tracker.testing)
        assertTrue(tracker.gpuSweepDue())

        val nativeRefuted = FrameProbe(
            BufferFates(64, 0),
            Bursts(128, 128),
            null,
            periodicity = Periodicity(2, 0.70, 4.5),
            gpuPeriodicity = GpuPeriodicity(0, 0.02, 1.1),
        )
        feed(4, 60.0, nativeRefuted, cap = null)
        assertFalse(tracker.testing)
        assertNull(tracker.gen)
        assertEquals(30, AutoRunner.cap(30, tracker))
    }

    @Test fun gpuOnlyDetectionKeepsGpuSweepActiveUntilTurnedOff() {
        val gpuOnly = FrameProbe(
            BufferFates(64, 0),
            Bursts(128, 128),
            null,
            periodicity = null,
            gpuPeriodicity = GpuPeriodicity(2, 0.79, 2.1),
        )
        feed(5, 60.0, gpuOnly)
        assertEquals(2, tracker.gen?.multiplier)
        assertTrue("re-checks GPU periodicity while active via GPU-only", tracker.gpuSweepDue())

        val gpuOff = FrameProbe(BufferFates(64, 0), Bursts(128, 128), null, null, GpuPeriodicity(0, 0.0, 1.05))
        feed(60, 60.0, gpuOff)
        assertNull(tracker.gen)
        assertFalse(tracker.gpuSweepDue())
    }

    @Test fun steadyPeriodicityProbesEveryTwelveSeconds() {
        val paced = FrameProbe(
            BufferFates(64, 0),
            Bursts(128, 128),
            null,
            periodicity = Periodicity(2, 0.85, 10.0),
            gpuPeriodicity = GpuPeriodicity(2, 0.88, 3.0),
        )
        // Turns on at the 2nd probe.
        feed(5, 60.0, paced)
        assertEquals(2, tracker.gen?.multiplier)
        // Once active via periodicity, probes slow to IDLE_PROBE_MS (12 s) to keep Tier 2 CPU low.
        val times = (0 until 25).map { tracker.probeDue(clock).also { feed(1, 60.0, paced) } }
        assertEquals(listOf(9, 21), times.withIndex().filter { it.value }.map { it.index })
    }

    @Test fun nonFiniteFrameGenRatesDoNotThrowInDetailOrDroppedPercent() {
        val g = FrameGen(2, Double.NaN, Double.NaN, FrameGenSource.GAME_LAYER, shownFps = Double.NaN)
        assertEquals(0, g.droppedPercent)
        assertEquals("FG 2x", FrameGenText.detail(g))
    }
}
