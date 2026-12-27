package fi.voima.thor.panel.edit

import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelPreset
import fi.voima.thor.panel.model.PartEdge
import fi.voima.thor.panel.model.PartPage
import fi.voima.thor.panel.model.TileOrderState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What both screens show while the player arranges the panel. */
data class PanelEditState(
    val active: Boolean = false,
    /** The part with handles on the panel and its options on the top screen. */
    val selected: PanelPart? = null,
    /** The layout under the finger while a part moves or is resized; null when nothing does. */
    val layout: PanelLayout? = null,
    val moving: PanelPart? = null,
    /** The page [moving] came from, and the one it goes to when the bar's spot for it is under the finger. */
    val movingFrom: Int? = null,
    val movingTo: Int? = null,
    val movingTile: String? = null,
    /** The tile the player tapped: outlined on the panel, with its choices on the top screen. */
    val chosenTile: String? = null,
    /** What is held is over the bar: letting go takes it off the panel. */
    val removing: Boolean = false,
    /** The tiles by page, with the empty pages the player added. */
    val tilePages: List<List<String>> = emptyList(),
    val tilePage: Int = 0,
    val canUndo: Boolean = false,
) {
    val busy: Boolean get() = moving != null || movingTile != null
}

/** Everything one step back restores. */
data class PanelEditSnapshot(val layout: PanelLayout, val tiles: TileOrderState, val details: List<Boolean>)

/** Where the editor reads and saves. Each change is saved at once, so the panel keeps it however editing ends. */
interface PanelEditStore {
    var layout: PanelLayout

    /** The tiles the panel shows now, in pages. */
    fun tilePages(layout: PanelLayout = this.layout): List<List<String>>
    fun saveTilePages(pages: List<List<String>>)
    fun snapshot(): PanelEditSnapshot
    fun restore(snapshot: PanelEditSnapshot)
}

/**
 * Arranging the bottom panel. The panel itself takes the dragging and the top screen the picking, so both call this one
 * object, on the main thread.
 */
class PanelEditor(private val store: PanelEditStore) {
    private val _state = MutableStateFlow(PanelEditState())
    val state: StateFlow<PanelEditState> = _state.asStateFlow()

    private val undo = ArrayDeque<PanelEditSnapshot>()
    private var before: PanelEditSnapshot? = null

    /** The layout without what is held, and the box a held part came from. */
    private var base: PanelLayout = store.layout
    private var target: Any? = null
    private var tilesBefore: List<List<String>> = emptyList()

    fun open(selected: PanelPart? = null, tile: String? = null) {
        undo.clear()
        _state.value = PanelEditState(active = true, selected = selected, tilePages = store.tilePages())
        if (tile != null) showTile(tile)
    }

    fun close() {
        cancel()
        undo.clear()
        _state.value = PanelEditState()
    }

    fun select(part: PanelPart?) = _state.update { it.copy(selected = part, chosenTile = null) }

    // ---- Parts ----

    fun startMove(part: PanelPart) = hold { it.copy(selected = part, moving = part, movingFrom = store.layout.pageOf(part)) }

    /** The held part's top left cell is at [x], [y] of [page]. */
    fun moveTo(page: Int, x: Int, y: Int) {
        val part = _state.value.moving ?: return
        val from = base.placed(part) ?: return
        val at = Triple(page, x.coerceIn(0, PanelGrid.COLUMNS - from.w), y.coerceIn(0, PanelGrid.ROWS - from.h))
        if (target == at) return
        target = at
        val pages = base.parts.map { p -> p.filter { it.part != part } }
        val home = from.takeIf { base.pageOf(part) == page }
        val room = PanelGrid.place(pages[page], from.copy(x = at.second, y = at.third), home)
        show(room?.let { pages.with(page, it) } ?: _state.value.layout?.parts ?: base.parts)
    }

    /** Whether what is held is over the bar. The panel closes the gap already, so letting go shows no surprise. */
    fun overBar(over: Boolean) {
        val s = _state.value
        if (s.removing == over) return
        target = null
        _state.update { it.copy(removing = over) }
        if (over && s.moving != null) show(base.parts.map { p -> p.filter { it.part != s.moving } })
    }

    /** The held part is over the bar's spot for [page]: it goes to the first place that has room there. */
    fun overPage(page: Int?) {
        val s = _state.value
        val part = s.moving ?: return
        if (s.movingTo == page) return
        target = null
        _state.update { it.copy(movingTo = page) }
        if (page == null) return
        val pages = base.parts.map { p -> p.filter { it.part != part } }
        val from = base.placed(part) ?: return
        val free = PanelGrid.free(pages[page], from) ?: PanelGrid.add(pages[page], part)
        if (free != null) show(pages.with(page, free))
    }

    fun startStretch(part: PanelPart) = hold { it.copy(selected = part) }

    fun stretch(edge: PartEdge, dx: Int, dy: Int) {
        val part = _state.value.selected ?: return
        val page = base.pageOf(part) ?: return
        val was = base.placed(part) ?: return
        val now = PanelGrid.pulled(was, edge, dx, dy)
        if (target == now) return
        target = now
        PanelGrid.stretch(base.parts[page], was, now, edge)?.let { show(base.parts.with(page, it)) }
    }

    /** Lets go of a part or a tile, and saves. */
    fun drop() {
        val s = _state.value
        val start = before ?: return
        before = null
        val tile = s.movingTile
        if (tile != null) {
            var pages = if (s.removing) s.tilePages.map { it - tile } else s.tilePages
            // A page made on the way and left again goes away.
            while (pages.size > tilesBefore.size && pages.last().isEmpty()) pages = pages.dropLast(1)
            if (pages != tilesBefore && pages.any { it.isNotEmpty() }) saveTiles(pages) else _state.update { it.copy(tilePages = tilesBefore) }
        } else {
            s.layout?.let { store.layout = it }
        }
        _state.update {
            it.copy(
                layout = null, moving = null, movingFrom = null, movingTo = null, movingTile = null, removing = false,
                selected = if (s.removing && tile == null) null else it.selected,
            )
        }
        settle(start)
    }

    /** Puts what is held back where it was. */
    fun cancel() {
        before = null
        _state.update {
            it.copy(
                layout = null, moving = null, movingFrom = null, movingTo = null, movingTile = null, removing = false,
                tilePages = if (it.movingTile != null) tilesBefore else it.tilePages,
            )
        }
        showTilePage(_state.value.tilePage)
    }

    fun add(part: PanelPart, page: Int) = change {
        val parts = store.layout.parts
        PanelGrid.add(parts[page], part)?.let {
            store.layout = store.layout.withPages(parts.with(page, it))
            select(part)
        }
    }

    fun remove(part: PanelPart) = change {
        store.layout = store.layout.withPages(store.layout.parts.map { p -> p.filter { it.part != part } })
        select(null)
    }

    fun fillGaps(page: Int) = change {
        val parts = store.layout.parts
        store.layout = store.layout.withPages(parts.with(page, PanelGrid.fillGaps(parts[page])))
    }

    fun use(preset: PanelPreset) = change {
        store.layout = preset.over(store.layout)
        _state.update { s -> s.copy(selected = s.selected?.takeIf { it in store.layout }, tilePage = 0) }
    }

    /** Any other change that Undo should take back. */
    fun change(block: () -> Unit) {
        val start = store.snapshot()
        block()
        settle(start)
    }

    // ---- Tiles ----

    fun showTilePage(page: Int) = _state.update { it.copy(tilePage = page.coerceIn(0, it.tilePages.lastIndex.coerceAtLeast(0))) }

    /** Turns to the page [tile] is on; false when it isn't on the panel. */
    fun showTile(tile: String): Boolean {
        val page = _state.value.tilePages.indexOfFirst { tile in it }
        if (page >= 0) _state.update { it.copy(selected = PanelPart.TILES, tilePage = page) }
        return page >= 0
    }

    /** Picks [tile] out, or nothing. */
    fun chooseTile(tile: String?) {
        if (tile == null || showTile(tile)) _state.update { it.copy(chosenTile = tile) }
    }

    fun addTilePage() = _state.update {
        if (it.tilePages.size >= MAX_TILE_PAGES) it
        else it.copy(tilePages = it.tilePages + listOf(emptyList()), tilePage = it.tilePages.size)
    }

    fun startTile(tile: String) = hold { s ->
        tilesBefore = s.tilePages
        s.copy(movingTile = tile, chosenTile = null)
    }

    /** The held tile is at [index] of the page that shows. */
    fun tileTo(index: Int) = _state.update { s ->
        val tile = s.movingTile ?: return
        s.copy(tilePages = moved(tilesBefore, tile, s.tilePage, index, s.tilePages.size))
    }

    /** Puts the held tile at the end of [page]; the one after the last is a new page. */
    fun tileToPage(page: Int) {
        val s = _state.value
        val tile = s.movingTile ?: return
        if (page < 0 || page > s.tilePages.size) return
        // A last page with only the held tile is already the new one.
        val to = if (page == s.tilePages.size && s.tilePages.last().all { it == tile }) s.tilePages.lastIndex else page
        if (to == s.tilePage && tile in s.tilePages[to]) return
        if (to == s.tilePages.size) addTilePage() else showTilePage(to)
        if (_state.value.tilePage == to) tileTo(Int.MAX_VALUE)
    }

    /** Moves [tile] to the end of [page] at once, or to a new page after the last. */
    fun moveTile(tile: String, page: Int) = change {
        val pages = _state.value.tilePages
        val from = pages.indexOfFirst { tile in it }
        if (from < 0 || from == page || page !in 0..pages.size || page >= MAX_TILE_PAGES) return@change
        if (page == pages.size && pages[from].size == 1 && from == pages.lastIndex) return@change
        saveTiles(moved(pages, tile, page, Int.MAX_VALUE, maxOf(pages.size, page + 1)))
        showTilePage(page)
    }

    /**
     * [pages] with [tile] at [index] of page [to], [count] pages in all. On a full page the last tile takes the place
     * [tile] came from, so no other page changes.
     */
    private fun moved(pages: List<List<String>>, tile: String, to: Int, index: Int, count: Int): List<List<String>> {
        val from = pages.indexOfFirst { tile in it }
        val hole = pages.getOrNull(from)?.indexOf(tile) ?: 0
        val out = List(maxOf(count, pages.size)) { i -> pages.getOrElse(i) { emptyList() }.minus(tile).toMutableList() }
        val page = out[to]
        if (from >= 0 && from != to && page.size >= store.layout.perPage) {
            val last = page.removeAt(page.lastIndex)
            out[from].add(hole.coerceAtMost(out[from].size), last)
        }
        page.add(index.coerceIn(0, page.size), tile)
        return out
    }

    /** Adds [tile] to the page that shows, or to the next one with room. */
    fun addTile(tile: String) = change {
        val s = _state.value
        val per = store.layout.perPage
        val pages = s.tilePages.toMutableList()
        var page = (s.tilePage..pages.lastIndex).firstOrNull { pages[it].size < per } ?: -1
        if (page < 0) {
            page = pages.size
            pages += emptyList<String>()
        }
        pages[page] = pages[page] + tile
        saveTiles(pages)
        showTilePage(page)
    }

    /** Takes [tile] off the panel, unless it is the last one. */
    fun removeTile(tile: String) = change {
        val pages = _state.value.tilePages.map { it - tile }
        if (pages.any { it.isNotEmpty() }) {
            saveTiles(pages)
            _state.update { s -> s.copy(chosenTile = s.chosenTile.takeIf { it != tile }) }
        }
    }

    fun undo() {
        val last = undo.removeLastOrNull() ?: return
        store.restore(last)
        _state.update { s ->
            s.copy(
                selected = s.selected?.takeIf { it in store.layout }, tilePages = store.tilePages(),
                chosenTile = null, canUndo = undo.isNotEmpty(),
            )
        }
        showTilePage(_state.value.tilePage)
    }

    // ---- Bookkeeping ----

    private fun hold(start: (PanelEditState) -> PanelEditState) {
        if (before != null || !_state.value.active) return
        before = store.snapshot()
        base = store.layout
        target = null
        _state.update(start)
    }

    private fun show(pages: List<PartPage>) = _state.update { it.copy(layout = base.withPages(pages)) }

    /** Empty pages live only here until something is on them. */
    private fun saveTiles(pages: List<List<String>>) {
        store.saveTilePages(pages)
        _state.update { it.copy(tilePages = pages) }
    }

    /** Remembers the step from [start], unless nothing changed, and lays the tiles out again when their box did. */
    private fun settle(start: PanelEditSnapshot) {
        val now = store.snapshot()
        if (now != start) {
            undo.addLast(start)
            if (undo.size > MAX_UNDO) undo.removeFirst()
        }
        if (now.layout.perPage != start.layout.perPage || now.tiles != start.tiles && !sameTiles()) {
            _state.update { it.copy(tilePages = store.tilePages()) }
        }
        _state.update { it.copy(canUndo = undo.isNotEmpty()) }
        showTilePage(_state.value.tilePage)
    }

    private fun sameTiles() = _state.value.tilePages.filter { it.isNotEmpty() } == store.tilePages()

    private fun List<PartPage>.with(page: Int, parts: PartPage): List<PartPage> = mapIndexed { i, p -> if (i == page) parts else p }

    companion object {
        private const val MAX_UNDO = 30
        const val MAX_TILE_PAGES = 8
    }
}
