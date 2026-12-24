package fi.voima.thor.core.helper

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import fi.voima.thor.core.hangUp
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.lights.LightsLedger
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.PlayerStats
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
import java.util.concurrent.LinkedBlockingQueue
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

    /** Connected. [connection] counts up with every new helper, so a reconnect is a new value: apply the state again. */
    data class Up(val connection: Int) : HelperStatus

    data class NotRunning(val message: String) : HelperStatus
}

/** Restart rule for the helper: try again 2 s after a failure, but give up after 3 failures within a minute. */
class ReconnectRule(private val now: () -> Long) {
    private val failures = ArrayDeque<Long>()

    /** Records a failure; true when another try should follow. */
    fun failed(): Boolean {
        val t = now()
        failures.addLast(t)
        while (failures.isNotEmpty() && t - failures.first() >= WINDOW_MS) failures.removeFirst()
        return failures.size < MAX_FAILURES
    }

    fun reset() = failures.clear()

    companion object {
        const val RETRY_MS = 2_000L
        const val WINDOW_MS = 60_000L
        const val MAX_FAILURES = 3
    }
}

/**
 * The app side of the root helper. Each owner (power, lights) asks for it with [start] and lets go with [stop]: the
 * helper launches and connects in the background when the first owner asks, and the connection closes (the helper
 * hands back and exits) when the last lets go. An owner that lets go sends `release` first, so the helper hands
 * back that owner alone and once. Requests block the calling thread (call them from the owner's loop), one at a time,
 * and fail when no helper is connected or when they change the state of an owner that doesn't hold the helper.
 */
class HelperClient(
    private val connector: HelperConnector,
    now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val schedule: (delayMs: Long, task: () -> Unit) -> Unit = defaultScheduler(),
    private val replyTimeoutMs: Long = REPLY_TIMEOUT_MS,
) {
    private val rule = ReconnectRule(now)
    private val lock = Any()
    private val callLock = Any()
    private val owners = mutableSetOf<HelperOwner>()
    private var shared: HelperStatus = HelperStatus.Stopped
    private var pending = false
    private var current: Connection? = null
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
                attemptLater(0)
            } else {
                publish(shared)
            }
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
            if (last) publish(HelperStatus.Stopped)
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
    fun heard(codes: Set<Int>): Result<Unit> = call(Request.Heard(codes)).map { }
    fun pass(code: Int, down: Boolean): Result<Unit> = call(Request.Pass(code, down)).map { }
    fun key(keyCode: Int): Result<Unit> = call(Request.Key(keyCode)).map { }
    fun press(code: Int, down: Boolean): Result<Unit> = call(Request.Press(code, down)).map { }
    fun holds(combos: List<HoldCombo>): Result<Unit> = call(Request.Holds(combos)).map { }
    fun live(on: Boolean): Result<Unit> = call(Request.Live(on)).map { }
    fun homeLock(on: Boolean?): Result<Unit> = call(Request.HomeLock(on)).map { }
    fun frames(pkg: String, targetFps: Int, refreshHz: Int, probe: Boolean = false, overlay: String? = null, gpuSweep: Boolean = false): Result<FrameRead?> =
        call(Request.Frames(pkg, targetFps, refreshHz, probe, overlay, gpuSweep)).mapCatching(FrameCodec::parse)
    fun framesStop(): Result<Unit> = call(Request.FramesStop).map { }

    fun lightsLook(look: Look, startMs: Long, beat: Boolean): Result<Unit> = call(Request.LightsLook(look, startMs, beat)).map { }
    fun lightsInputs(batteryPercent: Int, charging: Boolean): Result<Unit> = call(Request.LightsInputs(batteryPercent, charging)).map { }
    fun lightsStop(): Result<Unit> = call(Request.LightsStop).map { }
    fun lightsPut(key: String, value: String?): Result<Unit> = call(Request.LightsPut(key, value)).map { }
    fun lightsLedger(ledger: LightsLedger): Result<Unit> = call(Request.LightsLedger(ledger)).map { }
    fun lightsStats(): Result<PlayerStats> = call(Request.LightsStats).mapCatching(LightsCodec::stats)

    /** A helper is connected, whichever owner holds it. */
    fun connected(): Boolean = synchronized(lock) { current != null }

    /** The reply's fields after `ok`. */
    internal fun call(request: Request): Result<List<String?>> = synchronized(callLock) {
        val c = synchronized(lock) {
            request.owner?.let { if (it !in owners) return Result.failure(IOException("$it doesn't hold the root helper")) }
            current
        } ?: return Result.failure(IOException(NOT_RUNNING))
        exchange(c, request)
    }

    private fun exchange(c: Connection, request: Request): Result<List<String?>> {
        val line = c.exchange(request.encode(), replyTimeoutMs) ?: return Result.failure(IOException("no reply from the root helper"))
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
        publish(HelperStatus.Starting)
        if (pending) return
        pending = true
        schedule(delayMs) { attempt() }
    }

    private fun attempt() {
        synchronized(lock) {
            pending = false
            if (owners.isEmpty() || current != null) return
        }
        val link = runCatching { connector.connect() }.getOrNull()
        synchronized(lock) {
            if (link == null) {
                if (current == null) failed()
                return
            }
            if (owners.isEmpty() || current != null) {
                runCatching { link.close() }
                return
            }
            val c = Connection(link)
            current = c
            publish(HelperStatus.Up(++connections))
            Thread({ c.readLoop() }, "helper-reader").apply { isDaemon = true; start() }
        }
    }

    private fun closed(c: Connection) {
        synchronized(lock) {
            if (current !== c) return
            current = null
            failed()
        }
    }

    private fun failed() {
        if (owners.isEmpty()) return
        if (rule.failed()) attemptLater(ReconnectRule.RETRY_MS) else publish(HelperStatus.NotRunning(NOT_RUNNING))
    }

    private inner class Connection(private val link: HelperLink) {
        private val replies = LinkedBlockingQueue<String>()
        private val writer = link.output.bufferedWriter()
        private var abandoned = 0
        private var consecutiveTimeouts = 0
        @Volatile private var open = true

        fun readLoop() {
            runCatching {
                link.input.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        val push = HelperPush.decode(line)
                        if (push != null) _pushes.tryEmit(push) else reply(line)
                    }
                }
            }
            open = false
            replies.offer(CLOSED)
            runCatching { link.close() }
            closed(this)
        }

        @Synchronized private fun reply(line: String) {
            if (abandoned > 0) abandoned-- else replies.offer(line)
        }

        fun exchange(line: String, timeoutMs: Long): String? {
            if (!open) return null
            runCatching {
                writer.write(line)
                writer.write("\n")
                writer.flush()
            }.onFailure {
                open = false
                close()
                closed(this)
                return null
            }
            // A reply too slow to wait for still comes later: count it so the reader drops it and order holds.
            val r = replies.poll(timeoutMs, TimeUnit.MILLISECONDS)
                ?: synchronized(this) { replies.poll().also { if (it == null) abandoned++ } }
            if (r == CLOSED) replies.offer(CLOSED)
            if (r == null) {
                if (++consecutiveTimeouts >= MAX_CONSECUTIVE_TIMEOUTS) {
                    open = false
                    close()
                    closed(this)
                }
                return null
            }
            if (r != CLOSED) consecutiveTimeouts = 0
            return r.takeIf { it != CLOSED }
        }

        fun close() = runCatching { link.close() }
    }

    companion object {
        const val NOT_RUNNING = "Root helper is not running"
        const val REPLY_TIMEOUT_MS = 15_000L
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
        val line = "CLASSPATH=$apk /system/bin/app_process /system/bin ${HelperMain::class.java.name} $name ${Process.myUid()} >/dev/null 2>&1 &\n"
        if (root.runScript(context.filesDir, "helper.sh", line).isFailure) return null
        val deadline = System.currentTimeMillis() + connectWaitMs
        while (System.currentTimeMillis() < deadline) {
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
