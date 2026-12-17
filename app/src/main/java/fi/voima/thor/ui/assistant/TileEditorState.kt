package fi.voima.thor.ui.assistant

import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.model.TileOrderState

internal data class TileCheckpoint(val order: TileOrderState, val page: Int)

/** A destination is provisional until the user places the tile. */
internal data class TileEditorState(
    val order: TileOrderState,
    val supported: Set<String>,
    val capacity: Int,
    val page: Int = 0,
    val placement: ToggleEdit? = null,
    val history: List<TileCheckpoint> = emptyList(),
    val origin: Int = page,
) {
    val keys = order.enabledKeys(supported)
    val preview = placement?.applyTo(keys) ?: keys
    val pages = TileOrder.pageCount(preview.size, capacity)
    val target = when (placement) {
        is ToggleEdit.Add -> placement.index
        is ToggleEdit.Move -> placement.to
        else -> null
    }
    val selected = target?.let(preview::getOrNull)

    fun pick(key: String): TileEditorState {
        if (key !in supported || key !in order.order) return this
        val index = keys.indexOf(key)
        val edit = if (index < 0) ToggleEdit.Add(key, (page * capacity).coerceAtMost(keys.size))
            else ToggleEdit.Move(key, index)
        return copy(placement = edit, origin = page).aim(if (index < 0) page * capacity else index)
    }

    fun aim(index: Int): TileEditorState {
        val i = index.coerceIn(0, preview.lastIndex.coerceAtLeast(0))
        val edit = when (placement) {
            is ToggleEdit.Add -> placement.copy(index = i)
            is ToggleEdit.Move -> placement.copy(to = i)
            else -> null
        }
        return copy(page = i / capacity, placement = edit)
    }

    fun cancel() = if (placement == null) this else copy(page = origin, placement = null)

    fun committed(next: TileOrderState, index: Int): TileEditorState {
        if (next == order) return cancel()
        return TileEditorState(next, supported, capacity, history = history + TileCheckpoint(order, cancel().page)).aim(index)
    }

    fun undo(): TileEditorState {
        val last = history.lastOrNull() ?: return this
        return TileEditorState(last.order, supported, capacity, history = history.dropLast(1)).aim(last.page * capacity)
    }

    fun sync(next: TileOrderState, available: Set<String>, perPage: Int): TileEditorState {
        val first = page * capacity
        if (order != next || supported != available) return TileEditorState(next, available, perPage).aim(first)
        if (capacity == perPage) return this
        return copy(capacity = perPage, origin = origin * capacity / perPage).aim(target ?: first)
    }
}
