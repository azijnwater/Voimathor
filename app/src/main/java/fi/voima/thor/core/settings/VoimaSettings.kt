package fi.voima.thor.core.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Everything Voimathor itself persists, in one immutable value. */
data class Settings(
    // Setup
    val onboardingDone: Boolean = false,
    // Performance: owned by power (its own store, voima_power), see power/facade/VoimaPower.kt.
    // Sleep: owned by sleep (its own store, voima_sleep), see sleep/VoimaSleep.kt.
    // Bottom screen: owned by the panel (its own store, voima_panel_prefs), see panel/controls/PanelPrefs.kt.
)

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

    private fun read(): Settings {
        val d = Settings()
        return Settings(
            onboardingDone = prefs.getBoolean("onboardingDone", d.onboardingDone),
        )
    }

    private fun write(s: Settings) {
        prefs.edit()
            .putBoolean("onboardingDone", s.onboardingDone)
            .apply()
    }

    companion object {
        const val FILE = "voima"
        @Volatile private var instance: VoimaSettings? = null

        fun get(context: Context): VoimaSettings = instance ?: synchronized(this) {
            instance ?: VoimaSettings(
                context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE),
            ).also { instance = it }
        }

        /** Test seam. */
        fun resetForTest() { instance = null }
    }
}
