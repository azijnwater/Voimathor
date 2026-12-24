package fi.voima.thor.sleep

import fi.voima.thor.core.str
import fi.voima.thor.R
import android.content.Context
import android.content.SharedPreferences

/** What sleep can change and give back. Restore runs in [restoreOrder]; apps are given back after the radios. */
enum class Item(val label: String) {
    GAME("Paused game"),
    APPS("Paused apps"),
    BATTERY_SAVER("Battery Saver"),
    SAVER_THEME("Dark theme with Battery Saver"),
    BLUETOOTH("Bluetooth"),
    WIFI("Wi-Fi"),
    LOCATION("Location"),
    WIFI_SCAN("Wi-Fi scanning"),
    BLUETOOTH_SCAN("Bluetooth scanning"),
    DEEP_DOZE("Deep Doze"),
    DOZE_WINDOWS("Deep Doze"),
    CHARGING_SEPARATION("Direct Power Supply"),
    SYNCTHING("Syncthing-Fork"),
    BASICSYNC("BasicSync"),
    TAILSCALE("Tailscale"),
    KEYMAPPER("Key Mapper");

    companion object {
        val SWITCHES = listOf(BATTERY_SAVER, SAVER_THEME, BLUETOOTH, WIFI, LOCATION, WIFI_SCAN, BLUETOOTH_SCAN)

        /** Go off and on with their radio, so the log says nothing about them. */
        val PART_OF_A_RADIO = setOf(WIFI_SCAN, BLUETOOTH_SCAN)

        /** "Wi-Fi, Deep Doze": each label once, for the pending-restore line. */
        fun labels(items: List<Item>) = items.map { it.label }.distinct().joinToString(", ")

        /** [labels] in the player's language, for the Sleep page. */
        fun shown(items: List<Item>) = items.map { item ->
            when (item) {
                GAME -> str(R.string.paused_game)
                APPS -> str(R.string.paused_apps)
                BATTERY_SAVER -> str(R.string.battery_saver)
                SAVER_THEME -> str(R.string.dark_theme_with_battery_saver)
                BLUETOOTH -> str(R.string.bluetooth)
                LOCATION -> str(R.string.location)
                WIFI_SCAN -> str(R.string.wi_fi_scanning)
                BLUETOOTH_SCAN -> str(R.string.bluetooth_scanning)
                DEEP_DOZE, DOZE_WINDOWS -> str(R.string.keep_apps_from_waking_it)
                CHARGING_SEPARATION -> str(R.string.direct_power_supply)
                else -> item.label
            }
        }.distinct().joinToString(str(R.string.list_separator))
    }
}

/** One change sleep made: the state before it and the state it set. Switches use [ON] and [OFF]. */
data class Change(val earlier: String, val setTo: String) {
    companion object {
        const val ON = "on"
        const val OFF = "off"
        fun state(on: Boolean) = if (on) ON else OFF
    }
}

/**
 * The persisted cycle record, the single source of truth for what to give back.
 * [active] means a cycle has started (past its conditions) and the Thor has not really woken since.
 * [separationHeld] means the closed lid still wants charging separation off: its entry lives with the lid, not the
 * cycle, so it is neither the cycle's to give back nor a pending restore. Every other entry left while not active is.
 */
data class CycleState(
    val active: Boolean = false,
    val changes: Map<Item, Change> = emptyMap(),
    val separationHeld: Boolean = false,
) {
    private val cycleItems: Set<Item>
        get() = if (separationHeld) changes.keys - Item.CHARGING_SEPARATION else changes.keys

    /** The cycle has something to finish or give back. */
    val exists: Boolean get() = active || cycleItems.isNotEmpty()
    val pending: List<Item> get() = if (active) emptyList() else cycleItems.sortedBy { it.ordinal }
}

/** Where [CycleState] lives between process starts. [save] must be durable when it returns. */
interface CycleStore {
    fun load(): CycleState
    fun save(state: CycleState): Boolean
}

/**
 * The live record. Every write goes to the store before the caller makes the change it describes. The cycle thread
 * and the lid thread both write it, so writes are serialized and reads see the last whole state.
 */
class CycleRecord(private val store: CycleStore) {
    @Volatile var state: CycleState = store.load()
        private set

    val changes: Map<Item, Change> get() = state.changes

    @Synchronized fun put(item: Item, change: Change): Boolean = save(state.copy(changes = state.changes + (item to change)))
    @Synchronized fun remove(item: Item): Boolean {
        if (item !in state.changes) return true
        return save(state.copy(changes = state.changes - item, separationHeld = state.separationHeld && item != Item.CHARGING_SEPARATION))
    }
    @Synchronized fun setActive(active: Boolean): Boolean =
        if (state.active != active) save(state.copy(active = active)) else true
    @Synchronized fun setSeparationHeld(held: Boolean): Boolean =
        if (state.separationHeld != held) save(state.copy(separationHeld = held)) else true
    /** Ends the cycle's part. A separation entry the lid holds belongs to the lid thread and stays. */
    @Synchronized fun clear(): Boolean = save(
        if (state.separationHeld) CycleState(changes = state.changes.filterKeys { it == Item.CHARGING_SEPARATION }, separationHeld = true)
        else CycleState(),
    )

    private fun save(next: CycleState): Boolean {
        if (!store.save(next)) return false
        state = next
        return true
    }
}

/** [CycleStore] in its own SharedPreferences file, written with commit() so a crash right after still has it. */
class PrefsCycleStore(private val prefs: SharedPreferences) : CycleStore {
    override fun load(): CycleState = decode(prefs.getString(KEY, null))

    override fun save(state: CycleState): Boolean =
        prefs.edit().putString(KEY, encode(state)).commit()

    companion object {
        private const val KEY = "record"

        fun open(context: Context) =
            PrefsCycleStore(context.applicationContext.getSharedPreferences("voima_sleep_cycle", Context.MODE_PRIVATE))

        /** One line per entry, `ITEM earlier setTo`, after `active 0|1` and `separation_held 0|1`. States never contain whitespace. */
        fun encode(state: CycleState): String = buildString {
            append("active ").append(if (state.active) 1 else 0)
            append("\nseparation_held ").append(if (state.separationHeld) 1 else 0)
            state.changes.forEach { (item, c) -> append('\n').append("${item.name} ${c.earlier} ${c.setTo}") }
        }

        /** Unreadable lines are skipped: a damaged record must never stop sleep from starting. */
        fun decode(text: String?): CycleState {
            if (text.isNullOrBlank()) return CycleState()
            var active = false
            var held = false
            val changes = linkedMapOf<Item, Change>()
            for (line in text.lines()) {
                val parts = line.trim().split(' ')
                if (parts.size == 2 && parts[0] == "active") active = parts[1] == "1"
                if (parts.size == 2 && parts[0] == "separation_held") held = parts[1] == "1"
                if (parts.size != 3) continue
                val item = Item.entries.firstOrNull { it.name == parts[0] } ?: continue
                changes[item] = Change(parts[1], parts[2])
            }
            return CycleState(active, changes, held)
        }
    }
}
