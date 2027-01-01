package fi.voima.thor.replay

import android.content.Context
import android.net.LocalServerSocket
import android.os.Looper
import android.os.Process
import android.util.Log
import fi.voima.thor.replay.capture.AndroidAudioPlatform
import fi.voima.thor.replay.capture.AndroidVideoPlatform
import fi.voima.thor.replay.capture.AudioCapture
import fi.voima.thor.replay.capture.CaptureSink
import fi.voima.thor.replay.capture.VideoCapture
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream

/** What the app asks the capture process for. Travels as command-line arguments. */
data class CaptureArgs(
    val socket: String,
    val uid: Int,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitRate: Int,
    val audio: ReplayAudio,
) {
    fun toArgs(): List<String> = listOf(socket, "$uid", "$width", "$height", "$fps", "$bitRate", audio.name)

    companion object {
        fun parse(a: Array<String>) = CaptureArgs(a[0], a[1].toInt(), a[2].toInt(), a[3].toInt(), a[4].toInt(), a[5].toInt(), ReplayAudio.valueOf(a[6]))
    }
}

/**
 * The replay capture process, run as root through PServer:
 * `CLASSPATH=<apk> app_process /system/bin fi.voima.thor.replay.CaptureMain <CaptureArgs>`.
 *
 * It mirrors display 0 straight into the hardware encoder's input surface (no pixel copies on the CPU), tees game
 * audio through a loopback AudioPolicy, and streams the encoded samples as [Record]s to the one client allowed to
 * connect: the app's uid. It lives exactly as long as that connection, so a crashed or stopped app never leaves it
 * recording. It starts in the background cpuset (the little cores), away from the game; once it records, only the threads that
 * copy stay there.
 */
object CaptureMain {
    private const val TAG = "VoimaReplayCapture"
    private const val CONNECT_TIMEOUT_MS = 10_000L

    @JvmStatic
    fun main(argv: Array<String>) {
        val args = runCatching { CaptureArgs.parse(argv) }.getOrElse {
            Log.e(TAG, "bad arguments ${argv.toList()}")
            return
        }
        stayOutOfTheGamesWay()
        disableCloseGuard()
        liftHiddenApiChecks()
        Looper.prepareMainLooper()
        // Only audio needs a Context, and building the system one loads a good part of the framework.
        val context = if (args.audio != ReplayAudio.OFF) systemContext() else null

        val server = LocalServerSocket(args.socket)
        val watchdog = Thread({
            try {
                Thread.sleep(CONNECT_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            Log.w(TAG, "nobody connected; exiting")
            Process.killProcess(Process.myPid())
        }, "replay-connect-timeout").apply { isDaemon = true; start() }
        val socket = server.accept()
        watchdog.interrupt()
        server.close()
        if (socket.peerCredentials.uid != args.uid) {
            Log.w(TAG, "refused uid ${socket.peerCredentials.uid}")
            socket.close()
            return
        }

        lateinit var video: VideoCapture<*>
        var audio: AudioCapture? = null
        val stopping = java.util.concurrent.atomic.AtomicBoolean(false)
        val stopAll = {
            if (stopping.compareAndSet(false, true)) {
                runCatching { audio?.stop() }
                runCatching { video.stop() }
                runCatching { socket.close() }
                Process.killProcess(Process.myPid())
            }
        }
        // Off the calling thread: a capture's own thread asks for the stop, and stopping joins it.
        val requestStop = { Thread(stopAll, "replay-stop").start() }
        val sink = StreamSink(socket.outputStream, onBroken = requestStop)
        video = VideoCapture(AndroidVideoPlatform, args, sink, requestStop)
        video.start()?.let { failure ->
            sink.fail(failure)
            stopAll()
            return
        }
        if (args.audio != ReplayAudio.OFF) {
            audio = AudioCapture(
                platform = AndroidAudioPlatform(context),
                withMic = args.audio == ReplayAudio.GAME_AND_MIC,
                sink = sink,
            ).takeIf { it.start() }
        }
        Log.i(TAG, "capturing ${args.width}x${args.height}@${args.fps} ${args.bitRate}bps audio=${args.audio} (${if (audio != null) "on" else "none"})")

        // The app closes the socket to stop; any read result other than data means it is gone.
        Thread({
            runCatching { while (socket.inputStream.read() >= 0) Unit }
            stopAll()
        }, "replay-peer").apply { isDaemon = true; start() }
        Looper.loop()
    }

    private fun stayOutOfTheGamesWay() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        runCatching { File("/dev/cpuset/background/cgroup.procs").writeText("${Process.myPid()}") }
            .onFailure { Log.w(TAG, "could not join the background cpuset", it) }
    }

    private fun disableCloseGuard() {
        runCatching {
            Class.forName("dalvik.system.CloseGuard")
                .getMethod("setEnabled", Boolean::class.javaPrimitiveType)
                .invoke(null, false)
        }
    }

    /** Every class descriptor starts with "L", so this exempts them all. Runs before any reflection on hidden classes. */
    private fun liftHiddenApiChecks() {
        runCatching {
            val vmRuntimeClass = Class.forName("dalvik.system.VMRuntime")
            val vmRuntime = vmRuntimeClass.getMethod("getRuntime").invoke(null)
            vmRuntimeClass.getMethod("setHiddenApiExemptions", Array<String>::class.java).invoke(vmRuntime, arrayOf("L"))
        }.onFailure { Log.w(TAG, "hidden API checks still on", it) }
    }

    /**
     * The system Context, for AudioManager and AudioPolicy. Runs on the main looper thread after prepareMainLooper.
     * The hardware renderer is turned off first: this process never draws.
     */
    private fun systemContext(): Context? = runCatching {
        runCatching {
            val disable = Class.forName("android.view.ThreadedRenderer").methods.firstOrNull {
                it.name == "disable" && it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
            }
            disable?.invoke(null, true)
        }
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val activityThread = activityThreadClass.getMethod("systemMain").invoke(null)
        activityThreadClass.getMethod("getSystemContext").invoke(activityThread) as Context
    }.onFailure { Log.w(TAG, "no system context; game audio unavailable", it) }.getOrNull()
}

/**
 * Writes [Record]s to the app. Encoders on two threads share it, so every write holds the lock. The first write that
 * fails (the app went away) calls [onBroken] once; later writes are dropped.
 */
class StreamSink(
    stream: OutputStream,
    private val nowNs: () -> Long = System::nanoTime,
    private val onBroken: () -> Unit,
) : CaptureSink {
    private val out = DataOutputStream(BufferedOutputStream(stream, 1 shl 16))
    private val headerBuf = ByteArray(RecordCodec.HEADER_SIZE)
    private var broken = false
    private var lastFlush = 0L
    private var audioSamplesSinceFlushCheck = 0

    override fun format(track: Track, format: TrackFormat) = guarded { RecordCodec.write(out, Record.Format(track, format)); out.flush() }

    override fun sample(track: Track, key: Boolean, ptsUs: Long, bytes: ByteArray, length: Int) = guarded {
        RecordCodec.writeSample(out, track, key, ptsUs, bytes, length, headerBuf)
        // Batch socket writes to ~4 flushes/s instead of per frame; check every 3 audio chunks (~300 ms) so
        // audio on a still screen (no video frames) doesn't sit unflushed in the 64 KiB buffer.
        if (track == Track.VIDEO || ++audioSamplesSinceFlushCheck >= AUDIO_FLUSH_CHECK_SAMPLES) {
            audioSamplesSinceFlushCheck = 0
            val now = nowNs()
            if (now - lastFlush > FLUSH_NS) {
                out.flush()
                lastFlush = now
            }
        }
    }

    override fun fail(reason: CaptureFailure) = guarded { RecordCodec.write(out, Record.Failed(reason)); out.flush() }

    private companion object {
        const val FLUSH_NS = 250_000_000L
        const val AUDIO_FLUSH_CHECK_SAMPLES = 3
    }

    @Synchronized private fun guarded(block: () -> Unit) {
        if (broken) return
        try {
            block()
        } catch (t: Throwable) {
            broken = true
            onBroken()
        }
    }
}
