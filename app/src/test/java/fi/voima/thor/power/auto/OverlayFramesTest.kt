package fi.voima.thor.power.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayFramesTest {
    private val host = FakeHost()
    private val io = FakeIo()
    private var auto = false
    private var overlay = true
    private val frames = OverlayFrames(host, io, { auto }, { overlay }, { 120 }).also { it.attach() }

    @Test fun aGameIsReadInEveryModeWhileTheOverlayShowsIt() {
        host.game = "info.cemu.cemu"
        host.tick()
        assertEquals(listOf(Triple("info.cemu.cemu", 120, 120)), io.frameCalls)
        assertEquals("info.cemu.cemu", frames.game)
        overlay = false
        repeat(3) { host.tick() }
        assertEquals("nobody looks", 1, io.frameCalls.size)
        assertEquals(1, io.stops)
        assertNull(frames.game)
    }

    @Test fun autoReadsForItself() {
        host.game = "info.cemu.cemu"
        host.tick()
        auto = true
        repeat(3) { host.tick() }
        assertEquals(1, io.frameCalls.size)
        assertEquals("a stop would end Auto's reads", 0, io.stops)
        assertNull(frames.game)
    }

    @Test fun withoutAGameNothingIsRead() {
        host.tick()
        assertTrue(io.frameCalls.isEmpty())
        host.game = "info.cemu.cemu"
        host.tick()
        host.stop()
        assertEquals(1, io.stops)
        assertNull(frames.game)
    }
}
