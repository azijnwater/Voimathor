package fi.voima.thor.power.auto

import fi.voima.thor.power.device.BufferFates
import fi.voima.thor.power.device.Bursts
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.FrameProbe
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.OverlayLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test fun probesEveryTwelveSecondsUntilSomethingIsSeenThenEveryFour() {
        val idle = (0 until 25).map { tracker.probeDue(clock).also { feed(1, 60.0, plain) } }
        assertEquals(listOf(0, 12, 24), idle.withIndex().filter { it.value }.map { it.index })
        clock += 12_000
        val seen = (0 until 9).map { tracker.probeDue(clock).also { feed(1, 60.0, pairsShown) } }
        assertEquals(listOf(0, 4, 8), seen.withIndex().filter { it.value }.map { it.index })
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
        // Same drops again under the cap: no new test for a minute (until t = 64 s).
        feed(59, 30.0, collapsed, cap = 30)
        assertFalse(tracker.testing)
        feed(1, 30.0, collapsed, cap = 30)
        assertTrue(tracker.testing)
        feed(4, 60.0, plain, cap = null)
        assertFalse(tracker.testing)
        // Second wait is two minutes (until t = 188 s).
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
}
