package fi.voima.thor.sound

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import fi.voima.thor.core.settings.VoimaSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Runs [BetterSpeakers] while its switch is on, on a thread that exists only then. */
object VoimaSpeakers {
    private const val SECOND_LOOK_MS = 2_000L

    private class Running(val thread: HandlerThread, val handler: Handler, val speakers: BetterSpeakers)

    private val scope = CoroutineScope(Dispatchers.IO)
    private var following: Job? = null
    private var followingApp: Context? = null
    @Volatile private var running: Running? = null

    private val _state = MutableStateFlow(SpeakersState.OFF)
    val state: StateFlow<SpeakersState> = _state.asStateFlow()

    /** Follows the setting from now on, so a restored backup and a reset count too. Safe to call repeatedly. */
    @Synchronized fun start(context: Context) {
        val app = context.applicationContext
        if (followingApp === app) return
        followingApp = app
        following?.cancel()
        following = scope.launch {
            VoimaSettings.get(app).state.map { it.onboardingDone && it.betterSpeakers }.distinctUntilChanged()
                .collect { on -> if (on) turnOn(app) else turnOff() }
        }
    }

    /**
     * The panel moved the sound to another output. Android doesn't tell apps about that, and after Automatic it moves the
     * sound a moment later, so this looks twice. Turning the effect off drops the second look with its thread.
     */
    fun outputPicked() {
        running?.let {
            it.handler.post(it.speakers::check)
            it.handler.postDelayed(it.speakers::check, SECOND_LOOK_MS)
        }
    }

    private fun turnOn(app: Context) {
        turnOff()
        val thread = HandlerThread("voima-speakers").apply { start() }
        val handler = Handler(thread.looper)
        val speakers = BetterSpeakers(AndroidSpeakerSound(app, handler), _state)
        handler.post(speakers::turnOn)
        running = Running(thread, handler, speakers)
    }

    private fun turnOff() {
        val old = running ?: return
        running = null
        old.handler.post { old.speakers.turnOff() }
        old.thread.quitSafely()
        // The next one starts only when this effect is gone.
        old.thread.join()
    }
}
