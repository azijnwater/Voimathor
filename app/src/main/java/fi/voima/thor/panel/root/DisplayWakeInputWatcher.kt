package fi.voima.thor.panel.root

import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Passively watches hardware/gamepad `/dev/input/eventN` nodes while temporary OLED-off mode
 * (`displaysOff`) is active, firing [onWake] on any hardware or gamepad button press without
 * taking window focus away from running apps or games.
 *
 * File descriptors are opened only on [start] and closed immediately on [stop].
 */
class DisplayWakeInputWatcher(
    private val readDevices: () -> String = { runCatching { File(InputDeviceList.PATH).readText() }.getOrDefault("") },
    private val openInput: (String) -> InputStream = { FileInputStream(it) },
    private val onWake: () -> Unit,
) {
    private val streams = mutableListOf<InputStream>()
    @Volatile private var active = false

    val isActive: Boolean get() = active

    @Synchronized fun start() {
        if (active) return
        active = true
        val nodes = findKeyInputNodes(readDevices())
        for (node in nodes) {
            val stream = runCatching { openInput(node) }.getOrNull() ?: continue
            streams += stream
            Thread({ readLoop(stream) }, "voima-wake-input").apply { isDaemon = true; start() }
        }
    }

    @Synchronized fun stop() {
        active = false
        streams.forEach { runCatching { it.close() } }
        streams.clear()
    }

    private fun readLoop(stream: InputStream) {
        runCatching {
            InputRecord.readAll(BufferedInputStream(stream, InputRecord.SIZE * 32)) { record ->
                if (active && shouldWakeOnRecord(record)) {
                    onWake()
                }
            }
        }
        synchronized(this) { streams.remove(stream) }
    }

    companion object {
        const val EV_KEY = InputRecord.EV_KEY
        const val EV_ABS = 3

        const val KEY_POWER = 116
        const val KEY_SLEEP = 142
        const val KEY_SUSPEND = 205

        /** `BTN_TOOL_PEN` (320) through `BTN_TOOL_QUADTAP` (335), including `BTN_TOUCH` (330). */
        const val TOUCH_KEY_MIN = 320
        const val TOUCH_KEY_MAX = 335

        /** Gamepad D-pad hat axes (`ABS_HAT0X` = 16, `ABS_HAT0Y` = 17). */
        const val ABS_HAT0X = 16
        const val ABS_HAT0Y = 17

        /** Multitouch X axis (`ABS_MT_POSITION_X` = 53), used to identify touchscreens. */
        const val ABS_MT_POSITION_X = 53

        private val EVENT_HANDLER = Regex("\\bevent(\\d+)\\b")
        private val IGNORED_KEYS = setOf(KEY_POWER, KEY_SLEEP, KEY_SUSPEND)

        /**
         * Returns `/dev/input/eventN` nodes from `/proc/bus/input/devices` that can emit hardware
         * or gamepad button presses, excluding pure touchscreens (handled by the cover overlay)
         * and power-button-only devices (so Power puts Android to sleep normally).
         */
        fun findKeyInputNodes(text: String): List<String> = text.split(Regex("\\n\\s*\\n")).mapNotNull { block ->
            val lines = block.lines().map { it.trim() }
            val keys = lines.firstOrNull { it.startsWith("B: KEY=") }?.removePrefix("B: KEY=") ?: return@mapNotNull null
            if (!hasAnyWakeableKeyBit(keys)) return@mapNotNull null

            val abs = lines.firstOrNull { it.startsWith("B: ABS=") }?.removePrefix("B: ABS=")
            val isGamepad = InputDeviceList.hasBit(keys, InputDeviceList.BTN_SOUTH)
            val isTouchscreen = abs != null && InputDeviceList.hasBit(abs, ABS_MT_POSITION_X)
            if (isTouchscreen && !isGamepad) return@mapNotNull null

            val handlers = lines.firstOrNull { it.startsWith("H: Handlers=") } ?: return@mapNotNull null
            EVENT_HANDLER.find(handlers)?.let { "/dev/input/event${it.groupValues[1]}" }
        }

        /**
         * Returns true when [record] represents a fresh hardware or gamepad button press that
         * should wake OLED-off displays:
         * - Any `EV_KEY` press (`value == 1`) except power/sleep/suspend keys and touch/stylus pseudo-keys.
         * - Any `EV_ABS` D-pad hat press (`ABS_HAT0X` / `ABS_HAT0Y` with `value != 0`).
         */
        fun shouldWakeOnRecord(record: InputRecord): Boolean = when (record.type) {
            EV_KEY -> record.value == 1 &&
                record.code !in IGNORED_KEYS &&
                record.code !in TOUCH_KEY_MIN..TOUCH_KEY_MAX
            EV_ABS -> (record.code == ABS_HAT0X || record.code == ABS_HAT0Y) && record.value != 0
            else -> false
        }

        /**
         * Checks whether the `B: KEY=` bitmap contains at least one bit outside [IGNORED_KEYS]
         * and `[TOUCH_KEY_MIN..TOUCH_KEY_MAX]`.
         */
        internal fun hasAnyWakeableKeyBit(bitmap: String): Boolean {
            val words = bitmap.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.reversed()
            for ((wordIndex, hex) in words.withIndex()) {
                var bits = runCatching { java.lang.Long.parseUnsignedLong(hex, 16) }.getOrNull() ?: continue
                if (bits == 0L) continue
                val baseCode = wordIndex * 64
                for (ignored in IGNORED_KEYS) {
                    if (ignored in baseCode until baseCode + 64) {
                        bits = bits and (1L shl (ignored - baseCode)).inv()
                    }
                }
                for (touchKey in TOUCH_KEY_MIN..TOUCH_KEY_MAX) {
                    if (touchKey in baseCode until baseCode + 64) {
                        bits = bits and (1L shl (touchKey - baseCode)).inv()
                    }
                }
                if (bits != 0L) return true
            }
            return false
        }
    }
}
