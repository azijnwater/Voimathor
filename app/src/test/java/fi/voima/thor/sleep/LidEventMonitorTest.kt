package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LidEventMonitorTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun parsesLinux64BitSwLidEventsAndIgnoresOtherTypes() {
        val stream = ByteArrayInputStream(
            LidEventMonitor.encodeEvent(type = 1, code = 116, value = 1) + // EV_KEY KEY_POWER -> ignored
                LidEventMonitor.encodeEvent(type = LidEventMonitor.EV_SW, code = 2, value = 1) + // other switch -> ignored
                LidEventMonitor.encodeEvent(type = LidEventMonitor.EV_SW, code = LidEventMonitor.SW_LID, value = 1) +
                LidEventMonitor.encodeEvent(type = 0, code = 0, value = 0) + // EV_SYN -> ignored
                LidEventMonitor.encodeEvent(type = LidEventMonitor.EV_SW, code = LidEventMonitor.SW_LID, value = 0),
        )
        val seen = mutableListOf<Boolean>()
        LidEventMonitor.readEventsBlocking(stream) { seen += it }
        assertEquals(listOf(true, false), seen)
    }

    @Test fun parsesWindowPolicyLidStateFormats() {
        assertEquals(true, LidEventMonitor.parsePolicyLidClosed("mLidState=LID_CLOSED"))
        assertEquals(false, LidEventMonitor.parsePolicyLidClosed("mLidState=LID_OPEN"))
        assertEquals(true, LidEventMonitor.parsePolicyLidClosed("mLidState=0"))
        assertEquals(false, LidEventMonitor.parsePolicyLidClosed("mLidState=1"))
        assertEquals(false, LidEventMonitor.parsePolicyLidClosed("mLidState=LID_ABSENT\nmLidState=LID_OPEN"))
        assertEquals(true, LidEventMonitor.parsePolicyLidClosed("mLidState=LID_ABSENT\nmLidState=LID_CLOSED"))
        assertNull(LidEventMonitor.parsePolicyLidClosed("mLidState=LID_ABSENT"))
        assertNull(LidEventMonitor.parsePolicyLidClosed("unrelated"))
    }

    @Test fun reconnectsAfterEofAndRecoversMissedState() {
        val seen = Collections.synchronizedList(mutableListOf<Boolean>())
        val opens = AtomicInteger(0)
        val firstConnected = CountDownLatch(1)
        val secondConnected = CountDownLatch(1)
        val out1 = PipedOutputStream()
        val in1 = PipedInputStream(out1)
        val out2 = PipedOutputStream()
        val in2 = PipedInputStream(out2)
        var policyClosed = false

        val monitor = LidEventMonitor(
            devicePath = { "/dev/input/event3" },
            fifoFile = File(tmp.root, "lid.fifo"),
            openStream = {
                val n = opens.incrementAndGet()
                val input: InputStream = if (n == 1) in1 else in2
                object : LidEventMonitor.LidStream {
                    override val input: InputStream = input
                    override fun close() { runCatching { input.close() } }
                }
            },
            readCurrentState = { policyClosed },
            onLidState = { seen += it },
            onStatusChange = { up ->
                if (up && opens.get() == 1) firstConnected.countDown()
                if (up && opens.get() >= 2) secondConnected.countDown()
            },
        )

        monitor.start()
        try {
            assertTrue(firstConnected.await(3, TimeUnit.SECONDS))
            // Live close event over blocking pipe.
            out1.write(LidEventMonitor.encodeEvent(LidEventMonitor.EV_SW, LidEventMonitor.SW_LID, 1))
            out1.flush()
            val deadline1 = System.currentTimeMillis() + 3_000
            while (seen.lastOrNull() != true && System.currentTimeMillis() < deadline1) Thread.sleep(10)
            assertEquals(true, seen.lastOrNull())

            // Simulate helper/writer death AND a missed lid-open while disconnected.
            policyClosed = false
            out1.close()

            // Monitor must reconnect and sync the missed open state from policy.
            assertTrue(secondConnected.await(5, TimeUnit.SECONDS))
            assertEquals(false, seen.lastOrNull())
            assertTrue(monitor.connected)
        } finally {
            monitor.stop()
            runCatching { out2.close() }
        }
        assertFalse(monitor.connected)
    }
}
