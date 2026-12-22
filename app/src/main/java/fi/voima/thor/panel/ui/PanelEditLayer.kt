package fi.voima.thor.panel.ui

import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.edit.PanelEditState
import fi.voima.thor.panel.edit.PanelEditor
import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PartEdge
import kotlin.math.roundToInt

private const val HANDLE_REACH = 24
/** How long a held part waits at the side before the page turns. */
private const val TURN_MS = 350L
/** The same for a tile: longer at the side, where it also passes while it is only sorted, and short on a page number. */
private const val TILE_TURN_MS = 600L
private const val SPOT_MS = 180L
/** How far in from the side a held part turns the page. The bezel makes the last few millimetres hard to reach. */
private const val TURN_REACH = 22
/** The same inside the tile box, narrow enough to leave its outer tiles room. */
private const val TILE_TURN_REACH = 10
/** Zones of [Turning] from here up are the page numbers. */
private const val SPOTS = 10

private fun Rect.handle(edge: PartEdge) = Offset(
    if (edge.left) left else if (edge.right) right else center.x,
    if (edge.top) top else if (edge.bottom) bottom else center.y,
)

/** A small part has handles on its sides only, so its middle stays free to drag. */
private fun edgesOf(rect: Rect, tdp: Float): List<PartEdge> =
    if (minOf(rect.width, rect.height) < 120 * tdp) listOf(PartEdge.LEFT, PartEdge.TOP, PartEdge.RIGHT, PartEdge.BOTTOM)
    else PartEdge.entries

/** The cell at [at], staying with [last] a little past its edge, so a finger on the line between two doesn't flicker. */
private fun steady(at: Float, last: Int): Int = if (kotlin.math.abs(at - last) < 0.65f) last else at.roundToInt()

/** What the finger asks for beside the page: turn back (-1), on (1), a page by its number ([SPOTS] up) or nothing. */
private class Turning(private val startX: Float, private val slack: Float, val wait: (Int) -> Long = { TURN_MS }, val turn: (Int) -> Unit) {
    var side = 0
        private set
    var since = 0L
    private var away = false

    /** The finger is at [x], in the zone of side [zone]. Where it picked something up at a side counts once it moves out. */
    fun at(x: Float, zone: Int) {
        if (zone == 0) away = true
        val next = if (away || (x - startX) * zone > slack) zone else 0
        if (next != side) since = System.currentTimeMillis()
        side = next
    }
}

/** The next event of pointer [id]. Turns the page each time the finger stays at the side long enough. */
private suspend fun AwaitPointerEventScope.awaitTurning(turning: Turning, id: PointerId): PointerInputChange? {
    while (true) {
        val event = if (turning.side == 0) awaitPointerEvent() else {
            withTimeoutOrNull((turning.wait(turning.side) - (System.currentTimeMillis() - turning.since)).coerceAtLeast(1)) { awaitPointerEvent() }
        }
        if (event != null) return event.changes.firstOrNull { it.id == id }
        turning.turn(turning.side)
        turning.since = System.currentTimeMillis()
    }
}

/**
 * Takes every touch on the page while the player edits, and draws what only editing shows: the handles, the tile pages
 * and the held tile.
 */
@Composable
internal fun PanelEditLayer(
    state: ThorPanelUiState,
    page: Int,
    editor: PanelEditor,
    drag: PanelDrag,
    onSelectPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val haptics = LocalHapticFeedback.current
        val palette = LocalPanelPalette.current
        val tdp = with(density) { 1.tdp.toPx() }
        val geometry = remember(constraints, tdp) {
            PanelGeometry(Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()), PART_GAP * tdp)
        }
        var turnSide by remember { mutableIntStateOf(0) }
        var spotUnder by remember { mutableIntStateOf(-1) }
        val shownPage by rememberUpdatedState(page)
        val layout by rememberUpdatedState(state.layout)
        val selectPage by rememberUpdatedState(onSelectPage)

        fun rectOf(part: PanelPart, on: PanelLayout = layout): Rect? =
            on.parts[shownPage].firstOrNull { it.part == part }?.let(geometry::rect)
        fun board(rect: Rect) = TileBoard(rect.size, layout.shownColumns, layout.shownRows, tdp, editing = true)

        Box(
            Modifier.fillMaxSize().testTag(EDIT_LAYER_TAG).pointerInput(editor, geometry) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val edit = editor.state.value
                    val at = down.position
                    val selected = edit.selected
                    val selectedRect = selected?.let { rectOf(it) }

                    // A handle of the selected part comes first: it reaches over its neighbours.
                    // Inside the part it reaches less far, so a small part still moves when it is picked up.
                    // The open tile box keeps nearly all of its inside for its tiles.
                    val inset = if (selected == PanelPart.TILES) 6 * tdp else 14 * tdp
                    val edge = selectedRect?.takeIf { r -> !r.deflate(minOf(inset, r.minDimension * 0.16f)).contains(at) }?.let { rect ->
                        edgesOf(rect, tdp).map { it to (rect.handle(it) - at).getDistance() }
                            .minByOrNull { it.second }?.takeIf { it.second <= maxOf(HANDLE_REACH * tdp, 20.dp.toPx()) }?.first
                    }
                    if (selected != null && edge != null) {
                        editor.startStretch(selected)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            if (change == null) return@awaitEachGesture editor.cancel()
                            change.consume()
                            val by = change.position - at
                            editor.stretch(edge, (by.x / geometry.cell.width).roundToInt(), (by.y / geometry.cell.height).roundToInt())
                            if (!change.pressed) return@awaitEachGesture editor.drop()
                        }
                    }

                    val part = layout.parts[shownPage].firstOrNull { geometry.rect(it).contains(at) }
                    val tile = selectedRect?.takeIf { selected == PanelPart.TILES && it.contains(at) }?.let { rect ->
                        board(rect).takeIf { at.y - rect.top < it.height }?.let { b ->
                            edit.tilePages.getOrNull(edit.tilePage)?.getOrNull(b.indexAt(at - rect.topLeft))
                        }
                    }

                    // Beside a page number is a near miss, not a tap that closes the box.
                    val nearPages = selected == PanelPart.TILES && selectedRect != null && selectedRect.contains(at) &&
                        at.y > selectedRect.bottom - PAGE_BAR * tdp

                    // A tap selects; only a finger that moves picks something up.
                    var start = at
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        change.consume()
                        if (!change.pressed) {
                            when {
                                tile != null -> editor.chooseTile(tile.takeIf { it != edit.chosenTile })
                                nearPages -> Unit
                                edit.chosenTile != null && part?.part == PanelPart.TILES -> editor.chooseTile(null)
                                else -> editor.select(part?.part?.takeIf { it != selected })
                            }
                            return@awaitEachGesture
                        }
                        start = change.position
                        if ((start - at).getDistance() > viewConfiguration.touchSlop) break
                    }
                    if (part == null) return@awaitEachGesture

                    val home = geometry.rect(part)
                    val low = geometry.size.height + 12 * tdp
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (tile != null) {
                        val box = selectedRect
                        val board = board(box)
                        var index = board.indexAt(at - box.topLeft)
                        // The tile stays where the finger took hold of it, and where it is seen is where it goes.
                        val hold = box.topLeft + board.offset(index) + Offset(board.cell.width / 2, board.cell.height / 2) - at
                        editor.startTile(tile)
                        val turning = Turning(at.x, 8 * tdp, { if (it >= SPOTS) SPOT_MS else TILE_TURN_MS }) { zone ->
                            val s = editor.state.value
                            val to = if (zone >= SPOTS) zone - SPOTS else s.tilePage + zone
                            if (zone >= SPOTS || to in s.tilePages.indices) {
                                editor.tileToPage(to)
                                index = -1
                            }
                        }
                        var position = start
                        try {
                            while (true) {
                                drag.tile = position + hold
                                val spots = TilePageSpots(box, editor.state.value.tilePages.size, tdp)
                                val spot = spots.at(position)
                                spotUnder = spot ?: -1
                                val over = spot == null && position.y > low
                                editor.overBar(over)
                                val reach = TILE_TURN_REACH * tdp
                                val zone = when {
                                    spot != null -> SPOTS + spot
                                    over -> 0
                                    position.x < box.left + reach -> -1
                                    position.x > box.right - reach -> 1
                                    else -> 0
                                }
                                turning.at(position.x, zone)
                                if (!over && zone == 0) {
                                    index = board.indexAt(drag.tile - box.topLeft, index)
                                    editor.tileTo(index)
                                }
                                val change = awaitTurning(turning, down.id) ?: return@awaitEachGesture editor.cancel()
                                change.consume()
                                position = change.position
                                if (!change.pressed) {
                                    // Letting go on a number counts without the wait.
                                    spots.at(position)?.let(editor::tileToPage)
                                    return@awaitEachGesture editor.drop()
                                }
                            }
                        } finally {
                            spotUnder = -1
                        }
                    }

                    drag.picked = part
                    drag.part = home.topLeft + (start - at)
                    editor.startMove(part.part)
                    val turning = Turning(at.x, 8 * tdp) { by ->
                        val to = shownPage + by
                        if (to in 0 until PanelGrid.PAGES) selectPage(to)
                    }
                    var position = start
                    val otherPage = PanelGrid.PAGES - 1 - shownPage
                    var column = part.x
                    var row = part.y
                    try {
                        while (true) {
                            drag.part = home.topLeft + (position - at)
                            val onBar = position.y > low
                            // The bar has two spots: the other page on the left, off the panel on the right.
                            val onPageSpot = onBar && position.x < geometry.size.width / 2
                            val over = onBar && !onPageSpot
                            editor.overBar(over)
                            editor.overPage(otherPage.takeIf { onPageSpot })
                            if (onPageSpot && shownPage != otherPage) selectPage(otherPage)
                            val zone = if (onBar) 0 else if (position.x < TURN_REACH * tdp && shownPage > 0) -1
                                else if (position.x > geometry.size.width - TURN_REACH * tdp && shownPage < PanelGrid.PAGES - 1) 1 else 0
                            turning.at(position.x, zone)
                            turnSide = turning.side
                            column = steady(drag.part.x / geometry.cell.width, column)
                            row = steady(drag.part.y / geometry.cell.height, row)
                            if (!onBar) editor.moveTo(shownPage, column, row)
                            val change = awaitTurning(turning, down.id) ?: return@awaitEachGesture editor.cancel()
                            change.consume()
                            position = change.position
                            if (!change.pressed) return@awaitEachGesture editor.drop()
                        }
                    } finally {
                        turnSide = 0
                    }
                }
            },
        )

        val edit = state.edit
        val selectedRect = edit.selected?.let { rectOf(it, state.layout) }
        val holding = edit.moving != null
        Canvas(Modifier.fillMaxSize()) {
            val corner = CornerRadius(20 * tdp)
            if (selectedRect != null && !holding) {
                drawRoundRect(palette.accent, selectedRect.topLeft, selectedRect.size, corner, style = Stroke(3 * tdp))
                for (edge in edgesOf(selectedRect, tdp)) {
                    val side = (edge.left || edge.right) != (edge.top || edge.bottom)
                    val size = when {
                        !side -> Size(17 * tdp, 17 * tdp)
                        edge.left || edge.right -> Size(11 * tdp, 32 * tdp)
                        else -> Size(32 * tdp, 11 * tdp)
                    }
                    val topLeft = selectedRect.handle(edge) - Offset(size.width / 2, size.height / 2)
                    val round = CornerRadius(size.minDimension / 2)
                    drawRoundRect(Color.White, topLeft, size, round)
                    drawRoundRect(palette.accent, topLeft, size, round, style = Stroke(3.5f * tdp))
                }
            }
            if (turnSide != 0) {
                val x = if (turnSide < 0) 0f else this.size.width - 7 * tdp
                drawRoundRect(palette.accent.copy(alpha = 0.6f), Offset(x, 0f), Size(7 * tdp, this.size.height), CornerRadius(4 * tdp))
            }
        }
        if (edit.selected == PanelPart.TILES && selectedRect != null && !holding) {
            TilePageBar(edit, editor, TilePageSpots(selectedRect, edit.tilePages.size, tdp), spotUnder)
        }
        val held = edit.movingTile?.let { key -> state.quickTiles.firstOrNull { it.tile.key == key } }
        if (held != null && selectedRect != null) {
            val cell = board(selectedRect).cell
            Box(
                Modifier.layout { m, c ->
                    val p = m.measure(Constraints.fixed(cell.width.roundToInt(), cell.height.roundToInt()))
                    layout(c.maxWidth, c.maxHeight) {
                        p.placeWithLayer((drag.tile - Offset(cell.width / 2, cell.height / 2)).rounded()) {
                            val scale = if (edit.removing) 0.7f else 1.12f
                            scaleX = scale
                            scaleY = scale
                        }
                    }
                },
                contentAlignment = Alignment.Center,
            ) { QuickTile(held, cell, state.layout.namesShown, canFocus = false, onClick = {}) }
        }
    }
}

/** The numbered tile pages and "+" at the foot of the open tile box. While a tile is held they are places to drop it. */
@Composable
private fun TilePageBar(edit: PanelEditState, editor: PanelEditor, spots: TilePageSpots, under: Int) {
    val palette = LocalPanelPalette.current
    repeat(spots.count) { i ->
        val new = i == edit.tilePages.size
        val on = i == edit.tilePage || i == under
        val fill by animateColorAsState(
            if (on) palette.accent else if (edit.movingTile != null) palette.accent.copy(alpha = 0.22f) else palette.fifth, label = "page",
        )
        val description = if (new) str(R.string.add_a_tile_page) else str(R.string.tile_page_x, i + 1)
        val at = spots.spot(i)
        Box(
            Modifier
                .layout { m, c ->
                    val p = m.measure(Constraints.fixed(at.width.roundToInt(), at.height.roundToInt()))
                    layout(c.maxWidth, c.maxHeight) { p.place(at.topLeft.rounded()) }
                }
                .clip(RoundedCornerShape(50))
                .background(fill)
                .semantics { contentDescription = description }
                .panelClick(canFocus = false) { if (new) editor.addTilePage() else editor.showTilePage(i) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (new) "+" else "${i + 1}", color = if (on) palette.activeTileIconTint else if (new) palette.accent else palette.primary,
                fontSize = 16.tsp, fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** The tile box while editing. Every tile slides to its new place, also from one page to the next. */
@Composable
internal fun EditedTilesCard(state: ThorPanelUiState, size: DpSize) {
    val edit = state.edit
    val density = LocalDensity.current
    val open = edit.selected == PanelPart.TILES
    val layout = state.layout
    val board = remember(size, layout.shownColumns, layout.shownRows, density, open) {
        with(density) { TileBoard(Size(size.width.toPx(), size.height.toPx()), layout.shownColumns, layout.shownRows, 1.tdp.toPx(), open) }
    }
    val pages = state.tilePagesShown
    val palette = LocalPanelPalette.current
    Box(Modifier.fillMaxSize().panelCard()) {
        pages.forEachIndexed { page, tiles ->
            tiles.forEachIndexed { i, item ->
                key(item.tile) {
                    val to = board.offset(i) + Offset((page - edit.tilePage) * board.card.width, 0f)
                    val at by animateOffsetAsState(to, spring(dampingRatio = 0.9f, stiffness = 500f), label = "tile")
                    Box(
                        Modifier.boardCell(board) { at }.alpha(if (edit.movingTile == item.tile.key) 0f else 1f).then(
                            if (edit.chosenTile != item.tile.key) Modifier
                            else Modifier.drawBehind {
                                val line = 2.5f.tdp.toPx()
                                val inset = Offset(3.tdp.toPx(), 5.tdp.toPx())
                                drawRoundRect(
                                    palette.accent, inset, Size(this.size.width - 2 * inset.x, this.size.height - 2 * inset.y),
                                    CornerRadius(16.tdp.toPx()), style = Stroke(line),
                                )
                            },
                        ),
                        contentAlignment = Alignment.Center,
                    ) { QuickTile(item, board.cell, layout.namesShown, canFocus = false, onClick = {}) }
                }
            }
        }
        if (open && pages.getOrNull(edit.tilePage).isNullOrEmpty()) {
            Text(
                str(R.string.empty_page_drag_a_tile_here_or_pick_one),
                Modifier.align(Alignment.Center).padding(horizontal = 24.tdp),
                color = palette.secondary, fontSize = 13.tsp, textAlign = TextAlign.Center,
            )
        }
        if (!open && pages.size > 1) {
            Box(Modifier.align(Alignment.BottomCenter).height(size.height * 0.08f), contentAlignment = Alignment.Center) {
                PageDots(pages.size, edit.tilePage, palette)
            }
        }
    }
}

/** The bar at the foot of the panel while editing. While something is held it is the place to drop it off the panel. */
@Composable
internal fun PanelEditBar(edit: PanelEditState, page: Int, editor: PanelEditor?, onSelectPage: (Int) -> Unit, onDone: (() -> Unit)?) {
    val palette = LocalPanelPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(NAV_BAR_HEIGHT.tdp)
            .padding(start = 15.tdp, end = 15.tdp, top = 5.tdp, bottom = 15.tdp)
            .then(if (edit.busy) Modifier else Modifier.panelCard().padding(horizontal = 12.tdp)),
        horizontalArrangement = Arrangement.spacedBy(8.tdp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (edit.busy) {
            val from = edit.movingFrom
            if (from != null) {
                val on = edit.movingTo != null
                DropSpot(
                    str(R.string.move_to_x, str(PAGE_NAMES[PanelGrid.PAGES - 1 - from])), palette.accent.copy(alpha = if (on) 1f else 0.16f),
                    if (on) palette.activeTileIconTint else palette.primary,
                )
            }
            DropSpot(
                str(R.string.remove), DROP_RED.copy(alpha = if (edit.removing) 1f else 0.16f),
                if (edit.removing) Color.White else if (palette.isDark) DROP_RED_LIGHT else DROP_RED,
            )
            return@Row
        }
        Row(Modifier.weight(1f).height(46.tdp).clip(RoundedCornerShape(14.tdp)).background(palette.fifth).padding(4.tdp)) {
            PAGE_NAMES.forEachIndexed { i, name ->
                BarButton(
                    str(name), Modifier.weight(1f).fillMaxHeight(), fill = if (i == page) LocalPanelCardColor.current.copy(alpha = 1f) else null,
                ) { onSelectPage(i) }
            }
        }
        if (onDone == null) return@Row
        BarButton(
            str(R.string.undo), Modifier.width(70.tdp).height(46.tdp).alpha(if (edit.canUndo) 1f else 0.35f), color = palette.accent,
            enabled = edit.canUndo,
        ) { editor?.undo() }
        BarButton(str(R.string.done), Modifier.width(86.tdp).height(46.tdp), fill = palette.accent, color = palette.activeTileIconTint, onClick = onDone)
    }
}

@Composable
private fun RowScope.DropSpot(text: String, fill: Color, color: Color) {
    Box(Modifier.weight(1f).fillMaxHeight().panelCard(fill), contentAlignment = Alignment.Center) {
        Text(text, color = color, fontSize = 16.tsp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun BarButton(
    text: String,
    modifier: Modifier,
    fill: Color? = null,
    color: Color = LocalPanelPalette.current.primary,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier.clip(RoundedCornerShape(12.tdp)).then(if (fill != null) Modifier.background(fill) else Modifier)
            .panelClick(enabled = enabled, canFocus = false, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = color, fontSize = 15.tsp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

internal const val EDIT_LAYER_TAG = "panel_edit_layer"
private val PAGE_NAMES = listOf(R.string.mode, R.string.settings)
private val DROP_RED = Color(0xFFC8412F)
private val DROP_RED_LIGHT = Color(0xFFFF9C8C)
/** As high as the bar with its buttons, so the page keeps its size when editing starts. */
private const val NAV_BAR_HEIGHT = 117.5f
