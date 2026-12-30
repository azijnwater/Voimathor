package fi.voima.thor.sound

import fi.voima.thor.core.Thor
import fi.voima.thor.core.Feature
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.settings.Settings
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.root.WatchdogPolicy
import fi.voima.thor.panel.service.PanelRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Runs [EqualizerTakeover] while a preset is picked, on a thread that exists only then. */
object VoimaEqualizer {
    private const val TAG = "VoimaEqualizer"
    private const val LINES = 14

    private class Running(val thread: HandlerThread, val handler: Handler, val takeover: EqualizerTakeover) {
        @Volatile var next: List<Int> = FLAT
        val play = Runnable { takeover.play(next) }
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private var following: Job? = null
    private var followingApp: Context? = null
    private var running: Running? = null

    private val _state = MutableStateFlow(EqualizerState.OFF)
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    private val lines = ArrayDeque<String>()

    /** What it did last and what it read back, for the bug report. */
    fun report(): String = synchronized(lines) { lines.joinToString("\n") }.ifEmpty { "not used since Voimathor started" }

    private fun log(line: String) {
        Log.i(TAG, line)
        // A finger on a slider writes many times: only the last one stays.
        val write = line.startsWith("wrote")
        PanelEvents.record("Equalizer", line, merge = write)
        synchronized(lines) {
            if (write && lines.lastOrNull()?.startsWith("wrote") == true) lines.removeLast()
            if (lines.size == LINES) lines.removeFirst()
            lines.addLast(line)
        }
    }

    /** Follows the setting from now on, so a restored backup and a reset count too. Safe to call repeatedly. */
    @Synchronized fun start(context: Context) {
        if (!Thor.has(Feature.SOUND)) return
        val app = context.applicationContext
        if (followingApp === app) return
        followingApp = app
        following?.cancel()
        following = scope.launch {
            VoimaSettings.get(app).state.map { if (it.onboardingDone) it.equalizerCurve else null }.distinctUntilChanged()
                .collect { curve -> follow(app, curve) }
        }
    }

    /** Another go after [EqualizerState.FAILED]. */
    fun retry(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val curve = VoimaSettings.get(app).value.equalizerCurve ?: return@launch
            follow(app, null)
            follow(app, curve)
        }
    }

    /** Why it can't work here, known before anything is picked. */
    fun hindrance(context: Context): EqualizerState? = when {
        !hasEqualizer() -> EqualizerState.MISSING
        Conflict.SOUND.installed(context) -> EqualizerState.OTHER_APP
        else -> null
    }

    @Synchronized private fun follow(app: Context, curve: List<Int>?) {
        val now = running
        when {
            curve == null -> turnOff(app)
            now == null -> running = make(app).also { it.handler.post { it.takeover.turnOn(curve) } }
            else -> {
                // Only the newest place of a slider counts.
                now.next = curve
                now.handler.removeCallbacks(now.play)
                now.handler.post(now.play)
            }
        }
    }

    private fun turnOff(app: Context) {
        // A process that was killed can have left our levels in AYN's equalizer.
        val old = running ?: if (StoredEqualizer(app).theirs != null) make(app) else return
        running = null
        old.handler.post { old.takeover.turnOff() }
        old.thread.quitSafely()
        // The next one starts only when this one has given AYN's back.
        old.thread.join()
    }

    private fun make(app: Context): Running {
        val thread = HandlerThread("voima-equalizer").apply { start() }
        val handler = Handler(thread.looper)
        val sound = AndroidEqualizerSound(app, handler, marker = { ours -> mark(app, ours) }, logger = ::log)
        return Running(thread, handler, EqualizerTakeover(sound, StoredEqualizer(app), _state, found = { curve ->
            if (curve != FLAT) VoimaSettings.get(app).update { if (it.equalizerCustom == null) it.copy(equalizerCustom = curve) else it }
        }))
    }

    @Volatile private var marked: Boolean? = null

    /** The panel's helper reads it when Voimathor is uninstalled, and then starts AYN's app again, which puts its own levels back. */
    private fun mark(app: Context, ours: Boolean) {
        if (marked == ours) return
        val written = runCatching { PanelRuntime.get(app).bridge.setSystemProperty(WatchdogPolicy.EQUALIZER_PROP, if (ours) "1" else "0") }.getOrDefault(false)
        if (written) marked = ours else log("couldn't leave word for the panel's helper")
    }
}

/** The curve to play, or null while the equalizer is off. */
val Settings.equalizerCurve: List<Int>? get() = equalizer?.let { it.curve ?: equalizerCustom ?: FLAT }
