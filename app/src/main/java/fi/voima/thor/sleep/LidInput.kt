package fi.voima.thor.sleep

import android.content.Context
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.Handler
import android.view.Display
import fi.voima.thor.core.root.RootExec
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** One Linux input event without its timestamp. */
data class InputEvent(val type: Int, val code: Int, val value: Int) {
    /** True for lid closed, false for open, null for anything that isn't the lid switch. */
    val lidClosed: Boolean?
        get() = if (type == EV_SW && code == SW_LID && (value == 0 || value == 1)) value == 1 else null

    val powerPressed: Boolean get() = type == EV_KEY && code == KEY_POWER && value == 1

    companion object {
        const val EV_KEY = 1
        const val EV_SW = 5
        const val SW_LID = 0
        const val KEY_POWER = 116

        /** 64-bit layout: 16 bytes of time, then little-endian u16 type, u16 code, s32 value. */
        const val SIZE = 24

        fun parse(frame: ByteArray): InputEvent {
            val b = ByteBuffer.wrap(frame, 16, 8).order(ByteOrder.LITTLE_ENDIAN)
            return InputEvent(b.short.toInt() and 0xffff, b.short.toInt() and 0xffff, b.int)
        }

        /** Reads whole events until the stream ends. A trailing partial event is dropped. */
        fun readAll(stream: InputStream, onEvent: (InputEvent) -> Unit) {
            val data = DataInputStream(stream)
            val frame = ByteArray(SIZE)
            while (true) {
                try {
                    data.readFully(frame)
                } catch (_: EOFException) {
                    return
                }
                onEvent(parse(frame))
            }
        }
    }
}

enum class FoundBy { NAME, SW_LID_BIT }

/** An input device, as the `/dev/input/eventN` node the reader opens. */
data class InputNode(val path: String, val foundBy: FoundBy)

/** Finds the lid sensor and the power button under `/sys/class/input`. */
class InputDevices(
    private val sysClassInput: File = File("/sys/class/input"),
    private val devInput: String = "/dev/input",
    /** Opens a node for its reader thread. Tests pass a pipe. */
    val open: (String) -> InputStream = ::FileInputStream,
) {
    @Volatile private var cachedLid: InputNode? = null
    @Volatile private var cachedPowerButton: InputNode? = null

    private fun scanEvents(): List<File> = sysClassInput.listFiles { f -> EVENT.matches(f.name) }.orEmpty()
        .sortedBy { it.name.removePrefix("event").toInt() }

    /** `hall_switch` by name, else any device whose switch capabilities have SW_LID (bit 0 of the last hex word). */
    fun lid(): InputNode? {
        cachedLid?.let { return it }
        val list = scanEvents()
        return (
            named(list, LID_NAME)
                ?: list.firstOrNull { hasLidBit(read(it, "device/capabilities/sw")) }?.let { node(it, FoundBy.SW_LID_BIT) }
            )?.also { cachedLid = it }
    }

    fun powerButton(): InputNode? {
        cachedPowerButton?.let { return it }
        val list = scanEvents()
        return (named(list, POWER_NAME) ?: named(list, POWER_NAME_LITE))?.also { cachedPowerButton = it }
    }

    private fun named(list: List<File>, name: String) =
        list.firstOrNull { read(it, "device/name") == name }?.let { node(it, FoundBy.NAME) }
    private fun node(dir: File, by: FoundBy) = InputNode("$devInput/${dir.name}", by)
    private fun read(dir: File, path: String) = runCatching { File(dir, path).readText().trim() }.getOrNull()

    companion object {
        const val LID_NAME = "hall_switch"
        const val POWER_NAME = "pmic_pwrkey"
        /** The name the Lite's 4.19 kernel gives it. */
        const val POWER_NAME_LITE = "qpnp_pon"
        private val EVENT = Regex("event\\d+")

        internal fun hasLidBit(capabilities: String?): Boolean {
            val last = capabilities?.trim()?.split(Regex("\\s+"))?.lastOrNull() ?: return false
            return (last.toLongOrNull(16) ?: return false) and 1L == 1L
        }
    }
}

/** What the lid is now, before any event has arrived. */
object LidStart {
    private val HEX_WORD = Regex("\\b[0-9a-fA-F]{4,}\\b")

    /** `getevent -S` output: the first hex word of 4 or more digits is the switch mask; bit 0 set means closed. */
    fun parseGetevent(output: String?): Boolean? {
        val word = output?.let { HEX_WORD.find(it) }?.value ?: return null
        return (word.toLong(16) and 1L) == 1L
    }

    /** The app's reading, else PServer's, else open while the screen is on, else the last known state (open if none). */
    fun closed(asApp: String?, viaRoot: () -> String?, screenOn: Boolean, lastKnown: Boolean?): Boolean =
        parseGetevent(asApp) ?: parseGetevent(viaRoot()) ?: if (screenOn) false else lastKnown ?: false

    /** Runs `getevent -S` as the app, then through root. PServer returns one line, so root's output is joined into one. */
    fun probe(node: String, shell: RootExec, screenOn: Boolean, lastKnown: Boolean?): Boolean =
        closed(runAsApp(listOf("getevent", "-S", node)), {
            shell.exec("getevent -S $node 2>/dev/null | tr '\\n' ' '").getOrNull()
        }, screenOn, lastKnown)

    private fun runAsApp(command: List<String>): String? = runCatching {
        val p = ProcessBuilder(command).redirectErrorStream(true).start()
        if (!p.waitFor(2, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return null
        }
        p.inputStream.bufferedReader().readText().takeIf { p.exitValue() == 0 }
    }.getOrNull()
}

/** The last lid state seen, kept across restarts for [LidStart.closed]. */
class LidMemory(private val prefs: SharedPreferences) {
    var closed: Boolean?
        get() = if (prefs.contains(KEY)) prefs.getBoolean(KEY, false) else null
        set(value) {
            prefs.edit().apply { if (value == null) remove(KEY) else putBoolean(KEY, value) }.apply()
        }

    companion object {
        private const val KEY = "closed"
        fun open(context: Context) =
            LidMemory(context.applicationContext.getSharedPreferences("voima_sleep_lid", Context.MODE_PRIVATE))
    }
}

/**
 * Reads one `/dev/input/eventN` node on its own thread and hands each event to [onEvent] on that thread; the host
 * posts it to the sleep thread. Works only while SELinux is permissive. [onFailure] runs once if reading stops
 * for any reason other than [stop].
 */
class InputEventThread(
    private val path: String,
    private val open: (String) -> InputStream,
    private val onEvent: (InputEvent) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    @Volatile private var stream: InputStream? = null
    @Volatile private var stopped = false
    private var thread: Thread? = null

    fun start() {
        if (thread != null) return
        thread = Thread({
            val reason = runCatching {
                open(path).use { s ->
                    stream = s
                    if (!stopped) InputEvent.readAll(s, onEvent)
                }
                "$path closed"
            }.getOrElse { "Can't read $path: ${it.message ?: it.javaClass.simpleName}" }
            if (!stopped) onFailure(reason)
        }, "voima-input-${File(path).name}").apply { isDaemon = true; start() }
    }

    fun stop() {
        stopped = true
        runCatching { stream?.close() }
        thread?.interrupt()
        thread = null
    }
}

/** A display as the dock check sees it. */
data class DisplayInfo(val id: Int, val name: String, val on: Boolean) {
    /** Not the built-in screen, and named like a DisplayPort, HDMI or external output. The bottom screen must not match. */
    val external: Boolean
        get() = id != Display.DEFAULT_DISPLAY && name.lowercase().let { n -> EXTERNAL_NAMES.any { it in n } }

    companion object {
        private val EXTERNAL_NAMES = listOf("dp screen", "hdmi", "external")

        fun docked(displays: List<DisplayInfo>) = displays.any { it.external && it.on }
    }
}

/** Reports whether an external display is active, once at [start] and on every change after. */
class DisplayWatcher(context: Context, private val handler: Handler, private val onDocked: (Boolean) -> Unit) {
    private val manager = context.applicationContext.getSystemService(DisplayManager::class.java)
    private var last: Boolean? = null

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = check()
        override fun onDisplayRemoved(displayId: Int) = check()
        override fun onDisplayChanged(displayId: Int) = check()
    }

    fun docked(): Boolean =
        DisplayInfo.docked(manager.displays.map { DisplayInfo(it.displayId, it.name.orEmpty(), it.state == Display.STATE_ON) })

    fun start() {
        manager.registerDisplayListener(listener, handler)
        check()
    }

    fun stop() {
        manager.unregisterDisplayListener(listener)
        last = null
    }

    private fun check() {
        val now = docked()
        if (now != last) {
            last = now
            onDocked(now)
        }
    }
}
