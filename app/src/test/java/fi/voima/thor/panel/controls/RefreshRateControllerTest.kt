package fi.voima.thor.panel.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshRateControllerTest {

    private class FakeRefreshRateIo(
        var minHz: Float? = 60f,
        var peakHz: Float? = 60f,
        var activeDisplayHz: Float = 60f,
        var maxSupportedHz: Float = 120f,
        var writeResult: Boolean = true,
    ) : RefreshRateSettingsIo {
        val writes = mutableListOf<Pair<Float, Float>>()
        var beforeWrite: () -> Unit = {}

        override fun readPeakRefreshRate(): Float? = peakHz
        override fun readMinRefreshRate(): Float? = minHz
        override fun writeRefreshRates(minHz: Float, peakHz: Float): Boolean {
            beforeWrite()
            writes += minHz to peakHz
            if (!writeResult) return false
            this.minHz = minHz
            this.peakHz = peakHz
            return true
        }

        override fun readActiveDisplayRefreshRate(): Float = activeDisplayHz
        override fun readMaxSupportedRefreshRate(): Float = maxSupportedHz
    }

    private class FakeMainLooperScheduler : MainLooperScheduler {
        private data class ScheduledTask(
            val runAtMs: Long,
            val action: Runnable,
            var cancelled: Boolean = false,
        )

        var nowMs: Long = 0L
            private set
        private val tasks = mutableListOf<ScheduledTask>()

        override fun postDelayed(delayMs: Long, action: Runnable): MainLooperScheduler.Cancellable {
            val task = ScheduledTask(nowMs + delayMs, action)
            tasks += task
            return object : MainLooperScheduler.Cancellable {
                override fun cancel() {
                    task.cancelled = true
                }
            }
        }

        fun advanceBy(deltaMs: Long) {
            nowMs += deltaMs
            while (true) {
                val next = tasks
                    .filter { !it.cancelled && it.runAtMs <= nowMs }
                    .minByOrNull { it.runAtMs } ?: break
                tasks.remove(next)
                next.action.run()
            }
        }
    }

    @Test
    fun `requestRefreshRate updates UI immediately and defers Settings write by exactly 220 ms`() {
        val io = FakeRefreshRateIo(minHz = 60f, peakHz = 60f)
        val scheduler = FakeMainLooperScheduler()
        val controller = RefreshRateController(io, scheduler)

        assertEquals(60, controller.currentRefreshRateHz.value)
        assertFalse(controller.isHighRefreshRate)

        controller.requestRefreshRate(120f)
        assertEquals(120, controller.currentRefreshRateHz.value)
        assertTrue(controller.isHighRefreshRate)

        scheduler.advanceBy(219L)
        assertTrue("Write must not happen before 220 ms", io.writes.isEmpty())

        scheduler.advanceBy(1L)
        assertEquals(listOf(120f to 120f), io.writes)
    }

    @Test
    fun `rapid toggles coalesce into a single write after 220 ms from the last request`() {
        val io = FakeRefreshRateIo(minHz = 60f, peakHz = 60f)
        val scheduler = FakeMainLooperScheduler()
        val controller = RefreshRateController(io, scheduler)

        controller.requestRefreshRate(120f)
        scheduler.advanceBy(150L)
        assertTrue(io.writes.isEmpty())

        controller.requestRefreshRate(90f)
        scheduler.advanceBy(150L)
        assertTrue("Earlier 220 ms timer should have been cancelled", io.writes.isEmpty())

        scheduler.advanceBy(70L)
        assertEquals(listOf(90f to 90f), io.writes)
    }

    @Test
    fun `tolerance check skips write when both min and peak are within 0_5 Hz of target`() {
        val io = FakeRefreshRateIo(minHz = 119.7f, peakHz = 120.3f)
        val scheduler = FakeMainLooperScheduler()
        val controller = RefreshRateController(io, scheduler)

        controller.requestRefreshRate(120f)
        scheduler.advanceBy(220L)

        assertTrue("Both min and peak within 0.5 Hz tolerance; write should be skipped", io.writes.isEmpty())
    }

    @Test
    fun `tolerance check writes when either min or peak differs by more than 0_5 Hz`() {
        val io = FakeRefreshRateIo(minHz = 60f, peakHz = 120f)
        val scheduler = FakeMainLooperScheduler()
        val controller = RefreshRateController(io, scheduler)

        controller.requestRefreshRate(120f)
        scheduler.advanceBy(220L)

        assertEquals(listOf(120f to 120f), io.writes)
    }

    @Test
    fun `a missing or invalid refresh rate cannot suppress a requested write`() {
        for (invalid in listOf(null, Float.NaN, Float.POSITIVE_INFINITY)) {
            val io = FakeRefreshRateIo(minHz = 120f, peakHz = invalid, activeDisplayHz = 60f)
            val controller = RefreshRateController(io, FakeMainLooperScheduler())
            assertEquals(60, controller.currentRefreshRateHz.value)
            controller.requestRefreshRate(120f)
            assertTrue(controller.flush())
            assertEquals(listOf(120f to 120f), io.writes)
            io.minHz = invalid
            controller.requestRefreshRate(120f)
            assertTrue(controller.flush())
            assertEquals(120f, io.minHz)
        }
    }

    @Test
    fun `invalid display readings fall back to the supported rates`() {
        val io = FakeRefreshRateIo(peakHz = null, activeDisplayHz = Float.NaN, maxSupportedHz = Float.POSITIVE_INFINITY)
        val controller = RefreshRateController(io, FakeMainLooperScheduler())
        assertEquals(60, controller.refresh())
        assertEquals(120f, controller.toggleRefreshRate())
        controller.requestRefreshRate(Float.NaN)
        assertTrue(controller.flush())
        assertEquals(listOf(120f to 120f), io.writes)
    }

    @Test
    fun `unregister flushes pending write immediately`() {
        val io = FakeRefreshRateIo(minHz = 60f, peakHz = 60f)
        val scheduler = FakeMainLooperScheduler()
        val controller = RefreshRateController(io, scheduler)

        controller.requestRefreshRate(120f)
        scheduler.advanceBy(50L)
        assertTrue(io.writes.isEmpty())

        controller.unregister()
        assertEquals(listOf(120f to 120f), io.writes)

        // Advancing past original timer must not duplicate the write.
        scheduler.advanceBy(300L)
        assertEquals(1, io.writes.size)
    }

    @Test
    fun `toggleRefreshRate switches at 90 Hz threshold between 60 Hz and max supported rate`() {
        val io = FakeRefreshRateIo(minHz = 60f, peakHz = 60f, maxSupportedHz = 120f)
        val scheduler = FakeMainLooperScheduler()
        val controller = RefreshRateController(io, scheduler)

        assertEquals(120f, controller.toggleRefreshRate())
        assertEquals(120, controller.currentRefreshRateHz.value)
        scheduler.advanceBy(220L)
        assertEquals(120f to 120f, io.writes.last())

        assertEquals(60f, controller.toggleRefreshRate())
        assertEquals(60, controller.currentRefreshRateHz.value)
        scheduler.advanceBy(220L)
        assertEquals(60f to 60f, io.writes.last())

        // At 90 Hz (>= 90), toggle drops to 60 Hz.
        controller.requestRefreshRate(90f)
        scheduler.advanceBy(220L)
        assertEquals(60f, controller.toggleRefreshRate())
    }

    @Test
    fun `failed refresh-rate write restores actual rate without overwriting newer tap`() {
        val io = FakeRefreshRateIo(minHz = 60f, peakHz = 60f, writeResult = false)
        val scheduler = FakeMainLooperScheduler()
        val controller = RefreshRateController(io, scheduler)

        controller.requestRefreshRate(120f)
        assertEquals(120, controller.currentRefreshRateHz.value)

        scheduler.advanceBy(220L)
        assertEquals(60, controller.currentRefreshRateHz.value)
    }

    @Test
    fun `refresh preserves pending UI target while write is deferred`() {
        val io = FakeRefreshRateIo(minHz = 60f, peakHz = 60f)
        val scheduler = FakeMainLooperScheduler()
        val controller = RefreshRateController(io, scheduler)

        controller.requestRefreshRate(120f)
        assertEquals(120, controller.refresh())
        assertEquals(120, controller.currentRefreshRateHz.value)

        scheduler.advanceBy(220L)
        io.peakHz = 60f
        assertEquals(60, controller.refresh())
        assertEquals(60, controller.currentRefreshRateHz.value)
    }

    /** Opening the panel reads the rate on another thread, which can fall just before the write. */
    @Test
    fun `a read just before the write does not leave the old rate on the tile`() {
        val io = FakeRefreshRateIo(minHz = 60f, peakHz = 60f)
        val controller = RefreshRateController(io, FakeMainLooperScheduler())
        io.beforeWrite = { controller.refresh() }

        controller.requestRefreshRate(120f)
        assertTrue(controller.flush())
        assertEquals(120f, io.peakHz)
        assertEquals(120, controller.currentRefreshRateHz.value)
    }
}
