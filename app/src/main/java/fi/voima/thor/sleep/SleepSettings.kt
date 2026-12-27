package fi.voima.thor.sleep

import android.content.Context
import android.content.SharedPreferences
import java.io.Serializable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Every setting on the Sleep page. Build one through [normalized] so values stay inside their allowed sets. The defaults
 * leave all but location as it is, so settings or a backup without a field turn nothing else off; a new player starts from
 * [SUGGESTED].
 */
data class SleepSettings(
    val enabled: Boolean = false,
    val wifiOff: Boolean = false,
    val bluetoothOff: Boolean = false,
    val batterySaverOn: Boolean = false,
    val locationOff: Boolean = true,
    val deepDoze: Boolean = false,
    val pauseGame: Boolean = false,
    /** Packages paused while asleep, besides the game in front. */
    val pausedApps: Set<String> = emptySet(),
    /** Turn the Thor off at this battery percentage while asleep. 0 is never. */
    val powerOffAt: Int = 0,
    val delayMs: Long = 0,
    val batteryCondition: Boolean = false,
    val batteryBelow: Int = 30,
    val notChargingOnly: Boolean = false,
    val timeCondition: Boolean = false,
    val fromMinute: Int = 23 * 60,
    val untilMinute: Int = 7 * 60,
    val lidStayAsleep: Boolean = false,
    val lidCharge: Boolean = false,
    val syncthing: Boolean = false,
    val syncthingPackage: String? = null,
    val basicSync: Boolean = false,
    val syncAroundSleep: Boolean = false,
    val tailscale: Boolean = false,
    val keyMapper: Boolean = false,
) : Serializable {
    /** Without Wi-Fi, a VPN left up still counts as internet to Android and keeps jobs running that would stop. */
    val pausesTailscale: Boolean get() = tailscale || wifiOff

    fun normalized(): SleepSettings = copy(
        powerOffAt = powerOffAt.takeIf { it in POWER_OFF_AT } ?: 0,
        delayMs = delayMs.takeIf { it in DELAYS_MS } ?: 0,
        batteryBelow = (Math.round(batteryBelow / 5.0).toInt() * 5).coerceIn(5, 95),
        fromMinute = minuteOfDay(fromMinute),
        untilMinute = minuteOfDay(untilMinute),
        syncAroundSleep = syncAroundSleep && basicSync,
    )

    companion object {
        /** What sleep does for a player who turns it on without picking anything. Setup offers the same. */
        val SUGGESTED = SleepSettings(wifiOff = true, bluetoothOff = true, batterySaverOn = true, deepDoze = true, lidStayAsleep = true)

        val DELAYS_MS: List<Long> = listOf(0L, 3, 5, 10).map { it * 1_000 } +
            listOf(1L, 2, 3, 5, 10, 15, 30, 60).map { it * 60_000 }

        val POWER_OFF_AT = listOf(0, 3, 5, 10)

        private fun minuteOfDay(m: Int) = Math.floorMod(m, 24 * 60) / 15 * 15
    }
}

/** Sleep's own store, the SharedPreferences file `voima_sleep`. */
class SleepSettingsStore(private val prefs: SharedPreferences) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<SleepSettings> = _state.asStateFlow()
    val value: SleepSettings get() = _state.value
    internal val hasSavedSettings get() = prefs.contains("enabled")

    @Synchronized fun update(transform: (SleepSettings) -> SleepSettings) {
        val next = transform(_state.value).normalized()
        if (next == _state.value) return
        write(next)
        _state.value = next
    }

    /** Clears persisted sleep settings and emits defaults immediately. */
    @Synchronized fun reset() {
        prefs.edit().clear().commit()
        _state.value = SleepSettings.SUGGESTED
    }

    private fun write(s: SleepSettings) {
        prefs.edit()
            .putInt(K_SCHEMA, 1)
            .putBoolean("enabled", s.enabled)
            .putBoolean("wifi_off", s.wifiOff)
            .putBoolean("bluetooth_off", s.bluetoothOff)
            .putBoolean("battery_saver_on", s.batterySaverOn)
            .putBoolean("location_off", s.locationOff)
            .putBoolean("deep_doze", s.deepDoze)
            .putBoolean("pause_game", s.pauseGame)
            .putStringSet("paused_apps", s.pausedApps)
            .putInt("power_off_at", s.powerOffAt)
            .putLong("delay_ms", s.delayMs)
            .putBoolean("battery_condition", s.batteryCondition)
            .putInt("battery_below", s.batteryBelow)
            .putBoolean("not_charging_only", s.notChargingOnly)
            .putBoolean("time_condition", s.timeCondition)
            .putInt("from_minute", s.fromMinute)
            .putInt("until_minute", s.untilMinute)
            .putBoolean("lid_stay_asleep", s.lidStayAsleep)
            .putBoolean("lid_charge", s.lidCharge)
            .putBoolean("syncthing", s.syncthing)
            .putString("syncthing_package", s.syncthingPackage)
            .putBoolean("basicsync", s.basicSync)
            .putBoolean("sync_around_sleep", s.syncAroundSleep)
            .putBoolean("tailscale", s.tailscale)
            .putBoolean("keymapper", s.keyMapper)
            .apply()
    }

    private fun read(): SleepSettings {
        if (!hasSavedSettings) return SleepSettings.SUGGESTED
        val d = SleepSettings()
        return SleepSettings(
            enabled = prefs.getBoolean("enabled", d.enabled),
            wifiOff = prefs.getBoolean("wifi_off", d.wifiOff),
            bluetoothOff = prefs.getBoolean("bluetooth_off", d.bluetoothOff),
            batterySaverOn = prefs.getBoolean("battery_saver_on", d.batterySaverOn),
            locationOff = prefs.getBoolean("location_off", d.locationOff),
            deepDoze = prefs.getBoolean("deep_doze", d.deepDoze),
            pauseGame = prefs.getBoolean("pause_game", d.pauseGame),
            pausedApps = prefs.getStringSet("paused_apps", null)?.toSet() ?: d.pausedApps,
            powerOffAt = prefs.getInt("power_off_at", d.powerOffAt),
            delayMs = prefs.getLong("delay_ms", d.delayMs),
            batteryCondition = prefs.getBoolean("battery_condition", d.batteryCondition),
            batteryBelow = prefs.getInt("battery_below", d.batteryBelow),
            notChargingOnly = prefs.getBoolean("not_charging_only", d.notChargingOnly),
            timeCondition = prefs.getBoolean("time_condition", d.timeCondition),
            fromMinute = prefs.getInt("from_minute", d.fromMinute),
            untilMinute = prefs.getInt("until_minute", d.untilMinute),
            lidStayAsleep = prefs.getBoolean("lid_stay_asleep", d.lidStayAsleep),
            lidCharge = prefs.getBoolean("lid_charge", d.lidCharge),
            syncthing = prefs.getBoolean("syncthing", d.syncthing),
            syncthingPackage = prefs.getString("syncthing_package", d.syncthingPackage),
            basicSync = prefs.getBoolean("basicsync", d.basicSync),
            syncAroundSleep = prefs.getBoolean("sync_around_sleep", d.syncAroundSleep),
            tailscale = prefs.getBoolean("tailscale", d.tailscale),
            keyMapper = prefs.getBoolean("keymapper", d.keyMapper),
        ).normalized()
    }

    companion object {
        const val FILE = "voima_sleep"
        private const val K_SCHEMA = "schema"

        fun open(context: Context): SleepSettingsStore =
            SleepSettingsStore(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}
