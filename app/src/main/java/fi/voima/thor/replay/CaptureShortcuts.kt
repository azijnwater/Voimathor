package fi.voima.thor.replay

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.power.helper.HoldCombo
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a controller shortcut does. New actions go here.
 */
enum class ShortcutAction(@StringRes private val labelRes: Int) {
    SAVE_CLIP(R.string.save_a_replay_clip),
    SCREENSHOT(R.string.take_a_screenshot);

    val label: String get() = str(labelRes)
}

/** One controller shortcut: hold [buttons] together, and nothing else, for [holdMs] to run [action]. */
data class ControllerShortcut(val id: Int, val action: ShortcutAction, val buttons: Set<Int>, val holdMs: Int = DEFAULT_HOLD_MS) {
    companion object {
        const val DEFAULT_HOLD_MS = 600
        const val MIN_HOLD_MS = 300
        const val MAX_HOLD_MS = 2_000
        const val HOLD_STEP_MS = 100
    }
}

/**
 * The controller shortcuts' buttons, checks and storage. The root helper times the combos (power/helper/Buttons.kt);
 * the Home (AYN) button is left out because the system and the panel already use it.
 */
object CaptureShortcuts {
    /** Bindable buttons, in the order chips show them. Linux key codes, as the helper reads them. */
    val LABELS: Map<Int, String> get() = linkedMapOf(
        304 to "A", 305 to "B", 307 to "X", 308 to "Y",
        310 to "L1", 311 to "R1", 312 to "L2", 313 to "R2",
        314 to "Select", 315 to "Start", 317 to "L3", 318 to "R3",
        544 to str(R.string.up), 545 to str(R.string.down), 546 to str(R.string.left_2), 547 to str(R.string.right),
        158 to str(R.string.back),
    )
    val BUTTONS: Set<Int> = LABELS.keys

    /** At most this many buttons in one combo. */
    const val MAX_BUTTONS = 4

    /** "Select + Start", in chip order. */
    fun label(buttons: Set<Int>): String = sorted(buttons).joinToString(" + ") { LABELS[it] ?: "$it" }.ifEmpty { str(R.string.no_buttons) }

    fun sorted(buttons: Set<Int>): List<Int> {
        val order = LABELS.keys.toList()
        return buttons.sortedBy { order.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
    }

    fun holdLabel(ms: Int): String = str(R.string.x_s, "%.1f".format(java.util.Locale.US, ms / 1000.0))

    /** What the helper times. */
    fun combos(list: List<ControllerShortcut>): List<HoldCombo> =
        list.filter { it.buttons.isNotEmpty() }.map { HoldCombo(it.id, it.buttons, it.holdMs.toLong()) }

    fun nextId(list: List<ControllerShortcut>): Int = (list.maxOfOrNull { it.id } ?: 0) + 1

    /** Why [candidate] can't be saved into [list], or null when it can. */
    fun problem(list: List<ControllerShortcut>, candidate: ControllerShortcut): String? {
        if (candidate.buttons.isEmpty()) return str(R.string.record_a_button_combination_first)
        val same = list.firstOrNull { it.id != candidate.id && it.buttons == candidate.buttons }
        return same?.let { str(R.string.x_is_already_set_to_x, label(it.buttons), it.action.label.replaceFirstChar(Char::lowercase)) }
    }

    /**
     * A warning when [buttons] overlap the quick-menu shortcut ([quickMenu], key codes), or null. The same buttons
     * or more open the quick menu too; fewer can fire while the quick-menu buttons go down one by one.
     */
    fun quickMenuClash(buttons: Set<Int>, quickMenu: Collection<Int>): String? {
        if (buttons.isEmpty() || quickMenu.isEmpty()) return null
        val menu = quickMenu.toSet()
        val name = fi.voima.thor.power.store.ShortcutButtons.label(quickMenu.toList())
        return when {
            buttons.containsAll(menu) -> str(R.string.the_quick_menu_also_opens_with_x_so_holding, name)
            menu.containsAll(buttons) -> str(R.string.part_of_the_quick_menu_shortcut_x_press, name)
            else -> null
        }
    }

    fun encode(list: List<ControllerShortcut>): String = JSONArray().apply {
        list.forEach { s ->
            put(JSONObject().put("id", s.id).put("action", s.action.name).put("buttons", JSONArray(sorted(s.buttons))).put("holdMs", s.holdMs))
        }
    }.toString()

    /** Shortcuts from [json]; anything unreadable, unknown or unbindable is dropped. */
    fun decode(json: String?): List<ControllerShortcut> {
        val arr = json?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        val out = mutableListOf<ControllerShortcut>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val action = ShortcutAction.entries.firstOrNull { it.name == o.optString("action") } ?: continue
            val b = o.optJSONArray("buttons") ?: continue
            val buttons = (0 until b.length()).map { b.optInt(it) }.filter { it in BUTTONS }.toSet()
            if (buttons.isEmpty() || buttons.size > MAX_BUTTONS || out.any { it.buttons == buttons }) continue
            val id = o.optInt("id", 0).takeIf { it > 0 && out.none { s -> s.id == it } } ?: nextId(out)
            out += ControllerShortcut(id, action, buttons, clampHold(o.optInt("holdMs", ControllerShortcut.DEFAULT_HOLD_MS)))
        }
        return out
    }

    fun clampHold(ms: Int): Int {
        val clamped = ms.coerceIn(ControllerShortcut.MIN_HOLD_MS, ControllerShortcut.MAX_HOLD_MS)
        val stepped = (clamped + ControllerShortcut.HOLD_STEP_MS / 2) / ControllerShortcut.HOLD_STEP_MS * ControllerShortcut.HOLD_STEP_MS
        return stepped.coerceIn(ControllerShortcut.MIN_HOLD_MS, ControllerShortcut.MAX_HOLD_MS)
    }

    /**
     * The single-button holds of the first version (one key code each, held 0.8 s), as shortcuts. Home is no longer
     * bindable, so a Home hold is dropped.
     */
    fun fromOldHolds(replayHold: Int, shotHold: Int): List<ControllerShortcut> {
        val out = mutableListOf<ControllerShortcut>()
        if (replayHold in BUTTONS) out += ControllerShortcut(1, ShortcutAction.SAVE_CLIP, setOf(replayHold), OLD_HOLD_MS)
        if (shotHold in BUTTONS && shotHold != replayHold) out += ControllerShortcut(nextId(out), ShortcutAction.SCREENSHOT, setOf(shotHold), OLD_HOLD_MS)
        return out
    }

    private const val OLD_HOLD_MS = 800
}
