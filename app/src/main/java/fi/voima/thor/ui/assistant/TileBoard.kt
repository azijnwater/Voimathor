package fi.voima.thor.ui.assistant

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.ui.*
import fi.voima.thor.ui.components.*
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

internal class TileHits {
    val tray = mutableMapOf<String, Rect>()
    val cells = mutableMapOf<Int, Rect>()
    val pages = mutableMapOf<Int, Rect>()
    var board = Rect.Zero
    fun cell(point: Offset) = cells.entries.firstOrNull { point in it.value }?.key
    fun page(point: Offset) = pages.entries.firstOrNull { point in it.value }?.key
}

internal data class EditorGrid(val columns: Int, val rows: Int, val showNames: Boolean = true) {
    val perPage get() = columns * rows
    val tileHeight get() = when (rows) { 1, 2 -> 100.dp; 3 -> 78.dp; else -> 60.dp }
    val nameLines get() = when {
        !showNames -> 0
        rows >= 4 -> 1
        else -> 2
    }
}

@Composable
internal fun ColumnScope.TileBoard(
    board: TileEditorState,
    grid: EditorGrid,
    live: ThorPanelUiState,
    hits: TileHits,
    focus: Pair<Int, Int>?,
    highlight: String?,
    append: Boolean,
    lifting: Boolean,
    keys: Modifier,
    turn: (Int) -> Unit,
    tap: (Int) -> Unit,
    remove: (String) -> Unit,
    move: (String, Int) -> Unit,
) {
    val strip = rememberLazyListState()
    LaunchedEffect(board.page) { strip.scrollToItem(board.page) }
    val start = board.page * grid.perPage
    val palette = live.palette
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        SmallButton("Previous", Modifier.heightIn(min = 48.dp), board.page > 0) { turn(board.page - 1) }
        Txt("Page ${board.page + 1} of ${board.pages}", style = VoimaType.BodyStrong)
        SmallButton("Next", Modifier.heightIn(min = 48.dp), board.page + 1 < board.pages) { turn(board.page + 1) }
    }
    val currentTurn by rememberUpdatedState(turn)
    val currentPage by rememberUpdatedState(board.page)
    BoxWithConstraints(
        Modifier.fillMaxWidth().weight(1f).background(palette.primaryBackground, CardShape)
            .onGloballyPositioned { hits.board = it.boundsInRoot() }
            .then(keys)
            // Swipes turn pages only before a lift; a lifted tile's drag belongs to the editor.
            .then(if (lifting) Modifier else Modifier.pointerInput(Unit) {
                var dx = 0f
                detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
                    if (kotlin.math.abs(dx) > 36.dp.toPx()) currentTurn(currentPage + if (dx > 0) -1 else 1)
                }) { _, delta -> dx += delta }
            }),
    ) {
        val width = maxOf(48.dp, maxWidth / grid.columns)
        val height = maxOf(grid.tileHeight, maxHeight / grid.rows)
        Column(Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
            repeat(grid.rows) { row ->
                Row {
                    repeat(grid.columns) { col ->
                        val index = start + row * grid.columns + col
                        val key = board.preview.getOrNull(index)
                        val tile = key?.let(PanelTile::fromKey)
                        val selected = index == board.target || (append && index == board.keys.size)
                        // The trailing + offers a new tile only while nothing is lifted.
                        if (tile == null && (index != board.preview.size || (board.placement != null && !append))) {
                            Spacer(Modifier.size(width, height))
                            return@repeat
                        }
                        val requester = remember { FocusRequester() }
                        DisposableEffect(index) { onDispose { hits.cells.remove(index) } }
                        LaunchedEffect(focus, index) {
                            if (focus?.first == index) requester.requestFocus()
                        }
                        val name = tile?.defaultLabel ?: "Add tile"
                        val canRemove = board.keys.size > 1 && key in board.keys
                        val outline = when {
                            selected -> Modifier.border(3.dp, palette.accent, RowShape)
                            key != null && highlight == key -> Modifier.border(2.dp, palette.primary, RowShape)
                            else -> Modifier
                        }
                        Box(Modifier.size(width, height).padding(2.dp)
                            .onGloballyPositioned { hits.cells[index] = it.boundsInRoot() }
                            .semantics {
                                stateDescription = "Page ${board.page + 1}, position ${index - start + 1}"
                                this.selected = selected
                                if (key != null && board.placement == null) customActions = buildList {
                                    if (index > 0) add(CustomAccessibilityAction("Move before") { move(key, index - 1); true })
                                    if (index < board.keys.lastIndex) add(CustomAccessibilityAction("Move after") { move(key, index + 1); true })
                                    repeat(board.pages) { page ->
                                        if (page != board.page) add(CustomAccessibilityAction("Move to page ${page + 1}") {
                                            move(key, page * board.capacity); true
                                        })
                                    }
                                    if (canRemove) add(CustomAccessibilityAction("Remove") { remove(key); true })
                                }
                            }.onKeyEvent {
                                if (it.key != Key.ButtonX || key == null) false else {
                                    if (it.type == KeyEventType.KeyDown) remove(key)
                                    true
                                }
                            }.focusRequester(requester).focusClick { tap(index) }.then(outline),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (tile == null) {
                                Txt("+", Modifier.semantics { contentDescription = name }, VoimaType.Heading.copy(color = palette.primary))
                            } else {
                                val status = live.quickTiles.find { it.tile == tile }
                                val active = status?.active == true
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(Modifier.size(if (grid.rows > 2) 32.dp else 46.dp)
                                        .background(if (active) palette.accent else palette.panelBackgroundSelected, CircleShape),
                                        contentAlignment = Alignment.Center) {
                                        PanelIconImage(status?.icon ?: PanelIcons.forTile(tile), if (grid.showNames) null else name,
                                            Modifier.size(if (grid.rows > 2) 20.dp else 26.dp),
                                            if (active) palette.activeTileIconTint else palette.inactiveTileIconTint)
                                    }
                                    if (grid.showNames) Txt(name, style = VoimaType.BodyStrong.copy(color = palette.primary,
                                        fontSize = 12.sp, lineHeight = 14.sp, textAlign = TextAlign.Center), maxLines = grid.nameLines)
                                }
                            }
                            if (selected) Txt("✓", Modifier.align(Alignment.TopEnd).padding(4.dp), VoimaType.BodyStrong.copy(color = palette.accent))
                        }
                    }
                }
            }
        }
    }
    LazyRow(state = strip, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(board.pages) { page ->
            DisposableEffect(page) { onDispose { hits.pages.remove(page) } }
            val count = (board.preview.size - page * board.capacity).coerceIn(0, board.capacity)
            Box(Modifier.heightIn(min = 48.dp).onGloballyPositioned { hits.pages[page] = it.boundsInRoot() }
                .focusClick(ChipShape) { turn(page) }.padding(vertical = 5.dp)
                .background(if (page == board.page) Voima.AccentFill else Voima.Sunken, ChipShape).padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center) {
                Txt("${page + 1} · $count", style = VoimaType.BodyStrong.copy(color = if (page == board.page) Voima.OnAccent else Voima.Text))
            }
        }
    }
}
