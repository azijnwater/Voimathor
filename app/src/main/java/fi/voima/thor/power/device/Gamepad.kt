package fi.voima.thor.power.device

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/** Finds gamepads in `/proc/bus/input/devices`: devices whose `B: KEY=` bitmap has BTN_SOUTH. */
object InputDeviceList {
    const val PATH = "/proc/bus/input/devices"
    const val BTN_SOUTH = 304
    private val EVENT = Regex("\\bevent(\\d+)\\b")

    /** The `/dev/input/eventN` node of every gamepad, in file order. */
    fun gamepads(text: String): List<String> = text.split(Regex("\\n\\s*\\n")).mapNotNull { block ->
        val lines = block.lines().map { it.trim() }
        val keys = lines.firstOrNull { it.startsWith("B: KEY=") }?.removePrefix("B: KEY=") ?: return@mapNotNull null
        if (!hasBit(keys, BTN_SOUTH)) return@mapNotNull null
        val handlers = lines.firstOrNull { it.startsWith("H: Handlers=") } ?: return@mapNotNull null
        EVENT.find(handlers)?.let { "/dev/input/event${it.groupValues[1]}" }
    }

    /** The bitmap is 64-bit hex words, most significant first; the last word holds bits 0 to 63. */
    internal fun hasBit(bitmap: String, bit: Int): Boolean {
        val words = bitmap.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.reversed()
        val word = words.getOrNull(bit / 64) ?: return false
        val value = runCatching { java.lang.Long.parseUnsignedLong(word, 16) }.getOrNull() ?: return false
        return (value ushr (bit % 64)) and 1L == 1L
    }
}

/** One arm64 `input_event` without its time. For keys, [value] is 1 down, 0 up, 2 repeat. */
data class InputRecord(val type: Int, val code: Int, val value: Int) {
    val isKey: Boolean get() = type == EV_KEY

    /** Down or repeating: the key is held. */
    val held: Boolean get() = isKey && (value == 1 || value == 2)

    companion object {
        const val EV_KEY = 1
        const val SIZE = 24

        /** 16 bytes of time, then little-endian u16 type, u16 code, s32 value. */
        fun parse(bytes: ByteArray, offset: Int = 0): InputRecord {
            val base = offset + 16
            val type = (bytes[base].toInt() and 0xff) or ((bytes[base + 1].toInt() and 0xff) shl 8)
            val code = (bytes[base + 2].toInt() and 0xff) or ((bytes[base + 3].toInt() and 0xff) shl 8)
            val value = (bytes[base + 4].toInt() and 0xff) or
                ((bytes[base + 5].toInt() and 0xff) shl 8) or
                ((bytes[base + 6].toInt() and 0xff) shl 16) or
                ((bytes[base + 7].toInt() and 0xff) shl 24)
            return InputRecord(type, code, value)
        }

        /**
         * Reads whole records until the stream ends; a trailing partial record is dropped. With [keysOnly],
         * non-[EV_KEY] records (analog stick axes, EV_SYN) are skipped before allocating [InputRecord].
         */
        fun readAll(stream: InputStream, keysOnly: Boolean = false, onRecord: (InputRecord) -> Unit) {
            val data = DataInputStream(stream)
            val frame = ByteArray(SIZE)
            while (true) {
                try {
                    data.readFully(frame)
                } catch (_: EOFException) {
                    return
                }
                if (keysOnly) {
                    val type = (frame[16].toInt() and 0xff) or ((frame[17].toInt() and 0xff) shl 8)
                    if (type != EV_KEY) continue
                }
                onRecord(parse(frame))
            }
        }
    }
}
