package fi.voima.thor.core.helper

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.joinThreads
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.waitUntil
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** The answer to the ping that every new helper gets first. */
    fun answerFirst() = say(Wire.ok("pong"))

    fun say(line: String) {
        helperOut.write((line + "\n").toByteArray())
        helperOut.flush()
    }
}

class HelperClientTest {
    private val earlier = Thread.getAllStackTraces().keys
    private val clock = FakeClock()
    private val tasks = ConcurrentLinkedQueue<Pair<Long, () -> Unit>>()
    private val links = mutableListOf<PipeLink>()
    private var connectWorks = true
    private val connector = HelperConnector { if (connectWorks) PipeLink().also { links += it; it.answerFirst() } else null }

    private fun client(timeoutMs: Long = HelperClient.REPLY_TIMEOUT_MS, connector: HelperConnector = this.connector) =
        HelperClient(connector, clock.now, { delay, task -> tasks += delay to task }, timeoutMs)

    /** Runs the next scheduled task after advancing the clock by its delay. Waits for one to appear. */
    private fun runNext(): Long {
        waitUntil("something scheduled") { tasks.isNotEmpty() }
        val (delay, task) = tasks.remove()
        clock.ms += delay
        task()
        return delay
    }

    private fun awaitStatus(c: HelperClient, want: HelperStatus) = waitUntil("$want") { c.status(HelperOwner.POWER).value == want }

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
        joinThreads("helper-reader", except = earlier)
        assertEquals("power goes on trying", ReconnectRule.AGAIN_MS, tasks.remove().first)
        assertTrue(tasks.isEmpty())
        assertTrue(c.ping().exceptionOrNull()!!.message == HelperClient.NOT_RUNNING)

        c.start(HelperOwner.POWER)
        assertEquals(0L, runNext())
        assertEquals(HelperStatus.Up(4), c.status(HelperOwner.POWER).value)
    }

    @Test fun failedStartsCountToo() {
        connectWorks = false
        val c = client()
        c.start(HelperOwner.LIGHTS)
        runNext()
        runNext()
        runNext()
        assertEquals(HelperStatus.NotRunning(HelperClient.NOT_RUNNING), c.status(HelperOwner.LIGHTS).value)
        assertTrue("only power goes on trying", tasks.isEmpty())
    }

    @Test fun powerGetsAHelperBackByItselfAfterFailedStarts() {
        connectWorks = false
        val c = client()
        c.start(HelperOwner.POWER)
        repeat(3) { runNext() }
        repeat(20) {
            assertEquals(ReconnectRule.AGAIN_MS, runNext())
            assertEquals(HelperStatus.NotRunning(HelperClient.NOT_RUNNING), c.status(HelperOwner.POWER).value)
        }
        connectWorks = true
        runNext()
        assertEquals(HelperStatus.Up(1), c.status(HelperOwner.POWER).value)
        stopWithReply(c, HelperOwner.POWER, links.last())
    }

    /** With the screen on, power given up after three failed starts, and the tries [waits] ms apart after that. */
    private fun givenUpWithTheScreenOn(vararg waits: Long): HelperClient {
        connectWorks = false
        val c = client()
        c.screen(true)
        c.start(HelperOwner.POWER)
        repeat(3) { runNext() }
        for (ms in waits) assertEquals(ms, runNext())
        return c
    }

    @Test fun withTheScreenOnEveryFailureMakesTheNextTryRarer() {
        givenUpWithTheScreenOn(32_000, 64_000, 128_000, 256_000, 300_000, 300_000)
    }

    @Test fun askingAgainGoesBackToTheShortWait() {
        val c = givenUpWithTheScreenOn(32_000, 64_000, 128_000)
        tasks.clear()
        c.start(HelperOwner.POWER)
        assertEquals(listOf(0L, ReconnectRule.RETRY_MS, ReconnectRule.RETRY_MS, ReconnectRule.AGAIN_MS), List(4) { runNext() })
    }

    @Test fun theScreenGoingOffEndsALongWait() {
        val c = givenUpWithTheScreenOn(32_000, 64_000, 128_000)
        val (long, late) = tasks.remove()
        assertEquals(256_000L, long)
        clock.ms += 10_000
        c.screen(false)
        assertEquals("32 s after the last try", ReconnectRule.AGAIN_MS - 10_000, runNext())
        assertEquals(ReconnectRule.AGAIN_MS, runNext())
        connectWorks = true
        late()
        assertTrue("the long wait does nothing any more", links.isEmpty())
    }

    @Test fun theScreenGoingOffLateInALongWaitTriesAlmostAtOnce() {
        val c = givenUpWithTheScreenOn(32_000, 64_000, 128_000)
        tasks.clear()
        clock.ms += 200_000
        c.screen(false)
        assertEquals(ReconnectRule.RETRY_MS, runNext())
    }

    @Test fun onlyAHelperThatLastsAMinuteBringsTheShortWaitBack() {
        val c = givenUpWithTheScreenOn(32_000, 64_000)
        connectWorks = true
        assertEquals(128_000L, runNext())
        repeat(2) {
            links.last().kill()
            assertEquals("a helper that answered is replaced quickly", ReconnectRule.RETRY_MS, runNext())
        }
        links.last().kill()
        assertEquals("three that ended soon", 256_000L, runNext())
        assertTrue(c.status(HelperOwner.POWER).value is HelperStatus.Up)

        clock.ms += ReconnectRule.WINDOW_MS
        connectWorks = false
        links.last().kill()
        assertEquals(listOf(ReconnectRule.RETRY_MS, ReconnectRule.RETRY_MS, ReconnectRule.AGAIN_MS), List(3) { runNext() })
    }

    @Test fun askingAgainAfterAGiveUpDoesNotWaitForTheNextTry() {
        connectWorks = false
        val c = client()
        c.start(HelperOwner.POWER)
        repeat(3) { runNext() }
        val (_, late) = tasks.remove()
        connectWorks = true
        c.start(HelperOwner.POWER)
        assertEquals(0L, runNext())
        assertEquals(HelperStatus.Up(1), c.status(HelperOwner.POWER).value)
        late()
        assertEquals("the try that was due does nothing", 1, links.size)
        stopWithReply(c, HelperOwner.POWER, links.last())
    }

    @Test fun helpersThatEndWithoutAnAnswerCountHoweverLongTheyTook() {
        val c = client(connector = HelperConnector { PipeLink().also { links += it; clock.ms += 40_000; it.kill() } })
        c.start(HelperOwner.LIGHTS)
        repeat(3) { runNext() }
        assertEquals(HelperStatus.NotRunning(HelperClient.NOT_RUNNING), c.status(HelperOwner.LIGHTS).value)
        assertTrue(tasks.isEmpty())
    }

    @Test fun lettingGoEndsTheWaitForTheFirstAnswer() {
        val c = client(connector = HelperConnector { PipeLink().also { links += it } })
        c.start(HelperOwner.POWER)
        val starting = CompletableFuture.runAsync { runNext() }
        waitUntil("the ping") { links.size == 1 && links[0].helperIn.available() > 0 }
        assertEquals(HelperStatus.Starting, c.status(HelperOwner.POWER).value)
        c.stop(HelperOwner.POWER)
        starting.get(5, TimeUnit.SECONDS)
        assertTrue(links.single().closed)
        assertEquals(HelperStatus.Stopped, c.status(HelperOwner.POWER).value)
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
        val c = client(timeoutMs = 40)
        c.start(HelperOwner.POWER)
        runNext()
        c.stop(HelperOwner.POWER)
        assertTrue(links.last().closed)
        assertEquals(HelperStatus.Stopped, c.status(HelperOwner.POWER).value)
        links.last().kill()
        joinThreads("helper-reader", except = earlier)
        assertTrue(tasks.isEmpty())
    }

    @Test fun talksToARealHelperAndSeesPushes() {
        val device = FakeDevice().apply {
            fs.files[InputDeviceList.PATH] = "H: Handlers=event3\nB: KEY=7fff000000000000 0 0 0 0\n"
        }
        val pad = PipedOutputStream()
        val padIn = PipedInputStream(pad, 4096)
        val helper = Helper(device, { null }, FakeClock().now, quietLights()) { padIn }
        lateinit var serving: Thread
        val c = client(connector = HelperConnector {
            PipeLink().also { serving = Thread { helper.serve(it.helperIn, it.helperOut) }.apply { start() } }
        })
        c.start(HelperOwner.POWER)
        runNext()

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
        c.stop(HelperOwner.INPUT)
        serving.join(5_000)
        assertFalse("the helper ends with its last owner", serving.isAlive)
        assertTrue(device.writes().contains("write /sys/devices/system/cpu/cpu7/online 1"))
        pad.close()
    }

    @Test fun aLateReplyIsDroppedSoLaterRepliesStayInOrder() {
        val c = client(timeoutMs = 40)
        c.start(HelperOwner.POWER)
        runNext()
        val link = links.last()
        val requests = link.helperIn.bufferedReader()
        assertEquals("the first ping", "ping", requests.readLine())
        assertTrue(c.ping().isFailure)
        assertEquals("ping", requests.readLine())

        // The client reads in order: once the push is through, it has dealt with both replies.
        runBlocking {
            val push = async(start = CoroutineStart.UNDISPATCHED) { c.pushes.first() }
            for (line in listOf(Wire.ok("pong"), Wire.ok("0"), HelperPush.Held(1).encode())) link.helperOut.write((line + "\n").toByteArray())
            link.helperOut.flush()
            withTimeout(5_000) { push.await() }
        }
        assertEquals("0", c.shell("id -u").getOrThrow())
        assertEquals("sh\tid -u", requests.readLine())
        link.kill()
        c.stop(HelperOwner.POWER)
    }

    @Test fun aPermanentlySilentHelperIsClosedAndReconnected() {
        val c = client(timeoutMs = 40)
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
        links.last().kill()
        c.stop(HelperOwner.POWER)
    }

    /** A live helper answers release before closing its pipe. */
    private fun stopWithReply(client: HelperClient, owner: HelperOwner, link: PipeLink) {
        val request = CompletableFuture.supplyAsync {
            val requests = link.helperIn.bufferedReader()
            assertEquals(Request.Ping.encode(), requests.readLine())
            val line = requests.readLine()
            link.say(Wire.ok())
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
        val active = PipeLink().apply { answerFirst() }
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
