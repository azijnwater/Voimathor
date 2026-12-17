package fi.voima.thor.ui.assistant

/**
 * Quick-toggle bookkeeping for the Thor panel toggle editor (plain functions, no UI).
 */
internal class QuickToggleModel(s: PanelSettingsSnapshot) {
    /** Keys of the tiles the panel shows, in panel order. */
    val activeKeys: List<String> = s.tileOrder.enabledKeys(s.availableTileKeys)

    companion object {
        fun activeKeys(order: List<String>, disabled: Set<String>, supported: Set<String>): List<String> =
            order.filter { key -> key in supported && key !in disabled }
    }
}

/**
 * A provisional placement on the editor's board, named by tile key so it still means the same thing when applied to a
 * newer order. [applyTo] gives the order the board previews before the placement is committed.
 */
internal sealed interface ToggleEdit {
    /** Puts [key] on the panel at [index] (clamped; past the end appends). */
    data class Add(val key: String, val index: Int) : ToggleEdit
    data class Move(val key: String, val to: Int) : ToggleEdit

    fun applyTo(keys: List<String>): List<String> = when (this) {
        is Add -> if (key in keys) keys else keys.toMutableList().apply { add(index.coerceIn(0, size), key) }
        is Move -> {
            val from = keys.indexOf(key)
            if (from < 0) keys else keys.toMutableList().apply { add(to.coerceIn(0, lastIndex), removeAt(from)) }
        }
    }
}
