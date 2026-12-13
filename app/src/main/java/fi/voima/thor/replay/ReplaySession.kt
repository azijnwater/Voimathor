package fi.voima.thor.replay

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.os.StatFs
import android.util.Log
import fi.voima.thor.core.root.RootClient
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.security.SecureRandom

/**
 * One run of the capture process feeding one [SegmentRing]. [start] launches the root process and connects; a reader
 * thread then moves every sample into the ring until [stop], or until the stream ends, which reports [onEnd] with the
 * reason. Each session gets a fresh buffer: a new run never splices onto old footage.
 */
class ReplaySession(
    private val app: Context,
    private val prefs: ReplayPrefs,
    private val onEnd: (ReplayProblem) -> Unit,
) {
    private val dir = File(app.cacheDir, "replay")
    val ring = SegmentRing(dir, prefs.length.us)
    private var socket: LocalSocket? = null
    private var reader: Thread? = null
    @Volatile private var stopping = false

    /** Blocks for up to a few seconds. Null once samples can flow, or why the session could not start. */
    fun start(): ReplayProblem? {
        val need = SegmentRing.diskBudgetBytes(prefs.length.us, prefs.bitsPerSecond) + SPARE_BYTES
        if (StatFs(app.cacheDir.path).availableBytes < need) return ReplayProblem.NoSpace(need)
        if (!RootClient.shared.available()) return ReplayProblem.NoRoot

        val name = "voima_replay_" + ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val q = prefs.quality
        val args = CaptureArgs(name, Process.myUid(), q.width, q.height, q.fps, q.bitRate, prefs.audio)
        val apk = RootClient.quote(app.applicationInfo.sourceDir)
        val line = "CLASSPATH=$apk /system/bin/app_process /system/bin ${CaptureMain::class.java.name} ${args.toArgs().joinToString(" ")} >/dev/null 2>&1 &\n"
        if (RootClient.shared.runScript(app.filesDir, "replay_capture.sh", line).isFailure) return ReplayProblem.NoRoot

        val s = connect(name) ?: return ReplayProblem.Capture
        socket = s
        reader = Thread({ readLoop(s) }, "replay-reader").apply { start() }
        return null
    }

    fun stop() {
        stopping = true
        runCatching { socket?.close() }
        runCatching { reader?.join(1_000) }
        ring.close()
    }

    /** The capture process needs about a second to start its VM; keep trying for a few. */
    private fun connect(name: String): LocalSocket? {
        val deadline = System.currentTimeMillis() + CONNECT_WAIT_MS
        while (System.currentTimeMillis() < deadline && !stopping) {
            val s = LocalSocket()
            try {
                s.connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
                return s
            } catch (_: Exception) {
                runCatching { s.close() }
                Thread.sleep(100)
            }
        }
        return null
    }

    private fun readLoop(s: LocalSocket) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var problem: ReplayProblem = ReplayProblem.Stopped
        var recording = false
        var lastSpaceCheck = System.currentTimeMillis()
        try {
            val input = DataInputStream(BufferedInputStream(s.inputStream, 1 shl 16))
            while (true) {
                when (val r = RecordCodec.read(input) ?: break) {
                    is Record.Format -> ring.setFormat(r.track, r.format)
                    is Record.Sample -> { ring.append(r); recording = true }
                    // A failure after footage arrived is a stop mid-session, not a recorder that never started.
                    is Record.Failed -> { problem = if (recording) ReplayProblem.Stopped else ReplayProblem.Capture; break }
                }
                val now = System.currentTimeMillis()
                if (now - lastSpaceCheck > SPACE_CHECK_MS) {
                    lastSpaceCheck = now
                    if (StatFs(app.cacheDir.path).availableBytes < MIN_FREE_BYTES) {
                        problem = ReplayProblem.NoSpace(SegmentRing.diskBudgetBytes(prefs.length.us, prefs.bitsPerSecond) + SPARE_BYTES)
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            if (!stopping) Log.w(TAG, "capture stream broke", t)
        }
        runCatching { s.close() }
        if (!stopping) onEnd(problem)
    }

    private companion object {
        const val TAG = "VoimaReplay"
        const val CONNECT_WAIT_MS = 6_000L
        const val SPACE_CHECK_MS = 10_000L
        /** Free space left over after the buffer and a saved clip, so replay never fills the device. */
        const val SPARE_BYTES = 500L shl 20
        const val MIN_FREE_BYTES = 200L shl 20
    }
}

/** Why replay is not recording, and what fixes it. Messages are for the person holding the Thor. */
sealed interface ReplayProblem {
    val message: String

    data object NoRoot : ReplayProblem {
        override val message = "Replay needs root access. Open Voimathor, go to Setup and allow Root access."
    }

    data class NoSpace(val needBytes: Long) : ReplayProblem {
        override val message: String
            get() = "Replay needs %.1f GB free. Free up space, or pick a shorter length or lower quality.".format(needBytes / 1e9)
    }

    data object Capture : ReplayProblem {
        override val message = "The screen recorder didn't start. Turn replay off and on; if it keeps failing, restart the Thor."
    }

    data object Stopped : ReplayProblem {
        override val message = "Replay stopped unexpectedly. Turn it off and on to start it again."
    }
}
