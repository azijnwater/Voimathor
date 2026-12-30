package fi.voima.thor.replay

import fi.voima.thor.R
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.str
import fi.voima.thor.panel.model.GateShortcut
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.helper.HoldCombo
import org.json.JSONArray
import org.json.JSONObject

/**
 * One controller shortcut: press [buttons], and nothing else with them, to run [action]. [holdMs] is for a hold. Only a
 * single button can be pressed twice.
 */
data class ControllerShortcut(
    val id: Int,
    val action: ShortcutPick,
    val buttons: Set<Int>,
    val press: ButtonPress = ButtonPress.HOLD,
    val holdMs: Int = DEFAULT_HOLD_MS,
) {
    companion object {
        const val DEFAULT_HOLD_MS = 600
        const val MIN_HOLD_MS = 300
        const val MAX_HOLD_MS = 2_000
        const val HOLD_STEP_MS = 100
    }
}

/**
 * The controller shortcuts' buttons, checks and storage. The root helper times the combos (power/helper/Buttons.kt).
 */
object CaptureShortcuts {
    /** Bindable buttons, in the order chips show them. Linux key codes, as the helper reads them. */
    val LABELS: Map<Int, String> get() = linkedMapOf(
        304 to "A", 305 to "B", 307 to "X", 308 to "Y",
        310 to "L1", 311 to "R1", 312 to "L2", 313 to "R2",
        314 to "Select", 315 to "Start", 317 to "L3", 318 to "R3",
        544 to str(R.string.up), 545 to str(R.string.down), 546 to str(R.string.left_2), 547 to str(R.string.right),
        KEY_BACK to str(R.string.back), KEY_HOME to str(R.string.home), KEY_AYN to "AYN",
    )

    const val KEY_BACK = InputDeviceList.KEY_BACK
    const val KEY_HOME = InputDeviceList.KEY_HOME
    const val KEY_AYN = InputDeviceList.KEY_F24
    val BUTTONS: Set<Int> = LABELS.keys

    /** At most this many buttons in one combo. */
    const val MAX_BUTTONS = 4

    /** "Select + Start", in chip order. */
    fun label(buttons: Set<Int>, name: (Int) -> String = { LABELS[it] ?: "$it" }): String =
        sorted(buttons).joinToString(" + ", transform = name).ifEmpty { str(R.string.no_buttons) }

    fun sorted(buttons: Set<Int>): List<Int> {
        val order = LABELS.keys.toList()
        return buttons.sortedBy { order.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
    }

    fun holdLabel(ms: Int): String = str(R.string.x_s, "%.1f".format(java.util.Locale.US, ms / 1000.0))

    /** From letting go of a button to pressing it again. Longer is easier to hit, and a single press of Home waits as long. */
    const val TWICE_MS = 300L

    /** For Home where the Thor asks for two presses anyway, so nothing waits for the second. */
    const val HOME_TWICE_MS = 600L

    /** What the helper times. [homeNeedsTwo]: one press of Home does nothing on this Thor. */
    fun combos(list: List<ControllerShortcut>, homeNeedsTwo: Boolean = false): List<HoldCombo> =
        timed(list, homeNeedsTwo).map {
            HoldCombo(
                it.id, it.buttons, ms(it, list, homeNeedsTwo), it.press,
                eager = it.press == ButtonPress.CLICK && it.action.action == ShortcutAction.RECENT_APPS,
            )
        }

    /** The same shortcuts for the gate, which keeps their buttons from the game. */
    fun gated(list: List<ControllerShortcut>, homeNeedsTwo: Boolean): List<GateShortcut> =
        timed(list, homeNeedsTwo).map { GateShortcut(it.buttons, it.press, ms(it, list, homeNeedsTwo), left = it.action.action == ShortcutAction.LEAVE) }

    /**
     * Without the ones that would only hold up a press: "Nothing" on two presses of buttons that do something on one, and
     * a hold or two presses left to other apps where they get the single press as well.
     */
    private fun timed(list: List<ControllerShortcut>, homeNeedsTwo: Boolean) = list.filter {
        val pressRuns = find(list, it.buttons, ButtonPress.CLICK).let { click -> click != null && !click.left }
        when {
            it.buttons.isEmpty() -> false
            it.left -> it.press != ButtonPress.CLICK && it.buttons.size == 1 && if (it.buttons == HOME) !homeLeft(list, homeNeedsTwo) else pressRuns
            else -> !(it.press == ButtonPress.TWICE && it.action.action == ShortcutAction.NOTHING && pressRuns)
        }
    }

    private val ControllerShortcut.left get() = action.action == ShortcutAction.LEAVE
    private val HOME = setOf(KEY_HOME)

    /** A single press of Home is left to other apps. Where the Thor wants two presses, two of them are two single ones. */
    fun homeLeft(list: List<ControllerShortcut>, homeNeedsTwo: Boolean): Boolean {
        val click = find(list, HOME, ButtonPress.CLICK)
        return click?.left == true || homeNeedsTwo && click == null && find(list, HOME, ButtonPress.TWICE)?.left == true
    }

    /** Some way to press Home is left to other apps, so the Thor's own Home Lock has to stay as the player set it. */
    fun leavesHome(list: List<ControllerShortcut>): Boolean = list.any { it.left && it.buttons == HOME }

    /** Whether [list] has something to run or to keep from the Thor. */
    fun anyRuns(list: List<ControllerShortcut>): Boolean = list.any { !it.left }

    private fun ms(s: ControllerShortcut, list: List<ControllerShortcut>, homeNeedsTwo: Boolean): Long = when (s.press) {
        ButtonPress.CLICK -> 0L
        ButtonPress.HOLD -> s.holdMs.toLong()
        ButtonPress.TWICE -> if (homeNeedsTwo && s.buttons == setOf(KEY_HOME) && find(list, s.buttons, ButtonPress.CLICK) == null) HOME_TWICE_MS else TWICE_MS
    }

    /** The code the same physical button has in the other controller layout: AYN swaps A with B and X with Y. */
    fun swapped(code: Int): Int = SWAPPED[code] ?: code

    private val SWAPPED = mapOf(304 to 305, 305 to 304, 307 to 308, 308 to 307)

    fun find(list: List<ControllerShortcut>, buttons: Set<Int>, press: ButtonPress): ControllerShortcut? =
        list.firstOrNull { it.buttons == buttons && it.press == press }

    /** [list] with [pick] on [buttons], in place of what was there; null takes it away. */
    fun with(list: List<ControllerShortcut>, buttons: Set<Int>, press: ButtonPress, pick: ShortcutPick?, holdMs: Int): List<ControllerShortcut> {
        val old = find(list, buttons, press)
        return when {
            pick == null -> list - listOfNotNull(old).toSet()
            old != null -> list.map { if (it === old) it.copy(action = pick, holdMs = clampHold(holdMs)) else it }
            else -> list + ControllerShortcut(nextId(list), pick, buttons, press, clampHold(holdMs))
        }
    }

    fun nextId(list: List<ControllerShortcut>): Int = (list.maxOfOrNull { it.id } ?: 0) + 1

    fun encode(list: List<ControllerShortcut>): String = JSONArray().apply {
        list.forEach { s ->
            put(
                JSONObject().put("id", s.id).put("action", s.action.encode()).put("buttons", JSONArray(sorted(s.buttons)))
                    .put("holdMs", s.holdMs).put("press", s.press.name),
            )
        }
    }.toString()

    /** Shortcuts from [json]; anything unreadable, unknown or unbindable is dropped. */
    fun decode(json: String?): List<ControllerShortcut> {
        val arr = json?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        val out = mutableListOf<ControllerShortcut>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val action = ShortcutPick.decode(o.optString("action")) ?: continue
            val b = o.optJSONArray("buttons") ?: continue
            val buttons = (0 until b.length()).map { b.optInt(it) }.filter { it in BUTTONS }.toSet()
            // Builds from before the choice wrote `twice`, or nothing for a hold.
            val press = ButtonPress.entries.firstOrNull { it.name == o.optString("press") } ?: if (o.optBoolean("twice")) ButtonPress.TWICE else ButtonPress.HOLD
            if (buttons.isEmpty() || buttons.size > MAX_BUTTONS || press == ButtonPress.TWICE && buttons.size > 1 || find(out, buttons, press) != null) continue
            val id = o.optInt("id", 0).takeIf { it > 0 && out.none { s -> s.id == it } } ?: nextId(out)
            out += ControllerShortcut(id, action, buttons, press, clampHold(o.optInt("holdMs", ControllerShortcut.DEFAULT_HOLD_MS)))
        }
        return out
    }

    fun clampHold(ms: Int): Int {
        val clamped = ms.coerceIn(ControllerShortcut.MIN_HOLD_MS, ControllerShortcut.MAX_HOLD_MS)
        val stepped = (clamped + ControllerShortcut.HOLD_STEP_MS / 2) / ControllerShortcut.HOLD_STEP_MS * ControllerShortcut.HOLD_STEP_MS
        return stepped.coerceIn(ControllerShortcut.MIN_HOLD_MS, ControllerShortcut.MAX_HOLD_MS)
    }

    /**
     * The single-button holds of the first version (one key code each, held 0.8 s), as shortcuts. A button that can't
     * be used is dropped.
     */
    fun fromOldHolds(replayHold: Int, shotHold: Int): List<ControllerShortcut> {
        val out = mutableListOf<ControllerShortcut>()
        if (replayHold in BUTTONS) out += ControllerShortcut(1, ShortcutPick(ShortcutAction.SAVE_CLIP), setOf(replayHold), holdMs = OLD_HOLD_MS)
        if (shotHold in BUTTONS && shotHold != replayHold) out += ControllerShortcut(nextId(out), ShortcutPick(ShortcutAction.SCREENSHOT), setOf(shotHold), holdMs = OLD_HOLD_MS)
        return out
    }

    private const val OLD_HOLD_MS = 800
}
