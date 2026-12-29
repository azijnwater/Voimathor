package fi.voima.thor.core.settings

import fi.voima.thor.display.ScreenColors
import fi.voima.thor.core.str
import androidx.annotation.StringRes
import fi.voima.thor.R
import android.content.Context
import android.content.SharedPreferences
import fi.voima.thor.sound.EqualizerPreset
import fi.voima.thor.sound.parseCurve
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Everything Voimathor itself persists, in one immutable value. */
data class Settings(
    // Setup
    val onboardingDone: Boolean = false,
    // Firmware storage wear mitigation (opt-in)
    val stopWifiDebugLog: Boolean = false,
    // Shows tuning and diagnostic rows; off hides them without changing any setting.
    val advancedSettings: Boolean = false,
    // The app's own screens and its windows over games (notices, quick menu); the bottom-screen panel has its themes.
    val appTheme: AppTheme = AppTheme.SYSTEM,
    // What is printed or stuck on the player's buttons; what they do is the Thor's own setting.
    val buttonLook: ButtonLook = ButtonLook.NINTENDO,
    // Buttons and the stick in the app, and setup's music and sounds.
    val sounds: Boolean = true,
    // Android's own effect on what the built-in speakers play, see sound/VoimaSpeakers.kt.
    val betterSpeakers: Boolean = false,
    // How strong the screens' colors are in percent, see display/ScreenColors.kt.
    val saturation: Int = 100,
    // What the Thor's own equalizer plays, see sound/VoimaEqualizer.kt. Null is off.
    val equalizer: EqualizerPreset? = null,
    // The player's own curve. Null until there is one.
    val equalizerCustom: List<Int>? = null,
    // The most points in 45 seconds of archery under Test gyro.
    val archeryRecord: Int = 0,
    // Performance: owned by power (its own store, voima_power), see power/facade/VoimaPower.kt.
    // Sleep: owned by sleep (its own store, voima_sleep), see sleep/VoimaSleep.kt.
    // Bottom screen: owned by the panel (its own store, voima_panel_prefs), see panel/controls/PanelPrefs.kt.
)

/** Light, dark, or the system's night mode. */
enum class AppTheme(@StringRes private val labelRes: Int) {
    SYSTEM(R.string.follow_system),
    LIGHT(R.string.light),
    DARK(R.string.dark);

    val label: String get() = str(labelRes)


    fun dark(systemDark: Boolean): Boolean = this == DARK || this == SYSTEM && systemDark

    companion object {
        fun parse(name: String?): AppTheme = entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}

/** What the four face buttons have on them. The Thor's own print is Nintendo's. [print]: bottom, right, left, top. */
enum class ButtonLook(val label: String, val print: String) {
    NINTENDO("Nintendo", "BAYX"),
    XBOX("Xbox", "ABXY"),
    PLAYSTATION("PlayStation", "✕○□△");

    companion object {
        fun parse(name: String?): ButtonLook = entries.firstOrNull { it.name == name } ?: NINTENDO
    }
}

/**
 * The single settings store. Backed by one SharedPreferences file so services read it synchronously,
 * exposed as a [StateFlow] so UI and services react to the same value.
 */
class VoimaSettings private constructor(private val prefs: SharedPreferences) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Settings> = _state.asStateFlow()
    val value: Settings get() = _state.value

    @Synchronized
    fun update(transform: (Settings) -> Settings) {
        val next = transform(_state.value)
        if (next == _state.value) return
        write(next)
        _state.value = next
    }

    /** Clears persisted settings and emits clean defaults immediately. */
    @Synchronized
    fun reset() {
        prefs.edit().clear().commit()
        _state.value = Settings()
    }

    private fun read(): Settings {
        val d = Settings()
        return Settings(
            onboardingDone = prefs.getBoolean("onboardingDone", d.onboardingDone),
            stopWifiDebugLog = prefs.getBoolean("stopWifiDebugLog", d.stopWifiDebugLog),
            advancedSettings = prefs.getBoolean("advancedSettings", d.advancedSettings),
            appTheme = AppTheme.parse(prefs.getString("appTheme", null)),
            buttonLook = ButtonLook.parse(prefs.getString("buttonLook", null)),
            sounds = prefs.getBoolean("sounds", d.sounds),
            betterSpeakers = prefs.getBoolean("betterSpeakers", d.betterSpeakers),
            saturation = prefs.getInt("saturation", d.saturation).coerceIn(ScreenColors.LEAST, ScreenColors.FULL),
            equalizer = EqualizerPreset.parse(prefs.getString("equalizer", null)),
            equalizerCustom = parseCurve(prefs.getString("equalizerCustom", null)),
            archeryRecord = prefs.getInt("archeryRecord", d.archeryRecord),
        )
    }

    private fun write(s: Settings) {
        prefs.edit()
            .putBoolean("onboardingDone", s.onboardingDone)
            .putBoolean("stopWifiDebugLog", s.stopWifiDebugLog)
            .putBoolean("advancedSettings", s.advancedSettings)
            .putString("appTheme", s.appTheme.name)
            .putString("buttonLook", s.buttonLook.name)
            .putBoolean("sounds", s.sounds)
            .putBoolean("betterSpeakers", s.betterSpeakers)
            .putInt("saturation", s.saturation)
            .putString("equalizer", s.equalizer?.name)
            .putString("equalizerCustom", s.equalizerCustom?.joinToString(","))
            .putInt("archeryRecord", s.archeryRecord)
            .apply()
    }

    companion object {
        const val FILE = "voima"
        @Volatile private var instance: VoimaSettings? = null
        @Volatile private var instanceApp: Context? = null

        fun get(context: Context): VoimaSettings {
            val app = context.applicationContext
            instance?.takeIf { instanceApp === app }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { instanceApp === app } ?: VoimaSettings(
                    app.getSharedPreferences(FILE, Context.MODE_PRIVATE),
                ).also {
                    instance = it
                    instanceApp = app
                }
            }
        }

        /** Test seam. */
        fun resetForTest() {
            instance = null
            instanceApp = null
        }
    }
}
