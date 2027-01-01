package fi.voima.thor.sleep

import android.content.SharedPreferences
import java.io.Serializable

/**
 * All user-configurable sleep settings. Implements [Serializable] so Compose `rememberSaveable`
 * (e.g. in first-run setup) preserves staged choices across configuration changes.
 */
data class SleepSettings(
    val enabled: Boolean = false,
    val wifiOff: Boolean = false,
    val bluetoothOff: Boolean = false,
    val locationOff: Boolean = true,
    val batterySaverOn: Boolean = false,
    val deepDoze: Boolean = false,
    val pauseGame: Boolean = false,
    val pausedApps: Set<String> = emptySet(),
    val powerOffAt: Int = 0,
    val delayMs: Long = 0L,
    val batteryCondition: Boolean = false,
    val batteryBelow: Int = 30,
    val notChargingOnly: Boolean = false,
    val timeCondition: Boolean = false,
    val fromMinute: Int = 23 * 60,
    val untilMinute: Int = 7 * 60,
    val lidStayAsleep: Boolean = false,
    val lidCharge: Boolean = false,
    val tailscale: Boolean = false,
) : Serializable {
    fun normalized(): SleepSettings = copy(
        pausedApps = pausedApps.filter { it.isNotBlank() }.toSet(),
        powerOffAt = if (powerOffAt in POWER_OFF_AT) powerOffAt else 0,
        delayMs = if (delayMs in DELAYS_MS) delayMs else 0L,
        batteryBelow = batteryBelow.coerceIn(5, 100),
        fromMinute = fromMinute.mod(24 * 60),
        untilMinute = untilMinute.mod(24 * 60),
    )

    companion object {
        private const val serialVersionUID = 2L

        val SUGGESTED = SleepSettings(
            wifiOff = true,
            bluetoothOff = true,
            locationOff = true,
            batterySaverOn = true,
            deepDoze = true,
            lidStayAsleep = true,
        )

        val DELAYS_MS: List<Long> = listOf(
            0L,
            15_000L,
            30_000L,
            60_000L,
            2 * 60_000L,
            5 * 60_000L,
            10 * 60_000L,
            15 * 60_000L,
            30 * 60_000L,
            60 * 60_000L,
        )

        val POWER_OFF_AT: List<Int> = listOf(0, 3, 5, 10)

        internal const val PREFS_FILE = "voima_sleep"
        private const val KEY_SCHEMA = "schema"
        private const val CURRENT_SCHEMA = 2

        /** Legacy keys from older builds that are ignored on load and cleaned up on save. */
        private val REMOVED_KEYS = listOf(
            "syncthing",
            "syncthing_package",
            "basicsync",
            "sync_around_sleep",
            "keymapper",
        )

        internal fun hasSaved(prefs: SharedPreferences): Boolean = prefs.all.isNotEmpty()

        internal fun load(prefs: SharedPreferences): SleepSettings {
            if (prefs.all.isEmpty()) return SUGGESTED
            val d = SUGGESTED
            return SleepSettings(
                enabled = prefs.getBoolean("enabled", d.enabled),
                wifiOff = prefs.getBoolean("wifi_off", d.wifiOff),
                bluetoothOff = prefs.getBoolean("bluetooth_off", d.bluetoothOff),
                locationOff = prefs.getBoolean("location_off", d.locationOff),
                batterySaverOn = prefs.getBoolean("battery_saver_on", d.batterySaverOn),
                deepDoze = prefs.getBoolean("deep_doze", d.deepDoze),
                pauseGame = prefs.getBoolean("pause_game", d.pauseGame),
                pausedApps = prefs.getStringSet("paused_apps", d.pausedApps)?.toSet() ?: d.pausedApps,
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
                tailscale = prefs.getBoolean("tailscale", d.tailscale),
            ).normalized()
        }

        internal fun save(prefs: SharedPreferences, settings: SleepSettings) {
            val s = settings.normalized()
            prefs.edit().apply {
                putInt(KEY_SCHEMA, CURRENT_SCHEMA)
                putBoolean("enabled", s.enabled)
                putBoolean("wifi_off", s.wifiOff)
                putBoolean("bluetooth_off", s.bluetoothOff)
                putBoolean("location_off", s.locationOff)
                putBoolean("battery_saver_on", s.batterySaverOn)
                putBoolean("deep_doze", s.deepDoze)
                putBoolean("pause_game", s.pauseGame)
                putStringSet("paused_apps", s.pausedApps.toSet())
                putInt("power_off_at", s.powerOffAt)
                putLong("delay_ms", s.delayMs)
                putBoolean("battery_condition", s.batteryCondition)
                putInt("battery_below", s.batteryBelow)
                putBoolean("not_charging_only", s.notChargingOnly)
                putBoolean("time_condition", s.timeCondition)
                putInt("from_minute", s.fromMinute)
                putInt("until_minute", s.untilMinute)
                putBoolean("lid_stay_asleep", s.lidStayAsleep)
                putBoolean("lid_charge", s.lidCharge)
                putBoolean("tailscale", s.tailscale)
                for (old in REMOVED_KEYS) remove(old)
            }.apply()
        }
    }
}

enum class LidChange { OK, NO_SENSOR }

enum class LogKind { SLEEP, WAKE, LID, RECOVERY, SYSTEM }

data class LogGroup(
    val kind: LogKind,
    val startedAt: Long,
    val lastAt: Long = startedAt,
    val steps: List<String>,
)

enum class WakeCause { TURNED_OFF, POWER_BUTTON, LID, CHARGER, BUTTON, APP }

data class WokenBy(val cause: WakeCause, val pkg: String? = null)

data class SleepSession(
    val startedAt: Long,
    val endedAt: Long,
    val startPercent: Int,
    val endPercent: Int,
    val durationMs: Long,
    val charged: Boolean,
    val falseWakes: Int,
    val deepSleepMs: Long? = null,
    val drainMah: Double? = null,
    val preciseDrainPercent: Double? = null,
    val startChargeUah: Long? = null,
    val endChargeUah: Long? = null,
    val wokenBy: WokenBy? = null,
    val notCountedReason: String? = null,
    /** What held the Thor awake, as [KeptAwakeBy.reported]. */
    val keptAwakeBy: List<String> = emptyList(),
) {
    val drainPercent: Double
        get() = preciseDrainPercent ?: (startPercent - endPercent).coerceAtLeast(0).toDouble()

    val drainPerHour: Double?
        get() {
            if (charged || durationMs < MIN_RATE_MS) return null
            return drainPercent / (durationMs.toDouble() / HOUR_MS)
        }

    val deepSleepPercent: Double?
        get() {
            val deep = deepSleepMs ?: return null
            if (durationMs <= 0L) return null
            return (deep.toDouble() / durationMs.toDouble() * 100.0).coerceIn(0.0, 100.0)
        }

    companion object {
        const val HOUR_MS = 3_600_000L
        const val MIN_AVERAGE_MS = 3 * HOUR_MS
        private const val MIN_RATE_MS = 60_000L
    }
}

data class BatteryAverages(
    val drainPerHour: Double,
    val mahPerHour: Double?,
    val deepSleepPercent: Double?,
    val bestPerHour: Double,
    val worstPerHour: Double,
    val measuredMs: Long,
    val hoursFromNow: Double?,
    val hoursFromFull: Double?,
    val sessions: Int,
)

data class BatteryView(
    val percent: Int?,
    val precisePercent: Double?,
    val chargeMah: Int?,
    val capacityMah: Int?,
    val healthPercent: Double?,
    val averages: BatteryAverages?,
    val last: SleepSession?,
)

data class SwitchStates(
    val wifi: Boolean? = null,
    val bluetooth: Boolean? = null,
    val location: Int? = null,
    val batterySaver: Boolean? = null,
    val chargingSeparation: Boolean? = null,
    val wirelessDebugging: Boolean? = null,
)

data class SleepCapabilities(
    val root: Boolean,
    val lidFound: Boolean,
    val isThor: Boolean,
    val batterySaverControl: Boolean,
    val chargingSeparationControl: Boolean,
)

data class SleepStatus(
    val capabilities: SleepCapabilities,
    val switches: SwitchStates,
    val tailscaleInstalled: Boolean,
    val battery: BatteryView,
    val log: List<LogGroup>,
    val pendingRestore: String?,
    val lastLogAt: Long,
)
