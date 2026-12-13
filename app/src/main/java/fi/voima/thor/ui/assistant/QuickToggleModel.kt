package fi.voima.thor.ui.assistant

import fi.voima.thor.panel.model.PanelTile

/**
 * Quick-toggle bookkeeping for the Thor panel toggle editor (plain functions, no UI).
 */
internal class QuickToggleModel(s: PanelSettingsSnapshot) {
    val supportedTiles: List<PanelTile> = PanelTile.entries
    private val supportedKeys: Set<String> = PanelTile.allKeys

    /** Keys of the tiles the panel shows, in panel order. */
    val activeKeys: List<String> = activeKeys(s.tileOrder.order, s.tileOrder.disabled, supportedKeys)

    /** Whether "Reset" has anything to reset. */
    val isModified: Boolean = run {
        val currentOrder = s.tileOrder.order.filter { it in supportedKeys }
        val currentDisabled = s.tileOrder.disabled.intersect(supportedKeys)
        currentOrder != PanelTile.defaultOrder || currentDisabled != PanelTile.defaultDisabledKeys
    }

    companion object {
        fun activeKeys(
            order: List<String>,
            disabled: Set<String>,
            supported: Set<String> = PanelTile.allKeys,
        ): List<String> = order.filter { key ->
            key in supported && key !in disabled
        }
    }
}

/**
 * One change to the panel's toggles, named by tile key so it still means the same thing when applied to a newer order.
 * [applyTo] gives the order the editor shows straight away; [inverse] is what Undo applies.
 */
internal sealed interface ToggleEdit {
    /** Puts [key] on the panel at [index] (clamped; past the end appends). */
    data class Add(val key: String, val index: Int) : ToggleEdit
    data class Remove(val key: String) : ToggleEdit
    data class Move(val key: String, val to: Int) : ToggleEdit

    fun applyTo(keys: List<String>): List<String> = when (this) {
        is Add -> if (key in keys) keys else keys.toMutableList().apply { add(index.coerceIn(0, size), key) }
        is Remove -> keys - key
        is Move -> {
            val from = keys.indexOf(key)
            if (from < 0) keys else keys.toMutableList().apply { add(to.coerceIn(0, lastIndex), removeAt(from)) }
        }
    }

    /** The edit that takes [applyTo]`(before)` back to [before]. */
    fun inverse(before: List<String>): ToggleEdit = when (this) {
        is Add -> Remove(key)
        is Remove -> Add(key, before.indexOf(key))
        is Move -> Move(key, before.indexOf(key))
    }
}

/** Where the D-pad moves a lifted tile: one cell sideways or one row (of [columns]) up or down, across pages. */
internal fun stepTarget(index: Int, dx: Int, dy: Int, size: Int, columns: Int = 4): Int =
    (index + dx + dy * columns).coerceIn(0, size - 1)
