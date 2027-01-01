package fi.voima.thor.core.root

import android.os.IBinder
import android.os.Parcel
import fi.voima.thor.core.DuoDiagnostics
import fi.voima.thor.core.HardwareGate
import fi.voima.thor.core.Thor
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Runs one shell command as root. Success with null means the command ran and printed nothing. */
fun interface RootExec {
    fun exec(command: String): Result<String?>
}

/** Sends one command to the root service and returns the raw reply. Throws when the call fails. */
fun interface RootTransport {
    fun call(command: String): ByteArray?
}

/** The firmware's `PServerBinder` service: transaction 0, a string array `[command, "1"]` in, stdout bytes out. */
object BinderTransport : RootTransport {
    const val SERVICE = "PServerBinder"
    private const val CODE = 0

    private val getService by lazy {
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
    }

    private fun service(): IBinder? = runCatching { getService.invoke(null, SERVICE) as IBinder? }.getOrNull()

    override fun call(command: String): ByteArray? {
        val binder = service() ?: throw RootException("$SERVICE is not running")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeStringArray(arrayOf(command, "1"))
            if (!binder.transact(CODE, data, reply, 0)) throw RootException("$SERVICE refused the call")
            return reply.createByteArray()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

/** Through the player's root manager, on LineageOS, which has no `PServerBinder`. Every call starts its own [su]. */
class SuTransport(private val su: String = "su", private val open: (ProcessBuilder) -> Process = ProcessBuilder::start) : RootTransport {
    override fun call(command: String): ByteArray {
        val process = try {
            // Errors stay out of the reply, as with the firmware's root service.
            open(ProcessBuilder(su, "-c", command).redirectError(File("/dev/null")))
        } catch (e: Exception) {
            throw RootException("Could not start su: ${e.message}")
        }
        val output = FutureTask { process.inputStream.use { it.readBytes() } }
        Thread(output, "voima-su-output").apply { isDaemon = true; start() }
        try {
            if (!process.waitFor(6, TimeUnit.SECONDS)) throw RootException("su timed out or root permission was not granted")
            val bytes = output.get(1, TimeUnit.SECONDS)
            if (process.exitValue() != 0) throw RootException("su exited ${process.exitValue()}")
            if (command == ProbedTransport.PROBE && RootClient.decode(bytes)?.trim() == "0") onRoot?.invoke()
            return bytes
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    companion object {
        /** Root was asked for and is there: the first time anything needs it, and when a page checks the accesses. */
        @Volatile var onRoot: (() -> Unit)? = null
    }
}

class RootException(message: String) : Exception(message)

/**
 * For firmware whose root service was never tried: sends nothing through [inner] until it has answered `id -u` as root,
 * so a service with the same name but another meaning gets one harmless question and nothing else.
 */
class ProbedTransport(private val inner: RootTransport) : RootTransport {
    @Volatile private var proven = false

    override fun call(command: String): ByteArray? {
        if (!proven) {
            if (RootClient.decode(inner.call(PROBE))?.trim() != "0") throw RootException("the root service did not answer as root")
            proven = true
        }
        return inner.call(command)
    }

    internal companion object {
        const val PROBE = "id -u"
    }
}

/**
 * The root client. Calls are serialised by one lock and run on a worker thread; a call that takes longer than
 * [timeoutMs] fails, and while it stays stuck every later call fails at once instead of queueing behind it.
 */
class RootClient(
    @Volatile var transport: RootTransport = BinderTransport,
    private val timeoutMs: Long = TIMEOUT_MS,
    private val mayRun: (String) -> Boolean = { HardwareGate.mayRun(it) },
) : RootExec {
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "voima-root").apply { isDaemon = true } }
    @Volatile private var stuck: Future<*>? = null

    override fun exec(command: String): Result<String?> {
        val startMs = System.currentTimeMillis()
        if (!mayRun(command)) {
            DuoDiagnostics.recordRootCall(command, 0L, "REFUSED", "blocked by HardwareGate")
            return Result.failure(RootException("not on this device"))
        }
        if (hung()) {
            DuoDiagnostics.recordRootCall(command, 0L, "HUNG", "earlier root call still hung")
            return Result.failure(RootException("an earlier root call is still hung"))
        }
        synchronized(lock) {
            if (hung()) {
                DuoDiagnostics.recordRootCall(command, 0L, "HUNG", "earlier root call still hung")
                return Result.failure(RootException("an earlier root call is still hung"))
            }
            val t = transport
            val call = worker.submit<ByteArray?> { t.call(command) }
            return try {
                val out = decode(call.get(timeoutMs, TimeUnit.MILLISECONDS))
                DuoDiagnostics.recordRootCall(command, System.currentTimeMillis() - startMs, "OK", out)
                Result.success(out)
            } catch (_: TimeoutException) {
                stuck = call
                DuoDiagnostics.recordRootCall(command, System.currentTimeMillis() - startMs, "TIMEOUT", ">${timeoutMs}ms")
                Result.failure(RootException("root call took longer than $timeoutMs ms"))
            } catch (e: ExecutionException) {
                val cause = e.cause ?: e
                DuoDiagnostics.recordRootCall(command, System.currentTimeMillis() - startMs, "ERROR", "${cause.javaClass.simpleName}: ${cause.message}")
                Result.failure(cause)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                DuoDiagnostics.recordRootCall(command, System.currentTimeMillis() - startMs, "INTERRUPTED", e.message)
                Result.failure(e)
            }
        }
    }

    private fun hung(): Boolean = stuck?.isDone == false

    fun run(command: String): String? = exec(command).getOrNull()

    /** Runs [statements] packed into commands of at most [CHUNK] characters; stops at the first failed call. */
    fun runAll(statements: List<String>): Boolean = pack(statements).all { exec(it).isSuccess }

    /** Writes [body] to `dir/name`, makes it and [dir] world-readable and executable, and runs it with `sh`. */
    fun runScript(dir: File, name: String, body: String): Result<String?> {
        if (!mayRun(body)) return Result.failure(RootException("not on this device"))
        val file = File(dir, name)
        val written = runCatching {
            dir.mkdirs()
            file.writeText(body)
            for (f in listOf(dir, file)) {
                f.setReadable(true, false)
                f.setExecutable(true, false)
            }
        }
        written.exceptionOrNull()?.let { return Result.failure(it) }
        return exec("sh ${quote(file.absolutePath)}")
    }

    /** True when root answers and runs as uid 0. */
    fun available(): Boolean = run("id -u")?.trim() == "0"

    companion object {
        const val TIMEOUT_MS = 8_000L
        const val CHUNK = 200

        val shared: RootClient by lazy { RootClient(transportHere()) }

        internal fun transportHere(): RootTransport {
            val transport = if (Thor.isLineageThor) SuTransport() else BinderTransport
            return if (Thor.profile.proveRoot) ProbedTransport(transport) else transport
        }

        internal fun decode(bytes: ByteArray?): String? {
            val text = bytes?.toString(Charsets.UTF_8) ?: return null
            return if (text.isBlank() || text.trim() == "null") null else text.trimEnd('\n')
        }

        /** Joins statements with `; ` into chunks of at most [limit] characters. A longer statement goes alone. */
        fun pack(statements: List<String>, limit: Int = CHUNK): List<String> {
            val chunks = mutableListOf<String>()
            val current = StringBuilder()
            for (s in statements) {
                if (current.isNotEmpty() && current.length + 2 + s.length > limit) {
                    chunks += current.toString()
                    current.clear()
                }
                if (current.isNotEmpty()) current.append("; ")
                current.append(s)
            }
            if (current.isNotEmpty()) chunks += current.toString()
            return chunks
        }

        fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
    }
}
