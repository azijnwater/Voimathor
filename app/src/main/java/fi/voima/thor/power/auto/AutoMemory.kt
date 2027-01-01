package fi.voima.thor.power.auto

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Where the memory's JSON text is kept. */
interface MemoryStorage {
    fun load(): String?
    fun save(json: String)
    fun clear() = save("")
}

class InMemoryStorage(var text: String? = null) : MemoryStorage {
    override fun load() = text
    override fun save(json: String) {
        text = json
    }
    override fun clear() {
        text = null
    }
}

/** The SharedPreferences file `voima_power_auto`. */
class PrefsMemoryStorage(private val prefs: SharedPreferences) : MemoryStorage {
    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    override fun load(): String? = prefs.getString(KEY, null)
    override fun save(json: String) {
        prefs.edit().putString(KEY, json).apply()
    }
    override fun clear() {
        prefs.edit().clear().commit()
    }

    companion object {
        const val FILE = "voima_power_auto"
        const val KEY = "levels"
    }
}

/**
 * What Auto remembers: per game key and target fps, the slowest GPU level that held the target for 60 ticks.
 * Also the games that Android's frame cap halves ([CapCheck]) and those whose load jumps ([JumpFloor]). Keeps the [limit] most
 * recently used keys of each.
 */
class AutoMemory(private val storage: MemoryStorage, private val limit: Int = LIMIT) {
    private var otherDropped = false
    private val halved = LinkedHashSet<String>()
    private val jumping = LinkedHashSet<String>()
    private val entries: LinkedHashMap<String, MutableMap<Int, Int>> = load()

    /**
     * Once per memory: forgets [slowest] for games of an app that controls the GPU itself ([its], asked with the package).
     * While that app held the clock up every level looked fast enough, so Auto went down to the slowest and kept that. Other
     * levels stay: on the way down none is held long enough to be remembered.
     */
    @Synchronized fun dropTaughtByOther(its: (String) -> Boolean, slowest: Int) {
        if (otherDropped) return
        otherDropped = true
        entries.filterKeys { its(it.substringBefore('#')) }.forEach { (key, levels) ->
            levels.values.removeAll { it >= slowest }
            if (levels.isEmpty()) entries.remove(key)
        }
        save()
    }

    @Synchronized fun level(key: String, fps: Int): Int? = entries[key]?.get(fps)

    /** The level a new session starts at: one faster than the remembered one, or the top (0) when unknown. */
    @Synchronized fun startLevel(key: String, fps: Int): Int = level(key, fps)?.let { (it - 1).coerceAtLeast(0) } ?: 0

    @Synchronized fun remember(key: String, fps: Int, level: Int) {
        val existing = entries[key]
        if (existing != null && existing[fps] == level && entries.keys.lastOrNull() == key) return
        val levels = entries.remove(key) ?: mutableMapOf()
        levels[fps] = level
        entries[key] = levels
        while (entries.size > limit) entries.remove(entries.keys.first())
        save()
    }

    @Synchronized fun forget(key: String, fps: Int) {
        val levels = entries[key] ?: return
        if (levels.remove(fps) == null) return
        if (levels.isEmpty()) entries.remove(key)
        save()
    }

    /** The frame cap at [fps] holds this game at half its speed. */
    @Synchronized fun capHalves(key: String, fps: Int): Boolean = "$key@$fps" in halved

    @Synchronized fun setCapHalves(key: String, fps: Int, halves: Boolean) = put(halved, "$key@$fps", halves)

    /** This game's load jumps at a high frame rate. */
    @Synchronized fun loadJumps(key: String): Boolean = key in jumping

    @Synchronized fun setLoadJumps(key: String, jumps: Boolean) = put(jumping, key, jumps)

    private fun put(set: LinkedHashSet<String>, entry: String, present: Boolean) {
        val changed = if (present) set.add(entry) else set.remove(entry)
        if (!changed) return
        while (set.size > limit) set.remove(set.first())
        save()
    }

    @Synchronized fun keys(): List<String> = entries.keys.toList()

    @Synchronized fun clear() {
        entries.clear()
        halved.clear()
        jumping.clear()
        storage.clear()
    }

    private fun save() {
        val root = JSONObject()
        val order = JSONArray()
        for ((key, levels) in entries) {
            order.put(key)
            root.put(key, JSONObject().apply { levels.forEach { (fps, level) -> put(fps.toString(), level) } })
        }
        storage.save(JSONObject().put(ORDER, order).put(LEVELS, root).put(HALVED, JSONArray(halved)).put(JUMPING, JSONArray(jumping)).apply { if (otherDropped) put(OTHER_DROPPED, true) }.toString())
    }

    private fun load(): LinkedHashMap<String, MutableMap<Int, Int>> {
        val out = LinkedHashMap<String, MutableMap<Int, Int>>()
        val json = storage.load()?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return out
        otherDropped = json.optBoolean(OTHER_DROPPED)
        json.optJSONArray(HALVED)?.let { for (i in 0 until it.length()) halved += it.optString(i) }
        json.optJSONArray(JUMPING)?.let { for (i in 0 until it.length()) jumping += it.optString(i) }
        val order = json.optJSONArray(ORDER) ?: return out
        val levels = json.optJSONObject(LEVELS) ?: return out
        for (i in 0 until order.length()) {
            val key = order.optString(i)
            val obj = levels.optJSONObject(key) ?: continue
            val map = mutableMapOf<Int, Int>()
            obj.keys().forEach { fps -> fps.toIntOrNull()?.let { f -> map[f] = obj.optInt(fps) } }
            if (map.isNotEmpty()) out[key] = map
        }
        return out
    }

    companion object {
        const val LIMIT = 100
        private const val ORDER = "order"
        private const val LEVELS = "levels"
        private const val HALVED = "capHalves"
        private const val JUMPING = "loadJumps"
        private const val OTHER_DROPPED = "otherDropped"
    }
}
