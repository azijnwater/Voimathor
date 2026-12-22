package fi.voima.thor.core.root

import android.os.IBinder
import android.os.Parcel
import fi.voima.thor.core.Thor
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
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

    private companion object {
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
) : RootExec {
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "voima-root").apply { isDaemon = true } }
    @Volatile private var stuck: Future<*>? = null

    override fun exec(command: String): Result<String?> {
        if (hung()) return Result.failure(RootException("an earlier root call is still hung"))
        synchronized(lock) {
            if (hung()) return Result.failure(RootException("an earlier root call is still hung"))
            val t = transport
            val call = worker.submit<ByteArray?> { t.call(command) }
            return try {
                Result.success(decode(call.get(timeoutMs, TimeUnit.MILLISECONDS)))
            } catch (_: TimeoutException) {
                stuck = call
                Result.failure(RootException("root call took longer than $timeoutMs ms"))
            } catch (e: ExecutionException) {
                Result.failure(e.cause ?: e)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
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

        val shared: RootClient by lazy { RootClient(if (Thor.isLite()) ProbedTransport(BinderTransport) else BinderTransport) }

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
