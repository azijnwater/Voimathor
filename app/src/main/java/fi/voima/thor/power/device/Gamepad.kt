package fi.voima.thor.power.device

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/** Finds input devices in `/proc/bus/input/devices` by their name and the keys in their `B: KEY=` bitmap. */
object InputDeviceList {
    const val PATH = "/proc/bus/input/devices"
    const val BTN_SOUTH = 304
    const val KEY_HOME = 102
    const val KEY_BACK = 158

    /** Up, down, left and right as keys. On most gamepads they are two axes: see [HatKeys]. */
    val DPAD = 544..547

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
    fun ownPad(text: String): String? = own(text).firstNotNullOfOrNull { gamepads(it).firstOrNull() }

    /** The kernel drops a press of a key that a device doesn't have. */
    fun ownPadHas(text: String, key: Int): Boolean = own(text).any { block -> nodes(block) { _, keys -> hasBit(keys, BTN_SOUTH) && hasBit(keys, key) }.isNotEmpty() }

    /** Xbox layout creates `Product=0112`, Odin/Nintendo layout creates `Product=0111` (the virtual mouse shares `0111` but lacks `BTN_SOUTH`). */
    private fun own(text: String) = text.split(Regex("\\n\\s*\\n")).filter {
        "Vendor=2020 Product=0112" in it || "Vendor=2020 Product=0111" in it
    }

    /** The paired and plugged in gamepads: all but the Thor's own. None when that one isn't found, because any of them can then be it. */
    fun otherPads(text: String): Set<String> = ownPad(text)?.let { gamepads(text).toSet() - it }.orEmpty()

    /** The code the same physical button has in the other controller layout: AYN swaps A with B and X with Y. */
    fun inOtherLayout(code: Int): Int = SWAPPED[code] ?: code

    private val SWAPPED = mapOf(304 to 305, 305 to 304, 307 to 308, 308 to 307)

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
         * everything but keys and the d-pad's two axes (the sticks, EV_SYN) is skipped before allocating [InputRecord].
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
                    val code = (frame[18].toInt() and 0xff) or ((frame[19].toInt() and 0xff) shl 8)
                    if (type != EV_KEY && (type != EV_ABS || code !in HatKeys.AXES)) continue
                }
                onRecord(parse(frame))
            }
        }
    }
}

/** The d-pad of one gamepad as keys, where it is two axes: ABS_HAT0Y for up and down, ABS_HAT0X for left and right. */
class HatKeys {
    private val down = mutableMapOf<Int, Int>()

    /** [r] itself, or for an axis of the d-pad the keys that went up and down with it. */
    fun of(r: InputRecord): List<InputRecord> {
        if (r.type != InputRecord.EV_ABS) return listOf(r)
        val code = CODES.entries.firstOrNull { (_, axis) -> axis.first == r.code && r.value != 0 && axis.second == Integer.signum(r.value) }?.key
        val before = down[r.code]
        if (code == before) return emptyList()
        if (code == null) down.remove(r.code) else down[r.code] = code
        return listOfNotNull(before?.let { InputRecord.key(it, down = false) }, code?.let { InputRecord.key(it, down = true) })
    }

    companion object {
        /** Each key's axis, and its value while the key is down. */
        val CODES = mapOf(544 to (17 to -1), 545 to (17 to 1), 546 to (16 to -1), 547 to (16 to 1))
        val AXES = 16..17
    }
}

/**
 * Presses a button on the Thor's own gamepad, as if AYN's mapping service had. The kernel drops a press of a button that is
 * already down, and a release of one that isn't.
 */
class PadWriter(private val devices: () -> String, private val write: (node: String, bytes: ByteArray) -> Boolean) {
    private var node: String? = null
    private val pressed = mutableSetOf<Int>()

    /** Whether the gamepad has the key [code], so a press of it arrives. */
    fun has(code: Int): Boolean = InputDeviceList.ownPadHas(devices(), code)

    /** Lets go of what was pressed here: whoever asked for it is gone. */
    @Synchronized fun releaseAll() = pressed.toList().forEach { pass(it, false) }

    @Synchronized fun pass(code: Int, down: Boolean): Boolean {
        if (down) pressed += code else pressed -= code
        val hat = HatKeys.CODES[code]
        val event = if (hat == null) InputRecord.key(code, down) else InputRecord(InputRecord.EV_ABS, hat.first, if (down) hat.second else 0)
        val bytes = event.bytes() + InputRecord(InputRecord.EV_SYN, 0, 0).bytes()
        if (node?.let { write(it, bytes) } == true) return true
        // The service makes a new gamepad after a restart, or when the button layout changes.
        node = InputDeviceList.ownPad(devices())
        return node?.let { write(it, bytes) } == true
    }
}
