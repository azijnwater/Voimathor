package fi.voima.thor.replay

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ClipLength(val seconds: Int, val label: String) {
    S30(30, "30 s"),
    M1(60, "1 min"),
    M5(300, "5 min");

    val us: Long get() = seconds * 1_000_000L
}

/** Encoder presets. Lower ones cost less SurfaceFlinger composition, encoder time and disk. */
enum class ReplayQuality(val label: String, val width: Int, val height: Int, val fps: Int, val bitRate: Int) {
    P1080_60("1080p60", 1920, 1080, 60, 12_000_000),
    P720_60("720p60", 1280, 720, 60, 7_000_000),
    P720_30("720p30", 1280, 720, 30, 4_000_000),
}

enum class ReplayAudio(val label: String) {
    OFF("Off"),
    GAME("Game"),
    GAME_AND_MIC("Game + mic"),
}

data class ReplayPrefs(
    /** Keep recording the top screen while it is on. */
    val enabled: Boolean = false,
    val length: ClipLength = ClipLength.M1,
    val quality: ReplayQuality = ReplayQuality.P720_60,
    val audio: ReplayAudio = ReplayAudio.GAME,
) {
    /** Stream bits per second the buffer holds, video plus audio. */
    val bitsPerSecond: Long get() = quality.bitRate + if (audio == ReplayAudio.OFF) 0L else AUDIO_BIT_RATE.toLong()

    companion object {
        const val AUDIO_BIT_RATE = 128_000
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
        prefs.edit()
            .putBoolean("enabled", next.enabled)
            .putString("length", next.length.name)
            .putString("quality", next.quality.name)
            .putString("audio", next.audio.name)
            .apply()
        _state.value = next
    }

    private fun read(): ReplayPrefs {
        val d = ReplayPrefs()
        return ReplayPrefs(
            enabled = prefs.getBoolean("enabled", d.enabled),
            length = enumOr(prefs.getString("length", null), d.length),
            quality = enumOr(prefs.getString("quality", null), d.quality),
            audio = enumOr(prefs.getString("audio", null), d.audio),
        )
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: fallback

    companion object {
        @Volatile private var instance: ReplaySettings? = null

        fun get(context: Context): ReplaySettings = instance ?: synchronized(this) {
            instance ?: ReplaySettings(context.applicationContext.getSharedPreferences("voima_replay", Context.MODE_PRIVATE))
                .also { instance = it }
        }

        /** Test seam: the next [get] reads the store again. */
        fun resetForTest() { instance = null }
    }
}
