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
        leftOn = key?.substringBefore(',')?.trim() != "0"
        rightOn = key?.substringAfter(',')?.trim() != "0"
    }

    /** False when a write failed; the files are closed then. */
    fun show(pair: StickPair, brightness: Float): Boolean {
        val l = left ?: return false
        val r = right ?: return false
        return try {
            if (leftOn) write(l, pair.left, brightness)
            if (rightOn) write(r, pair.right, brightness)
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
        private const val MAX_LENGTH = "1-255:255:255".length

        /** AYN's app takes half when the key is absent or no number. */
        private const val DEFAULT_BRIGHTNESS = 0.5f

        /** The factor AYN's app reads from the brightness key. */
        fun brightness(key: String?): Float = (key?.toFloatOrNull() ?: DEFAULT_BRIGHTNESS).coerceIn(0f, 1f)
    }
}
