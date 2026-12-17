package fi.voima.thor.core.helper

import fi.voima.thor.power.device.RealSysFs
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.SysFs
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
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
) : DeviceIo, SysFs by RealSysFs, Closeable {
    /** One buffer for every read. Both requests (main thread) and the fan keeper (ticker thread) read, so reads lock. */
    private var buf = ByteArray(4096)
    private var bb = ByteBuffer.wrap(buf)

    /**
     * Cached read-only channels for `/sys/` and `/proc/` nodes so periodic polling uses a single `pread(..., 0)`
     * syscall per node instead of `openat + read + read(EOF) + close` + `FileInputStream` allocations.
     */
    private val fdCache = object : LinkedHashMap<String, RandomAccessFile>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RandomAccessFile>): Boolean {
            if (size > MAX_CACHED_FDS) {
                runCatching { eldest.value.close() }
                return true
            }
            return false
        }
    }

    @Synchronized override fun read(path: String): String? = runCatching {
        val stopAfterProcStatCpu = path == PROC_STAT_PATH
        val n = if (isCacheable(path)) readCached(path, stopAfterProcStatCpu) else readUncached(path)
        if (n < 0) return null
        var s = 0
        var e = n
        while (s < e && blank(buf[s])) s++
        while (e > s && blank(buf[e - 1])) e--
        if (s == e) "" else String(buf, s, e - s, Charsets.UTF_8)
    }.getOrNull()

    private fun readCached(path: String, stopAfterProcStatCpu: Boolean): Int {
        var raf = fdCache[path]
        if (raf != null) {
            try {
                return preadAll(raf, stopAfterProcStatCpu)
            } catch (_: IOException) {
                fdCache.remove(path)
                runCatching { raf.close() }
            }
        }
        val opened = RandomAccessFile(path, "r")
        return try {
            val n = preadAll(opened, stopAfterProcStatCpu)
            fdCache[path] = opened
            n
        } catch (e: IOException) {
            runCatching { opened.close() }
            throw e
        }
    }

    private fun preadAll(raf: RandomAccessFile, stopAfterProcStatCpu: Boolean): Int {
        val ch = raf.channel
        var n = 0
        var scanPos = 0
        var sawCpu = false
        while (true) {
            if (n == buf.size) {
                buf = buf.copyOf(buf.size * 2)
                bb = ByteBuffer.wrap(buf)
            }
            bb.limit(buf.size)
            bb.position(n)
            val got = ch.read(bb, n.toLong())
            if (got <= 0) break
            n += got
            if (stopAfterProcStatCpu) {
                val packed = scanProcStatCpuLines(buf, n, scanPos, sawCpu)
                if (packed >= 0L) return packed.toInt()
                val decoded = -packed - 1L
                sawCpu = (decoded and 1L) != 0L
                scanPos = (decoded ushr 1).toInt()
            } else if (n < buf.size) {
                // sysfs/procfs attributes under one page return the entire snapshot in a single pread(0).
                break
            }
        }
        return n
    }

    private fun readUncached(path: String): Int {
        var n = 0
        FileInputStream(path).use { input ->
            while (true) {
                if (n == buf.size) {
                    buf = buf.copyOf(buf.size * 2)
                    bb = ByteBuffer.wrap(buf)
                }
                val got = input.read(buf, n, buf.size - n)
                if (got < 0) break
                n += got
            }
        }
        return n
    }

    @Synchronized override fun close() {
        fdCache.values.forEach { runCatching { it.close() } }
        fdCache.clear()
    }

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

    internal companion object {
        private const val MAX_CACHED_FDS = 64
        private const val PROC_STAT_PATH = "/proc/stat"

        /** Cache open read fds only for sysfs/procfs virtual files; regular files stay uncached. */
        fun isCacheable(path: String) = path.startsWith("/sys/") || path.startsWith("/proc/")

        /** ASCII control and space bytes; UTF-8 never uses them inside a multi-byte character (those bytes are >= 0x80). */
        fun blank(b: Byte) = (b.toInt() and 0xFF) <= 0x20

        /**
         * Scans `buf[startPos until len)` for `/proc/stat`'s leading `cpu*` lines.
         * Returns `>= 0` (the truncated byte length right before the first non-`cpu` line) once done,
         * or `-(((nextPos.toLong() shl 1) or sawCpuBit) + 1L)` when more chunks are needed.
         */
        fun scanProcStatCpuLines(buf: ByteArray, len: Int, startPos: Int, initialSawCpu: Boolean): Long {
            var pos = startPos
            var sawCpu = initialSawCpu
            while (pos < len) {
                var nl = pos
                while (nl < len && buf[nl] != '\n'.code.toByte()) nl++
                var i = pos
                while (i < nl && (buf[i] == ' '.code.toByte() || buf[i] == '\t'.code.toByte())) i++
                val rem = nl - i
                if (nl == len && rem < 3) {
                    return -(((pos.toLong() shl 1) or (if (sawCpu) 1L else 0L)) + 1L)
                }
                val isCpu = rem >= 3 &&
                    buf[i] == 'c'.code.toByte() &&
                    buf[i + 1] == 'p'.code.toByte() &&
                    buf[i + 2] == 'u'.code.toByte()
                if (isCpu) {
                    sawCpu = true
                } else if (sawCpu) {
                    return pos.toLong()
                }
                if (nl == len) {
                    return -(((pos.toLong() shl 1) or (if (sawCpu) 1L else 0L)) + 1L)
                }
                pos = nl + 1
            }
            return -(((pos.toLong() shl 1) or (if (sawCpu) 1L else 0L)) + 1L)
        }
    }
}
