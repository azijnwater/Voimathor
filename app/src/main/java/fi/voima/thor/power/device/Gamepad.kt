package fi.voima.thor.power.device

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/** Finds input devices in `/proc/bus/input/devices` by their name and the keys in their `B: KEY=` bitmap. */
object InputDeviceList {
    const val PATH = "/proc/bus/input/devices"
    const val BTN_SOUTH = 304
    const val KEY_HOME = 102

    /** The AYN button, on the Thor's `gpio-keys` device next to Volume up. */
    const val KEY_F24 = 194
    private val EVENT = Regex("\\bevent(\\d+)\\b")

    /** The `/dev/input/eventN` node of every gamepad (it has BTN_SOUTH), in file order. */
    fun gamepads(text: String): List<String> = nodes(text) { _, keys -> hasBit(keys, BTN_SOUTH) }

    /** The gamepads and the AYN button. By its name, because a paired keyboard can have an F24 too. */
    fun shortcutNodes(text: String): List<String> = nodes(text) { name, keys ->
        hasBit(keys, BTN_SOUTH) || (name == "gpio-keys" && hasBit(keys, KEY_F24))
    }

    /**
     * The gamepad AYN's mapping service makes. By its ID as well as its name, because a paired controller can have the same
     * name.
     */
    fun ownPad(text: String): String? = text.split(Regex("\\n\\s*\\n"))
        .filter { "Vendor=2020 Product=0112" in it }.firstNotNullOfOrNull { gamepads(it).firstOrNull() }

    private fun nodes(text: String, wanted: (name: String, keys: String) -> Boolean) = text.split(Regex("\\n\\s*\\n")).mapNotNull { block ->
        val lines = block.lines().map { it.trim() }
        val keys = lines.firstOrNull { it.startsWith("B: KEY=") }?.removePrefix("B: KEY=") ?: return@mapNotNull null
        val name = lines.firstOrNull { it.startsWith("N: Name=") }?.removePrefix("N: Name=")?.trim('"').orEmpty()
        if (!wanted(name, keys)) return@mapNotNull null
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

    /** As the kernel takes it, which fills in the time itself. */
    fun bytes(): ByteArray = java.nio.ByteBuffer.allocate(SIZE).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .putLong(0).putLong(0).putShort(type.toShort()).putShort(code.toShort()).putInt(value).array()

    companion object {
        const val EV_SYN = 0
        const val EV_KEY = 1
        const val EV_ABS = 3
        const val SIZE = 24

        fun key(code: Int, down: Boolean) = InputRecord(EV_KEY, code, if (down) 1 else 0)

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

/**
 * Presses a button on the Thor's own gamepad, as if AYN's mapping service had. The kernel drops a press of a button that is
 * already down, and a release of one that isn't.
 */
class PadWriter(private val devices: () -> String, private val write: (node: String, bytes: ByteArray) -> Boolean) {
    private var node: String? = null

    @Synchronized fun pass(code: Int, down: Boolean): Boolean {
        val hat = HAT[code]
        val event = if (hat == null) InputRecord.key(code, down) else InputRecord(InputRecord.EV_ABS, hat.first, if (down) hat.second else 0)
        val bytes = event.bytes() + InputRecord(InputRecord.EV_SYN, 0, 0).bytes()
        if (node?.let { write(it, bytes) } == true) return true
        // The service makes a new gamepad after a restart, or when the button layout changes.
        node = InputDeviceList.ownPad(devices())
        return node?.let { write(it, bytes) } == true
    }

    private companion object {
        /** The d-pad is two axes on that gamepad: ABS_HAT0Y for up and down, ABS_HAT0X for left and right. */
        val HAT = mapOf(544 to (17 to -1), 545 to (17 to 1), 546 to (16 to -1), 547 to (16 to 1))
    }
}
