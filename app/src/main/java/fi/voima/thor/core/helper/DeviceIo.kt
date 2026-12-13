package fi.voima.thor.core.helper

import fi.voima.thor.power.device.RealSysFs
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.SysFs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/** What the helper does to the device. Reads come from [SysFs]; tests use a fake tree. */
interface DeviceIo : SysFs {
    fun write(path: String, value: String): Boolean

    /** [mode] is octal text such as `666`. */
    fun chmod(path: String, mode: String): Boolean

    /** Runs [command] with `sh -c`. Null when it couldn't run or timed out. */
    fun shell(command: String): ShellResult?
}

data class ShellResult(val exit: Int, val firstLine: String?)

/**
 * Runs [steps] in order, every one of them, and says what each did. A write counts only when its mode after took too:
 * a cap left writable, or a stock node left read-only, isn't what the plan asked for.
 */
fun DeviceIo.run(steps: List<Step>): List<StepOutcome> = steps.map { step ->
    when (step) {
        is Step.Write -> {
            step.modeBefore?.let { chmod(step.path, it) }
            val wrote = write(step.path, step.value)
            val moded = step.modeAfter?.let { chmod(step.path, it) } ?: true
            StepOutcome(wrote && moded)
        }
        is Step.Shell -> StepOutcome(shell(step.command)?.exit == 0)
        is Step.ExpectFile -> read(step.path).let { StepOutcome(it == step.value, it) }
        is Step.ExpectOutput -> shell(step.command)?.firstLine.let { StepOutcome(it == step.value, it) }
    }
}

/**
 * The real device: direct file I/O, never a spawned `cat`. [setMode] is `android.system.Os.chmod` in the helper.
 */
class RealDeviceIo(
    private val setMode: (path: String, mode: Int) -> Unit,
    private val shellTimeoutMs: Long = 10_000,
) : DeviceIo, SysFs by RealSysFs {
    /** One buffer for every read. Both requests (main thread) and the fan keeper (ticker thread) read, so reads lock. */
    private var buf = ByteArray(4096)

    @Synchronized override fun read(path: String): String? = runCatching {
        var n = 0
        FileInputStream(path).use { input ->
            while (true) {
                if (n == buf.size) buf = buf.copyOf(buf.size * 2)
                val got = input.read(buf, n, buf.size - n)
                if (got < 0) break
                n += got
            }
        }
        var s = 0
        while (s < n && blank(buf[s])) s++
        while (n > s && blank(buf[n - 1])) n--
        String(buf, s, n - s, Charsets.UTF_8).trim()
    }.getOrNull()

    override fun write(path: String, value: String): Boolean =
        runCatching { FileOutputStream(path).use { it.write(value.toByteArray()) } }.isSuccess

    override fun chmod(path: String, mode: String): Boolean =
        runCatching { setMode(path, mode.toInt(8)) }.isSuccess

    override fun shell(command: String): ShellResult? = exec(command)?.let { (exit, out) ->
        ShellResult(exit, out.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() && it != "null" })
    }

    /** All of [command]'s stdout; null when it couldn't run or timed out. */
    fun shellText(command: String): String? = exec(command)?.second

    private fun exec(command: String): Pair<Int, String>? = runCatching {
        val p = ProcessBuilder("sh", "-c", command)
            .redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .start()
        var out = ""
        val reader = Thread({ runCatching { out = p.inputStream.bufferedReader().use { it.readText() } } }, "helper-sh-out")
            .apply { isDaemon = true; start() }
        if (!p.waitFor(shellTimeoutMs, TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            return null
        }
        reader.join(1_000)
        p.exitValue() to out
    }.getOrNull()

    private companion object {
        /** ASCII control and space bytes; UTF-8 never uses them inside a multi-byte character (those bytes are >= 0x80). */
        fun blank(b: Byte) = (b.toInt() and 0xFF) <= 0x20
    }
}
