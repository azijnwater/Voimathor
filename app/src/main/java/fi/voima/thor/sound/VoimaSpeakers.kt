package fi.voima.thor.sound

import fi.voima.thor.core.Thor
import fi.voima.thor.core.Feature
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import fi.voima.thor.core.settings.VoimaSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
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
        if (!Thor.has(Feature.SOUND)) return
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
        picked.tryEmit(Unit)
        running?.let {
            it.handler.post(it.speakers::check)
            it.handler.postDelayed(it.speakers::check, SECOND_LOOK_MS)
        }
    }

    /** Called when Voimathor starts or stops its own internal-audio loopback (Instant Replay or screen recorder). */
    internal fun setOwnAudioCapture(source: OwnAudioCapture, capturing: Boolean) {
        if (!OwnAudioCaptures.set(source, capturing)) return
        picked.tryEmit(Unit)
        running?.let { it.handler.post(it.speakers::check) }
    }

    private val picked = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Whether media plays on the Thor's own speakers and nowhere else, also with the switch off. Follows it while collected. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun onSpeakers(context: Context): Flow<Boolean> {
        val audio = context.applicationContext.getSystemService(AudioManager::class.java)
        val devices = callbackFlow {
            val main = Handler(Looper.getMainLooper())
            val deviceCallback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { trySend(Unit) }
                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { trySend(Unit) }
            }
            val recordingCallback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) { trySend(Unit) }
            }
            audio.registerAudioDeviceCallback(deviceCallback, main)
            audio.registerAudioRecordingCallback(recordingCallback, main)
            send(Unit)
            awaitClose {
                audio.unregisterAudioDeviceCallback(deviceCallback)
                audio.unregisterAudioRecordingCallback(recordingCallback)
            }
        }
        return merge(devices, picked).transformLatest {
            emit(mediaOnSpeakers(audio))
            delay(SECOND_LOOK_MS)
            emit(mediaOnSpeakers(audio))
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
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
