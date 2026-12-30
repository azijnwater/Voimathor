package fi.voima.thor.sleep

import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams Linux `SW_LID` switch events from the lid input device (e.g. `/dev/input/event3`)
 * using a blocking kernel read (0% CPU while idle, works with the screen off).
 *
 * Uses a FIFO in app cache fed by a root `cat <device> > <fifo>` process so the app never needs
 * to hold a blocking `PServerBinder` call. Automatically reconnects on EOF/restart and reconciles
 * current lid state via [readCurrentState] so missed events during a gap are caught immediately.
 */
class LidEventMonitor(
    private val devicePath: () -> String?,
    private val fifoFile: File,
    private val root: RootExec = RootClient.shared,
    private val openStream: ((String) -> LidStream?)? = null,
    private val readCurrentState: () -> Boolean? = { readPolicyLidClosed(root) },
    private val onLidState: (Boolean) -> Unit,
    private val onStatusChange: ((Boolean) -> Unit)? = null,
) {
    interface LidStream : AutoCloseable {
        val input: InputStream
    }

    private val running = AtomicBoolean(false)
    @Volatile private var readerThread: Thread? = null
    @Volatile private var activeStream: LidStream? = null
    @Volatile private var activePid: Int? = null
    @Volatile var connected: Boolean = false
        private set

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val t = Thread(::loop, "voima-lid-reader").apply { isDaemon = true }
        readerThread = t
        t.start()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        connected = false
        onStatusChange?.invoke(false)
        closeActive()
        readerThread?.interrupt()
        readerThread = null
    }

    /** Re-queries the kernel/window-policy lid state to catch any event missed while disconnected. */
    fun syncState(): Boolean? {
        val state = runCatching { readCurrentState() }.getOrNull()
        if (state != null) onLidState(state)
        return state
    }

    private fun loop() {
        var backoffMs = INITIAL_BACKOFF_MS
        while (running.get()) {
            val path = devicePath()
            if (path == null) {
                sleepQuietly(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                continue
            }
            // Reconcile state before blocking so any event missed before start or across a restart is caught.
            syncState()
            val stream = openLidStream(path)
            if (stream == null) {
                sleepQuietly(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                continue
            }
            activeStream = stream
            connected = true
            onStatusChange?.invoke(true)
            backoffMs = INITIAL_BACKOFF_MS
            try {
                readEventsBlocking(stream.input, onLidState)
            } catch (_: Throwable) {
                // Stream closed, interrupted, or helper restarted; loop will reconnect if still running.
            } finally {
                connected = false
                onStatusChange?.invoke(false)
                closeActive()
            }
            if (running.get()) {
                sleepQuietly(RECONNECT_DELAY_MS)
            }
        }
    }

    private fun openLidStream(path: String): LidStream? {
        openStream?.let { return runCatching { it(path) }.getOrNull() }
        val fifo = fifoFile.absolutePath
        val quotedFifo = RootClient.quote(fifo)
        val quotedPath = RootClient.quote(path)
        fifoFile.parentFile?.mkdirs()
        // Recreate FIFO in app cache (explicit chmod because root's umask 077 strips mkfifo -m) and start blocking `cat`.
        root.exec("rm -f $quotedFifo; mkfifo $quotedFifo && chmod 666 $quotedFifo")
        val pidOut = root.exec("cat $quotedPath > $quotedFifo </dev/null 2>/dev/null & echo \$!").getOrNull()?.trim()
        val pid = pidOut?.lines()?.lastOrNull()?.trim()?.toIntOrNull() ?: return null
        activePid = pid
        return runCatching {
            val fis = FileInputStream(fifoFile)
            object : LidStream {
                override val input: InputStream = fis
                override fun close() {
                    runCatching { fis.close() }
                }
            }
        }.getOrNull() ?: run {
            killPid(pid)
            null
        }
    }

    private fun closeActive() {
        val stream = activeStream
        activeStream = null
        runCatching { stream?.close() }
        val pid = activePid
        activePid = null
        if (pid != null) killPid(pid)
    }

    private fun killPid(pid: Int) {
        root.exec("kill $pid 2>/dev/null")
    }

    private fun sleepQuietly(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }

    companion object {
        const val EVENT_SIZE_64 = 24
        const val EV_SW = 5
        const val SW_LID = 0

        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 15_000L
        private const val RECONNECT_DELAY_MS = 1_000L

        /**
         * Reads 24-byte 64-bit Linux `struct input_event` frames until EOF.
         * Layout (little-endian): tv_sec(8), tv_usec(8), type(u16 @ 16), code(u16 @ 18), value(s32 @ 20).
         */
        internal fun readEventsBlocking(input: InputStream, onLidState: (Boolean) -> Unit) {
            val buf = ByteArray(EVENT_SIZE_64)
            while (true) {
                var offset = 0
                while (offset < EVENT_SIZE_64) {
                    val n = input.read(buf, offset, EVENT_SIZE_64 - offset)
                    if (n < 0) return
                    offset += n
                }
                val type = (buf[16].toInt() and 0xFF) or ((buf[17].toInt() and 0xFF) shl 8)
                val code = (buf[18].toInt() and 0xFF) or ((buf[19].toInt() and 0xFF) shl 8)
                val value = (buf[20].toInt() and 0xFF) or
                    ((buf[21].toInt() and 0xFF) shl 8) or
                    ((buf[22].toInt() and 0xFF) shl 16) or
                    ((buf[23].toInt() and 0xFF) shl 24)
                if (type == EV_SW && code == SW_LID) {
                    onLidState(value != 0)
                }
            }
        }

        /** Encodes a single 24-byte 64-bit Linux `struct input_event` (used by tests). */
        internal fun encodeEvent(type: Int, code: Int, value: Int): ByteArray = ByteArray(EVENT_SIZE_64).apply {
            this[16] = (type and 0xFF).toByte()
            this[17] = ((type ushr 8) and 0xFF).toByte()
            this[18] = (code and 0xFF).toByte()
            this[19] = ((code ushr 8) and 0xFF).toByte()
            this[20] = (value and 0xFF).toByte()
            this[21] = ((value ushr 8) and 0xFF).toByte()
            this[22] = ((value ushr 16) and 0xFF).toByte()
            this[23] = ((value ushr 24) and 0xFF).toByte()
        }

        /**
         * Reads current lid state from Android's `dumpsys window`.
         * Dual-screen devices may print multiple `mLidState=` lines (one `LID_ABSENT`, one `LID_OPEN`/`LID_CLOSED`).
         */
        internal fun readPolicyLidClosed(root: RootExec): Boolean? {
            // PServerBinder returns only the first line of stdout, so flatten with `tr`.
            val out = root.exec("dumpsys window | grep -o 'mLidState=[^ ]*' | tr '\\n' ' '").getOrNull() ?: return null
            return parsePolicyLidClosed(out)
        }

        internal fun parsePolicyLidClosed(text: String): Boolean? {
            for (token in text.split(Regex("\\s+"))) {
                val value = token.substringAfter("mLidState=", "").trim().uppercase()
                when (value) {
                    "LID_CLOSED", "0" -> return true
                    "LID_OPEN", "1" -> return false
                }
            }
            return null
        }
    }
}
