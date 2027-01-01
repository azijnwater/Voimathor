@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package fi.voima.thor.ui.assistant

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.edit.PanelEditState
import fi.voima.thor.panel.edit.PanelEditor
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelDetail
import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelPreset
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.PanelIconImage
import fi.voima.thor.panel.ui.PanelIcons
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.components.AreaEdges
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusAreaTarget
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.rememberFocusArea
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Whether the panel can be arranged on the bottom screen itself: both screens are on and the app is on the top one. */
internal fun canEditOnBothScreens(context: Context, displayMode: Int): Boolean {
    if (displayMode != DisplayMode.DUAL) return false
    val dm = context.applicationContext.getSystemService(DisplayManager::class.java) ?: return false
    val bottomDisplay = dm.getDisplay(Thor.BOTTOM_DISPLAY) ?: return false
    if (bottomDisplay.state == Display.STATE_OFF) return false
    val currentDisplayId = runCatching { context.display?.displayId }.getOrNull() ?: Thor.TOP_DISPLAY
    return currentDisplayId != Thor.BOTTOM_DISPLAY
}

/** Which screens are on. The whole panel state would also recompose the caller for every reading the open panel shows. */
@Composable
internal fun PanelRuntime.displayMode(): Int {
    val modes = remember(this) { controls.state.map { it.displayMode }.distinctUntilChanged() }
    return modes.collectAsState(remember(this) { controls.state.value.displayMode }).value
}

/**
 * Edit panel. The bottom screen is the panel itself, to drag its parts and tiles; this page has everything to pick from:
 * layouts, parts, tiles and what the chosen part shows. With one screen the panel is on this page as well.
 *
 * [tile] opens the page with that tile, and puts it on the panel first when it isn't there.
 */
@Composable
internal fun PanelEditorPage(
    panel: PanelSettings,
    s: PanelSettingsSnapshot,
    tile: String? = null,
    bothScreens: Boolean? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val runtime = panel.runtime
    val editor = runtime.editor
    val displayMode = runtime.displayMode()
    val both = bothScreens ?: remember(context, displayMode) { canEditOnBothScreens(context, displayMode) }
    val edit by editor.state.collectAsState()
    val ui by remember(runtime) { runtime.uiState.map { it.activeTab }.distinctUntilChanged() }
        .collectAsState(remember(runtime) { runtime.uiState.value.activeTab })
    val layout by runtime.layout.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val close by rememberUpdatedState(onClose)

    DisposableEffect(runtime, both) {
        runtime.setEditing(true, tile = tile, onPanel = both)
        if (tile != null && !editor.showTile(tile) && tile in s.availableTileKeys) {
            editor.select(PanelPart.TILES)
            editor.addTile(tile)
        }
        onDispose { runtime.setEditing(false) }
    }
    // Leaving the app ends editing, so the panel works; coming back goes on with the same part.
    DisposableEffect(lifecycle, runtime, both) {
        var selected: PanelPart? = null
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    selected = editor.state.value.selected
                    runtime.setEditing(false)
                }
                Lifecycle.Event.ON_START -> if (!editor.state.value.active) runtime.setEditing(true, select = selected, onPanel = both)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(runtime) { runtime.editDone.collect { close() } }
    val sought = LocalNav.current?.sought
    LaunchedEffect(sought) { sought?.part?.takeIf { it in layout }?.let(editor::select) }

    fun back() = when {
        edit.chosenTile != null -> editor.chooseTile(null)
        edit.selected != null -> editor.select(null)
        else -> onClose()
    }
    BackHandler { back() }

    val compact = compactWidth()
    val barFocus = rememberFocusArea()
    val layoutsFocus = rememberFocusArea()
    val choicesFocus = rememberFocusArea()
    val sideLayouts = !compact && both
    Column(
        Modifier.fillMaxSize().background(Voima.Surface).onPreviewKeyEvent { e ->
            val by = if (e.key == Key.ButtonL1) -1 else if (e.key == Key.ButtonR1) 1 else return@onPreviewKeyEvent false
            if (e.type == KeyEventType.KeyDown) {
                if (edit.selected == PanelPart.TILES) editor.showTilePage(edit.tilePage + by) else runtime.selectTab(ui + by)
            }
            true
        }.padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FocusArea(handle = barFocus, edges = AreaEdges(down = FocusAreaTarget.Area(choicesFocus))) {
            FocusStrip {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    val tileKey = edit.chosenTile
                    val title = tileKey?.let(PanelTile::fromKey)?.defaultLabel ?: edit.selected?.title ?: str(R.string.edit_panel)
                    Txt(title, Modifier.weight(1f), VoimaType.Heading, maxLines = 1)
                    edit.selected?.let { part ->
                        SmallButton(str(R.string.remove), enabled = tileKey == null || edit.tilePages.sumOf { it.size } > 1) {
                            if (tileKey != null) editor.removeTile(tileKey) else editor.remove(part)
                        }
                        SmallButton(str(R.string.back)) { back() }
                    }
                    SmallButton(str(R.string.undo), enabled = edit.canUndo) { editor.undo() }
                    PrimaryButton(str(R.string.done), onClick = onClose)
                }
            }
        }
        val choices: @Composable (Modifier) -> Unit = { m ->
            FocusArea(
                handle = choicesFocus,
                edges = AreaEdges(
                    up = FocusAreaTarget.Area(barFocus),
                    left = if (sideLayouts) FocusAreaTarget.Area(layoutsFocus) else FocusAreaTarget.Wall,
                ),
                modifier = m,
            ) {
                Pane(Modifier.fillMaxSize()) { Choices(panel, s, editor, edit, layout, ui, withLayouts = !both || compact) }
            }
        }
        when {
            compact -> {
                if (!both) Box(Modifier.fillMaxWidth(), Alignment.Center) { EditablePanel(COMPACT_PANEL_WIDTH) }
                choices(Modifier.weight(1f).fillMaxWidth())
            }
            else -> BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // As big as the room allows, and never under the title or off the screen.
                val panelWidth = minOf(PANEL_WIDTH, maxWidth * 0.56f, maxHeight * PANEL_RATIO)
                val layoutsWidth = if (maxWidth < 640.dp) 200.dp else 232.dp
                Row(Modifier.fillMaxSize(), Arrangement.spacedBy(12.dp)) {
                    if (both) FocusArea(
                        handle = layoutsFocus,
                        edges = AreaEdges(up = FocusAreaTarget.Area(barFocus), right = FocusAreaTarget.Area(choicesFocus)),
                        modifier = Modifier.width(layoutsWidth).fillMaxHeight(),
                    ) {
                        Pane(Modifier.fillMaxSize()) { Layouts(editor) }
                    }
                    else EditablePanel(panelWidth)
                    choices(Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

/** The "+" after the page numbers. */
private const val NEW_PAGE = -1

private val PANEL_WIDTH = 400.dp
/** Width over height of the bottom screen. */
private const val PANEL_RATIO = 1240f / 1080f
private val COMPACT_PANEL_WIDTH = 230.dp

@Composable
private fun Pane(modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier.background(Voima.Raised, RowShape).padding(12.dp), Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun Title(text: String) = Txt(text, style = VoimaType.BodyStrong)

/** The ready-made layouts, drawn small. */
@Composable
private fun Layouts(editor: PanelEditor, perRow: Int = 2) {
    Title(str(R.string.layouts))
    FocusStrip {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelPreset.entries.chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                    row.forEach { LayoutCard(it, Modifier.weight(1f)) { editor.use(it) } }
                }
            }
        }
    }
}

/** [picked] outlines the layout the panel has, where the pictures are a choice and not a place to start from. */
@Composable
internal fun LayoutCard(preset: PanelPreset, modifier: Modifier, picked: Boolean = false, onClick: () -> Unit) {
    val card = Voima.Raised
    val tiles = Voima.Accent.copy(alpha = 0.55f)
    Column(
        modifier.semantics { selected = picked }.focusClick(RoundedCornerShape(14.dp), selected = picked, onClick = onClick)
            .then(if (picked) Modifier.border(2.dp, Voima.Accent, RoundedCornerShape(14.dp)) else Modifier).padding(6.dp),
        Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.45f).clip(RoundedCornerShape(9.dp)).background(Voima.Sunken).padding(4.dp)) {
            val gap = 2.5.dp.toPx()
            val cell = Size((size.width + gap) / PanelGrid.COLUMNS, (size.height + gap) / PanelGrid.ROWS)
            for (p in preset.layout.parts[PanelGrid.SETTINGS_PAGE]) drawRoundRect(
                if (p.part == PanelPart.TILES) tiles else card,
                Offset(p.x * cell.width, p.y * cell.height),
                Size(p.w * cell.width - gap, p.h * cell.height - gap),
                CornerRadius(3.dp.toPx()),
            )
        }
        Txt(preset.title, style = VoimaType.Muted, maxLines = 1)
    }
}

/** What there is to pick now: parts to add, the tiles, or what the chosen part shows. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(
    panel: PanelSettings,
    s: PanelSettingsSnapshot,
    editor: PanelEditor,
    edit: PanelEditState,
    layout: PanelLayout,
    page: Int,
    withLayouts: Boolean,
) {
    val part = edit.selected
    if (part == PanelPart.TILES) {
        Tiles(panel, s, editor, edit, layout)
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        if (part != null) {
            Details(panel, s, editor, part, layout)
            return@Column
        }
        val free = PanelPart.entries.filter { it !in layout && it !in Thor.profile.missingParts }
        Title(if (free.isEmpty()) str(R.string.everything_is_on_the_panel) else str(R.string.add_to_the_panel))
        FocusFlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            free.forEach { SmallButton("+ " + it.title) { editor.add(it, page.coerceIn(0, PanelGrid.PAGES - 1)) } }
            if (PanelGrid.hasGaps(layout.parts[page.coerceIn(0, PanelGrid.PAGES - 1)])) {
                SmallButton(str(R.string.fill_the_gaps)) { editor.fillGaps(page) }
            }
        }
        if (withLayouts) BoxWithConstraints {
            val perRow = if (maxWidth < 340.dp) 2 else 4
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Layouts(editor, perRow) }
        }
    }
}

/** What [part] shows. At least one of its readings or sliders stays on. */
@Composable
private fun Details(panel: PanelSettings, s: PanelSettingsSnapshot, editor: PanelEditor, part: PanelPart, layout: PanelLayout) {
    fun write(block: PanelRuntime.() -> Unit) = editor.change { panel.write(block) }
    val details = PanelDetail.entries.filter { it.part == part }
    val sticks = part == PanelPart.BRIGHTNESS && s.showLedBrightnessSlider
    val on = details.count { layout.shows(it) } + if (sticks) 1 else 0
    details.forEach { d ->
        val shown = layout.shows(d)
        ToggleRow(d.title, shown, enabled = d == PanelDetail.RATE || !shown || on > 1) { v ->
            write { updateLayout { it.copy(hidden = if (v) it.hidden - d.key else it.hidden + d.key) } }
        }
    }
    when (part) {
        PanelPart.FPS -> ToggleRow(str(R.string.frame_time_graph), s.showFrameTimeGraph) { v -> write { showFrameTimeGraph = v } }
        PanelPart.TEMP, PanelPart.LINE -> ChoiceRow(
            str(R.string.temperature_unit), null, listOf(false, true), s.tempFahrenheit, { if (it) str(R.string.fahrenheit) else str(R.string.celsius) },
        ) { v -> write { tempFahrenheit = v } }
        PanelPart.BRIGHTNESS -> ToggleRow(str(R.string.stick_lights_2), sticks, enabled = !sticks || on > 1) { v ->
            write { showLedBrightnessSlider = v }
        }
        PanelPart.SCREENS -> {
            ToggleRow(str(R.string.swap_screens), s.showSwapScreensButton) { v -> write { showSwapScreensButton = v } }
            ToggleRow(str(R.string.confirm_before_switching_to_top_only), s.showCloseBottomScreenTip) { v -> panel.write { noMoreCloseTip = !v } }
        }
        else -> Unit
    }
}

/** Every tile the Thor supports: those not on the panel first. */
@Composable
private fun Tiles(panel: PanelSettings, s: PanelSettingsSnapshot, editor: PanelEditor, edit: PanelEditState, layout: PanelLayout) {
    val placed = edit.tilePages.flatten()
    val free = PanelTile.entries.filter { it.key in s.availableTileKeys && it.key !in placed }.sortedBy { it.category.ordinal }
    val chosen = edit.chosenTile?.takeIf { it in placed }?.let(PanelTile::fromKey)
    fun grid(change: (PanelLayout) -> PanelLayout) = editor.change { panel.runtime.updateLayout { change(it.withPages(it.parts)) } }

    SettingRow(if (chosen != null) str(R.string.move_x_to_page, chosen.defaultLabel) else str(R.string.tap_a_tile_to_add_it_to_page)) {
        val pages = edit.tilePages.indices.toList() + if (edit.tilePages.size < PanelEditor.MAX_TILE_PAGES) listOf(NEW_PAGE) else emptyList()
        ChoiceChips(pages, edit.tilePage, { if (it == NEW_PAGE) "+" else "${it + 1}" }) { page ->
            when {
                chosen != null -> editor.moveTile(chosen.key, if (page == NEW_PAGE) edit.tilePages.size else page)
                page == NEW_PAGE -> editor.addTilePage()
                else -> editor.showTilePage(page)
            }
        }
    }
    val list = rememberLazyGridState()
    val sought = LocalNav.current?.sought
    // The search only means the rows below the tiles, and those aren't there to be found until they come into view.
    LaunchedEffect(sought) {
        if (sought?.part == PanelPart.TILES) list.scrollToItem(snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 } - 1)
    }
    FocusStrip(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            GridCells.Adaptive(92.dp), Modifier.fillMaxSize(), list,
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
        fun row(key: String, content: @Composable () -> Unit) = item(key, span = { GridItemSpan(maxLineSpan) }) { content() }
        if (free.isEmpty()) row("free") { Title(str(R.string.every_tile_is_on_the_panel)) }
        // A key of its own in each group: the grid scrolls along with its first row's key when a tile changes groups.
        items(free, key = { "free " + it.key }) { tile -> TileCell(tile, placed = false, chosen = false) { editor.addTile(tile.key) } }
        row("placed") { Box(Modifier.padding(top = 6.dp)) { Title(str(R.string.on_the_panel)) } }
        items(placed.mapNotNull(PanelTile::fromKey), key = { "placed " + it.key }) { tile ->
            TileCell(tile, placed = true, chosen = tile == chosen) { editor.chooseTile(tile.key.takeIf { tile != chosen }) }
        }
        row("size") {
            Column(Modifier.padding(top = 6.dp)) {
                ToggleRow(str(R.string.tile_names), layout.toggleNames) { v -> grid { it.copy(toggleNames = v) } }
                Stepper(
                    str(R.string.columns), "${layout.shownColumns}",
                    onDec = { grid { it.copy(columns = (it.shownColumns - 1).coerceAtLeast(1)) } },
                    onInc = { grid { it.copy(columns = (it.shownColumns + 1).coerceAtMost(it.maxColumns)) } },
                )
                Stepper(
                    str(R.string.rows), "${layout.shownRows}",
                    onDec = { grid { it.copy(rows = (it.shownRows - 1).coerceAtLeast(1)) } },
                    onInc = { grid { it.copy(rows = (it.shownRows + 1).coerceAtMost(it.maxRows)) } },
                )
            }
        }
    }
    }
}

@Composable
private fun TileCell(tile: PanelTile, placed: Boolean, chosen: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.focusClick(RoundedCornerShape(16.dp), onClick = onClick).padding(vertical = 7.dp, horizontal = 2.dp).heightIn(min = 76.dp),
        Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(width = 54.dp, height = 44.dp)) {
            Box(
                Modifier.align(Alignment.Center).size(44.dp).alpha(if (placed && !chosen) 0.5f else 1f).background(Voima.Sunken, CircleShape)
                    .then(if (chosen) Modifier.border(2.5.dp, Voima.Accent, CircleShape) else Modifier),
                Alignment.Center,
            ) { PanelIconImage(PanelIcons.forTile(tile), null, Modifier.size(22.dp), tint = Voima.Text) }
            if (!placed) Box(
                Modifier.align(Alignment.TopEnd).size(18.dp).background(Voima.AccentFill, ChipShape), Alignment.Center,
            ) { Txt("+", style = VoimaType.BodyStrong.copy(color = Voima.OnAccent, fontSize = 13.sp, lineHeight = 15.sp)) }
        }
        Txt(
            tile.defaultLabel, style = VoimaType.Muted.copy(fontSize = 12.sp, lineHeight = 14.sp, textAlign = TextAlign.Center), maxLines = 2,
        )
    }
}
