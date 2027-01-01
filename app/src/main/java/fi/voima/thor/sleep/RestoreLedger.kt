package fi.voima.thor.sleep

import android.content.SharedPreferences
import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.listed
import fi.voima.thor.core.str

/** Every device setting, service, or app that sleep can alter and must restore on wake or recovery. */
enum class Item(val key: String, @param:StringRes private val labelRes: Int?, private val fixedLabel: String? = null) {
    WIFI("wifi", R.string.wi_fi),
    WIFI_SCAN("wifi_scan", R.string.wi_fi_scanning),
    BLUETOOTH("bluetooth", R.string.bluetooth),
    BLE_SCAN("ble_scan", R.string.bluetooth_scanning),
    LOCATION("location", R.string.location),
    BATTERY_SAVER("battery_saver", R.string.androids_battery_saver),
    BATTERY_SAVER_CONSTANTS("battery_saver_constants", R.string.dark_theme_with_battery_saver),
    DEEP_DOZE("deep_doze", R.string.keep_apps_from_waking_it),
    DOZE_CONSTANTS("doze_constants", R.string.keep_apps_from_waking_it),
    IDLE_COMPILE("idle_compile", R.string.keep_apps_from_waking_it),
    CHARGING_SEPARATION("charging_separation", R.string.direct_power_supply),
    GAME("game", R.string.pause_the_game),
    PAUSED_APPS("paused_apps", R.string.paused_apps),
    TAILSCALE("tailscale", R.string.tailscale),
    WIRELESS_DEBUGGING("wireless_debugging", R.string.wireless_debugging),
    // Legacy-only keys kept solely so an upgrade mid-sleep can resume apps stopped by an older version once.
    LEGACY_SYNCTHING("syncthing", null, "Syncthing-Fork"),
    LEGACY_BASICSYNC("basicsync", null, "BasicSync"),
    LEGACY_KEYMAPPER("keymapper", R.string.key_mapper),
    ;

    val label: String get() = labelRes?.let(::str) ?: fixedLabel.orEmpty()

    companion object {
        fun byKey(key: String): Item? = entries.firstOrNull { it.key == key }

        /** Localized comma-separated names of [items], deduplicated in order. */
        fun shown(items: Collection<Item>): String = listed(items.map { it.label }.distinct())
    }
}

/** A recorded state transition: [before] is what must be restored; [after] is what sleep wrote. */
data class Change(val before: String, val after: String) {
    companion object {
        const val ON = "1"
        const val OFF = "0"
    }
}

data class CycleState(
    val active: Boolean = false,
    val separationHeld: Boolean = false,
    val changes: Map<Item, Change> = emptyMap(),
)

/** Durable backing store for [CycleRecord]. Must commit synchronously so crashes never lose state. */
interface LedgerStore {
    fun read(): String?
    fun write(data: String): Boolean
    fun clear(): Boolean
}

class MemoryStore(private var value: String? = null) : LedgerStore {
    override fun read(): String? = value
    override fun write(data: String): Boolean {
        value = data
        return true
    }
    override fun clear(): Boolean {
        value = null
        return true
    }
}

class PrefsLedgerStore(private val prefs: SharedPreferences) : LedgerStore {
    override fun read(): String? = prefs.getString(KEY_RECORD, null)
    override fun write(data: String): Boolean = prefs.edit().putString(KEY_RECORD, data).commit()
    override fun clear(): Boolean = prefs.edit().clear().commit()

    companion object {
        const val PREFS_FILE = "voima_sleep_cycle"
        private const val KEY_RECORD = "record"
    }
}

/**
 * Durable ledger of everything sleep has changed on the device. Every mutation commits to [store]
 * before returning; if [store] fails to commit, the in-memory state is not updated and callers
 * must skip mutating the device.
 */
class CycleRecord(private val store: LedgerStore) {
    private val lock = Any()
    private var current: CycleState = decode(store.read())

    val state: CycleState get() = synchronized(lock) { current }
    val changes: Map<Item, Change> get() = synchronized(lock) { current.changes }
    val active: Boolean get() = synchronized(lock) { current.active }
    val separationHeld: Boolean get() = synchronized(lock) { current.separationHeld }

    fun setActive(active: Boolean): Boolean = update { it.copy(active = active) }

    fun setSeparationHeld(held: Boolean): Boolean = update { it.copy(separationHeld = held) }

    fun put(item: Item, change: Change): Boolean = update {
        it.copy(changes = it.changes + (item to change))
    }

    fun remove(item: Item): Boolean = update {
        if (item !in it.changes) return@update it
        it.copy(changes = it.changes - item)
    }

    fun clearAll(): Boolean = synchronized(lock) {
        if (!store.clear()) return false
        current = CycleState()
        true
    }

    private inline fun update(transform: (CycleState) -> CycleState): Boolean = synchronized(lock) {
        val next = transform(current)
        if (next == current) return true
        if (!store.write(encode(next))) return false
        current = next
        true
    }

    companion object {
        internal fun encode(s: CycleState): String = buildString {
            append("active ").append(if (s.active) '1' else '0').append('\n')
            append("separation_held ").append(if (s.separationHeld) '1' else '0')
            for ((item, change) in s.changes) {
                append('\n')
                append("item ")
                append(item.key)
                append(' ')
                append(escape(change.before))
                append(' ')
                append(escape(change.after))
            }
        }

        internal fun decode(raw: String?): CycleState {
            if (raw.isNullOrBlank()) return CycleState()
            var active = false
            var sepHeld = false
            val map = linkedMapOf<Item, Change>()
            for (line in raw.lines()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val parts = trimmed.split(' ')
                when (parts.firstOrNull()) {
                    "active" -> active = parts.getOrNull(1) == "1"
                    "separation_held" -> sepHeld = parts.getOrNull(1) == "1"
                    "item" -> {
                        val item = parts.getOrNull(1)?.let(Item::byKey) ?: continue
                        val before = unescape(parts.getOrNull(2).orEmpty())
                        val after = unescape(parts.getOrNull(3).orEmpty())
                        map[item] = Change(before, after)
                    }
                }
            }
            return CycleState(active = active, separationHeld = sepHeld, changes = map)
        }

        private fun escape(s: String): String =
            s.replace("%", "%25").replace(" ", "%20").replace("\n", "%0A").replace("\r", "%0D")

        private fun unescape(s: String): String =
            s.replace("%0D", "\r").replace("%0A", "\n").replace("%20", " ").replace("%25", "%")
    }
}
