package fi.voima.thor.sleep

import android.os.SystemClock
import java.io.File

/** Monotonic and wall-clock time source for testable sleep scheduling. */
interface Clock {
    fun wallMs(): Long
    fun elapsedMs(): Long
    fun uptimeMs(): Long
}

object SystemClockSource : Clock {
    override fun wallMs(): Long = System.currentTimeMillis()
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
    override fun uptimeMs(): Long = SystemClock.uptimeMillis()
}

class FakeClock(
    var wall: Long = 1_700_000_000_000L,
    var elapsed: Long = 10_000L,
    var uptime: Long = 10_000L,
) : Clock {
    override fun wallMs(): Long = wall
    override fun elapsedMs(): Long = elapsed
    override fun uptimeMs(): Long = uptime

    fun advance(ms: Long, deepSleepMs: Long = 0L) {
        wall += ms
        elapsed += ms
        uptime += (ms - deepSleepMs).coerceAtLeast(0L)
    }
}

/** A readable and writable boolean device switch. */
interface Switch {
    fun read(): Boolean?
    fun set(on: Boolean): Boolean
}

/** Sends a sleep key to turn the screen off (e.g. when woken with the lid closed). */
fun interface SleepKey {
    fun press(): Boolean
}

/**
 * Discovers built-in input devices under `/sys/class/input/event*` without invoking root.
 * Checks Linux input capability bitmasks first (`SW_LID` = bit 0 of `sw`, `KEY_POWER` = bit 116 of `key`),
 * falling back to known device names (`hall_switch`, `pmic_pwrkey`).
 */
class InputDevices(private val inputDir: File = File("/sys/class/input")) {
    enum class FoundBy { CAPABILITY, NAME }

    data class Device(val path: String, val name: String, val foundBy: FoundBy)

    fun lid(): Device? {
        val events = eventDirs()
        for (dir in events) {
            val sw = readText(File(dir, "device/capabilities/sw"))
            if (hasBit(sw, SW_LID_BIT)) {
                return Device("/dev/input/${dir.name}", readText(File(dir, "device/name")).orEmpty(), FoundBy.CAPABILITY)
            }
        }
        for (dir in events) {
            val name = readText(File(dir, "device/name")) ?: continue
            if (LID_NAMES.any { name.contains(it, ignoreCase = true) }) {
                return Device("/dev/input/${dir.name}", name, FoundBy.NAME)
            }
        }
        return null
    }

    fun powerButton(): Device? {
        val events = eventDirs()
        for (dir in events) {
            val key = readText(File(dir, "device/capabilities/key"))
            if (hasBit(key, KEY_POWER_BIT)) {
                return Device("/dev/input/${dir.name}", readText(File(dir, "device/name")).orEmpty(), FoundBy.CAPABILITY)
            }
        }
        for (dir in events) {
            val name = readText(File(dir, "device/name")) ?: continue
            if (POWER_NAMES.any { name.contains(it, ignoreCase = true) }) {
                return Device("/dev/input/${dir.name}", name, FoundBy.NAME)
            }
        }
        return null
    }

    private fun eventDirs(): List<File> =
        inputDir.listFiles { f -> f.name.startsWith("event") && f.name.removePrefix("event").all(Char::isDigit) }
            .orEmpty()
            .sortedBy { it.name.removePrefix("event").toIntOrNull() ?: Int.MAX_VALUE }

    private fun readText(file: File): String? = runCatching { file.readText().trim() }.getOrNull()?.ifEmpty { null }

    companion object {
        private const val SW_LID_BIT = 0
        private const val KEY_POWER_BIT = 116
        private val LID_NAMES = listOf("hall_switch", "hall", "lid")
        private val POWER_NAMES = listOf("pmic_pwrkey", "pwrkey", "qpnp_pon", "power")

        /**
         * Parses a Linux sysfs capability hex-word list (most-significant word first, space-separated).
         * Word width is 64 bits on 64-bit kernels (and 32 bits if all words are <= 8 hex digits on 32-bit,
         * though Android handhelds are arm64; we infer 64-bit word width unless a word is <=8 chars and
         * bit >= 32 is checked with multiple words).
         */
        internal fun hasBit(hexWords: String?, bit: Int): Boolean {
            if (hexWords.isNullOrBlank() || bit < 0) return false
            val words = hexWords.trim().split(Regex("\\s+")).reversed()
            val bitsPerWord = if (words.any { it.length > 8 }) 64 else 64
            val wordIndex = bit / bitsPerWord
            val bitInWord = bit % bitsPerWord
            val word = words.getOrNull(wordIndex)?.toULongOrNull(16) ?: return false
            return ((word shr bitInWord) and 1UL) != 0UL
        }
    }
}
