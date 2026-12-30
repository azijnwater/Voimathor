package fi.voima.thor.core.helper

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.os.SystemClock
import fi.voima.thor.core.hangUp
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.lights.LightsLedger
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.PlayerStats
import fi.voima.thor.power.gyro.Deflection
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.helper.HoldCombo
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit

/** One open connection to a helper. Closing it makes the helper hand back and exit. */
interface HelperLink : Closeable {
    val input: InputStream
    val output: OutputStream
}

/** Starts a helper and connects to it; null when either fails. Blocks for up to a few seconds. */
fun interface HelperConnector {
    fun connect(): HelperLink?
}

sealed interface HelperStatus {
    data object Stopped : HelperStatus
    data object Starting : HelperStatus

    /** Connected, and it answers. [connection] counts up with every new helper, so a reconnect is a new value: apply the state again. */
    data class Up(val connection: Int) : HelperStatus

    /** Given up until an owner asks again. While power holds the helper, tries go on behind this status. */
    data class NotRunning(val message: String) : HelperStatus
}

/**
 * Restart rule for the helper: try again 2 s after a failure, but give up after 3 failures within a minute, or after 3
 * helpers in a row that never answered, however long that took.
 */
class ReconnectRule(private val now: () -> Long) {
    private val failures = ArrayDeque<Long>()
    private var silent = 0
    private var gaveUp = false
    private var answeredAt: Long? = null
    private var rarerMs = AGAIN_MS

    /** How long a new helper gets for its first answer. Longer once three were too slow, so one that is only slow gets in. */
    val firstReplyMs: Long get() = if (silent < MAX_FAILURES) FIRST_REPLY_MS else PATIENT_REPLY_MS

    /** Records a failure, [silent] when the helper took the connection and never answered; true when another try should follow. */
    fun failed(silent: Boolean): Boolean {
        val t = now()
        // One that ends soon after its first answer still counts as a failure in a row, or a crashing helper would start all the time.
        if (answeredAt.let { it != null && t - it >= WINDOW_MS }) rarerMs = AGAIN_MS
        answeredAt = null
        if (silent) this.silent++ else failures.addLast(t)
        while (failures.isNotEmpty() && t - failures.first() >= WINDOW_MS) failures.removeFirst()
        if (failures.size >= MAX_FAILURES || this.silent >= MAX_FAILURES) gaveUp = true
        return !gaveUp
    }

    /** A new helper answered. */
    fun answered() {
        silent = 0
        gaveUp = false
        answeredAt = now()
    }

    /** From one try to the next after giving up, with the screen on: longer after every failure. */
    fun nextRarerMs(): Long = rarerMs.also { rarerMs = (2 * it).coerceAtMost(RAREST_MS) }

    /**
     * An owner asked again. Silent helpers still count: with the screen off power asks every minute, and a helper that needs
     * [PATIENT_REPLY_MS] would never get it.
     */
    fun reset() {
        failures.clear()
        gaveUp = false
        rarerMs = AGAIN_MS
    }

    companion object {
        const val RETRY_MS = 2_000L
        const val WINDOW_MS = 60_000L
        const val MAX_FAILURES = 3

        /** A healthy helper may first wait [EarlierHelpers.LIMIT_MS] for an older one, and starts in the background on a busy Thor. */
        const val FIRST_REPLY_MS = 12_000L
        const val PATIENT_REPLY_MS = 30_000L

        /** From one try to the next after giving up, while power needs the helper for the fan with the screen off. */
        const val AGAIN_MS = 32_000L

        /** The most it grows to with the screen on: each try is a new root process, often during a game. */
        const val RAREST_MS = 300_000L
    }
}

/**
 * The app side of the root helper. Each owner (power, lights) asks for it with [start] and lets go with [stop]: the
 * helper launches and connects in the background when the first owner asks, and the connection closes (the helper
 * hands back and exits) when the last lets go. A new helper has to answer a ping before the owners see it, so one that
 * never answers holds up only the thread that starts helpers, not their loops. An owner that lets go sends `release`
 * first, so the helper hands back that owner alone and once. Requests block the calling thread (call them from the
 * owner's loop), one at a time but for the presses of buttons, and fail when no helper is connected or when they change the state of an owner that
 * doesn't hold the helper.
 */
class HelperClient(
    private val connector: HelperConnector,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val schedule: (delayMs: Long, task: () -> Unit) -> Unit = defaultScheduler(),
    private val replyTimeoutMs: Long = REPLY_TIMEOUT_MS,
    /** Waits for the next reply; null when none came in time. Tests let simulated time pass here. */
    private val awaitReply: (replies: LinkedBlockingQueue<String>, timeoutMs: Long) -> String? = { q, ms -> q.poll(ms, TimeUnit.MILLISECONDS) },
) {
    private val rule = ReconnectRule(now)
    private val lock = Any()
    private val callLock = Any()
    private val owners = mutableSetOf<HelperOwner>()
    private var shared: HelperStatus = HelperStatus.Stopped

    /** Counts the scheduled tries: only the last one runs. */
    private var ticket = 0
    private var triedAt = 0L

    /** Off until power says otherwise: that keeps the tries close together. */
    private var screenOn = false

    /** The scheduled try waits longer than [ReconnectRule.AGAIN_MS] would, because the screen is on. */
    private var rare = false
    private var current: Connection? = null

    /** Connected, and not answered yet. */
    private var fresh: Connection? = null
    private var connections = 0

    private val views = HelperOwner.entries.associateWith { MutableStateFlow<HelperStatus>(HelperStatus.Stopped) }

    private val _pushes = MutableSharedFlow<HelperPush>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val pushes: SharedFlow<HelperPush> = _pushes.asSharedFlow()

    /** The helper as [owner] sees it: [HelperStatus.Stopped] while it doesn't hold the helper. */
    fun status(owner: HelperOwner): StateFlow<HelperStatus> = views.getValue(owner).asStateFlow()

    /** [owner] wants a helper running. Also the "asked again" that clears a give-up. Safe to call repeatedly. */
    fun start(owner: HelperOwner) {
        synchronized(lock) {
            val gaveUp = shared is HelperStatus.NotRunning
            if (owner in owners && !gaveUp) return
            val first = owners.isEmpty()
            owners += owner
            if (first || gaveUp) {
                rule.reset()
                publish(HelperStatus.Starting)
                attemptLater(0)
            } else {
                publish(shared)
            }
        }
    }

    /** Power says whether the screen is on. Tries after a give-up get rarer only then: with it off the fan needs the helper. */
    fun screen(on: Boolean) {
        synchronized(lock) {
            screenOn = on
            if (!on && rare) tryAgain(ReconnectRule.AGAIN_MS)
        }
    }

    /**
     * [owner] lets go: the helper hands it back, and the reply's fields say what went back. The last owner's stop then
     * closes the connection, and the helper exits.
     */
    fun stop(owner: HelperOwner): Result<List<String?>> {
        val (c, last) = synchronized(lock) {
            if (!owners.remove(owner)) return Result.failure(IOException("$owner doesn't hold the root helper"))
            views.getValue(owner).value = HelperStatus.Stopped
            val last = owners.isEmpty()
            if (last) {
                publish(HelperStatus.Stopped)
                // Nobody has asked it for anything yet, so there is nothing to release.
                fresh?.close()
                fresh = null
            }
            (if (last) current.also { current = null } else current) to last
        }
        if (c == null) return Result.failure(IOException(NOT_RUNNING))
        val reply = synchronized(callLock) { exchange(c, Request.Release(owner)) }
        if (last) c.close()
        return reply
    }

    fun ping(): Result<Unit> = call(Request.Ping).map { }
    fun read(paths: List<String>): Result<List<String>> = call(Request.Read(paths)).map { f -> f.map { it.orEmpty() } }
    fun apply(steps: List<Step>): Result<List<StepOutcome>> = call(Request.Apply(steps)).mapCatching { f -> f.map(StepOutcome::parse) }
    fun shell(command: String): Result<String?> = call(Request.Shell(command)).map { it.firstOrNull() }

    /** Which Windows game an app such as DroidDeck runs; null when none is seen. */
    fun gameIdentity(): Result<String?> = call(Request.GameIdentity).map { it.firstOrNull() }

    /** A duty to hold, or null to hand the fan back to the vendor. */
    fun fan(duty: Int?): Result<Unit> = call(Request.Fan(duty)).map { }
    fun ledger(state: HandBackState): Result<Unit> = call(Request.Ledger(state)).map { }
    fun heard(codes: Set<Int>, swapped: Boolean = false): Result<Unit> = call(Request.Heard(codes, swapped)).map { }
    fun pass(code: Int, down: Boolean): Result<Unit> = quick(Request.Pass(code, down)).map { }
    fun gyro(on: Boolean, hold: Int?): Result<Unit> = call(Request.Gyro(on, hold)).map { }
    fun gyroTurn(to: Deflection): Result<Unit> = quick(Request.GyroTurn((to.x * 1000).toInt(), (to.y * 1000).toInt())).map { }
    fun canPass(code: Int): Result<Boolean> = call(Request.CanPass(code)).map { it.firstOrNull() == "1" }
    fun key(keyCode: Int): Result<Unit> = call(Request.Key(keyCode)).map { }
    fun focusedDisplay(): Result<Int> = call(Request.FocusedDisplay).mapCatching { checkNotNull(it.firstOrNull()?.toIntOrNull()) { "no display" } }
    fun press(code: Int, down: Boolean, atMs: Long? = null): Result<Unit> = quick(Request.Press(code, down, atMs)).map { }
    fun holds(combos: List<HoldCombo>): Result<Unit> = call(Request.Holds(combos)).map { }
    fun live(on: Boolean): Result<Unit> = call(Request.Live(on)).map { }
    fun homeLock(on: Boolean?): Result<Unit> = call(Request.HomeLock(on)).map { }
    fun frames(pkg: String, targetFps: Int, refreshHz: Int, probe: Boolean = false, overlay: String? = null, gpuSweep: Boolean = false): Result<FrameRead?> =
        call(Request.Frames(pkg, targetFps, refreshHz, probe, overlay, gpuSweep)).mapCatching(FrameCodec::parse)
    fun releaseScreenHz(): Result<Unit> = call(Request.ReleaseScreenHz).map { }
    fun framesStop(): Result<Unit> = call(Request.FramesStop).map { }

    fun lightsLook(look: Look, startMs: Long, beat: Boolean): Result<Unit> = call(Request.LightsLook(look, startMs, beat)).map { }
    fun lightsInputs(batteryPercent: Int, charging: Boolean, brightness: String?, sticks: String?, bottomOnly: Boolean = false): Result<Unit> =
        call(Request.LightsInputs(batteryPercent, charging, brightness, sticks, bottomOnly)).map { }
    fun lightsStop(): Result<Unit> = call(Request.LightsStop).map { }
    fun lightsPut(key: String, value: String?): Result<Unit> = call(Request.LightsPut(key, value)).map { }
    fun lightsLedger(ledger: LightsLedger): Result<Unit> = call(Request.LightsLedger(ledger)).map { }
    fun lightsPreview(pair: fi.voima.thor.lights.StickPair?): Result<Unit> = call(Request.LightsPreview(pair)).map { }
    fun lightsStats(): Result<PlayerStats> = call(Request.LightsStats).mapCatching(LightsCodec::stats)

    /** A helper is connected, whichever owner holds it. */
    fun connected(): Boolean = synchronized(lock) { current != null }

    /** The reply's fields after `ok`. */
    internal fun call(request: Request): Result<List<String?>> = synchronized(callLock) {
        connectionFor(request).mapCatching { exchange(it, request).getOrThrow() }
    }

    /** For a press of a button: doesn't wait for a request that is still being answered. */
    private fun quick(request: Request): Result<List<String?>> =
        connectionFor(request).mapCatching { answer(it.quick(request.encode())).getOrThrow() }

    private fun connectionFor(request: Request): Result<Connection> = synchronized(lock) {
        val owner = request.owner
        if (owner != null && owner !in owners) return Result.failure(IOException("$owner doesn't hold the root helper"))
        current?.let { Result.success(it) } ?: Result.failure(IOException(NOT_RUNNING))
    }

    private fun exchange(c: Connection, request: Request): Result<List<String?>> = answer(c.exchange(request.encode(), replyTimeoutMs))

    private fun answer(line: String?): Result<List<String?>> {
        if (line == null) return Result.failure(IOException("no reply from the root helper"))
        val f = Wire.fields(line)
        return when (f.firstOrNull()) {
            Wire.OK -> runCatching { f.drop(1) }
            Wire.ERR -> Result.failure(IOException(f.getOrNull(1) ?: "helper error"))
            else -> Result.failure(ProtocolException("unexpected reply $line"))
        }
    }

    /** Sets the shared status; each owner holding the helper sees it. */
    private fun publish(s: HelperStatus) {
        shared = s
        for ((o, view) in views) if (o in owners) view.value = s
    }

    private fun attemptLater(delayMs: Long) {
        val mine = ++ticket
        rare = false
        schedule(delayMs) { attempt(mine) }
    }

    private fun attempt(mine: Int) {
        synchronized(lock) {
            if (mine != ticket || owners.isEmpty() || current != null || fresh != null) return
            triedAt = now()
            rare = false
        }
        val link = runCatching { connector.connect() }.getOrNull()
        val (c, waitMs) = synchronized(lock) {
            if (link == null) {
                if (current == null && fresh == null) failed(silent = false)
                return
            }
            if (owners.isEmpty() || current != null || fresh != null) {
                runCatching { link.close() }
                return
            }
            val c = Connection(link)
            fresh = c
            Thread({ c.readLoop() }, "helper-reader").apply { isDaemon = true; start() }
            c to rule.firstReplyMs
        }
        val answered = c.exchange(Request.Ping.encode(), waitMs) != null
        synchronized(lock) {
            // Every owner let go meanwhile.
            if (fresh !== c) return
            fresh = null
            if (answered) rule.answered()
            // The reader only reports the end of [current], so a helper that ended just now is seen here.
            if (answered && c.open) {
                current = c
                publish(HelperStatus.Up(++connections))
            } else {
                c.close()
                failed(silent = !answered)
            }
        }
    }

    private fun closed(c: Connection) {
        synchronized(lock) {
            if (current !== c) return
            current = null
            failed(silent = false)
        }
    }

    private fun failed(silent: Boolean) {
        if (owners.isEmpty()) return
        if (rule.failed(silent)) {
            publish(HelperStatus.Starting)
            attemptLater(ReconnectRule.RETRY_MS)
            return
        }
        publish(HelperStatus.NotRunning(NOT_RUNNING))
        // The fan and its heat guards run through the helper, so power never stops trying.
        if (HelperOwner.POWER !in owners) return
        tryAgain(if (screenOn) rule.nextRarerMs() else ReconnectRule.AGAIN_MS)
        rare = screenOn
    }

    /** The next try, [afterMs] after the last one began. */
    private fun tryAgain(afterMs: Long) = attemptLater((afterMs - (now() - triedAt)).coerceAtLeast(ReconnectRule.RETRY_MS))

    private inner class Connection(private val link: HelperLink) {
        private val replies = LinkedBlockingQueue<String>()
        private val quickReplies = ConcurrentHashMap<Long, CompletableFuture<String?>>()
        private val quickIds = AtomicLong()
        private val writer = link.output.bufferedWriter()
        private var abandoned = 0
        private var consecutiveTimeouts = 0
        @Volatile var open = true
            private set

        fun readLoop() {
            runCatching {
                link.input.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        val push = HelperPush.decode(line)
                        val quick = if (push == null) Quick.unwrap(line) else null
                        when {
                            push != null -> _pushes.tryEmit(push)
                            quick != null -> quickReplies.remove(quick.first)?.complete(quick.second)
                            else -> reply(line)
                        }
                    }
                }
            }
            close()
            closed(this)
        }

        /** Null when it couldn't be sent or got no answer. */
        fun quick(line: String): String? {
            val id = quickIds.incrementAndGet()
            val answer = CompletableFuture<String?>()
            quickReplies[id] = answer
            if (!open || runCatching { send(Quick.wrap(id, line)) }.isFailure) {
                quickReplies.remove(id)
                return null
            }
            return runCatching { answer.get(QUICK_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrNull().also { quickReplies.remove(id) }
        }

        private fun send(line: String) = synchronized(writer) {
            writer.write(line)
            writer.write("\n")
            writer.flush()
        }

        @Synchronized private fun reply(line: String) {
            if (abandoned > 0) abandoned-- else replies.offer(line)
        }

        fun exchange(line: String, timeoutMs: Long): String? {
            if (!open) return null
            runCatching { send(line) }.onFailure {
                close()
                closed(this)
                return null
            }
            // A reply too slow to wait for still comes later: count it so the reader drops it and order holds.
            val r = awaitReply(replies, timeoutMs)
                ?: synchronized(this) { replies.poll().also { if (it == null) abandoned++ } }
            if (r == CLOSED) replies.offer(CLOSED)
            if (r == null) {
                if (++consecutiveTimeouts >= MAX_CONSECUTIVE_TIMEOUTS) {
                    close()
                    closed(this)
                }
                return null
            }
            if (r != CLOSED) consecutiveTimeouts = 0
            return r.takeIf { it != CLOSED }
        }

        /** Also ends a wait for a reply. */
        fun close() {
            open = false
            replies.offer(CLOSED)
            quickReplies.values.forEach { it.complete(null) }
            runCatching { link.close() }
        }
    }

    companion object {
        const val NOT_RUNNING = "Root helper is not running"
        const val REPLY_TIMEOUT_MS = 15_000L
        private const val QUICK_TIMEOUT_MS = 2_000L
        private const val MAX_CONSECUTIVE_TIMEOUTS = 2

        @Volatile private var instance: HelperClient? = null

        /** The app's one client, which every owner shares. */
        fun of(context: Context): HelperClient = instance ?: synchronized(this) {
            instance ?: HelperClient(RootHelperConnector(context.applicationContext)).also { instance = it }
        }
        private const val CLOSED = "\u0000closed"

        fun defaultScheduler(): (Long, () -> Unit) -> Unit {
            val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "helper-start").apply { isDaemon = true } }
            return { delay, task -> executor.schedule(task, delay, TimeUnit.MILLISECONDS) }
        }
    }
}

/** Launches the helper as root the way replay launches its capture process, then connects to its abstract socket. */
class RootHelperConnector(
    private val context: Context,
    private val root: RootClient = RootClient.shared,
    private val connectWaitMs: Long = 3_000,
) : HelperConnector {
    override fun connect(): HelperLink? {
        val name = "voima_helper_" + ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val apk = RootClient.quote(context.applicationInfo.sourceDir)
        val libraries = RootClient.quote(context.applicationInfo.nativeLibraryDir)
        val line = "CLASSPATH=$apk /system/bin/app_process /system/bin ${HelperMain::class.java.name} $name ${Process.myUid()} $libraries >/dev/null 2>&1 &\n"
        if (root.runScript(context.filesDir, "helper.sh", line).isFailure) return null
        val deadline = SystemClock.elapsedRealtime() + connectWaitMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val s = LocalSocket()
            try {
                s.connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
                return object : HelperLink {
                    override val input: InputStream = s.inputStream
                    override val output: OutputStream = s.outputStream
                    override fun close() = s.hangUp()
                }
            } catch (_: IOException) {
                runCatching { s.close() }
                Thread.sleep(100)
            }
        }
        return null
    }
}
