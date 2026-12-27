package fi.voima.thor.core.helper

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.power.helper.NoopGpuProbe
import fi.voima.thor.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Gamepads that come, go and come back while the helper reads the buttons. The AYN button's own node always stays. */
class ButtonNodesTest {
    private class Node(val name: String) {
        private val kernel = PipedOutputStream()
        @Volatile var closed = false
        @Volatile var reader: Thread? = null
        val stream = object : PipedInputStream(kernel, 4096) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reader = Thread.currentThread()
                return super.read(b, off, len)
            }

            override fun close() {
                closed = true
                super.close()
            }
        }

        fun send(vararg parts: ByteArray) {
            kernel.write(records(*parts))
            kernel.flush()
        }

        /** The device is gone: its reader gets no more. */
        fun unplug() = kernel.close()
    }

    private val device = FakeDevice()
    private val opened = CopyOnWriteArrayList<Node>()
    @Volatile private var endAtOnce = false
    private val helper = Helper(
        device, { null }, FakeClock().now, quietLights(),
        openInput = { path ->
            val node = Node(path.substringAfterLast('/'))
            opened += node
            if (endAtOnce && node.name != "event0") node.unplug()
            node.stream
        },
        gpuProbe = NoopGpuProbe,
    )
    private val toHelper = PipedOutputStream()
    private val helperIn = PipedInputStream(toHelper, 65536)
    private val fromHelper = PipedInputStream(65536)
    private val helperOut = PipedOutputStream(fromHelper)
    private val lines = LinkedBlockingQueue<String>()

    @Before fun start() {
        thread(isDaemon = true) { helper.serve(helperIn, helperOut) }
        thread(isDaemon = true) { runCatching { fromHelper.bufferedReader().forEachLine { lines += it } } }
    }

    @After fun stop() {
        toHelper.close()
        opened.forEach { runCatching { it.unplug() } }
    }

    private fun plugged(vararg gamepads: Int) {
        val button = """
            I: Bus=0019 Vendor=0001 Product=0001 Version=0100
            N: Name="gpio-keys"
            H: Handlers=event0
            B: KEY=4 0 0 0
        """.trimIndent()
        val pads = gamepads.map {
            """
            I: Bus=0003 Vendor=2020 Product=0112 Version=0000
            N: Name="Xbox Wireless Controller"
            H: Handlers=event$it js0
            B: KEY=7fff000000000000 0 0 0 0
            """.trimIndent()
        }
        device.fs.files[InputDeviceList.PATH] = (listOf(button) + pads).joinToString("\n\n")
    }

    private fun watchL2() = ask(Request.Holds(listOf(HoldCombo(9, setOf(L2), 0, ButtonPress.CLICK))))

    private fun ask(request: Request) {
        toHelper.write((request.encode() + "\n").toByteArray())
        toHelper.flush()
        assertEquals(Wire.ok(), lines.poll(5, TimeUnit.SECONDS))
    }

    private fun names() = opened.map { it.name }

    private fun assertL2Works(node: Node) {
        node.send(key(L2, 1), syn(), key(L2, 0), syn())
        assertEquals("L2 on ${node.name}", HelperPush.Held(9).encode(), lines.poll(3, TimeUnit.SECONDS))
    }

    @Test fun aNewGamepadInPlaceOfTheOldOneIsRead() {
        plugged(5)
        watchL2()
        assertEquals(listOf("event0", "event5"), names())
        assertL2Works(opened[1])

        opened[1].unplug()
        plugged(7)
        watchL2()
        assertEquals(listOf("event0", "event5", "event7"), names())
        assertL2Works(opened[2])
    }

    @Test fun aControllerThatConnectsLaterIsReadToo() {
        plugged(5)
        watchL2()
        plugged(5, 8)
        watchL2()
        assertEquals("each node once", listOf("event0", "event5", "event8"), names())
        assertL2Works(opened[2])
        assertL2Works(opened[1])
    }

    /** The app can hear of the new gamepad before the reader of the old one has seen it end. */
    @Test fun aNewGamepadUnderTheSameNumberIsRead() {
        plugged(5)
        watchL2()
        watchL2()
        assertEquals(listOf("event0", "event5"), names())
        opened[1].unplug()
        waitUntil("event5 to be opened again", seconds = 3) { opened.size == 3 }
        assertL2Works(opened[2])
    }

    @Test fun aButtonHeldWhenItsControllerGoesIsLetGo() {
        plugged(5, 8)
        watchL2()
        val old = opened[1]
        val other = opened[2]
        old.send(key(310, 1), syn())
        waitUntil("310 to be read") { old.stream.available() == 0 }
        old.unplug()
        waitUntil("a press of L2 alone to count", seconds = 3) {
            other.send(key(L2, 1), syn(), key(L2, 0), syn())
            lines.poll(50, TimeUnit.MILLISECONDS) == HelperPush.Held(9).encode()
        }
    }

    /** A waiting read can outlast the close. When it ends at last, the same gamepad is already read by another reader. */
    @Test fun aReaderClosedOnPurposeLeavesTheHeldButtonsWhenItEnds() {
        plugged(5)
        watchL2()
        val old = opened[1]
        waitUntil("the old reader to wait") { old.reader?.state == Thread.State.TIMED_WAITING }
        ask(Request.Holds(emptyList()))
        ask(Request.Live(true))
        assertEquals(listOf("event0", "event5", "event0", "event5"), names())
        val now = opened[3]
        now.send(key(L2, 1), syn())
        assertEquals(HelperPush.Pressed(listOf(L2)).encode(), lines.poll(3, TimeUnit.SECONDS))

        assertTrue("the old reader still waits", old.reader!!.isAlive)
        old.unplug()
        old.reader!!.join(3000)
        assertTrue("the old reader ended", !old.reader!!.isAlive)
        now.send(key(R2, 1), syn())
        assertEquals(HelperPush.Pressed(listOf(L2, R2)).encode(), lines.poll(3, TimeUnit.SECONDS))
    }

    @Test fun aGamepadThatKeepsEndingIsClosedAndNotOpenedOverAndOver() {
        endAtOnce = true
        plugged(5, 8)
        repeat(3) { watchL2() }
        waitUntil("the ended ones to be closed", seconds = 3) { onlyTheAynButtonIsOpen() }
        Thread.sleep(300)
        assertTrue(onlyTheAynButtonIsOpen())
        assertEquals(1, names().count { it == "event0" })
        for (pad in listOf("event5", "event8")) {
            val times = names().count { it == pad }
            assertTrue("$pad was opened $times times", times <= 6)
        }
    }

    private fun onlyTheAynButtonIsOpen() = opened.all { it.closed == (it.name != "event0") }

    private companion object {
        const val L2 = 312
        const val R2 = 313
    }
}
