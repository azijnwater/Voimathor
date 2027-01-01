package fi.voima.thor.sleep

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import fi.voima.thor.R
import fi.voima.thor.core.str
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Snapshot of current battery state read without invoking root. */
data class BatterySnapshot(
    val percent: Int?,
    val plugged: Boolean,
    val chargeUah: Long?,
    val fullUah: Long?,
    val designUah: Long?,
) {
    val chargeMah: Int? get() = chargeUah?.takeIf { it > 0 }?.let { (it / 1000L).toInt() }
    val capacityMah: Int? get() = fullUah?.takeIf { it > 0 }?.let { (it / 1000L).toInt() }
    val precisePercent: Double?
        get() {
            val c = chargeUah?.takeIf { it > 0 } ?: return null
            val f = fullUah?.takeIf { it > 0 } ?: return null
            return (c.toDouble() / f.toDouble() * 100.0).coerceIn(0.0, 100.0)
        }
    val healthPercent: Double?
        get() {
            val f = fullUah?.takeIf { it > 0 } ?: return null
            val d = designUah?.takeIf { it > 0 } ?: return null
            return (f.toDouble() / d.toDouble() * 100.0).coerceIn(0.0, 120.0)
        }
}

/** Reads battery level, charge counter, and capacity from Android's BatteryManager + sysfs without root. */
object BatteryReader {
    private val FULL_PATHS = listOf(
        "/sys/class/power_supply/battery/charge_full",
        "/sys/class/power_supply/bms/charge_full",
    )
    private val DESIGN_PATHS = listOf(
        "/sys/class/power_supply/battery/charge_full_design",
        "/sys/class/power_supply/bms/charge_full_design",
    )

    fun read(context: Context): BatterySnapshot {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else null
        val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

        val bm = context.getSystemService(BatteryManager::class.java)
        val chargeUah = runCatching {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                ?.takeIf { it > 0 && it != Int.MIN_VALUE }
                ?.toLong()
        }.getOrNull()

        val fullUah = readFirstPositiveLong(FULL_PATHS)
        val designUah = readFirstPositiveLong(DESIGN_PATHS)
        return BatterySnapshot(percent, plugged, chargeUah, fullUah, designUah)
    }

    private fun readFirstPositiveLong(paths: List<String>): Long? {
        for (p in paths) {
            val v = runCatching { File(p).readText().trim().toLongOrNull() }.getOrNull()
            if (v != null && v > 0L) return v
        }
        return null
    }
}

/**
 * Persistent storage for sleep session history (`voima_sleep_battery`).
 * Guards against non-finite doubles and malformed entries when parsing JSON.
 */
class PrefsSessionStore(private val prefs: SharedPreferences) {
    fun loadHistory(): List<SleepSession> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return parseHistory(raw)
    }

    fun saveHistory(sessions: List<SleepSession>) {
        prefs.edit().putString(KEY_HISTORY, encodeHistory(sessions.take(MAX_SESSIONS))).apply()
    }

    fun append(session: SleepSession) {
        val updated = listOf(session) + loadHistory()
        saveHistory(updated.take(MAX_SESSIONS))
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val PREFS_FILE = "voima_sleep_battery"
        private const val KEY_HISTORY = "history"
        private const val MAX_SESSIONS = 60

        fun open(context: Context): PrefsSessionStore =
            PrefsSessionStore(context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE))

        internal fun encodeHistory(sessions: List<SleepSession>): String {
            val arr = JSONArray()
            for (s in sessions) {
                arr.put(
                    JSONObject().apply {
                        put("startedAt", s.startedAt)
                        put("endedAt", s.endedAt)
                        put("startPercent", s.startPercent)
                        put("endPercent", s.endPercent)
                        put("durationMs", s.durationMs)
                        put("chargedDuringSleep", s.charged)
                        put("falseWakeCount", s.falseWakes)
                        s.deepSleepMs?.let { put("deepSleepMs", it) }
                        s.drainMah?.takeIf { it.isFinite() }?.let { put("drainMah", it) }
                        s.preciseDrainPercent?.takeIf { it.isFinite() }?.let { put("preciseDrainPercent", it) }
                        s.startChargeUah?.let { put("startChargeUah", it) }
                        s.endChargeUah?.let { put("endChargeUah", it) }
                        s.wokenBy?.let { w ->
                            put("wokenBy", w.cause.name)
                            w.pkg?.let { put("wokenByPkg", it) }
                        }
                        s.notCountedReason?.let { put("notCountedReason", it) }
                        if (s.keptAwakeBy.isNotEmpty()) put("keptAwakeBy", JSONArray(s.keptAwakeBy))
                    },
                )
            }
            return arr.toString()
        }

        internal fun parseHistory(json: String): List<SleepSession> = runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val startedAt = o.optLong("startedAt", -1L)
                    val endedAt = o.optLong("endedAt", -1L)
                    val durationMs = o.optLong("durationMs", -1L)
                    if (startedAt < 0L || endedAt < 0L || durationMs < 0L) continue
                    val cause = o.optString("wokenBy", "").takeIf { it.isNotEmpty() }
                        ?.let { name -> runCatching { WakeCause.valueOf(name) }.getOrNull() }
                    val pkg = o.optString("wokenByPkg", "").takeIf { it.isNotEmpty() }
                    val wokenBy = cause?.let { if (it == WakeCause.APP && pkg == null) null else WokenBy(it, pkg) }
                    add(
                        SleepSession(
                            startedAt = startedAt,
                            endedAt = endedAt,
                            startPercent = o.optInt("startPercent", 0),
                            endPercent = o.optInt("endPercent", 0),
                            durationMs = durationMs,
                            charged = o.optBoolean("chargedDuringSleep", false),
                            falseWakes = o.optInt("falseWakeCount", 0).coerceAtLeast(0),
                            deepSleepMs = if (o.has("deepSleepMs") && !o.isNull("deepSleepMs")) o.optLong("deepSleepMs") else null,
                            drainMah = o.optFiniteDouble("drainMah"),
                            preciseDrainPercent = o.optFiniteDouble("preciseDrainPercent"),
                            startChargeUah = if (o.has("startChargeUah") && !o.isNull("startChargeUah")) o.optLong("startChargeUah") else null,
                            endChargeUah = if (o.has("endChargeUah") && !o.isNull("endChargeUah")) o.optLong("endChargeUah") else null,
                            wokenBy = wokenBy,
                            notCountedReason = o.optString("notCountedReason", "").takeIf { it.isNotEmpty() },
                            keptAwakeBy = o.optJSONArray("keptAwakeBy")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty(),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())

        private fun JSONObject.optFiniteDouble(key: String): Double? {
            if (!has(key) || isNull(key)) return null
            val v = optDouble(key, Double.NaN)
            return v.takeIf { it.isFinite() }
        }
    }
}

/** Computes 7-day rolling averages and builds [BatteryView] from live readings and session history. */
object SessionAnalytics {
    private const val SEVEN_DAYS_MS = 7L * 24L * SleepSession.HOUR_MS

    fun buildView(snapshot: BatterySnapshot, history: List<SleepSession>, nowMs: Long): BatteryView {
        val cutoff = nowMs - SEVEN_DAYS_MS
        val qualifying = history.filter { s ->
            !s.charged &&
                s.durationMs >= SleepSession.MIN_AVERAGE_MS &&
                s.endedAt in cutoff..nowMs + 60_000L &&
                s.notCountedReason == null
        }

        val averages = if (qualifying.isEmpty()) {
            null
        } else {
            val totalMs = qualifying.sumOf { it.durationMs }
            val totalHours = totalMs.toDouble() / SleepSession.HOUR_MS
            val totalDrainPct = qualifying.sumOf { it.drainPercent }
            val avgPerHour = (totalDrainPct / totalHours).coerceAtLeast(0.0)

            val mahSessions = qualifying.filter { it.drainMah != null }
            val mahPerHour = if (mahSessions.isNotEmpty()) {
                val mahTotal = mahSessions.sumOf { it.drainMah!! }
                val mahHours = mahSessions.sumOf { it.durationMs }.toDouble() / SleepSession.HOUR_MS
                if (mahHours > 0.0) (mahTotal / mahHours).coerceAtLeast(0.0) else null
            } else {
                null
            }

            val deepSessions = qualifying.filter { it.deepSleepMs != null }
            val deepPct = if (deepSessions.isNotEmpty()) {
                val deepTotal = deepSessions.sumOf { it.deepSleepMs!! }
                val durTotal = deepSessions.sumOf { it.durationMs }
                if (durTotal > 0L) (deepTotal.toDouble() / durTotal.toDouble() * 100.0).coerceIn(0.0, 100.0) else null
            } else {
                null
            }

            val rates = qualifying.mapNotNull { it.drainPerHour }
            val best = rates.minOrNull() ?: avgPerHour
            val worst = rates.maxOrNull() ?: avgPerHour

            val nowPct = snapshot.precisePercent ?: snapshot.percent?.toDouble()
            val hoursFromNow = if (avgPerHour > 0.01 && nowPct != null) nowPct / avgPerHour else null
            val hoursFromFull = if (avgPerHour > 0.01) 100.0 / avgPerHour else null

            BatteryAverages(
                drainPerHour = avgPerHour,
                mahPerHour = mahPerHour,
                deepSleepPercent = deepPct,
                bestPerHour = best,
                worstPerHour = worst,
                measuredMs = totalMs,
                hoursFromNow = hoursFromNow,
                hoursFromFull = hoursFromFull,
                sessions = qualifying.size,
            )
        }

        return BatteryView(
            percent = snapshot.percent,
            precisePercent = snapshot.precisePercent,
            chargeMah = snapshot.chargeMah,
            capacityMah = snapshot.capacityMah,
            healthPercent = snapshot.healthPercent,
            averages = averages,
            last = history.firstOrNull(),
        )
    }

    /** Creates a [SleepSession] at the end of a cycle, validating wall/monotonic timestamps. */
    fun finishSession(
        startedWallMs: Long,
        endedWallMs: Long,
        startedElapsedMs: Long,
        endedElapsedMs: Long,
        startedUptimeMs: Long,
        endedUptimeMs: Long,
        startSnapshot: BatterySnapshot,
        endSnapshot: BatterySnapshot,
        charged: Boolean,
        falseWakes: Int,
        wokenBy: WokenBy?,
    ): SleepSession? {
        val elapsedDelta = endedElapsedMs - startedElapsedMs
        val wallDelta = endedWallMs - startedWallMs
        // Skip impossible durations from reboots or moved system clocks.
        if (elapsedDelta <= 0L || wallDelta < 0L) return null
        val clockDrift = kotlin.math.abs(wallDelta - elapsedDelta)
        if (clockDrift > 120_000L) return null
        val notCounted = when {
            charged -> str(R.string.it_charged_during_this_sleep_so_it_does_not)
            elapsedDelta < SleepSession.MIN_AVERAGE_MS -> str(R.string.shorter_than_3_hours_so_it_does_not_count)
            else -> null
        }

        val uptimeDelta = (endedUptimeMs - startedUptimeMs).coerceIn(0L, elapsedDelta)
        val deepSleepMs = (elapsedDelta - uptimeDelta).coerceAtLeast(0L)

        val startPct = startSnapshot.percent ?: endSnapshot.percent ?: 0
        val endPct = endSnapshot.percent ?: startPct
        val startUah = startSnapshot.chargeUah
        val endUah = endSnapshot.chargeUah
        val drainMah = if (!charged && startUah != null && endUah != null && startUah >= endUah) {
            (startUah - endUah) / 1000.0
        } else {
            null
        }
        val fullUah = endSnapshot.fullUah ?: startSnapshot.fullUah
        val preciseDrainPct = if (!charged && drainMah != null && fullUah != null && fullUah > 0L) {
            (drainMah * 1000.0 / fullUah.toDouble() * 100.0).coerceAtLeast(0.0)
        } else {
            null
        }

        return SleepSession(
            startedAt = startedWallMs,
            endedAt = endedWallMs,
            startPercent = startPct,
            endPercent = endPct,
            durationMs = elapsedDelta,
            charged = charged,
            falseWakes = falseWakes,
            deepSleepMs = deepSleepMs,
            drainMah = drainMah,
            preciseDrainPercent = preciseDrainPct,
            startChargeUah = startUah,
            endChargeUah = endUah,
            wokenBy = wokenBy,
            notCountedReason = notCounted,
        )
    }
}

/** Classifies what woke the Thor from lid events, charger state, or `dumpsys power`. */
object WakeClassifier {
    private val WAKE_REASON_LINE = Regex("""mLastWakeReason=([^\s(]+)""")
    private val WAKE_DETAILS_PKG = Regex("""wakeReason=.*?\b([a-zA-Z][a-zA-Z0-9_]*\.[a-zA-Z0-9_.]+)""")

    fun classify(
        lidOpenedRecently: Boolean,
        chargerPluggedNow: Boolean,
        wasPluggedAtSleep: Boolean,
        dumpsysPowerOutput: String?,
    ): WokenBy? {
        // Opening the lid always takes precedence even if a button press follows right after.
        if (lidOpenedRecently) return WokenBy(WakeCause.LID)
        if (!wasPluggedAtSleep && chargerPluggedNow) return WokenBy(WakeCause.CHARGER)
        val out = dumpsysPowerOutput ?: return null
        val reason = WAKE_REASON_LINE.find(out)?.groupValues?.get(1)?.lowercase() ?: return null
        return when {
            "lid" in reason -> WokenBy(WakeCause.LID)
            "power_button" in reason || "wake_key" in reason && "power" in out.lowercase() -> WokenBy(WakeCause.POWER_BUTTON)
            "plugged" in reason || "charger" in reason -> WokenBy(WakeCause.CHARGER)
            "button" in reason || "key" in reason -> WokenBy(WakeCause.BUTTON)
            "application" in reason -> {
                val pkg = WAKE_DETAILS_PKG.find(out)?.groupValues?.get(1)
                if (pkg != null) WokenBy(WakeCause.APP, pkg) else WokenBy(WakeCause.BUTTON)
            }
            else -> null
        }
    }
}
