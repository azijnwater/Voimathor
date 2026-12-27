package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.FakeDevice
import fi.voima.thor.core.helper.Helper
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperConnector
import fi.voima.thor.core.helper.HelperLink
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.core.helper.Request
import fi.voima.thor.core.helper.noInput
import fi.voima.thor.core.helper.quietLights
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.store.PowerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The power loop and the thread that starts helpers, on one simulated clock. While one waits the other goes on. */
private class TwoThreads {
    enum class Lane { LOOP, STARTER }

    private class Task(val at: Long, val lane: Lane, val run: () -> Unit)

    private val tasks = mutableListOf<Task>()
    private val running = ArrayDeque<Lane>()

    @Volatile var now = 0L
        private set

    /** How long the power loop waited for replies. */
    var loopStoodMs = 0L
        private set

    fun schedule(lane: Lane, delayMs: Long, run: () -> Unit): () -> Unit {
        val t = Task(now + delayMs, lane, run)
        synchronized(tasks) { tasks.add(t) }
        return { synchronized(tasks) { tasks.remove(t) } }
    }

    private fun next(end: Long): Task? = synchronized(tasks) {
        tasks.filter { it.at <= end && it.lane !in running }.minByOrNull { it.at }?.also { tasks.remove(it) }
    }

    fun advanceTo(end: Long) {
        while (true) {
            val t = next(end) ?: break
            now = maxOf(now, t.at)
            running.addLast(t.lane)
            try {
                t.run()
            } finally {
                running.removeLast()
            }
        }
        now = maxOf(now, end)
    }

    fun <T> waiting(block: () -> T): T {
        val from = now
        val onLoop = running.lastOrNull() == Lane.LOOP
        return block().also { if (onLoop) loopStoodMs += now - from }
    }
}

/** A connection to a helper that answers nothing before [readyAt], or never when that is null. */
private class SlowLink(val readyAt: Long?) : HelperLink {
    private val helper = Helper(FakeDevice(), { null }, { 0L }, quietLights(), noInput)
    private val toApp = LinkedBlockingQueue<ByteArray>()
    private val line = StringBuilder()
    private val unanswered = mutableListOf<String>()
    val heard = mutableListOf<Request>()
    @Volatile var closed = false

    override val output = object : OutputStream() {
        override fun write(b: Int) {
            if (b == '\n'.code) {
                unanswered.add(line.toString())
                line.setLength(0)
            } else {
                line.append(b.toChar())
            }
        }
    }

    override val input = object : InputStream() {
        private var chunk = ByteArray(0)
        private var at = 0

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at == chunk.size) {
                chunk = toApp.take()
                at = 0
                if (chunk.isEmpty()) return -1
            }
            val n = minOf(len, chunk.size - at)
            chunk.copyInto(b, off, at, at + n)
            at += n
            return n
        }
    }

    fun answer() {
        for (l in unanswered) {
            heard.add(Request.decode(l))
            toApp.add((helper.handle(l) + "\n").toByteArray())
        }
        unanswered.clear()
    }

    override fun close() {
        closed = true
        toApp.add(ByteArray(0))
    }
}

/** A root helper that takes the connection and then answers late or never, with the real client and the real engine. */
@RunWith(RobolectricTestRunner::class)
class SilentHelperTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val sim = TwoThreads()
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    /** How long after connecting a helper answers for the first time; null for never. */
    private var firstAnswerMs: Long? = null

    /** False for a helper that can't even start. */
    private var connects = true
    private val links = mutableListOf<SlowLink>()
    private val startedAt = mutableListOf<Long>()
    private val statuses = mutableListOf<Pair<Long, HelperStatus>>()
    private var readings = Readings(cpuC = 42, gpuC = 40, batteryC = 27.0, skinC = 40.0)

    private var alarmAt: Long? = null
    private var alarmsSet = 0
    private val alarm = object : CheckAlarm {
        override fun set(delayMs: Long) {
            alarmAt = sim.now + delayMs
            alarmsSet++
        }
        override fun cancel() { alarmAt = null }
    }

    private val client = HelperClient(
        connector = HelperConnector {
            startedAt.add(sim.now)
            sim.advanceTo(sim.now + CONNECT_MS)
            if (connects) SlowLink(firstAnswerMs?.let { sim.now + it }).also { links.add(it) } else null
        },
        now = { sim.now },
        schedule = { delay, task -> sim.schedule(TwoThreads.Lane.STARTER, delay, task) },
        awaitReply = { replies, ms -> sim.waiting { reply(replies, ms) } },
    )

    private val loop = object : PowerLoop {
        override fun schedule(delayMs: Long, task: () -> Unit) = sim.schedule(TwoThreads.Lane.LOOP, delayMs, task)
    }

    private fun reply(replies: LinkedBlockingQueue<String>, ms: Long): String? {
        val end = sim.now + ms
        val link = links.last()
        val readyAt = link.readyAt
        if (readyAt == null || readyAt > end) {
            sim.advanceTo(end)
            return replies.poll()
        }
        sim.advanceTo(maxOf(sim.now, readyAt))
        link.answer()
        return replies.poll(10, TimeUnit.SECONDS)
    }

    private fun startPower(screenOn: Boolean): PowerEngine {
        store.setManage(true)
        store.setFanMode(FanMode.QUIET)
        val engine = PowerEngine(
            store, HelperPort(client, scope), FakeThor.fs(), { readings }, loop, FakeWakeLock(),
            vendorFanMode = { 4 }, now = { sim.now }, alarm = alarm,
        )
        scope.launch { client.status(HelperOwner.POWER).collect { statuses.add(sim.now to it) } }
        engine.start(run = true, screenOn = screenOn)
        return engine
    }

    /** The helper ends. The client hears it on its own reader thread, so this waits for that in real time. */
    private fun endHelper() {
        links.last().close()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (client.connected() && System.nanoTime() < until) Thread.sleep(5)
        assertFalse("the client saw the helper end", client.connected())
    }

    private val status: HelperStatus get() = client.status(HelperOwner.POWER).value

    @After fun tearDown() {
        scope.cancel()
        links.forEach { it.close() }
    }

    @Test fun aSilentHelperDoesNotStopThePowerLoop() {
        startPower(screenOn = true)
        sim.advanceTo(TEN_MINUTES)
        val gaveUp = statuses.firstOrNull { it.second is HelperStatus.NotRunning }?.let { "from second ${it.first / 1000}" } ?: "never"
        assertEquals(
            "loop stood still 0 s of 600, 7 helpers started, status not running from second 43, NotRunning at the end",
            "loop stood still ${sim.loopStoodMs / 1000} s of 600, ${startedAt.size} helpers started, " +
                "status not running $gaveUp, ${status.javaClass.simpleName} at the end",
        )
    }

    @Test fun powerKeepsTryingForEverWithTheScreenOn() = keepsTrying(screenOn = true, longestMs = FIVE_MINUTES)

    /** Never less often than before a silent helper was counted. */
    @Test fun powerKeepsTryingForEverWithTheScreenOff() = keepsTrying(screenOn = false, longestMs = OLD_CYCLE_MS)

    private fun keepsTrying(screenOn: Boolean, longestMs: Long) {
        startPower(screenOn)
        sim.advanceTo(12 * TEN_MINUTES)
        val longest = startedAt.zipWithNext { a, b -> b - a }.maxOrNull() ?: Long.MAX_VALUE
        assertTrue("$longest ms between two tries", longest <= longestMs)
        assertTrue("it still tries", sim.now - startedAt.last() <= longestMs)
    }

    /** Each start is a root process, during a game. */
    @Test fun withTheScreenOnSilentHelpersStartEverMoreRarely() {
        assertEquals("11 in 30 minutes: 0, 15, 30, 62, 126, 254, 510, 810, 1110, 1410, 1710", startsInHalfAnHour(screenOn = true))
    }

    @Test fun withTheScreenOnHelpersThatCannotStartAreTriedEverMoreRarely() {
        connects = false
        assertEquals("11 in 30 minutes: 0, 3, 6, 38, 102, 230, 486, 786, 1086, 1386, 1686", startsInHalfAnHour(screenOn = true))
    }

    @Test fun withTheScreenOffSilentHelpersStartAsOftenAsEver() {
        val at = listOf(0, 15, 30) + (60..1800 step 33)
        assertEquals("56 in 30 minutes: ${at.joinToString()}", startsInHalfAnHour(screenOn = false))
    }

    @Test fun withTheScreenOffHelpersThatCannotStartAreTriedAsOftenAsEver() {
        connects = false
        // The engine asks again every minute, and each time there are three quick tries and one after 32 s.
        val at = (0..1800 step 60).flatMap { listOf(it, it + 3, it + 6, it + 38) }.filter { it <= 1800 }
        assertEquals("121 in 30 minutes: ${at.joinToString()}", startsInHalfAnHour(screenOn = false))
    }

    private fun startsInHalfAnHour(screenOn: Boolean): String {
        startPower(screenOn)
        sim.advanceTo(3 * TEN_MINUTES)
        val at = startedAt.filter { it <= 3 * TEN_MINUTES }
        return "${at.size} in 30 minutes: ${at.joinToString { "${it / 1000}" }}"
    }

    @Test fun theScreenGoingOffDuringALongWaitBringsTheShortOneBack() {
        val engine = startPower(screenOn = true)
        // The last try was at second 810 and the next is due at 1110.
        sim.advanceTo(900_000)
        val before = startedAt.size
        engine.setScreen(false)
        sim.advanceTo(3 * TEN_MINUTES)
        val after = startedAt.drop(before)
        assertEquals("tries at once", 900_000L, after.first())
        val longest = after.zipWithNext { a, b -> b - a }.max()
        assertTrue("$longest ms between two tries", longest <= OLD_CYCLE_MS)
    }

    @Test fun theFanRunsAsSoonAsAHelperAnswersWithTheScreenOff() {
        readings = readings.copy(batteryC = 46.0, plugged = true)
        startPower(screenOn = false)
        sim.advanceTo(TEN_MINUTES)
        firstAnswerMs = 0
        sim.advanceTo(TEN_MINUTES + 2 * OLD_CYCLE_MS)
        assertTrue("$status", status is HelperStatus.Up)
        assertTrue(links.last().heard.any { it is Request.Fan && (it.duty ?: 0) > 0 })
    }

    @Test fun pullingTheChargerOutEndsTheWakeUpsWhileHelpersStaySilent() {
        readings = readings.copy(plugged = true)
        firstAnswerMs = 0
        val engine = startPower(screenOn = false)
        sim.advanceTo(60_000)
        assertEquals(HelperStatus.Up(1), status)

        firstAnswerMs = null
        endHelper()
        sim.advanceTo(180_000)
        assertTrue("on the charger it wakes for the tries", alarmAt != null)

        readings = readings.copy(plugged = false)
        engine.checkFan()
        // A helper that is still being waited for has moved the clock past the time asked for above.
        sim.advanceTo(sim.now + 1_000)
        assertNull("cool on battery", alarmAt)
        val before = alarmsSet
        sim.advanceTo(sim.now + TEN_MINUTES)
        assertEquals("nothing wakes it", before, alarmsSet)
    }

    @Test fun aHelperThatAnswersAfterTenSecondsIsKept() {
        firstAnswerMs = 10_000
        startPower(screenOn = true)
        sim.advanceTo(TEN_MINUTES)
        assertEquals("one helper", 1, startedAt.size)
        assertEquals(HelperStatus.Up(1), status)
        assertFalse(links.single().closed)
    }

    @Test fun aHelperThatAlwaysNeedsHalfAMinuteStillGetsIn() {
        firstAnswerMs = 28_000
        startPower(screenOn = false)
        sim.advanceTo(TEN_MINUTES)
        assertTrue("$status", status is HelperStatus.Up)
    }

    @Test fun withoutPowerASilentHelperIsGivenUpUntilAskedAgain() {
        client.start(HelperOwner.LIGHTS)
        askEverySecond()
        sim.advanceTo(TEN_MINUTES)
        assertEquals(3, startedAt.size)
        assertEquals(HelperStatus.NotRunning(HelperClient.NOT_RUNNING), client.status(HelperOwner.LIGHTS).value)

        firstAnswerMs = 0
        client.start(HelperOwner.LIGHTS)
        sim.advanceTo(TEN_MINUTES + 5_000)
        assertTrue(client.status(HelperOwner.LIGHTS).value is HelperStatus.Up)
    }

    private fun askEverySecond() {
        loop.schedule(1_000) {
            client.lightsStats()
            askEverySecond()
        }
    }

    private companion object {
        const val TEN_MINUTES = 600_000L
        const val FIVE_MINUTES = 300_000L
        const val CONNECT_MS = 1_000L

        /** Connecting, two replies of 15 s that never come, and the pause of 2 s. */
        const val OLD_CYCLE_MS = CONNECT_MS + 2 * HelperClient.REPLY_TIMEOUT_MS + 2_000L
    }
}
