package fi.voima.thor.panel.service

import fi.voima.thor.panel.root.ScreenRecordQueryResult
import fi.voima.thor.panel.root.ScreenRecordState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Serializes manual screen-recording start and stop transitions across the worker queue and main thread.
 *
 * - Tracks pending starts so an `ACTION_SCREEN_OFF` or shutdown event arriving before the worker
 *   replies (or before main publishes the active state) cancels the pending start or stops the
 *   newly started recording instead of leaving it active while the screen is off.
 * - Verifies stop results before clearing recording state, keeping the retry action and polling
 *   alive when a live worker fails to confirm stop, and clearing state with a notice if the worker died.
 */
internal class ScreenRecordCoordinator(
    private val enqueueWorker: (() -> Unit) -> Unit,
    private val postMain: (() -> Unit) -> Unit,
    private val startOnWorker: (targetMode: Int) -> Pair<Boolean, ScreenRecordState>?,
    private val stopOnWorker: (reason: String) -> ScreenRecordQueryResult,
    private val currentOutputPath: () -> String?,
    private val scanOutputFile: (String) -> Unit,
    private val onCancelPoll: () -> Unit,
    private val onResumePoll: () -> Unit = {},
    private val onStarted: (ScreenRecordState) -> Unit,
    private val onStartFailed: (ScreenRecordState?) -> Unit,
    /** With the worker's reason: a recording that ended by itself can be stopped before the poll notices. */
    private val onStopped: (reason: String?) -> Unit,
    private val onStopFailed: () -> Unit = {},
    private val onWorkerLost: () -> Unit = {},
    private val onStartingChanged: (Boolean) -> Unit = {},
) {
    private val generation = AtomicLong(0L)
    private val activeOrPending = AtomicBoolean(false)

    // Accessed only on the single-threaded worker queue.
    private var workerRecording = false

    /** Reserves a start before any hide delay; returns the generation token, or null if already active/pending. */
    fun reserveStart(): Long? {
        if (!activeOrPending.compareAndSet(false, true)) return null
        val gen = generation.incrementAndGet()
        onStartingChanged(true)
        return gen
    }

    /** Executes a previously reserved start; no-ops if cancelled (e.g. screen-off) during the hide delay. */
    fun startReserved(gen: Long, targetMode: Int) {
        if (generation.get() != gen) return
        enqueueStart(gen, targetMode)
    }

    fun start(targetMode: Int) {
        val gen = generation.incrementAndGet()
        activeOrPending.set(true)
        onStartingChanged(true)
        enqueueStart(gen, targetMode)
    }

    private fun enqueueStart(gen: Long, targetMode: Int) {
        enqueueWorker {
            if (generation.get() != gen) {
                return@enqueueWorker
            }
            val started = startOnWorker(targetMode)
            if (started != null && started.first) {
                workerRecording = true
                val state = started.second
                if (generation.get() != gen) {
                    // Cancelled while startOnWorker was in flight; the queued stop will stop the worker.
                    return@enqueueWorker
                }
                postMain {
                    if (generation.get() != gen) return@postMain
                    onStartingChanged(false)
                    onStarted(state)
                }
            } else {
                workerRecording = false
                if (generation.get() == gen) {
                    activeOrPending.set(false)
                }
                if (generation.get() != gen) {
                    return@enqueueWorker
                }
                postMain {
                    onStartingChanged(false)
                }
                onStartFailed(started?.second)
            }
        }
    }

    fun stop(reason: String) {
        generation.incrementAndGet()
        onCancelPoll()
        enqueueWorker {
            handleStopResult(stopOnWorker(reason))
        }
    }

    /** Stops an active or in-flight recording on screen-off, shutdown, or reboot. */
    fun stopIfActiveOrPending(reason: String) {
        if (!activeOrPending.get()) return
        generation.incrementAndGet()
        onCancelPoll()
        postMain { onStartingChanged(false) }
        enqueueWorker {
            if (!workerRecording) {
                activeOrPending.set(false)
                return@enqueueWorker
            }
            handleStopResult(stopOnWorker(reason))
        }
    }

    private fun handleStopResult(result: ScreenRecordQueryResult) {
        when (result) {
            is ScreenRecordQueryResult.Ok -> {
                if (!result.state.recording) {
                    workerRecording = false
                    activeOrPending.set(false)
                    val completedPath = result.state.outputPath ?: currentOutputPath()
                    if (!completedPath.isNullOrBlank()) {
                        scanOutputFile(completedPath)
                    }
                    postMain { onStopped(result.state.lastStopReason) }
                } else {
                    // Worker reports recording is still running; keep Stop action and polling active.
                    workerRecording = true
                    activeOrPending.set(true)
                    postMain {
                        onStopFailed()
                        onResumePoll()
                    }
                }
            }
            ScreenRecordQueryResult.WorkerDead -> {
                workerRecording = false
                activeOrPending.set(false)
                val completedPath = currentOutputPath()
                if (!completedPath.isNullOrBlank()) {
                    scanOutputFile(completedPath)
                }
                postMain {
                    onStopped(null)
                    onWorkerLost()
                }
            }
            ScreenRecordQueryResult.TransactFailed -> {
                // Worker binder is still alive but stop transaction failed: keep badge & retry available.
                activeOrPending.set(true)
                postMain {
                    onStopFailed()
                    onResumePoll()
                }
            }
        }
    }

    /** Called when polling observes that the worker stopped recording on its own (e.g. low storage or worker exit). */
    fun onExternalStop() {
        val gen = generation.get()
        activeOrPending.set(false)
        enqueueWorker {
            if (generation.get() == gen) {
                workerRecording = false
            }
        }
    }
}
