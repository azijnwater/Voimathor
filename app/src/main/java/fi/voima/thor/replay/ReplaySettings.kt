package fi.voima.thor.replay

import fi.voima.thor.core.str
import androidx.annotation.StringRes
import fi.voima.thor.R
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ClipLength(val seconds: Int) {
    S30(30),
    M1(60),
    M5(300);

    val label: String get() = fi.voima.thor.ui.seconds(seconds.toLong())
    val us: Long get() = seconds * 1_000_000L
}

/** Encoder presets. Lower ones cost less SurfaceFlinger composition, encoder time and disk. */
enum class ReplayQuality(val label: String, val width: Int, val height: Int, val fps: Int, val bitRate: Int) {
    P1080_60("1080p60", 1920, 1080, 60, 12_000_000),
    P720_60("720p60", 1280, 720, 60, 7_000_000),
    P720_30("720p30", 1280, 720, 30, 4_000_000),
}

enum class ReplayAudio(@StringRes private val labelRes: Int) {
    OFF(R.string.off),
    GAME(R.string.game),
    GAME_AND_MIC(R.string.game_mic);

    val label: String get() = str(labelRes)
}

enum class ReplayMode(@StringRes private val labelRes: Int) {
    ALWAYS(R.string.always),
    GAMES_ONLY(R.string.games_only);

    val label: String get() = str(labelRes)
}

data class ReplayPrefs(
    /** Keep recording the top screen while it is on. */
    val enabled: Boolean = false,
    /** Whether to record whenever the top screen is on, or only while a game is in front. */
    val mode: ReplayMode = ReplayMode.ALWAYS,
    val length: ClipLength = ClipLength.M1,
    val quality: ReplayQuality = ReplayQuality.P720_60,
    val audio: ReplayAudio = ReplayAudio.GAME,
    /** The folder picked for clips (a document tree URI), or null for [CaptureKind.CLIP]'s default. */
    val clipTree: String? = null,
    /** The folder picked for screenshots (a document tree URI), or null for [CaptureKind.SHOT]'s default. */
    val shotTree: String? = null,
    val shortcuts: List<ControllerShortcut> = emptyList(),
    /** A short soft vibration when a controller shortcut fires, so a held combo is felt to have taken. */
    val shortcutVibration: Boolean = true,
) {
    /** Stream bits per second the live ring buffer holds: video plus uncompressed 48 kHz 16-bit stereo PCM audio. */
    val bitsPerSecond: Long get() = quality.bitRate + if (audio == ReplayAudio.OFF) 0L else RAW_AUDIO_BIT_RATE.toLong()

    /** Stream bits per second of a saved MP4 clip: video plus AAC-LC audio. */
    val savedBitsPerSecond: Long get() = quality.bitRate + if (audio == ReplayAudio.OFF) 0L else AUDIO_BIT_RATE.toLong()

    /** True when [other] uses the same capture process parameters (only clip length differs). */
    fun sameCaptureAs(other: ReplayPrefs): Boolean = quality == other.quality && audio == other.audio

    companion object {
        const val AUDIO_BIT_RATE = 128_000
        /** 48 kHz * 2 channels * 16 bits/sample = 1,536,000 bps for raw PCM buffered before deferred AAC encoding. */
        const val RAW_AUDIO_BIT_RATE = 48_000 * 2 * 16
    }
}

/** Replay's own store (one SharedPreferences file), so nothing outside replay/ owns its settings. */
class ReplaySettings private constructor(private val prefs: SharedPreferences) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<ReplayPrefs> = _state.asStateFlow()
    val value: ReplayPrefs get() = _state.value

    @Synchronized fun update(transform: (ReplayPrefs) -> ReplayPrefs) {
        val next = transform(_state.value)
        if (next == _state.value) return
        val edit = prefs.edit()
            .putBoolean("enabled", next.enabled)
            .putString("mode", next.mode.name)
            .putString("length", next.length.name)
            .putString("quality", next.quality.name)
            .putString("audio", next.audio.name)
            .putString("clipTree", next.clipTree)
            .putString("shotTree", next.shotTree)
            .putString(KEY_SHORTCUTS, CaptureShortcuts.encode(next.shortcuts))
            .putBoolean("shortcutVibration", next.shortcutVibration)
        // The first version's keys: read into the list until the first write.
        OLD_KEYS.forEach(edit::remove)
        edit.apply()
        _state.value = next
    }

    /** Clears persisted replay settings and emits defaults immediately. */
    @Synchronized fun reset() {
        prefs.edit().clear().commit()
        _state.value = ReplayPrefs()
    }

    private fun read(): ReplayPrefs {
        val d = ReplayPrefs()
        return ReplayPrefs(
            enabled = prefs.getBoolean("enabled", d.enabled),
            mode = enumOr(prefs.getString("mode", null), d.mode),
            length = enumOr(prefs.getString("length", null), d.length),
            quality = enumOr(prefs.getString("quality", null), d.quality),
            audio = enumOr(prefs.getString("audio", null), d.audio),
            clipTree = prefs.getString("clipTree", null),
            shotTree = prefs.getString("shotTree", null),
            shortcuts = if (prefs.contains(KEY_SHORTCUTS)) {
                CaptureShortcuts.decode(prefs.getString(KEY_SHORTCUTS, null))
            } else {
                CaptureShortcuts.fromOldHolds(prefs.getInt("replayHold", 0), prefs.getInt("shotHold", 0))
            },
            shortcutVibration = prefs.getBoolean("shortcutVibration", d.shortcutVibration),
        )
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: fallback

    companion object {
        private const val KEY_SHORTCUTS = "shortcuts"
        private val OLD_KEYS = listOf("replayHold", "shotHold", "clipFolder", "shotFolder")

        @Volatile private var instance: ReplaySettings? = null
        @Volatile private var instanceApp: Context? = null

        fun get(context: Context): ReplaySettings {
            val app = context.applicationContext
            instance?.takeIf { instanceApp === app }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { instanceApp === app } ?: ReplaySettings(
                    app.getSharedPreferences("voima_replay", Context.MODE_PRIVATE),
                ).also {
                    instance = it
                    instanceApp = app
                }
            }
        }

        /** Test seam: the next [get] reads the store again. */
        fun resetForTest() {
            instance = null
            instanceApp = null
        }
    }
}
