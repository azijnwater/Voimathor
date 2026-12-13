package fi.voima.thor.replay

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where replay is. [Failed] stays until replay is turned off, on again, or pressed. */
sealed interface ReplayState {
    data object Off : ReplayState
    data object Starting : ReplayState
    /** On, but the top screen is off: nothing is recorded and the buffer is gone. */
    data object Paused : ReplayState
    data object Recording : ReplayState
    data class Failed(val problem: ReplayProblem) : ReplayState
}

data class ReplayStatus(val state: ReplayState = ReplayState.Off, val saving: Boolean = false)

/**
 * Instant replay. While [ReplayPrefs.enabled] is on and the top screen is on, a [ReplaySession] keeps the last
 * [ReplayPrefs.length] of the top screen on disk; [save] writes the end of it to the gallery.
 *
 * The UI and the panel only call [setEnabled], [press] and [save], and show [status] and [messages]; they hold no
 * replay state of their own. Every start and stop goes through one serial [reconcile], so taps, settings changes and
 * screen changes in any order end in the state the settings and the screen ask for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Replay private constructor(private val app: Context) {
    val settings = ReplaySettings.get(app)
    private val _status = MutableStateFlow(ReplayStatus())
    val status: StateFlow<ReplayStatus> = _status.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** One-line feedback for whoever shows it (the panel toasts it): saved, failed and how to fix it. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val control = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val saver = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var session: ReplaySession? = null
    private var sessionPrefs: ReplayPrefs? = null
    @Volatile private var topScreenOn = true
    @Volatile private var started = false

    /** Starts following the settings and the top screen. Called once the app's services run; safe to call again. */
    fun start() {
        if (started) return
        started = true
        val dm = app.getSystemService(DisplayManager::class.java)
        topScreenOn = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state.isOn()
        dm.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(id: Int) {
                if (id != Display.DEFAULT_DISPLAY) return
                val on = dm.getDisplay(id)?.state.isOn()
                if (on != topScreenOn) {
                    topScreenOn = on
                    reconcile()
                }
            }
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
        }, Handler(Looper.getMainLooper()))
        control.launch { settings.state.collect { reconcile() } }
    }

    fun setEnabled(on: Boolean) = settings.update { it.copy(enabled = on) }

    /** The panel tile's press: turns replay on when off, retries after a failure, saves while recording. */
    fun press() {
        val s = _status.value
        when (s.state) {
            ReplayState.Off -> setEnabled(true)
            is ReplayState.Failed -> retry()
            ReplayState.Recording -> save(settings.value.length)
            ReplayState.Starting -> say("Replay is starting; try again in a moment.")
            ReplayState.Paused -> say("Replay is paused while the top screen is off.")
        }
    }

    /** Writes the last [length] (or all of the buffer, if less) to Movies/Voimathor. */
    fun save(length: ClipLength) {
        if (_status.value.saving) return say("Still saving the last clip.")
        val ring = session?.ring ?: return say("Replay is off. Press it to turn it on.")
        val plan = ring.plan(length.us) ?: return say("Replay just started; nothing to save yet.")
        _status.update { it.copy(saving = true) }
        saver.launch {
            try {
                ClipWriter.save(app, plan)
                say(savedMessage(plan.durationUs, length))
            } catch (t: Throwable) {
                Log.w(TAG, "save failed", t)
                say("Couldn't save the clip. Free up some space and try again.")
            } finally {
                ring.release(plan)
                _status.update { it.copy(saving = false) }
            }
        }
    }

    /** For the debug driver: how much is buffered and what it takes on disk. */
    internal fun bufferSummary(): String = session?.ring?.let { "buffered=${it.bufferedUs / 1_000_000}s disk=${it.bytesOnDisk / 1_000_000}MB" } ?: "no buffer"

    private fun retry() {
        control.launch {
            stopSession()
            setState(ReplayState.Off)
            reconcile()
        }
    }

    private fun reconcile() {
        control.launch {
            val prefs = settings.value
            when {
                !prefs.enabled -> { stopSession(); setState(ReplayState.Off) }
                !topScreenOn -> { stopSession(); setState(ReplayState.Paused) }
                // Running with these settings, or failed with them: a failure waits for a press or a change.
                sessionPrefs == prefs && (session != null || _status.value.state is ReplayState.Failed) -> Unit
                else -> startSession(prefs)
            }
        }
    }

    private fun startSession(prefs: ReplayPrefs) {
        stopSession()
        sessionPrefs = prefs
        setState(ReplayState.Starting)
        lateinit var s: ReplaySession
        s = ReplaySession(app, prefs) { problem ->
            control.launch {
                if (session !== s) return@launch
                stopSession()
                fail(problem)
            }
        }
        val problem = s.start()
        if (problem != null) {
            s.stop()
            fail(problem)
            return
        }
        session = s
        setState(ReplayState.Recording)
    }

    private fun stopSession() {
        session?.stop()
        session = null
    }

    private fun fail(problem: ReplayProblem) {
        setState(ReplayState.Failed(problem))
        say(problem.message)
    }

    private fun setState(state: ReplayState) = _status.update { it.copy(state = state) }

    private fun say(message: String) {
        _messages.tryEmit(message)
    }

    private fun Int?.isOn() = this == Display.STATE_ON || this == Display.STATE_VR

    companion object {
        private const val TAG = "VoimaReplay"
        @Volatile private var instance: Replay? = null

        fun get(context: Context): Replay = instance ?: synchronized(this) {
            instance ?: Replay(context.applicationContext).also { instance = it }
        }

        /** "Saved last 1 min" when the clip covers what was asked; otherwise how much there was, e.g. "Saved last 42 s". */
        fun savedMessage(durationUs: Long, asked: ClipLength): String {
            if (durationUs >= asked.us) return "Saved last ${asked.label}"
            val s = ((durationUs + 500_000) / 1_000_000).coerceAtLeast(1)
            return if (s < 60) "Saved last $s s" else "Saved last ${s / 60} min ${s % 60} s"
        }
    }
}
