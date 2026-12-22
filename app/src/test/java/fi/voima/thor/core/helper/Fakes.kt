package fi.voima.thor.core.helper

import fi.voima.thor.lights.LightsPlayer
import fi.voima.thor.lights.SettingsWriter
import fi.voima.thor.power.device.FakeFs
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.InputRecord
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A device on a fake tree that logs every write, mode change and command in order. */
class FakeDevice(val fs: FakeFs = FakeThor.fs()) : DeviceIo {
    val log = mutableListOf<String>()
    val modes = mutableMapOf<String, String>()
    var outputs: (String) -> ShellResult? = { ShellResult(0, null) }
    val readOnly = mutableSetOf<String>()
    val chmodFails = mutableSetOf<String>()
    var commandLines: List<String> = emptyList()

    override fun commandLines(): List<String> = commandLines

    override fun read(path: String): String? = fs.read(path)
    override fun list(dir: String): List<String> = fs.list(dir)

    @Synchronized override fun write(path: String, value: String): Boolean {
        log += "write $path $value"
        if (path in readOnly) return false
        fs.files[path] = value
        return true
    }

    @Synchronized override fun chmod(path: String, mode: String): Boolean {
        log += "chmod $mode $path"
        if (path in chmodFails) return false
        modes[path] = mode
        return true
    }

    @Synchronized override fun shell(command: String): ShellResult? {
        log += "sh $command"
        return outputs(command)
    }

    @Synchronized fun writes() = log.filter { it.startsWith("write ") }
    @Synchronized fun commands() = log.filter { it.startsWith("sh ") }.map { it.removePrefix("sh ") }
}

class FakeClock(var ms: Long = 1_000_000) {
    val now: () -> Long = { ms }
}

fun key(code: Int, value: Int): ByteArray =
    ByteBuffer.allocate(InputRecord.SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
        putLong(0)
        putLong(0)
        putShort(InputRecord.EV_KEY.toShort())
        putShort(code.toShort())
        putInt(value)
    }.array()

fun syn(): ByteArray = ByteArray(InputRecord.SIZE)

fun records(vararg parts: ByteArray): ByteArray = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()

val noInput: (String) -> InputStream = { error("no input devices in this test") }

/** `Settings.System` in memory, logging each write with the thread that made it. */
class FakeSettings : SettingsWriter {
    val values = mutableMapOf<String, String>()
    val log = mutableListOf<String>()
    val threads = mutableListOf<String>()
    var works = true

    @Synchronized override fun put(key: String, value: String?): Boolean {
        log += "$key=$value"
        threads += Thread.currentThread().name
        if (!works) return false
        if (value == null) values.remove(key) else values[key] = value
        return true
    }

    @Synchronized fun writes(key: String) = log.filter { it.startsWith("$key=") }.map { it.substringAfter('=') }
}

/** A player whose writes go nowhere a test looks. */
fun quietLights() = LightsPlayer(FakeSettings(), FakeClock().now, { null })
