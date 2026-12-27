package fi.voima.thor.sleep

import android.content.Context
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A sysfs number read on each call. A file that can't be read once is skipped until the process restarts.
 */
class SysfsNumber(private val file: File) {
    @Volatile private var broken = false

    fun read(): Long? {
        if (broken) return null
        return runCatching { file.readText().trim().toLong() }.getOrNull().also { if (it == null) broken = true }
    }
}

class AndroidBattery(
    context: Context,
    powerSupply: File = File("/sys/class/power_supply/battery"),
) : BatterySource {
    private val app = context.applicationContext
    private val manager = app.getSystemService(BatteryManager::class.java)
    private val full = SysfsNumber(File(powerSupply, "charge_full"))
    private val design = SysfsNumber(File(powerSupply, "charge_full_design"))
    // Hardware constant for the battery pack; cache once read.
    @Volatile private var cachedDesign: Long? = null

    override fun read(): BatteryNow {
        val sticky = BatteryReading.read(app)
        return BatteryNow(
            percent = sticky.percent,
            charging = sticky.charging,
            chargeUah = runCatching { manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) }
                .getOrNull()?.takeIf { it > 0 },
            fullUah = full.read(),
            designRawUah = cachedDesign ?: design.read()?.also { cachedDesign = it },
        )
    }

    override fun wall() = System.currentTimeMillis()
    override fun elapsed() = SystemClock.elapsedRealtime()
    override fun uptime() = SystemClock.uptimeMillis()
}

/** Sessions as JSON in their own SharedPreferences file, written with commit(). */
class PrefsSessionStore(private val prefs: SharedPreferences) : SessionStore {
    override fun loadOpen(): OpenSession? = prefs.getString(OPEN, null)?.let { runCatching { SessionJson.open(JSONObject(it)) }.getOrNull() }

    override fun saveOpen(session: OpenSession?) {
        prefs.edit().apply { if (session == null) remove(OPEN) else putString(OPEN, SessionJson.open(session).toString()) }.commit()
    }

    override fun loadHistory(): List<SleepSession> = SessionJson.history(prefs.getString(HISTORY, null))

    override fun saveHistory(sessions: List<SleepSession>) {
        prefs.edit().putString(HISTORY, JSONArray(sessions.map(SessionJson::session)).toString()).commit()
    }

    companion object {
        private const val OPEN = "open"
        private const val HISTORY = "history"

        fun open(context: Context) =
            PrefsSessionStore(context.applicationContext.getSharedPreferences("voima_sleep_battery", Context.MODE_PRIVATE))
    }
}

/**
 * Sessions to and from JSON. The finished-session shape uses the old module's `history` field names, so
 * [history] reads both this store and the old file.
 */
object SessionJson {
    /** The objects of a JSON array that have every required field; invalid JSON is an empty list. */
    fun history(text: String?): List<SleepSession> {
        val array = text?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let { runCatching { session(it) }.getOrNull() } }
    }

    fun session(o: JSONObject): SleepSession = SleepSession(
        startedAt = o.getLong("startedAt"),
        endedAt = o.getLong("endedAt"),
        startPercent = o.getInt("startPercent"),
        endPercent = o.getInt("endPercent"),
        durationMs = o.getLong("durationMs"),
        charged = o.getBoolean("chargedDuringSleep"),
        falseWakes = o.getInt("falseWakeCount"),
        deepSleepMs = o.longOrNull("deepSleepMs"),
        drainMah = o.doubleOrNull("drainMah"),
        preciseDrainPercent = o.doubleOrNull("preciseDrainPercent"),
        startChargeUah = o.longOrNull("startChargeUah"),
        endChargeUah = o.longOrNull("endChargeUah"),
        wokenBy = WokenBy.of(o.optString("wokenBy")),
    )

    fun session(s: SleepSession): JSONObject = JSONObject()
        .put("startedAt", s.startedAt)
        .put("endedAt", s.endedAt)
        .put("startPercent", s.startPercent)
        .put("endPercent", s.endPercent)
        .put("durationMs", s.durationMs)
        .put("chargedDuringSleep", s.charged)
        .put("falseWakeCount", s.falseWakes)
        .putOpt("deepSleepMs", s.deepSleepMs)
        .putOpt("drainMah", s.drainMah)
        .putOpt("preciseDrainPercent", s.preciseDrainPercent)
        .putOpt("startChargeUah", s.startChargeUah)
        .putOpt("endChargeUah", s.endChargeUah)
        .putOpt("wokenBy", s.wokenBy?.toString())

    fun open(o: JSONObject): OpenSession = OpenSession(
        startedAt = o.getLong("startedAt"),
        startPercent = o.getInt("startPercent"),
        startChargeUah = o.longOrNull("startChargeUah"),
        capacityUah = o.longOrNull("capacityUah"),
        startElapsed = o.getLong("startElapsed"),
        startUptime = o.getLong("startUptime"),
        charged = o.getBoolean("charged"),
        falseWakes = o.getInt("falseWakes"),
    )

    fun open(s: OpenSession): JSONObject = JSONObject()
        .put("startedAt", s.startedAt)
        .put("startPercent", s.startPercent)
        .putOpt("startChargeUah", s.startChargeUah)
        .putOpt("capacityUah", s.capacityUah)
        .put("startElapsed", s.startElapsed)
        .put("startUptime", s.startUptime)
        .put("charged", s.charged)
        .put("falseWakes", s.falseWakes)

    private fun JSONObject.longOrNull(key: String): Long? = if (has(key) && !isNull(key)) getLong(key) else null
    private fun JSONObject.doubleOrNull(key: String): Double? =
        if (has(key) && !isNull(key)) getDouble(key).takeIf { it.isFinite() } else null
}
