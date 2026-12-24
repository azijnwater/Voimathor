package fi.voima.thor.core.helper

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.helper.HoldCombo
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Both directions of one connection. [kill] is the helper dying. */
class PipeLink : HelperLink {
    private val toHelper = PipedOutputStream()
    val helperIn = PipedInputStream(toHelper, 65536)
    val helperOut = PipedOutputStream()
    override val input = PipedInputStream(helperOut, 65536)
    override val output = toHelper
    @Volatile var closed = false

    override fun close() {
        closed = true
        runCatching { toHelper.close() }
        runCatching { input.close() }
    }

    fun kill() = helperOut.close()
}

class HelperClientTest {
    private val clock = FakeClock()
    private val tasks = ConcurrentLinkedQueue<Pair<Long, () -> Unit>>()
    private val links = mutableListOf<PipeLink>()
    private var connectWorks = true
    private val connector = HelperConnector { if (connectWorks) PipeLink().also { links += it } else null }

    private fun client(timeoutMs: Long = HelperClient.REPLY_TIMEOUT_MS, connector: HelperConnector = this.connector) =
        HelperClient(connector, clock.now, { delay, task -> tasks += delay to task }, timeoutMs)

    /** Runs the next scheduled task after advancing the clock by its delay. Waits for one to appear. */
    private fun runNext(): Long {
        val deadline = System.currentTimeMillis() + 5_000
        while (tasks.isEmpty()) {
            check(System.currentTimeMillis() < deadline) { "nothing was scheduled" }
            Thread.sleep(5)
        }
        val (delay, task) = tasks.remove()
        clock.ms += delay
        task()
        return delay
    }

    private fun awaitStatus(c: HelperClient, want: HelperStatus) {
        val deadline = System.currentTimeMillis() + 5_000
        while (c.status(HelperOwner.POWER).value != want) {
            check(System.currentTimeMillis() < deadline) { "status ${c.status(HelperOwner.POWER).value}, wanted $want" }
            Thread.sleep(5)
        }
    }

    @Test fun reconnectsTwoSecondsAfterTheHelperDies() {
        val c = client()
        c.start(HelperOwner.POWER)
        assertEquals(HelperStatus.Starting, c.status(HelperOwner.POWER).value)
        assertEquals(0L, runNext())
        assertEquals(HelperStatus.Up(1), c.status(HelperOwner.POWER).value)
        links.last().kill()
        assertEquals(ReconnectRule.RETRY_MS, runNext())
        assertEquals(HelperStatus.Up(2), c.status(HelperOwner.POWER).value)
    }

    @Test fun givesUpAfterThreeFailuresInAMinuteUntilAskedAgain() {
        val c = client()
        c.start(HelperOwner.POWER)
        runNext()
        links.last().kill()
        runNext()
        links.last().kill()
        runNext()
        links.last().kill()
        awaitStatus(c, HelperStatus.NotRunning(HelperClient.NOT_RUNNING))
        Thread.sleep(50)
        assertTrue(tasks.isEmpty())
        assertTrue(c.ping().exceptionOrNull()!!.message == HelperClient.NOT_RUNNING)

        c.start(HelperOwner.POWER)
        assertEquals(0L, runNext())
        assertEquals(HelperStatus.Up(4), c.status(HelperOwner.POWER).value)
    }

    @Test fun failedStartsCountToo() {
        connectWorks = false
        val c = client()
        c.start(HelperOwner.POWER)
        runNext()
        runNext()
        runNext()
        assertEquals(HelperStatus.NotRunning(HelperClient.NOT_RUNNING), c.status(HelperOwner.POWER).value)
        assertTrue(tasks.isEmpty())
    }

    @Test fun failuresSpreadOverMoreThanAMinuteKeepRetrying() {
        val c = client()
        c.start(HelperOwner.POWER)
        runNext()
        repeat(5) {
            clock.ms += 40_000
            links.last().kill()
            assertEquals(ReconnectRule.RETRY_MS, runNext())
        }
        assertEquals(HelperStatus.Up(6), c.status(HelperOwner.POWER).value)
    }

    @Test fun stopClosesTheLinkAndDoesNotReconnect() {
        val c = client(timeoutMs = 200)
        c.start(HelperOwner.POWER)
        runNext()
        c.stop(HelperOwner.POWER)
        assertTrue(links.last().closed)
        assertEquals(HelperStatus.Stopped, c.status(HelperOwner.POWER).value)
        Thread.sleep(50)
        assertTrue(tasks.isEmpty())
    }

    @Test fun talksToARealHelperAndSeesPushes() {
        val device = FakeDevice().apply {
            fs.files[InputDeviceList.PATH] = "H: Handlers=event3\nB: KEY=7fff000000000000 0 0 0 0\n"
        }
        val pad = PipedOutputStream()
        val padIn = PipedInputStream(pad, 4096)
        val helper = Helper(device, { null }, FakeClock().now, quietLights()) { padIn }
        val c = client()
        c.start(HelperOwner.POWER)
        runNext()
        val link = links.last()
        val serving = Thread { helper.serve(link.helperIn, link.helperOut) }.apply { start() }

        assertTrue(c.ping().isSuccess)
        assertEquals(listOf("0-7", ""), c.read(listOf("/sys/devices/system/cpu/possible", "/missing")).getOrThrow())
        assertEquals(listOf(StepOutcome(true), StepOutcome(true, "1")), c.apply(listOf(Step.Write("/sys/x", "1"), Step.ExpectFile("/sys/x", "1"))).getOrThrow())
        assertTrue(c.start(HelperOwner.INPUT).let { c.holds(listOf(HoldCombo(1, setOf(314, 315), 0, ButtonPress.CLICK))) }.isSuccess)

        runBlocking {
            val combo = async(start = CoroutineStart.UNDISPATCHED) { c.pushes.first() }
            pad.write(records(key(314, 1), key(315, 1)))
            pad.flush()
            assertEquals(HelperPush.Held(1), withTimeout(5_000) { combo.await() })
        }
        assertTrue(c.frames("com.example.game", 60, 120).getOrThrow() == null)

        c.stop(HelperOwner.POWER)
        serving.join(5_000)
        assertTrue(device.writes().contains("write /sys/devices/system/cpu/cpu7/online 1"))
        pad.close()
    }

    @Test fun aLateReplyIsDroppedSoLaterRepliesStayInOrder() {
        val c = client(timeoutMs = 200)
        c.start(HelperOwner.POWER)
        runNext()
        val link = links.last()
        val requests = link.helperIn.bufferedReader()
        assertTrue(c.ping().isFailure)
        assertEquals("ping", requests.readLine())

        val reply = { line: String ->
            link.helperOut.write((line + "\n").toByteArray())
            link.helperOut.flush()
        }
        reply(Wire.ok("pong"))
        val responder = Thread {
            assertEquals("sh\tid -u", requests.readLine())
            reply(Wire.ok("0"))
        }.apply { start() }
        assertEquals("0", c.shell("id -u").getOrThrow())
        responder.join()
        c.stop(HelperOwner.POWER)
    }

    @Test fun aPermanentlySilentHelperIsClosedAndReconnected() {
        val c = client(timeoutMs = 100)
        c.start(HelperOwner.POWER)
        runNext()
        assertEquals(1, links.size)
        assertTrue(c.status(HelperOwner.POWER).value is HelperStatus.Up)

        // First timeout keeps the connection alive (allows a single late reply).
        assertTrue(c.ping().isFailure)
        assertTrue(c.connected())

        // Second consecutive timeout invalidates the silent connection and triggers reconnect.
        assertTrue(c.ping().isFailure)
        assertTrue(!c.connected())
        runNext()
        assertEquals(2, links.size)
        assertTrue(c.status(HelperOwner.POWER).value is HelperStatus.Up)
        c.stop(HelperOwner.POWER)
    }

    /** A live helper answers release before closing its pipe. */
    private fun stopWithReply(client: HelperClient, owner: HelperOwner, link: PipeLink) {
        val request = CompletableFuture.supplyAsync {
            val line = link.helperIn.bufferedReader().readLine()
            link.helperOut.write((Wire.ok() + "\n").toByteArray())
            link.helperOut.flush()
            line
        }
        assertTrue(client.stop(owner).isSuccess)
        assertEquals(Request.Release(owner).encode(), request.get(5, TimeUnit.SECONDS))
        assertTrue(link.closed)
    }

    @Test fun overlappingConnectClosesDuplicateLinkAndIgnoresLateFailure() {
        val duplicate = PipeLink()
        finishFirstConnectionLate(duplicate)
        assertTrue(duplicate.closed)
    }

    @Test fun lateFailedOverlappingConnectDoesNotClobberActiveUpConnection() {
        finishFirstConnectionLate(null)
    }

    private fun finishFirstConnectionLate(late: PipeLink?) {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val active = PipeLink()
        val c = client(connector = HelperConnector {
            if (entered.count > 0) {
                entered.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                late
            } else active
        })
        c.start(HelperOwner.POWER)
        val first = CompletableFuture.runAsync { runNext() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            c.stop(HelperOwner.POWER)
            c.start(HelperOwner.LIGHTS)
            runNext()
            assertEquals(HelperStatus.Up(1), c.status(HelperOwner.LIGHTS).value)
        } finally {
            resume.countDown()
        }
        first.get(5, TimeUnit.SECONDS)
        assertTrue(!active.closed)
        assertEquals(HelperStatus.Up(1), c.status(HelperOwner.LIGHTS).value)
        assertTrue(tasks.isEmpty())
        stopWithReply(c, HelperOwner.LIGHTS, active)
    }

    @Test fun brokenOutputPipeTriggersImmediateReconnectEvenIfInputStaysOpen() {
        val c = client()
        c.start(HelperOwner.POWER)
        runNext()
        val broken = links.single()
        broken.helperIn.close()
        assertTrue(c.ping().isFailure)
        assertTrue(broken.closed)
        assertEquals(HelperStatus.Starting, c.status(HelperOwner.POWER).value)
        assertEquals(1, tasks.size)
        assertEquals(ReconnectRule.RETRY_MS, runNext())
        assertEquals(HelperStatus.Up(2), c.status(HelperOwner.POWER).value)
        stopWithReply(c, HelperOwner.POWER, links.last())
    }

    @Test fun stopOneOwnerDuringEofLeavesRemainingOwnerReconnectingCleanly() {
        val c = client()
        c.start(HelperOwner.POWER)
        c.start(HelperOwner.LIGHTS)
        runNext()
        assertEquals(HelperStatus.Up(1), c.status(HelperOwner.POWER).value)
        assertEquals(HelperStatus.Up(1), c.status(HelperOwner.LIGHTS).value)

        links.single().kill()
        assertTrue(c.stop(HelperOwner.POWER).isFailure)
        assertEquals(HelperStatus.Stopped, c.status(HelperOwner.POWER).value)
        assertEquals(ReconnectRule.RETRY_MS, runNext())
        assertEquals(HelperStatus.Up(2), c.status(HelperOwner.LIGHTS).value)
        assertEquals(HelperStatus.Stopped, c.status(HelperOwner.POWER).value)
        stopWithReply(c, HelperOwner.LIGHTS, links.last())
    }
}
