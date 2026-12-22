package fi.voima.thor.panel.keyboard

import fi.voima.thor.panel.root.DaemonConnection
import fi.voima.thor.panel.root.KeyboardRecord

/**
 * The open keyboard's own connection to the daemon, where its virtual keyboard and mouse live exactly as long as this
 * does. A thread writes, so a busy daemon never holds up a touch, and another waits for the connection to end.
 */
internal class KeyboardLink(private val connection: DaemonConnection, private val onLost: () -> Unit) {
    private val lock = Object()
    private var pending = ByteArray(KeyboardRecord.SIZE * 64)
    private var count = 0
    private var ending = false

    @Volatile private var closed = false

    init {
        connection.setTimeout(0)
        Thread(::write, "voima-keyboard-out").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start()
        Thread(::watch, "voima-keyboard-in").apply { isDaemon = true }.start()
    }

    fun send(type: Int, a: Int = 0, b: Int = 0) = synchronized(lock) {
        if (ending) return@synchronized
        if (count + KeyboardRecord.SIZE > pending.size) pending = pending.copyOf(pending.size * 2)
        KeyboardRecord.encode(pending, count, type, a, b)
        count += KeyboardRecord.SIZE
        lock.notify()
    }

    /**
     * Lets go of every key and ends the connection. With [restored] the player's input method is back already;
     * otherwise the daemon puts it back.
     */
    fun close(restored: Boolean) {
        send(KeyboardRecord.RELEASE_ALL)
        if (restored) send(KeyboardRecord.CLOSED)
        closed = true
        synchronized(lock) {
            ending = true
            lock.notify()
        }
    }

    private fun write() {
        var out = ByteArray(pending.size)
        try {
            while (true) {
                val n: Int
                val last: Boolean
                synchronized(lock) {
                    while (count == 0 && !ending) lock.wait()
                    val full = pending
                    pending = out
                    out = full
                    n = count
                    count = 0
                    last = ending
                }
                if (n > 0) connection.output.write(out, 0, n)
                if (last) break
            }
        } catch (_: java.io.IOException) {
            // The daemon is gone; [watch] sees the same end.
        }
        runCatching { connection.close() }
    }

    private fun watch() {
        runCatching { while (connection.input.read() >= 0) Unit }
        if (!closed) {
            closed = true
            synchronized(lock) {
                ending = true
                lock.notify()
            }
            onLost()
        }
    }
}
