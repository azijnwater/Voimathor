package fi.voima.thor.core.helper

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.power.helper.NoopGpuProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Presses on their way from the app to the timing in the helper, with the real client and helper on piped streams. */
class ShortcutRoutesTest {
    private val pad = PipedOutputStream()
    private val padIn = PipedInputStream(pad, 65536)
    private val dumping = CountDownLatch(1)
    private val dumpDone = CountDownLatch(1)
    private val padWrites = CopyOnWriteArrayList<ByteArray>()
    private val helper = Helper(
        FakeDevice().apply {
            fs.files[InputDeviceList.PATH] = """
                I: Bus=0003 Vendor=2020 Product=0112 Version=0000
                N: Name="Thor Gamepad"
                H: Handlers=event5 js0
                B: KEY=7fff000000000000 0 40000000 0 0
            """.trimIndent()
        },
        {
            dumping.countDown()
            dumpDone.await(5, TimeUnit.SECONDS)
            null
        },
        { System.nanoTime() / 1_000_000 }, quietLights(),
        openInput = { padIn },
        gpuProbe = NoopGpuProbe,
        writeInput = { _, bytes -> padWrites += bytes; true },
    )
    private val client = HelperClient(connector = {
        val toHelper = PipedOutputStream()
        val helperIn = PipedInputStream(toHelper, 65536)
        val fromHelper = PipedInputStream(65536)
        val helperOut = PipedOutputStream(fromHelper)
        thread(isDaemon = true) { helper.serve(helperIn, helperOut) }
        // The ticker of HelperMain.
        thread(isDaemon = true) {
            while (true) {
                Thread.sleep(5)
                if (helper.needsTick) helper.tick()
            }
        }
        object : HelperLink {
            override val input = fromHelper
            override val output = toHelper
            override fun close() = toHelper.close()
        }
    })
    private val fired = CopyOnWriteArrayList<Int>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private fun connect(vararg combos: HoldCombo) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { client.pushes.collect { if (it is HelperPush.Held) fired += it.id } }
        client.start(HelperOwner.INPUT)
        client.start(HelperOwner.POWER)
        waitFor("the helper") { client.connected() && client.status(HelperOwner.POWER).value is HelperStatus.Up }
        assertTrue(client.heard(setOf(BACK, UP)).isSuccess)
        assertTrue(client.holds(combos.toList()).isSuccess)
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 3_000_000_000
        while (!done()) {
            check(System.nanoTime() < end) { "still waiting for $what" }
            Thread.sleep(2)
        }
    }

    @After fun end() {
        dumpDone.countDown()
        scope.cancel()
        client.stop(HelperOwner.POWER)
        client.stop(HelperOwner.INPUT)
        pad.close()
    }

    /** Auto's look at the frames of a game takes up to a second, and its presses are on time all the same. */
    @Test fun aHoldFiresWhileTheHelperReadsFrames() {
        connect(HoldCombo(7, setOf(BACK, UP), 150))
        val reading = thread { client.frames("game", 60, 60, probe = true) }
        assertTrue(dumping.await(3, TimeUnit.SECONDS))
        val presses = thread {
            client.press(BACK, true)
            client.press(UP, true)
            Thread.sleep(400)
            client.press(UP, false)
            client.press(BACK, false)
        }
        Thread.sleep(600)
        val inTime = fired.toList()
        dumpDone.countDown()
        presses.join(3_000)
        reading.join(3_000)
        assertEquals("fired while held", listOf(7), inTime)
        Thread.sleep(50)
        assertEquals("once", listOf(7), fired.toList())
    }

    @Test fun theGameGetsBackAtOnceWhileTheHelperReadsFrames() {
        connect(HoldCombo(7, setOf(BACK, UP), 150))
        val reading = thread { client.frames("game", 60, 60) }
        assertTrue(dumping.await(3, TimeUnit.SECONDS))
        val passing = thread { client.pass(BACK, true) }
        passing.join(500)
        val inTime = padWrites.size
        dumpDone.countDown()
        reading.join(3_000)
        assertEquals(1, inTime)
    }

    /** With AYN's Standard controller, or a paired one, nobody tells the app of the d-pad. It is two axes on the gamepad. */
    @Test fun theDpadCountsAsTheGamepadsAxisToo() {
        connect(HoldCombo(7, setOf(BACK, UP), 0, ButtonPress.CLICK), HoldCombo(8, setOf(BACK, DOWN), 0, ButtonPress.CLICK))
        fun hat(value: Int) = InputRecord(InputRecord.EV_ABS, 17, value).bytes()
        pad.write(records(key(BACK, 1), syn(), hat(-1), syn(), hat(0), syn(), hat(1), syn(), hat(0), syn(), key(BACK, 0), syn()))
        pad.flush()
        waitFor("both directions") { fired.size >= 2 }
        assertEquals(listOf(7, 8), fired.toList())
    }

    /** Let through to the game, the press is on the gamepad after the app told of it. */
    @Test fun aDirectionTheAppToldOfCountsOnce() {
        connect(HoldCombo(7, setOf(UP), 300, ButtonPress.TWICE), HoldCombo(9, setOf(312), 0, ButtonPress.CLICK))
        client.press(UP, true)
        client.press(UP, false)
        val hat = { v: Int -> InputRecord(InputRecord.EV_ABS, 17, v).bytes() }
        pad.write(records(hat(-1), syn(), hat(0), syn(), key(312, 1), syn()))
        pad.flush()
        waitFor("L2") { 9 in fired }
        assertEquals(listOf(9), fired.toList())
    }

    private companion object {
        const val BACK = InputDeviceList.KEY_BACK
        const val UP = 544
        const val DOWN = 545
    }
}
