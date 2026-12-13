package fi.voima.thor.ui.assistant

import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import fi.voima.thor.dual.Assistant
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileCategory
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.PanelIcon
import fi.voima.thor.panel.ui.PanelIconImage
import fi.voima.thor.panel.ui.PanelIcons
import fi.voima.thor.ui.components.CardShape
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Switch
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.delay

private val GAP = 8.dp

/**
 * The panel's quick-toggle grid as the Layout page sets it (filled row by row), drawn
 * in the editor's fixed-width card: more rows make the tiles shorter, and at four rows names take one line.
 */
internal data class EditorGrid(val columns: Int, val rows: Int) {
    val perPage get() = columns * rows
    val tileHeight get() = when (rows) { 1, 2 -> 100.dp; 3 -> 78.dp; else -> 60.dp }
    val nameLines get() = if (rows >= 4) 1 else 2
    val pageHeight get() = tileHeight * rows + GAP * (rows - 1)
    /** Top of page [p] in the editor's stacked pages: each page has its label above it and a gap below. */
    fun pageTop(p: Int) = (PAGE_LABEL + pageHeight + PAGE_GAP) * p
    /** Top of the row holding tile [i]; its page's label sits just above the first row. */
    fun rowTop(i: Int, perPage: Int) = pageTop(i / perPage) + PAGE_LABEL + (tileHeight + GAP) * ((i % perPage) / columns)
}

/** A request to scroll tile [index] into view. */
private class Reveal(val index: Int)

private val PAGE_LABEL = 22.dp
private val PAGE_GAP = 10.dp

/** One toggle as the editor shows it. */
private data class EditorTile(val key: String, val title: String, val description: String, val icon: PanelIcon)

private enum class ListFilter(val label: String) { ALL("All"), ON("On the panel"), OFF("Not on the panel") }

/**
 * The toggle editor, over the whole screen so the panel and the list of toggles fit side by side. Opened from the
 * Bottom screen page and from the panel's Edit button.
 */
@Composable
internal fun QuickTogglesEditor(panel: PanelSettings, s: PanelSettingsSnapshot, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        QuickTogglesEditorContent(panel, s, onClose)
    }
}

/**
 * Left: the panel as the bottom screen shows it, page by page. Right: every toggle with its description and a switch.
 * Choosing what is on the panel and arranging it are separate controls, both always on screen.
 *
 * Moving a tile: hold and drag it, or select it and use the D-pad (or Earlier / Later). The other tiles shift live.
 * Every change shows at once ([pending]) and is written to [PanelRuntime] in order on its writer thread; Undo applies inverses.
 */
@Composable
internal fun QuickTogglesEditorContent(panel: PanelSettings, s: PanelSettingsSnapshot, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val m = remember(s) { QuickToggleModel(s) }
    val layout by panel.runtime.layout.collectAsState()
    val grid = EditorGrid(layout.shownColumns, layout.shownRows)
    val perPage = grid.perPage
    val groups = remember(m) { catalog(m) }
    val byKey = remember(groups) { groups.flatMap { it.second }.associateBy { it.key } }

    // The order the editor shows: the last edit's result until the snapshot catches up with it.
    var pending by remember { mutableStateOf<List<String>?>(null) }
    val order = (pending ?: m.activeKeys).filter { it in byKey }
    LaunchedEffect(m.activeKeys) { if (pending == m.activeKeys) pending = null }
    LaunchedEffect(pending) { if (pending != null) { delay(2000); pending = null } }

    val undo = remember { mutableStateListOf<ToggleEdit>() }
    var lifted by remember { mutableStateOf<String?>(null) }
    var flash by remember { mutableStateOf<String?>(null) }
    // A tile to scroll into view in the stacked pages (after an add, a move or an undo).
    var reveal by remember { mutableStateOf<Reveal?>(null) }
    val panelScroll = rememberScrollState()
    var filter by remember { mutableStateOf(ListFilter.ALL) }
    var confirmingReset by remember { mutableStateOf(false) }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }

    if (lifted != null && lifted !in order) lifted = null

    fun apply(edit: ToggleEdit, record: Boolean = true) {
        if (record) undo.add(edit.inverse(order))
        pending = edit.applyTo(order)
        panel.write { write(edit) }
    }
    fun showIndex(i: Int) { reveal = Reveal(i) }
    fun add(key: String) {
        apply(ToggleEdit.Add(key, order.size))
        showIndex(order.size)
        flash = key
    }
    fun remove(key: String) {
        if (order.size <= 1) return
        if (lifted == key) lifted = null
        apply(ToggleEdit.Remove(key))
    }
    // X on a focused tile: remove it and hand focus to the tile that takes its place, so X can be pressed again.
    var focusAfterRemove by remember { mutableStateOf<String?>(null) }
    fun removeWithButton(key: String) {
        val i = order.indexOf(key)
        if (i < 0 || order.size <= 1) return
        val next = order.getOrNull(i + 1)
        focusAfterRemove = next ?: order.getOrNull(i - 1)
        remove(key)
        showIndex(if (next != null) i else i - 1)
    }
    fun moveLifted(to: Int) {
        val key = lifted ?: return
        if (to == order.indexOf(key)) return
        apply(ToggleEdit.Move(key, to))
        showIndex(to)
    }

    LaunchedEffect(flash) { if (flash != null) { delay(1200); flash = null } }
    LaunchedEffect(lifted) { lifted?.let { runCatching { requesters[it]?.requestFocus() } } }
    LaunchedEffect(focusAfterRemove) {
        focusAfterRemove?.let { runCatching { requesters[it]?.requestFocus() } }
        focusAfterRemove = null
    }

    Column(
        Modifier.fillMaxSize().background(Voima.Surface).padding(horizontal = 16.dp).onPreviewKeyEvent { e ->
            val key = lifted ?: return@onPreviewKeyEvent false
            val step = when (e.key) {
                Key.DirectionLeft -> -1 to 0
                Key.DirectionRight -> 1 to 0
                Key.DirectionUp -> 0 to -1
                Key.DirectionDown -> 0 to 1
                else -> null
            }
            when {
                step != null -> {
                    if (e.type == KeyEventType.KeyDown) moveLifted(stepTarget(order.indexOf(key), step.first, step.second, order.size, grid.columns))
                    true
                }
                e.key == Key.Back || e.key == Key.ButtonB || e.key == Key.Escape -> {
                    if (e.type == KeyEventType.KeyUp) lifted = null
                    true
                }
                else -> false
            }
        },
    ) {
        Header(
            canUndo = undo.isNotEmpty(),
            canReset = m.isModified,
            confirmingReset = confirmingReset,
            onBack = onClose,
            onShowPanel = { Assistant.show(ctx) },
            onUndo = {
                lifted = null
                val edit = undo.removeAt(undo.lastIndex)
                apply(edit, record = false)
                when (edit) {
                    is ToggleEdit.Add -> { showIndex(edit.index.coerceAtMost(order.size)); flash = edit.key }
                    is ToggleEdit.Move -> showIndex(edit.to)
                    is ToggleEdit.Remove -> Unit
                }
            },
            onReset = { confirmingReset = it },
            onConfirmReset = {
                confirmingReset = false
                lifted = null
                undo.clear()
                pending = null
                reveal = Reveal(0)
                panel.write { resetTileOrder() }
            },
        )
        Row(Modifier.fillMaxWidth().weight(1f).padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.width(404.dp).fillMaxHeight().background(Voima.Raised, CardShape).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("Panel", style = VoimaType.Caption)
                    Spacer(Modifier.width(10.dp))
                    Spacer(Modifier.weight(1f))
                    Txt("${order.size} on", style = VoimaType.Muted)
                }
                val density = LocalDensity.current
                LaunchedEffect(reveal) {
                    val i = reveal?.index ?: return@LaunchedEffect
                    with(density) {
                        val top = grid.rowTop(i, perPage).roundToPx()
                        val bottom = top + grid.tileHeight.roundToPx()
                        val pad = 12.dp.roundToPx()
                        val view = panelScroll.viewportSize
                        val target = when {
                            top - pad < panelScroll.value -> top - pad
                            bottom + pad > panelScroll.value + view -> bottom + pad - view
                            else -> return@LaunchedEffect
                        }
                        panelScroll.animateScrollTo(target.coerceAtLeast(0))
                    }
                }
                PanelGrid(
                    modifier = Modifier.weight(1f).verticalScroll(panelScroll),
                    scroll = panelScroll,
                    grid = grid,
                    tiles = order.mapNotNull(byKey::get),
                    lifted = lifted,
                    flash = flash,
                    canRemove = order.size > 1,
                    requesters = requesters,
                    onTap = { key -> lifted = if (lifted == key) null else key },
                    onRemove = ::remove,
                    onRemoveButton = ::removeWithButton,
                    onDrop = { key, i -> lifted = null; apply(ToggleEdit.Move(key, i)) },
                )
                val key = lifted
                if (key == null) {
                    Txt("Hold and drag a tile to move it, or select it and use the D-pad. X removes the highlighted tile.", style = VoimaType.Muted)
                } else {
                    val i = order.indexOf(key)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmallButton("Earlier", enabled = i > 0) { moveLifted(i - 1) }
                        SmallButton("Later", enabled = i < order.lastIndex) { moveLifted(i + 1) }
                        SmallButton("Remove", enabled = order.size > 1) { remove(key) }
                        Spacer(Modifier.weight(1f))
                        PrimaryButton("Done") { lifted = null }
                    }
                }
            }
            ToggleList(
                groups = groups,
                on = order.toSet(),
                filter = filter,
                onFilter = { filter = it },
                canRemove = order.size > 1,
                onToggle = { key -> if (key in order) remove(key) else add(key) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun Header(
    canUndo: Boolean,
    canReset: Boolean,
    confirmingReset: Boolean,
    onBack: () -> Unit,
    onShowPanel: () -> Unit,
    onUndo: () -> Unit,
    onReset: (Boolean) -> Unit,
    onConfirmReset: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.focusClick(ChipShape, onClick = onBack).background(Voima.Sunken, ChipShape)
                .padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowIcon(Icons.Rounded.ChevronLeft, size = 22.dp)
            Txt("Bottom screen", style = VoimaType.BodyStrong)
        }
        Spacer(Modifier.width(14.dp))
        Txt("Toggles", style = VoimaType.Heading)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (confirmingReset) {
                Txt("Back to the default toggles?", style = VoimaType.Muted, maxLines = 2, modifier = Modifier.width(220.dp))
                SmallButton("Cancel") { onReset(false) }
                PrimaryButton("Reset", onClick = onConfirmReset)
            } else {
                SmallButton("Show the panel", onClick = onShowPanel)
                SmallButton("Undo", enabled = canUndo, onClick = onUndo)
                SmallButton("Reset", enabled = canReset) { onReset(true) }
            }
        }
    }
}

@Composable
private fun PanelGrid(
    modifier: Modifier,
    scroll: androidx.compose.foundation.ScrollState,
    grid: EditorGrid,
    tiles: List<EditorTile>,
    lifted: String?,
    flash: String?,
    canRemove: Boolean,
    requesters: MutableMap<String, FocusRequester>,
    onTap: (String) -> Unit,
    onRemove: (String) -> Unit,
    onRemoveButton: (String) -> Unit,
    onDrop: (key: String, index: Int) -> Unit,
) {
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragKeys by remember { mutableStateOf<List<String>?>(null) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    var cellAtPos by remember { mutableStateOf<((Offset, Int) -> Int)?>(null) }
    val keys = tiles.map { it.key }
    val current by rememberUpdatedState(keys)
    val drop by rememberUpdatedState(onDrop)
    val shown = (dragKeys ?: keys).mapNotNull { k -> tiles.firstOrNull { it.key == k } }
    val density = LocalDensity.current
    val columns = grid.columns
    val rows = grid.rows
    val perPage = grid.perPage
    val tileHeight = grid.tileHeight
    val pages = maxOf(1, (keys.size + perPage - 1) / perPage)
    val height = grid.pageTop(pages) - PAGE_GAP

    LaunchedEffect(dragKey) {
        if (dragKey == null) return@LaunchedEffect
        val edge = with(density) { 48.dp.toPx() }
        val speed = with(density) { 10.dp.toPx() }
        while (true) {
            androidx.compose.runtime.withFrameNanos { }
            val key = dragKey ?: break
            val onScreen = dragPos.y - scroll.value
            val step = when {
                onScreen < edge -> -speed
                onScreen > scroll.viewportSize - edge -> speed
                else -> 0f
            }
            if (step == 0f) continue
            val moved = scroll.scrollBy(step)
            if (moved == 0f) continue
            dragPos += Offset(0f, moved)
            val order = dragKeys ?: break
            val to = cellAtPos?.invoke(dragPos, order.size) ?: continue
            if (to != order.indexOf(key)) dragKeys = ToggleEdit.Move(key, to).applyTo(order)
        }
    }

    BoxWithConstraints(
        modifier.fillMaxWidth().height(height).pointerInput(grid) {
            val gap = GAP.toPx()
            val cellH = tileHeight.toPx()
            val label = PAGE_LABEL.toPx()
            val block = grid.pageTop(1).toPx()
            fun cellAt(p: Offset, count: Int): Int {
                val cellW = (size.width - gap * (columns - 1)) / columns
                val page = (p.y / block).toInt().coerceAtLeast(0)
                val y = (p.y - page * block - label).coerceAtLeast(0f)
                val col = (p.x / (cellW + gap)).toInt().coerceIn(0, columns - 1)
                val row = (y / (cellH + gap)).toInt().coerceIn(0, rows - 1)
                return (page * perPage + row * columns + col).coerceIn(0, count - 1)
            }
            cellAtPos = ::cellAt
            detectDragGesturesAfterLongPress(
                onDragStart = { p ->
                    val now = current
                    if (now.isEmpty()) return@detectDragGesturesAfterLongPress
                    val i = cellAt(p, now.size)
                    dragKey = now[i]; dragKeys = now; dragPos = p
                },
                onDrag = { change, amount ->
                    val key = dragKey
                    val order = dragKeys
                    if (key != null && order != null) {
                        change.consume()
                        dragPos += amount
                        val to = cellAt(dragPos, order.size)
                        if (to != order.indexOf(key)) dragKeys = ToggleEdit.Move(key, to).applyTo(order)
                    }
                },
                onDragEnd = {
                    val key = dragKey
                    val to = dragKeys?.indexOf(key) ?: -1
                    dragKey = null
                    dragKeys = null
                    if (key != null && to >= 0 && to != current.indexOf(key)) drop(key, to)
                },
                onDragCancel = { dragKey = null; dragKeys = null },
            )
        },
    ) {
        val cellW = (maxWidth - GAP * (columns - 1)) / columns
        fun cellOffset(i: Int) = with(density) {
            val page = i / perPage
            val local = i % perPage
            IntOffset(
                ((cellW + GAP) * (local % columns)).roundToPx(),
                (grid.pageTop(page) + PAGE_LABEL + (tileHeight + GAP) * (local / columns)).roundToPx(),
            )
        }
        if (pages > 1) for (p in 0 until pages) {
            Txt("Page ${p + 1}", style = VoimaType.Muted, modifier = Modifier.offset { with(density) { IntOffset(0, grid.pageTop(p).roundToPx()) } })
        }
        for (i in shown.size until pages * perPage) {
            Box(Modifier.offset { cellOffset(i) }.size(cellW, tileHeight).border(2.dp, Voima.Sunken, RowShape))
        }
        shown.forEachIndexed { i, t ->
            key(t.key) {
                val slot by animateIntOffsetAsState(cellOffset(i), label = "tile")
                val dragging = t.key == dragKey
                val at = if (dragging) {
                    with(density) { IntOffset((dragPos.x - cellW.toPx() / 2).toInt(), (dragPos.y - tileHeight.toPx() / 2).toInt()) }
                } else slot
                TileCell(
                    t,
                    nameLines = grid.nameLines,
                    lifted = t.key == lifted || dragging,
                    flash = t.key == flash,
                    showRemove = canRemove && t.key != lifted && !dragging,
                    requester = requesters.getOrPut(t.key) { FocusRequester() },
                    onTap = { onTap(t.key) },
                    onRemove = { onRemove(t.key) },
                    onRemoveButton = { if (canRemove) onRemoveButton(t.key) },
                    modifier = Modifier.offset { at }.size(cellW, tileHeight).zIndex(if (dragging) 2f else if (t.key == lifted) 1f else 0f),
                )
            }
        }
    }
}

@Composable
private fun TileCell(
    t: EditorTile,
    nameLines: Int,
    lifted: Boolean,
    flash: Boolean,
    showRemove: Boolean,
    requester: FocusRequester,
    onTap: () -> Unit,
    onRemove: () -> Unit,
    onRemoveButton: () -> Unit,
    modifier: Modifier,
) {
    val fg = if (lifted) Voima.OnAccent else Voima.Text
    Box(modifier) {
        var tile = Modifier.fillMaxSize().graphicsLayer { if (lifted) { scaleX = 1.06f; scaleY = 1.06f } }
            .onKeyEvent { e ->
                if (e.key != Key.ButtonX) return@onKeyEvent false
                if (e.type == KeyEventType.KeyDown) onRemoveButton()
                true
            }
            .focusRequester(requester).focusClick(onClick = onTap)
            .background(if (lifted) Voima.Accent else Voima.Surface, RowShape)
        if (flash) tile = tile.border(3.dp, Voima.Accent, RowShape)
        Column(
            tile.padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            TileIcon(t, fg, if (nameLines == 1) 22.dp else 28.dp)
            Spacer(Modifier.height(if (nameLines == 1) 3.dp else 5.dp))
            Txt(
                t.title,
                style = VoimaType.BodyStrong.copy(color = fg, fontSize = 12.sp, lineHeight = 15.sp, textAlign = TextAlign.Center),
                maxLines = nameLines,
            )
        }
        if (showRemove) {
            Box(
                Modifier.align(Alignment.TopEnd).offset(x = 9.dp, y = (-9).dp).size(30.dp)
                    .focusProperties { canFocus = false }.clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(22.dp).background(Voima.Muted, CircleShape).border(2.dp, Voima.Raised, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Remove, "Remove ${t.title}", tint = Color.White, modifier = Modifier.size(16.dp)) }
            }
        }
    }
}

@Composable
private fun ToggleList(
    groups: List<Pair<String, List<EditorTile>>>,
    on: Set<String>,
    filter: ListFilter,
    onFilter: (ListFilter) -> Unit,
    canRemove: Boolean,
    onToggle: (String) -> Unit,
    modifier: Modifier,
) {
    Column(modifier.background(Voima.Raised, CardShape).padding(top = 12.dp)) {
        ChoiceChips(ListFilter.entries, filter, { it.label }, Modifier.padding(horizontal = 12.dp), onFilter)
        val shown = groups.map { (name, tiles) ->
            name to tiles.filter { t -> filter == ListFilter.ALL || (filter == ListFilter.ON) == (t.key in on) }
        }.filter { it.second.isNotEmpty() }
        if (shown.isEmpty()) {
            Txt(
                if (filter == ListFilter.OFF) "Every toggle is on the panel." else "Nothing here.",
                style = VoimaType.Muted,
                modifier = Modifier.padding(16.dp),
            )
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp)) {
            shown.forEach { (name, tiles) ->
                item(key = "h:$name") { Txt(name, style = VoimaType.Caption, modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 4.dp)) }
                items(tiles, key = { it.key }) { t ->
                    val isOn = t.key in on
                    ToggleListRow(t, isOn, enabled = !isOn || canRemove) { onToggle(t.key) }
                }
            }
        }
    }
}

@Composable
private fun ToggleListRow(t: EditorTile, on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().focusClick(onClick = { if (enabled) onClick() }).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp).background(if (on) Voima.Accent else Voima.Surface, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) { TileIcon(t, if (on) Voima.OnAccent else Voima.Text, 22.dp) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(t.title, style = VoimaType.RowTitle.copy(fontSize = 15.sp, lineHeight = 19.sp), maxLines = 1)
            Txt(t.description, style = VoimaType.Muted, maxLines = 1)
        }
        Spacer(Modifier.width(12.dp))
        Box(if (enabled) Modifier else Modifier.alpha(0.4f)) { Switch(on) }
    }
}

@Composable
private fun TileIcon(t: EditorTile, tint: Color, size: androidx.compose.ui.unit.Dp) {
    PanelIconImage(icon = t.icon, contentDescription = null, modifier = Modifier.size(size), tint = tint)
}

/** Every toggle the panel can show on Thor, grouped by category. */
private fun catalog(m: QuickToggleModel): List<Pair<String, List<EditorTile>>> = buildList {
    TileCategory.entries.forEach { category ->
        val tiles = m.supportedTiles.filter { it.category == category }
            .map { EditorTile(it.key, it.defaultLabel, tileDescription(it), PanelIcons.forTile(it)) }
        if (tiles.isEmpty()) return@forEach
        add(categoryLabel(category) to tiles)
    }
}

private fun categoryLabel(category: TileCategory): String = when (category) {
    TileCategory.DISPLAY -> "Display"
    TileCategory.PERFORMANCE -> "Performance"
    TileCategory.CONTROLS -> "Controls"
    TileCategory.POWER -> "Power"
    TileCategory.CONNECTIVITY -> "Connectivity"
    TileCategory.CAPTURE -> "Capture"
}

private fun tileDescription(tile: PanelTile): String = when (tile) {
    PanelTile.FOCUS_LOCK -> "Lock controller focus to top or bottom screen"
    PanelTile.PERFORMANCE_MODE -> "Switch power profile"
    PanelTile.FAN_CONTROL -> "Change fan mode or custom speed"
    PanelTile.CLEAR_MEMORY -> "Free background memory"
    PanelTile.CONTROLLER_STYLE -> "Switch between Odin, Xbox, or disabled"
    PanelTile.CHARGING_SEPARATION -> "Power directly from USB without charging"
    PanelTile.VIBRATION -> "Toggle controller vibration"
    PanelTile.AMBIENT_LIGHT -> "Toggle stick lights; hold for colours"
    PanelTile.FORCE_LANDSCAPE -> "Keep apps in landscape orientation"
    PanelTile.THEME_MODE -> "Pick the panel's colour theme"
    PanelTile.REFRESH_RATE -> "Switch between 60 Hz and 120 Hz"
    PanelTile.WIFI -> "Toggle Wi-Fi"
    PanelTile.BLUETOOTH -> "Toggle Bluetooth"
    PanelTile.DO_NOT_DISTURB -> "Silence notifications"
    PanelTile.AIRPLANE_MODE -> "Turn off all radios"
    PanelTile.SCREEN_CAST -> "Open screen cast settings"
    PanelTile.MUTE -> "Mute or unmute media audio"
    PanelTile.NIGHT_LIGHT -> "Toggle warm screen tint"
    PanelTile.TOUCH_LOCK -> "Lock bottom screen touch in dual mode"
    PanelTile.SCREENSHOT -> "Capture screen; hold to pick target"
    PanelTile.SCREEN_RECORD -> "Record top, bottom, or both screens"
    PanelTile.INSTANT_REPLAY -> "Save recent gameplay; hold for clip length"
    PanelTile.PERF_OVERLAY -> "Show or hide in-game performance overlay"
    PanelTile.CLOSE_GAME -> "Force-stop the top screen app (tap twice)"
    PanelTile.FPS_TARGET -> "Step Auto mode's frame rate target"
    PanelTile.WIRELESS_DEBUGGING -> "Toggle ADB over Wi-Fi"
    PanelTile.SWAP_SCREENS -> "Swap top and bottom screen apps"
    PanelTile.TRIGGER_MODE -> "Switch analogue, digital, or both triggers"
    PanelTile.CHARGE_LIMIT_80 -> "Stop charging at 80%"
    PanelTile.GAMEPAD_MOUSE_MODE -> "Control pointer with the right stick"
    PanelTile.KEY_MAPPER -> "Toggle touch key mapper"
    PanelTile.KEEP_SCREEN_ON -> "Prevent the screen from sleeping"
    PanelTile.PREVENT_ACCIDENTAL_HOME -> "Require double-press for Home"
    PanelTile.CLEAR_ALL_TASKS -> "Close all recent apps"
    PanelTile.SLEEP -> "Turn off the screens and sleep now"
}

/** Applies [edit] against [PanelRuntime]'s current order. */
private fun PanelRuntime.write(edit: ToggleEdit) {
    fun place(key: String, toActiveIndex: Int) {
        val state = getTileOrderState()
        val active = state.enabledKeys()
        val fromActive = active.indexOf(key)
        if (fromActive < 0) return
        val targetActive = toActiveIndex.coerceIn(0, active.lastIndex)
        if (fromActive == targetActive) return
        val targetKey = active[targetActive]
        val fromOrder = state.order.indexOf(key)
        val toOrder = state.order.indexOf(targetKey)
        if (fromOrder >= 0 && toOrder >= 0 && fromOrder != toOrder) {
            moveTile(fromOrder, toOrder)
        }
    }
    when (edit) {
        is ToggleEdit.Add -> {
            setTileEnabled(edit.key, true)
            place(edit.key, edit.index)
        }
        is ToggleEdit.Remove -> setTileEnabled(edit.key, false)
        is ToggleEdit.Move -> place(edit.key, edit.to)
    }
}
