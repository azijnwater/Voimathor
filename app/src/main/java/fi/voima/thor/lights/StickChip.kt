package fi.voima.thor.lights

import fi.voima.thor.core.HardwareGate
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * The light chip behind each stick. AYN's settings app turns the three light keys into writes to these files, and a frame
 * written here skips the settings provider and that app. A write is `1-R:G:B`, each channel times the brightness. The
 * files can't be read back.
 *
 * Power is the `enable` file next to it, and that one stays AYN's: a colour never lights a stick that is off. The driver
 * reports success without power too, after 13 failed transfers that each log a kernel error, so [show] leaves out a stick
 * that [sticks] says is off.
 *
 * One colour is about 17 transfers to the chip, each of which wakes the thread: at 30 frames a second on two sticks that was 5 % of a
 * core in a heavy game. So a frame of Screen leaves out a stick whose colour nobody could tell from the one it has, up to [REPEAT_MS].
 */
class StickChip(
    private val openFile: (path: String) -> OutputStream = {
        if (HardwareGate.mayWrite(it)) FileOutputStream(it) else throw IOException("not on this device")
    },
) {
    private var left: OutputStream? = null
    private var right: OutputStream? = null
    private val line = ByteArray(MAX_LENGTH)
    private var leftOn = true
    private var rightOn = true
    private val leftHas = Shown()
    private val rightHas = Shown()

    val isOpen: Boolean get() = left != null && right != null

    /** Opens both files, or neither. */
    fun open() {
        if (isOpen) return
        try {
            left = openFile(LEFT)
            right = openFile(RIGHT)
        } catch (_: Exception) {
            close()
        }
    }

    /** The switch key's value, left then right. */
    fun sticks(key: String?) {
        val lit = Sticks.of(key)
        leftOn = lit.left
        rightOn = lit.right
    }

    /** AYN's app may have painted: the next frame is written whatever it is. */
    fun forget() {
        leftHas.colour = null
        rightHas.colour = null
    }

    /** What the sticks show when they should show [pair]: a frame that was left out leaves an older colour on them. */
    fun shows(pair: StickPair) = StickPair(
        leftHas.colour.takeIf { leftOn } ?: pair.left,
        rightHas.colour.takeIf { rightOn } ?: pair.right,
    )

    /** False when a write failed; the files are closed then. [movingAt] is the clock for a frame that may be left out, null for one that is always written. A [steep] stick, left then right, gets every one. */
    fun show(pair: StickPair, brightness: Float, movingAt: Long? = null, steep: Pair<Boolean, Boolean> = false to false): Boolean {
        val l = left ?: return false
        val r = right ?: return false
        return try {
            if (leftOn && leftHas.takes(pair.left, brightness, movingAt, steep.first)) write(l, pair.left, brightness)
            if (rightOn && rightHas.takes(pair.right, brightness, movingAt, steep.second)) write(r, pair.right, brightness)
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    private fun close() {
        runCatching { left?.close() }
        runCatching { right?.close() }
        left = null
        right = null
        forget()
    }

    /** What a stick was last given. */
    private class Shown {
        var colour: Rgb? = null
        private var brightness = 0f
        private var at = 0L

        /** Whether the stick needs [next]; it then counts as given. */
        fun takes(next: Rgb, brightness: Float, movingAt: Long?, steep: Boolean): Boolean {
            val had = colour
            if (!steep && movingAt != null && had != null && this.brightness == brightness && movingAt - at in 0 until REPEAT_MS && near(had, next)) return false
            colour = next.takeIf { movingAt != null }
            this.brightness = brightness
            at = movingAt ?: 0L
            return true
        }

        private fun near(a: Rgb, b: Rgb) = near(a.r, b.r) && near(a.g, b.g) && near(a.b, b.b)
        private fun near(a: Int, b: Int) = kotlin.math.abs(a - b) * SAME_PART <= a
    }

    /** One write call per colour: the driver reads each call as a whole command. */
    private fun write(file: OutputStream, c: Rgb, brightness: Float) {
        line[0] = '1'.code.toByte()
        line[1] = '-'.code.toByte()
        var n = channel(2, c.r, brightness)
        line[n++] = ':'.code.toByte()
        n = channel(n, c.g, brightness)
        line[n++] = ':'.code.toByte()
        n = channel(n, c.b, brightness)
        file.write(line, 0, n)
    }

    /** Cut off, not rounded, as AYN's app does. Returns where the next character goes. */
    private fun channel(at: Int, value: Int, brightness: Float): Int {
        val v = (value * brightness).toInt()
        var n = at
        if (v >= 100) line[n++] = digit(v / 100)
        if (v >= 10) line[n++] = digit(v / 10 % 10)
        line[n++] = digit(v % 10)
        return n
    }

    private fun digit(d: Int) = ('0'.code + d).toByte()

    companion object {
        const val LEFT = "/sys/class/sn3112l/led/brightness"
        const val RIGHT = "/sys/class/sn3112r/led/brightness"

        /** A colour that stays is written this often, in case AYN's app painted over it unheard. */
        const val REPEAT_MS = 500L

        /** Steps up to this part of a channel don't show: 1/32 is 3 %. A dark channel shows every step. */
        private const val SAME_PART = 32

        /** The largest step of a channel that is left out, rounded up. */
        const val MOST_LEFT_OUT = 255 / SAME_PART + 1
        private const val MAX_LENGTH = "1-255:255:255".length

        /** AYN's app takes half when the key is absent or no number. */
        private const val DEFAULT_BRIGHTNESS = 0.5f

        /** The factor AYN's app reads from the brightness key. */
        fun brightness(key: String?): Float = (key?.toFloatOrNull() ?: DEFAULT_BRIGHTNESS).coerceIn(0f, 1f)
    }
}
