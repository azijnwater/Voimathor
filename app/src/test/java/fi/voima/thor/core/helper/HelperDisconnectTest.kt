package fi.voima.thor.core.helper

import fi.voima.thor.power.helper.BoundedDump
import fi.voima.thor.power.helper.SurfaceDump
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** SurfaceFlinger holding every dump call until [release]. */
private class StuckSurface : SurfaceDump {
    val release = CountDownLatch(1)
    val calls = AtomicInteger()
    override fun dump(args: List<String>): String? {
        calls.incrementAndGet()
        release.await(30, TimeUnit.SECONDS)
        return null
    }
}

class HelperDisconnectTest {
    private val surface = StuckSurface()

    @After fun tearDown() = surface.release.countDown()

    @Test fun aStuckDumpDoesNotHideTheAppGoingAway() {
        val device = FakeDevice()
        val helper = Helper(device, surface, FakeClock().now, quietLights(), noInput)
        val toHelper = PipedOutputStream()
        val helperIn = PipedInputStream(toHelper, 65536)
        val fromHelper = PipedInputStream(65536)
        val helperOut = PipedOutputStream(fromHelper)
        val serving = Executors.newSingleThreadExecutor().submit<List<StepOutcome>> { helper.serve(helperIn, helperOut) }

        toHelper.write((Request.Fan(25_000).encode() + "\n").toByteArray())
        toHelper.write((Request.Frames("com.example.game", 60, 120).encode() + "\n").toByteArray())
        toHelper.flush()
        toHelper.close()

        serving.get(2, TimeUnit.SECONDS)
        assertTrue("handed back", device.commands().contains("settings put system fan_mode 4"))
        assertEquals(1, helper.dumpTimeouts)
    }

    @Test fun anAbandonedCallMakesLaterCallsReturnAtOnceUntilItEnds() {
        val bounded = BoundedDump(surface, 100)
        assertNull(bounded.dump(listOf("--timestats", "-dump")))
        val started = System.nanoTime()
        assertNull(bounded.dump(listOf("--timestats", "-clear")))
        assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(50))
        assertEquals("the second call never reached SurfaceFlinger", 1, surface.calls.get())

        surface.release.countDown()
        var waited = 0
        while (surface.calls.get() == 1 && bounded.dump(emptyList()) == null && waited++ < 50) Thread.sleep(10)
        assertEquals("calls go through again once the stuck one ends", 2, surface.calls.get())
        assertEquals(1, bounded.timeouts)
    }
}
