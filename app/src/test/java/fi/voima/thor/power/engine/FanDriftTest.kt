package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.store.PowerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Something outside Voima sets the vendor `fan_mode` back while Voima drives the fan. */
@RunWith(RobolectricTestRunner::class)
class FanDriftTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val port = FakePort()
    private val loop = FakeLoop()
    private val logs = mutableListOf<String>()
    private var readings = Readings(cpuC = 75, gpuC = 70)
    private val engine = PowerEngine(
        store, port, port.fs, { readings }, loop, FakeWakeLock(),
        vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() },
        now = { loop.now },
        log = { logs += it },
    )

    init {
        store.setManage(true)
        port.settings["fan_mode"] = "4"
    }

    private fun running() {
        engine.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()
    }

    private fun tick() = loop.advance(1_000)

    private fun retakes() = port.commands().count { "settings put system fan_mode 6" in it }

    /** The vendor takes the fan back and its ContentObserver fires. */
    private fun vendorTakesBack(mode: String = "4") {
        port.settings["fan_mode"] = mode
        engine.vendorFanChanged()
        loop.runReady()
    }

    @Test fun driftRetakesPassthroughAndResendsTheDutyAtOnce() {
        store.setFanMode(FanMode.QUIET)
        running()
        repeat(3) { tick() }
        val held = port.fans.last()!!
        assertTrue(held > 0)
        val entries = retakes()
        val sent = port.fans.size

        vendorTakesBack()

        assertEquals("6", port.settings["fan_mode"])
        assertEquals(entries + 1, retakes())
        assertEquals(sent + 1, port.fans.size)
        assertEquals(held, port.fans.last())
        assertTrue(logs.any { "drifted to 4" in it })
        assertTrue(logs.any { "retaken" in it && "was 4" in it })
        assertNull(engine.problem.value)
    }

    @Test fun theTickNoticesDriftTheObserverMissed() {
        store.setFanMode(FanMode.QUIET)
        running()
        tick()
        port.settings["fan_mode"] = "5"
        repeat(FanDriver.VENDOR_CHECK_MS.toInt() / 1000) { tick() }
        assertEquals("6", port.settings["fan_mode"])
        assertTrue(logs.any { "drifted to 5" in it })
    }

    @Test fun ownPassthroughWritesAreNotDrift() {
        store.setFanMode(FanMode.QUIET)
        running()
        val entries = retakes()
        engine.vendorFanChanged()
        loop.runReady()
        repeat(20) { tick() }
        assertEquals(entries, retakes())
        assertTrue(logs.isEmpty())
    }

    @Test fun repeatedDriftBacksOffWithGrowingDelaysAndReportsIt() {
        store.setFanMode(FanMode.QUIET)
        running()
        tick()
        val entries = retakes()
        repeat(DriftGuard.MAX_RETAKES) {
            vendorTakesBack()
            loop.advance(4_000)
        }
        assertEquals(entries + DriftGuard.MAX_RETAKES, retakes())
        assertNull(engine.problem.value)

        // One more within the window: back off instead of fighting, and say so.
        vendorTakesBack()
        assertEquals("4", port.settings["fan_mode"])
        assertEquals(entries + DriftGuard.MAX_RETAKES, retakes())
        assertEquals("${FanDriver.DRIFT_PROBLEM} (fan_mode 4)", engine.problem.value)
        assertTrue(logs.any { "backing off 10 s" in it })

        // Observer events while backing off change nothing.
        vendorTakesBack()
        loop.advance(5_000)
        assertEquals(entries + DriftGuard.MAX_RETAKES, retakes())

        // The first backoff ends: one retake from the tick.
        loop.advance(DriftGuard.FIRST_BACKOFF_MS)
        assertEquals("6", port.settings["fan_mode"])
        assertEquals(entries + DriftGuard.MAX_RETAKES + 1, retakes())

        // Taken back again at once: the delay doubles.
        vendorTakesBack()
        assertEquals("4", port.settings["fan_mode"])
        assertTrue(logs.any { "backing off 20 s" in it })
        loop.advance(DriftGuard.FIRST_BACKOFF_MS + 1_000)
        assertEquals("4", port.settings["fan_mode"])
        loop.advance(DriftGuard.FIRST_BACKOFF_MS)
        assertEquals("6", port.settings["fan_mode"])

        // Passthrough holds: the problem clears.
        loop.advance(DriftGuard.STABLE_MS + FanDriver.VENDOR_CHECK_MS)
        assertNull(engine.problem.value)
    }

    @Test fun backoffDelayIsCapped() {
        val g = DriftGuard()
        var t = 0L
        var lastDelay = 0L
        repeat(40) {
            when (val v = g.drifted(t)) {
                is DriftGuard.Verdict.BackOff -> {
                    assertTrue(v.delayMs >= lastDelay)
                    lastDelay = v.delayMs
                    t += v.delayMs
                }
                else -> t += 1_000
            }
        }
        assertEquals(DriftGuard.MAX_BACKOFF_MS, lastDelay)
    }

    @Test fun stockAndUnmanagedFansAreLeftAlone() {
        for (mode in listOf(FanMode.STOCK, null)) {
            port.batches.clear()
            if (mode == null) store.setFanMode(null) else store.setFanMode(mode)
            engine.settingsChanged()
            if (!port.connected) running() else loop.runReady()
            tick()
            port.batches.clear()
            val sent = port.fans.size
            vendorTakesBack("5")
            repeat(15) { tick() }
            assertEquals("$mode", 0, retakes())
            assertEquals("$mode", "5", port.settings["fan_mode"])
            assertEquals("$mode", sent, port.fans.size)
        }
        assertTrue(logs.isEmpty())
    }

    @Test fun screenOffHandsTheFanToTheVendorWithoutDrift() {
        store.setFanMode(FanMode.QUIET)
        running()
        tick()
        engine.setScreen(false)
        loop.runReady()
        val entries = retakes()
        vendorTakesBack()
        loop.advance(10_000)
        assertEquals(entries, retakes())
        assertTrue(logs.isEmpty())
    }

    @Test fun anUnchangedDutyIsResentPeriodically() {
        store.setFanMode(FanMode.QUIET)
        running()
        // Let the smoothed temperature settle so the computed duty stops changing.
        repeat(30) { tick() }
        val held = port.fans.last()!!
        val sent = port.fans.size
        // Once per REWRITE_MS, not once per tick, whatever phase the last write was in.
        repeat(FanDriver.REWRITE_MS.toInt() / 1000 * 3) { tick() }
        assertEquals(sent + 3, port.fans.size)
        assertTrue(port.fans.drop(sent).all { it == held })
    }

    @Test fun recordUsesVendorFanModeWithoutShell() {
        port.settings["fan_mode"] = "4"
        store.setFanMode(FanMode.QUIET)
        running()
        assertEquals(4, store.ledger.fanBefore)
        assertTrue(port.shells.none { "fan_mode" in it })
    }
}
