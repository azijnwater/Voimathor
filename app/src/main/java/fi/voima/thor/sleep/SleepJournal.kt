package fi.voima.thor.sleep

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

fun interface SleepLog {
    fun add(kind: LogKind, step: String)
}

/**
 * Persists grouped English activity log entries in `voima_sleep_log`.
 * Steps of the same [LogKind] logged within [MERGE_WINDOW_MS] fold into one group.
 */
class JournalStore(
    private val prefs: SharedPreferences? = null,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : SleepLog {
    private val lock = Any()
    private val groups = ArrayDeque<LogGroup>()

    init {
        prefs?.getString(KEY_GROUPS, null)?.let { loadInto(it) }
    }

    override fun add(kind: LogKind, step: String) {
        if (step.isBlank()) return
        val now = nowMs()
        synchronized(lock) {
            val head = groups.firstOrNull()
            if (head != null && head.kind == kind && now - head.lastAt in 0..MERGE_WINDOW_MS && head.steps.size < MAX_STEPS_PER_GROUP) {
                groups.removeFirst()
                groups.addFirst(head.copy(lastAt = now, steps = head.steps + step))
            } else {
                groups.addFirst(LogGroup(kind = kind, startedAt = now, lastAt = now, steps = listOf(step)))
                while (groups.size > MAX_GROUPS) groups.removeLast()
            }
            persistLocked()
        }
    }

    fun addAll(kind: LogKind, steps: List<String>) {
        if (steps.isEmpty()) return
        val now = nowMs()
        synchronized(lock) {
            groups.addFirst(LogGroup(kind = kind, startedAt = now, lastAt = now, steps = steps.take(MAX_STEPS_PER_GROUP)))
            while (groups.size > MAX_GROUPS) groups.removeLast()
            persistLocked()
        }
    }

    fun recent(limit: Int = MAX_GROUPS): List<LogGroup> = synchronized(lock) {
        groups.take(limit)
    }

    fun lastAt(): Long = synchronized(lock) {
        groups.firstOrNull()?.lastAt ?: 0L
    }

    fun clear() = synchronized(lock) {
        groups.clear()
        prefs?.edit()?.clear()?.apply()
    }

    private fun persistLocked() {
        val p = prefs ?: return
        val arr = JSONArray()
        for (g in groups) {
            arr.put(
                JSONObject().apply {
                    put("kind", g.kind.name)
                    put("startedAt", g.startedAt)
                    put("lastAt", g.lastAt)
                    put("steps", JSONArray(g.steps))
                },
            )
        }
        p.edit().putString(KEY_GROUPS, arr.toString()).apply()
    }

    private fun loadInto(json: String) {
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val kind = runCatching { LogKind.valueOf(o.optString("kind")) }.getOrNull() ?: continue
                val startedAt = o.optLong("startedAt", 0L)
                val lastAt = o.optLong("lastAt", startedAt)
                val stepsArr = o.optJSONArray("steps") ?: continue
                val steps = (0 until stepsArr.length()).mapNotNull { idx -> stepsArr.optString(idx)?.takeIf { it.isNotEmpty() } }
                if (steps.isNotEmpty()) {
                    groups.addLast(LogGroup(kind, startedAt, lastAt, steps))
                }
            }
        }
    }

    companion object {
        const val PREFS_FILE = "voima_sleep_log"
        private const val KEY_GROUPS = "groups"
        private const val MAX_GROUPS = 40
        private const val MAX_STEPS_PER_GROUP = 32
        private const val MERGE_WINDOW_MS = 10_000L
    }
}
