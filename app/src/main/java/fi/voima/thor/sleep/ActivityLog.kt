package fi.voima.thor.sleep

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** One activity-log entry: a sleep, a wake, a lid event and so on, with its steps. [lastAt] is its newest step's time. */
data class LogGroup(val kind: LogKind, val startedAt: Long, val lastAt: Long, val steps: List<String>)

interface LogStore {
    /** Newest first. */
    fun load(): List<LogGroup>
    fun save(groups: List<LogGroup>)
}

/**
 * Section 15. Steps of the same kind within [JOIN_MS] of the previous step join its group, while it has room for
 * them; otherwise they start a new one. Keeps the last [KEEP_COUNT] groups and only those of the last 7 days.
 */
class ActivityLog(private val store: LogStore, private val now: () -> Long) : SleepLog {
    private var groups: List<LogGroup> = store.load()

    @Synchronized override fun write(kind: LogKind, steps: List<String>) {
        if (steps.isEmpty()) return
        val t = now()
        val newest = groups.firstOrNull()
        val joins = newest != null && newest.kind == kind && t - newest.lastAt in 0..JOIN_MS &&
            newest.steps.size + steps.size <= MAX_STEPS
        val next = if (joins) {
            listOf(newest!!.copy(lastAt = t, steps = newest.steps + steps)) + groups.drop(1)
        } else {
            listOf(LogGroup(kind, t, t, steps.take(MAX_STEPS))) + groups
        }
        groups = keep(next, t)
        store.save(groups)
    }

    /** Newest first. */
    @Synchronized fun groups(): List<LogGroup> = keep(groups, now())

    @Synchronized fun lastAt(): Long? = groups().firstOrNull()?.lastAt

    @Synchronized fun clear() {
        groups = emptyList()
        store.save(emptyList())
    }

    companion object {
        const val JOIN_MS = 5 * 60_000L
        const val MAX_STEPS = 12
        const val KEEP_COUNT = 30
        const val KEEP_MS = 7 * 24 * 3_600_000L

        fun keep(groups: List<LogGroup>, now: Long) = groups.filter { it.lastAt >= now - KEEP_MS }.take(KEEP_COUNT)
    }
}

class PrefsLogStore(private val prefs: SharedPreferences) : LogStore {
    override fun load(): List<LogGroup> {
        val array = prefs.getString(KEY, null)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            runCatching {
                val o = array.getJSONObject(i)
                val steps = o.getJSONArray("steps")
                LogGroup(
                    LogKind.valueOf(o.getString("kind")), o.getLong("startedAt"), o.getLong("lastAt"),
                    (0 until steps.length()).map { steps.getString(it) },
                )
            }.getOrNull()
        }
    }

    override fun save(groups: List<LogGroup>) {
        val array = JSONArray(groups.map { g ->
            JSONObject().put("kind", g.kind.name).put("startedAt", g.startedAt).put("lastAt", g.lastAt)
                .put("steps", JSONArray(g.steps))
        })
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    companion object {
        private const val KEY = "groups"

        fun open(context: Context) =
            PrefsLogStore(context.applicationContext.getSharedPreferences("voima_sleep_log", Context.MODE_PRIVATE))
    }
}
