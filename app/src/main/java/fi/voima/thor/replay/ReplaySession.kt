package fi.voima.thor.replay

import fi.voima.thor.core.hangUp
import fi.voima.thor.ui.fmt1
import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import fi.voima.thor.core.root.RootClient
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.security.SecureRandom

/** One capture session lifecycle, abstracted so [Replay] startup/cancellation races can be tested on the host. */
internal interface SessionHandle {
    fun start(): ReplayProblem?
    fun stop()
}

/**
 * One run of the capture process feeding a [SegmentRing] owned by [Replay]. [start] launches the root process and
 * connects; a reader thread then moves every sample into the ring until [stop], or until the stream ends, which
 * reports [onEnd] with the reason. Stopping a session leaves [ring] intact so setting changes preserve buffered footage.
 */
class ReplaySession(
    private val app: Context,
    private val prefs: ReplayPrefs,
    val ring: SegmentRing,
    private val onEnd: (ReplayProblem) -> Unit,
) : SessionHandle {
    private val stateLock = Any()
    private var socket: LocalSocket? = null
    private var reader: Thread? = null
    @Volatile private var stopping = false

    /** Blocks for up to a few seconds. Null once samples can flow, or why the session could not start. */
    override fun start(): ReplayProblem? {
        if (stopping) return ReplayProblem.Stopped
        val budget = if (ring.inMemory) {
            SegmentRing.clipBytes(prefs.length.us, prefs.savedBitsPerSecond) + SPARE_BYTES
        } else {
            SegmentRing.diskBudgetBytes(prefs.length.us, prefs.bitsPerSecond) + SPARE_BYTES
        }
        val need = (budget - ring.bytesOnDisk).coerceAtLeast(SPARE_BYTES)
        if (StatFs(app.cacheDir.path).availableBytes < need) return ReplayProblem.NoSpace(budget)
        if (!RootClient.shared.available()) return ReplayProblem.NoRoot

        val name = "voima_replay_" + ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val q = prefs.quality
        val args = CaptureArgs(name, Process.myUid(), q.width, q.height, q.fps, q.bitRate, prefs.audio)
        val apk = RootClient.quote(app.applicationInfo.sourceDir)
        // Joining the small cores only once it runs is too late: the start itself makes a heavy game miss frames.
        val line = "echo $$ > /dev/cpuset/background/cgroup.procs; CLASSPATH=$apk /system/bin/app_process /system/bin ${CaptureMain::class.java.name} ${args.toArgs().joinToString(" ")} >/dev/null 2>&1 &\n"
        if (RootClient.shared.runScript(app.filesDir, "replay_capture.sh", line).isFailure) return ReplayProblem.NoRoot

        val s = connect(name) ?: return if (stopping) ReplayProblem.Stopped else ReplayProblem.Capture
        synchronized(stateLock) {
            if (stopping) {
                runCatching { s.close() }
                return ReplayProblem.Stopped
            }
            socket = s
            reader = Thread({ readLoop(s) }, "replay-reader").apply { start() }
        }
        return null
    }

    override fun stop() {
        val (s, r) = synchronized(stateLock) {
            stopping = true
            socket to reader
        }
        runCatching { s?.hangUp() }
        runCatching { r?.join(1_000) }
    }

    /** The capture process needs about a second to start its VM; keep trying for a few. */
    private fun connect(name: String): LocalSocket? {
        val deadline = SystemClock.elapsedRealtime() + CONNECT_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline && !stopping) {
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
        var lastSpaceCheck = SystemClock.elapsedRealtime()
        var samplesSinceCheck = 0
        val cachePath = app.cacheDir.path
        // In-memory rings do not write to disk while recording, so skip periodic StatFs polling.
        val statFs = if (ring.inMemory) null else StatFs(cachePath)
        try {
            val input = DataInputStream(BufferedInputStream(s.inputStream, 1 shl 16))
            val scratch = RecordCodec.SampleScratch()
            var failed = false
            while (!failed) {
                val more = RecordCodec.readInto(
                    input = input,
                    scratch = scratch,
                    onFormat = { track, format -> ring.setFormat(track, format) },
                    onSample = { track, ptsUs, key, data, size ->
                        ring.appendRaw(track, ptsUs, key, data, size)
                        recording = true
                    },
                    onFailed = {
                        // A failure after footage arrived is a stop mid-session, not a recorder that never started.
                        problem = if (recording) ReplayProblem.Stopped else ReplayProblem.Capture
                        failed = true
                    },
                )
                if (!more) break
                if (statFs != null && ++samplesSinceCheck >= SPACE_CHECK_SAMPLES) {
                    samplesSinceCheck = 0
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSpaceCheck > SPACE_CHECK_MS) {
                        lastSpaceCheck = now
                        statFs.restat(cachePath)
                        if (statFs.availableBytes < MIN_FREE_BYTES) {
                            problem = ReplayProblem.NoSpace(SegmentRing.diskBudgetBytes(prefs.length.us, prefs.bitsPerSecond) + SPARE_BYTES)
                            break
                        }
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
        const val SPACE_CHECK_SAMPLES = 256
        /** Free space left over after the buffer and a saved clip, so replay never fills the device. */
        const val SPARE_BYTES = 500L shl 20
        const val MIN_FREE_BYTES = 200L shl 20
    }
}

/** Why replay is not recording, and what fixes it. Messages are for the person holding the Thor. */
sealed interface ReplayProblem {
    val message: String

    data object NoRoot : ReplayProblem {
        override val message: String get() = str(R.string.replay_needs_the_thors_built_in_root_which)
    }

    data class NoSpace(val needBytes: Long) : ReplayProblem {
        override val message: String
            get() = str(R.string.replay_needs_x_gb_free, fmt1(needBytes / 1e9))
    }

    data object Capture : ReplayProblem {
        override val message: String get() = str(R.string.the_screen_recorder_didnt_start_turn_replay)
    }

    data object Stopped : ReplayProblem {
        override val message: String get() = str(R.string.replay_stopped_unexpectedly_turn_it_off_and)
    }
}
