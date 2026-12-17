package fi.voima.thor.ui.assistant

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import fi.voima.thor.core.Thor
import fi.voima.thor.dual.Assistant
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileCategory
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.model.TileOrderState
import fi.voima.thor.panel.ui.PanelIconImage
import fi.voima.thor.panel.ui.PanelIcons
import fi.voima.thor.ui.components.*
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.delay

/**
 * Returns true when Voimathor is running on the top screen (Display 0) while Display 4 is active in Dual mode,
 * enabling the live 1:1 dual-screen tile layout editor.
 */
internal fun canUseDualScreenTileEditor(context: Context, displayMode: Int): Boolean {
    if (displayMode != DisplayMode.DUAL) return false
    val dm = context.applicationContext.getSystemService(DisplayManager::class.java) ?: return false
    val bottomDisplay = dm.getDisplay(Thor.BOTTOM_DISPLAY) ?: return false
    if (bottomDisplay.state == Display.STATE_OFF) return false
    val currentDisplayId = runCatching { context.display?.displayId }.getOrNull() ?: Thor.TOP_DISPLAY
    return currentDisplayId != Thor.BOTTOM_DISPLAY
}

@Composable
internal fun QuickTogglesEditor(
    panel: PanelSettings,
    s: PanelSettingsSnapshot,
    gridFirst: Boolean = false,
    tile: String? = null,
    dualScreenOverride: Boolean? = null,
    onClose: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        QuickTogglesEditorContent(panel, s, gridFirst, tile, dualScreenOverride = dualScreenOverride, onClose = onClose)
    }
}

@Composable
internal fun QuickTogglesEditorContent(
    panel: PanelSettings,
    s: PanelSettingsSnapshot,
    gridFirst: Boolean = false,
    tile: String? = null,
    dualScreenOverride: Boolean? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val live by panel.runtime.uiState.collectAsState()
    val dualScreenLive = dualScreenOverride ?: remember(context, live.displayMode) {
        canUseDualScreenTileEditor(context, live.displayMode)
    }
    if (dualScreenLive) {
        DualScreenTileEditorContent(panel, s, tile, onClose)
    } else {
        SingleScreenTileEditorContent(panel, s, gridFirst, tile, onClose)
    }
}

private enum class DualEditorTab { TILES, GRID }

/**
 * Dual-screen live tile editor:
 * - Display 4 renders the actual 1:1 bottom panel in Edit Mode (live theme, blur, transparency, grid, direct slot taps).
 * - Display 0 renders a calm, uncluttered single-header picker (`Tiles | Grid`), inline category headers, and contextual selection bar.
 */
@Composable
private fun DualScreenTileEditorContent(
    panel: PanelSettings,
    s: PanelSettingsSnapshot,
    initialTile: String?,
    onClose: () -> Unit,
) {
    val runtime = panel.runtime
    val live by runtime.uiState.collectAsState()
    val layout by runtime.layout.collectAsState()
    val perPage = layout.perPage.coerceAtLeast(1)
    val lifecycleOwner = LocalLifecycleOwner.current

    var revision by remember { mutableLongStateOf(s.revision) }
    var board by remember {
        val state = TileEditorState(s.tileOrder, s.availableTileKeys, perPage)
        val startPage = runtime.visibleQuickTogglePage() ?: live.initialQuickTogglePage
        val start = state.aim(startPage * perPage)
        mutableStateOf(
            when {
                initialTile == null -> start
                initialTile in state.keys -> state.pick(initialTile)
                else -> start.pick(initialTile)
            },
        )
    }
    var activePage by remember { mutableIntStateOf(board.page) }
    var extraEmptyPage by remember { mutableStateOf(false) }
    var pendingSlotIndex by remember { mutableStateOf<Int?>(null) }
    var tab by remember { mutableStateOf(DualEditorTab.TILES) }
    var query by remember { mutableStateOf("") }
    var resetConfirm by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }
    var layoutHistory by remember { mutableStateOf(emptyList<PanelLayout>()) }

    val basePages = TileOrder.pageCount(board.keys.size, perPage)
    val totalPages = if (extraEmptyPage) basePages + 1 else basePages

    fun label(key: String) = PanelTile.fromKey(key)?.defaultLabel ?: key

    fun selectPage(page: Int) {
        val clamped = page.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        activePage = clamped
        if (clamped < basePages) {
            board = board.aim((clamped * perPage).coerceAtMost(board.preview.lastIndex.coerceAtLeast(0)))
        }
        runtime.setActiveEditPage(clamped)
    }

    fun clearSelection() {
        board = board.cancel()
        pendingSlotIndex = null
        resetConfirm = false
    }

    fun commitTiles(targetIndex: Int, feedback: String, isUndo: Boolean = false, change: () -> TileOrderState) {
        val next = try {
            change()
        } catch (_: RuntimeException) {
            statusMessage = "Could not save tiles"
            return
        }
        revision = runtime.prefs.revision.value
        board = if (isUndo) {
            board.undo().sync(next, board.supported, perPage)
        } else {
            board.committed(next, targetIndex)
        }
        extraEmptyPage = false
        pendingSlotIndex = null
        statusMessage = feedback
        val nextPages = TileOrder.pageCount(board.keys.size, perPage)
        val landedPage = (targetIndex / perPage).coerceIn(0, (nextPages - 1).coerceAtLeast(0))
        activePage = landedPage
        runtime.setActiveEditPage(landedPage)
    }

    fun placeTileAt(key: String, index: Int) {
        val isNew = key !in board.keys
        val maxIdx = if (isNew) board.keys.size else (board.keys.size - 1).coerceAtLeast(0)
        val to = index.coerceIn(0, maxIdx)
        val destPage = to / perPage + 1
        val destSlot = to % perPage + 1
        val actionWord = if (isNew) "Added" else "Moved"
        commitTiles(to, "$actionWord ${label(key)} · Page $destPage, slot $destSlot") {
            runtime.placeTile(key, to)
        }
    }

    fun removeTile(key: String) {
        if (key !in board.keys) return
        if (board.keys.size <= 1) {
            statusMessage = "Keep at least one tile"
            return
        }
        val oldIdx = board.keys.indexOf(key)
        commitTiles(oldIdx.coerceAtMost((board.keys.size - 2).coerceAtLeast(0)), "Removed ${label(key)}") {
            runtime.setTileEnabled(key, false)
        }
    }

    fun editLayout(change: (PanelLayout) -> PanelLayout) {
        val before = runtime.layout.value
        val after = runtime.updateLayout(change)
        if (after != before) {
            layoutHistory = layoutHistory + before
            extraEmptyPage = false
        }
    }

    // Enter Display 4 live Edit Mode immediately and tear down cleanly on exit or background.
    DisposableEffect(runtime) {
        runtime.setTileEditMode(true, initialPage = activePage)
        onDispose {
            runtime.setTileEditMode(false)
        }
    }
    DisposableEffect(lifecycleOwner, runtime) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> runtime.setTileEditMode(false)
                Lifecycle.Event.ON_START -> runtime.setTileEditMode(true, initialPage = activePage)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Keep board synced with prefs / grid changes.
    LaunchedEffect(s.tileOrder, s.availableTileKeys, s.revision, perPage) {
        if (s.revision >= revision) {
            revision = s.revision
            board = board.sync(s.tileOrder, s.availableTileKeys, perPage)
        } else {
            board = board.sync(board.order, board.supported, perPage)
        }
        val maxPage = (TileOrder.pageCount(board.keys.size, perPage) + (if (extraEmptyPage) 1 else 0) - 1).coerceAtLeast(0)
        if (activePage > maxPage) activePage = maxPage
    }

    // Mirror current selection / picked tile / extra empty page to Display 4.
    LaunchedEffect(board.selected, board.placement, extraEmptyPage) {
        runtime.updateTileEditSelection(
            selectedKey = board.selected,
            isPickingNewTile = board.placement is ToggleEdit.Add,
            selectedLabel = board.selected?.let(::label),
            extraEmptyPage = extraEmptyPage,
        )
    }

    // Sync page changes initiated by swiping or tapping dots on Display 4.
    LaunchedEffect(runtime) {
        runtime.activeEditPage.collect { panelPage ->
            if (panelPage != activePage && panelPage in 0 until totalPages) {
                activePage = panelPage
            }
        }
    }

    // Handle direct slot taps on Display 4.
    val currentBoard by rememberUpdatedState(board)
    val currentActivePage by rememberUpdatedState(activePage)
    LaunchedEffect(runtime) {
        runtime.editSlotEvents.collect { tap ->
            val cur = currentBoard
            val sel = cur.selected
            statusMessage = ""
            resetConfirm = false
            when {
                sel == null -> {
                    if (tap.tileKey != null && tap.tileKey in cur.keys) {
                        board = cur.pick(tap.tileKey)
                        pendingSlotIndex = null
                    } else {
                        pendingSlotIndex = tap.globalIndex
                        tab = DualEditorTab.TILES
                        statusMessage = "Tap an available tile below to place on Page ${currentActivePage + 1}"
                    }
                }
                cur.placement is ToggleEdit.Add -> {
                    val targetIdx = if (tap.tileKey != null) tap.globalIndex else cur.keys.size
                    placeTileAt(sel, targetIdx)
                }
                cur.placement is ToggleEdit.Move -> {
                    if (tap.tileKey == sel) {
                        clearSelection()
                    } else {
                        val targetIdx = if (tap.tileKey != null) tap.globalIndex else (cur.keys.size - 1).coerceAtLeast(0)
                        placeTileAt(sel, targetIdx)
                    }
                }
            }
        }
    }

    fun handleBack() {
        when {
            resetConfirm -> resetConfirm = false
            board.selected != null || pendingSlotIndex != null -> clearSelection()
            query.isNotEmpty() -> query = ""
            tab == DualEditorTab.GRID -> tab = DualEditorTab.TILES
            else -> onClose()
        }
    }
    BackHandler { handleBack() }

    val availableTiles = remember(board.supported, board.keys) {
        PanelTile.entries.filter { it.key in board.supported && it.key !in board.keys }
            .sortedBy { it.category.ordinal }
    }
    val placedTiles = remember(board.keys) {
        board.keys.mapNotNull(PanelTile::fromKey)
    }
    val filteredAvailable = remember(availableTiles, query) {
        if (query.isBlank()) availableTiles
        else availableTiles.filter { tile ->
            tile.defaultLabel.contains(query, ignoreCase = true) ||
                tileDescription(tile).contains(query, ignoreCase = true)
        }
    }
    val groupedAvailable = remember(filteredAvailable) {
        TileCategory.entries.mapNotNull { cat ->
            val items = filteredAvailable.filter { it.category == cat }
            if (items.isEmpty()) null else cat to items
        }
    }
    val filteredPlaced = remember(placedTiles, query) {
        if (query.isBlank()) placedTiles
        else placedTiles.filter { tile ->
            tile.defaultLabel.contains(query, ignoreCase = true) ||
                tileDescription(tile).contains(query, ignoreCase = true)
        }
    }

    val canUndo = (board.history.isNotEmpty() && board.placement == null) || layoutHistory.isNotEmpty()

    Column(
        Modifier.fillMaxSize()
            .background(Voima.Surface)
            .displayCutoutPadding()
            .navigationBarsPadding()
            .onPreviewKeyEvent { e ->
                val down = e.type == KeyEventType.KeyDown
                when (e.key) {
                    Key.ButtonB, Key.Back, Key.Escape -> { if (!down) handleBack(); true }
                    Key.ButtonL1 -> { if (down && activePage > 0) selectPage(activePage - 1); true }
                    Key.ButtonR1 -> { if (down && activePage + 1 < totalPages) selectPage(activePage + 1); true }
                    else -> false
                }
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. Single Clean Header Row: live dot · Tiles|Grid · Search… · Undo · Done
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(Status.OK)
            ChoiceChips(
                options = DualEditorTab.entries,
                selected = tab,
                label = { if (it == DualEditorTab.TILES) "Tiles" else "Grid" },
                onSelect = { tab = it },
            )
            Row(
                Modifier.weight(1f)
                    .heightIn(min = 38.dp)
                    .background(Voima.Raised, ChipShape)
                    .border(1.dp, Voima.Border, ChipShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RowIcon(Icons.Rounded.Search, tint = Voima.Muted, size = 18.dp)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Txt("Search tiles…", style = VoimaType.Muted, maxLines = 1)
                    BasicTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            if (it.isNotEmpty() && tab != DualEditorTab.TILES) tab = DualEditorTab.TILES
                        },
                        singleLine = true,
                        textStyle = VoimaType.Body,
                        cursorBrush = SolidColor(Voima.Accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        Modifier.size(24.dp).focusClick(CircleShape) { query = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        RowIcon(Icons.Rounded.Close, tint = Voima.Muted, size = 16.dp)
                    }
                }
            }
            SmallButton("Undo", enabled = canUndo) {
                if (board.history.isNotEmpty() && board.placement == null) {
                    val previous = board.undo()
                    commitTiles(previous.page * perPage, "Tiles restored", isUndo = true) {
                        runtime.restoreTiles(previous.order, board.order)
                    }
                } else if (layoutHistory.isNotEmpty()) {
                    runtime.setLayout(layoutHistory.last())
                    layoutHistory = layoutHistory.dropLast(1)
                    statusMessage = "Grid restored"
                }
            }
            PrimaryButton("Done") { onClose() }
        }

        // 2. Contextual Selection / Reset Bar (only visible when a tile or slot is active, or reset is confirming)
        val selectedKey = board.selected
        val selectedTile = selectedKey?.let(PanelTile::fromKey)
        if (resetConfirm) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Voima.Raised, RowShape)
                    .border(1.5.dp, Voima.Warn.copy(alpha = 0.5f), RowShape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Txt("Restore default tiles? Grid and appearance stay the same.", Modifier.weight(1f), style = VoimaType.BodyStrong)
                SmallButton("Cancel") { resetConfirm = false }
                PrimaryButton("Reset") {
                    resetConfirm = false
                    commitTiles(0, "Default tiles restored") { runtime.resetTileOrder() }
                }
            }
        } else if (selectedKey != null && selectedTile != null) {
            val isAdding = board.placement is ToggleEdit.Add
            Row(
                Modifier.fillMaxWidth()
                    .background(Voima.Accent.copy(alpha = 0.10f), RowShape)
                    .border(1.5.dp, Voima.Accent.copy(alpha = 0.45f), RowShape)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.size(34.dp).background(Voima.Accent.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    PanelIconImage(PanelIcons.forTile(selectedTile), null, Modifier.size(20.dp), tint = Voima.Accent)
                }
                Column(Modifier.weight(1f)) {
                    Txt(selectedTile.defaultLabel, style = VoimaType.BodyStrong, maxLines = 1)
                    if (isAdding) {
                        Txt("Tap any slot on the bottom screen to place", style = VoimaType.Muted, maxLines = 1)
                    } else {
                        val idx = board.keys.indexOf(selectedKey)
                        val p = if (idx >= 0) idx / perPage + 1 else activePage + 1
                        val slot = if (idx >= 0) idx % perPage + 1 else 1
                        Txt("Page $p · Slot $slot · Tap any bottom slot to move/swap", style = VoimaType.Muted, maxLines = 1)
                    }
                }
                if (isAdding) {
                    val pageTarget = ((activePage + 1) * perPage - 1).coerceAtMost(board.keys.size)
                    PrimaryButton("Add to Page ${activePage + 1}") {
                        placeTileAt(selectedKey, pendingSlotIndex ?: pageTarget)
                    }
                    SmallButton("Cancel") { clearSelection() }
                } else {
                    val curIdx = board.keys.indexOf(selectedKey)
                    val curPage = if (curIdx >= 0) curIdx / perPage else activePage
                    SmallButton("←", enabled = curIdx > 0) {
                        if (curIdx > 0) placeTileAt(selectedKey, curIdx - 1)
                    }
                    SmallButton("→", enabled = curIdx in 0 until board.keys.lastIndex) {
                        if (curIdx in 0 until board.keys.lastIndex) placeTileAt(selectedKey, curIdx + 1)
                    }
                    if (curPage > 0) {
                        SmallButton("Prev page") {
                            placeTileAt(selectedKey, (curPage - 1) * perPage)
                        }
                    }
                    if (curPage + 1 < totalPages) {
                        SmallButton("Next page") {
                            val dest = ((curPage + 1) * perPage).coerceAtMost((board.keys.size - 1).coerceAtLeast(0))
                            placeTileAt(selectedKey, dest)
                        }
                    }
                    if (board.keys.size > 1) {
                        SmallButton("Remove") { removeTile(selectedKey) }
                    }
                    SmallButton("Cancel") { clearSelection() }
                }
            }
        } else if (pendingSlotIndex != null) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Voima.Accent.copy(alpha = 0.08f), RowShape)
                    .border(1.dp, Voima.Accent.copy(alpha = 0.35f), RowShape)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Txt("Tap any available tile below to place it on Page ${activePage + 1}", Modifier.weight(1f), style = VoimaType.BodyStrong)
                SmallButton("Cancel") { pendingSlotIndex = null }
            }
        }

        // 3. Body: Spacious Categorized Tile Grid OR Grid & Pages Controls
        if (tab == DualEditorTab.GRID) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Pages card
                Column(
                    Modifier.fillMaxWidth()
                        .background(Voima.Raised, RowShape)
                        .border(1.dp, Voima.Border.copy(alpha = 0.5f), RowShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Txt("Pages", style = VoimaType.BodyStrong)
                        Txt(
                            "${count(board.keys.size, "tile")} · ${count(totalPages, "page")}",
                            style = VoimaType.Muted,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (p in 0 until totalPages) {
                            val selected = p == activePage
                            Box(
                                Modifier.defaultMinSize(minHeight = 36.dp)
                                    .focusClick(ChipShape) { selectPage(p) }
                                    .background(if (selected) Voima.AccentFill else Voima.Sunken, ChipShape)
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Txt(
                                    "Page ${p + 1}",
                                    style = VoimaType.BodyStrong.copy(color = if (selected) Voima.OnAccent else Voima.Text),
                                    maxLines = 1,
                                )
                            }
                        }
                        if (!extraEmptyPage) {
                            Box(
                                Modifier.defaultMinSize(minHeight = 36.dp)
                                    .focusClick(ChipShape) {
                                        extraEmptyPage = true
                                        val newPage = basePages
                                        activePage = newPage
                                        runtime.setActiveEditPage(newPage)
                                    }
                                    .background(Voima.Sunken, ChipShape)
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Txt("+ Page", style = VoimaType.BodyStrong.copy(color = Voima.Accent), maxLines = 1)
                            }
                        }
                    }
                }

                // Grid size & names card
                Row(
                    Modifier.fillMaxWidth()
                        .background(Voima.Raised, RowShape)
                        .border(1.dp, Voima.Border.copy(alpha = 0.5f), RowShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Txt("Grid layout", style = VoimaType.BodyStrong)
                        Txt("Changes apply live on the bottom screen", style = VoimaType.Muted)
                    }
                    CompactGridStepper(
                        label = "Cols",
                        value = layout.shownColumns,
                        canDec = layout.shownColumns > PanelLayout.MIN_COLUMNS,
                        canInc = layout.shownColumns < layout.maxColumns,
                        onDec = { editLayout { it.stepColumns(-1) } },
                        onInc = { editLayout { it.stepColumns(1) } },
                    )
                    CompactGridStepper(
                        label = "Rows",
                        value = layout.shownRows,
                        canDec = layout.shownRows > PanelLayout.MIN_ROWS,
                        canInc = layout.shownRows < layout.maxRows,
                        onDec = { editLayout { it.stepRows(-1) } },
                        onInc = { editLayout { it.stepRows(1) } },
                    )
                    if (layout.namesSwitchShown) {
                        CheckChip("Names", layout.toggleNames) {
                            editLayout { it.copy(toggleNames = !it.toggleNames) }
                        }
                    }
                }

                // Reset card
                Row(
                    Modifier.fillMaxWidth()
                        .background(Voima.Raised, RowShape)
                        .border(1.dp, Voima.Border.copy(alpha = 0.5f), RowShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Txt("Default tiles", style = VoimaType.BodyStrong)
                        Txt("Restore the default tile set without changing grid or theme", style = VoimaType.Muted)
                    }
                    SmallButton("Reset") { resetConfirm = !resetConfirm }
                }
            }
        } else if (groupedAvailable.isEmpty() && filteredPlaced.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Txt(
                    when {
                        board.supported.isEmpty() -> "No supported tiles on this device"
                        query.isNotBlank() -> "No tiles match \"$query\""
                        else -> "All supported tiles are already on the panel"
                    },
                    style = VoimaType.Muted,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(top = 2.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                groupedAvailable.forEachIndexed { groupIdx, (cat, tiles) ->
                    item(key = "hdr_${cat.name}", span = { GridItemSpan(maxLineSpan) }) {
                        Txt(
                            categoryLabel(cat),
                            Modifier.padding(top = if (groupIdx == 0) 2.dp else 8.dp, start = 4.dp),
                            style = VoimaType.Label.copy(color = Voima.Muted),
                        )
                    }
                    items(tiles, key = { "avail_${it.key}" }) { tile ->
                        val isSelected = board.selected == tile.key
                        DualEditorTileCard(
                            tile = tile,
                            subtitle = tileDescription(tile),
                            badgeText = if (isSelected) "Picked" else "+",
                            isSelected = isSelected,
                            onClick = {
                                statusMessage = ""
                                resetConfirm = false
                                when {
                                    pendingSlotIndex != null -> placeTileAt(tile.key, pendingSlotIndex!!)
                                    isSelected -> {
                                        val pageEnd = ((activePage + 1) * perPage - 1).coerceAtMost(board.keys.size)
                                        placeTileAt(tile.key, pageEnd)
                                    }
                                    else -> board = board.pick(tile.key)
                                }
                            },
                        )
                    }
                }

                if (filteredPlaced.isNotEmpty()) {
                    item(key = "hdr_on_panel", span = { GridItemSpan(maxLineSpan) }) {
                        Txt(
                            "On panel (${filteredPlaced.size})",
                            Modifier.padding(top = if (groupedAvailable.isEmpty()) 2.dp else 10.dp, start = 4.dp),
                            style = VoimaType.Label.copy(color = Voima.Muted),
                        )
                    }
                    items(filteredPlaced, key = { "placed_${it.key}" }) { tile ->
                        val isSelected = board.selected == tile.key
                        val placedIdx = board.keys.indexOf(tile.key)
                        val subtitle = if (placedIdx >= 0) {
                            "Page ${placedIdx / perPage + 1} · Slot ${placedIdx % perPage + 1}"
                        } else {
                            tileDescription(tile)
                        }
                        DualEditorTileCard(
                            tile = tile,
                            subtitle = subtitle,
                            badgeText = if (isSelected) "Selected" else "Select",
                            isSelected = isSelected,
                            onClick = {
                                statusMessage = ""
                                resetConfirm = false
                                board = board.pick(tile.key)
                                if (placedIdx >= 0) {
                                    val p = placedIdx / perPage
                                    activePage = p
                                    runtime.setActiveEditPage(p)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DualEditorTileCard(
    tile: PanelTile,
    subtitle: String,
    badgeText: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 54.dp)
            .focusClick(RowShape, onClick = onClick)
            .background(
                if (isSelected) Voima.Accent.copy(alpha = 0.14f) else Voima.Raised,
                RowShape,
            )
            .then(
                if (isSelected) Modifier.border(2.dp, Voima.Accent, RowShape)
                else Modifier.border(1.dp, Voima.Border.copy(alpha = 0.5f), RowShape),
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(34.dp)
                .background(
                    if (isSelected) Voima.Accent else Voima.Accent.copy(alpha = 0.12f),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            PanelIconImage(
                PanelIcons.forTile(tile),
                null,
                Modifier.size(19.dp),
                tint = if (isSelected) Voima.OnAccent else Voima.Accent,
            )
        }
        Column(Modifier.weight(1f)) {
            Txt(tile.defaultLabel, style = VoimaType.BodyStrong, maxLines = 1)
            Txt(subtitle, style = VoimaType.Muted, maxLines = 1)
        }
        Box(
            Modifier.background(
                if (isSelected) Voima.AccentFill else Voima.Sunken,
                ChipShape,
            ).padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Txt(
                badgeText,
                style = VoimaType.BodyStrong.copy(
                    color = if (isSelected) Voima.OnAccent else Voima.Text,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CompactGridStepper(
    label: String,
    value: Int,
    canDec: Boolean,
    canInc: Boolean,
    onDec: () -> Unit,
    onInc: () -> Unit,
) {
    Row(
        Modifier.background(Voima.Sunken, ChipShape).padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Txt(label, Modifier.padding(start = 4.dp), style = VoimaType.Muted, maxLines = 1)
        Box(
            Modifier.size(28.dp)
                .focusClick(CircleShape, enabled = canDec, onClick = onDec)
                .background(if (canDec) Voima.Raised else Voima.Sunken, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            RowIcon(Icons.Rounded.Remove, tint = if (canDec) Voima.Text else Voima.Muted, size = 16.dp)
        }
        Txt(value.toString(), style = VoimaType.BodyStrong, maxLines = 1)
        Box(
            Modifier.size(28.dp)
                .focusClick(CircleShape, enabled = canInc, onClick = onInc)
                .background(if (canInc) Voima.Raised else Voima.Sunken, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            RowIcon(Icons.Rounded.Add, tint = if (canInc) Voima.Text else Voima.Muted, size = 16.dp)
        }
    }
}

@Composable
private fun SingleScreenTileEditorContent(
    panel: PanelSettings,
    s: PanelSettingsSnapshot,
    gridFirst: Boolean = false,
    tile: String? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val runtime = panel.runtime
    val live by runtime.uiState.collectAsState()
    val layout by runtime.layout.collectAsState()
    val grid = EditorGrid(layout.shownColumns, layout.shownRows, layout.namesShown)
    val hits = remember { TileHits() }
    val haptic = LocalHapticFeedback.current
    var revision by remember { mutableLongStateOf(s.revision) }
    var board by remember {
        val state = TileEditorState(s.tileOrder, s.availableTileKeys, grid.perPage)
        // The page the open panel shows, else the one it would reopen on.
        val start = state.aim((runtime.visibleQuickTogglePage() ?: live.initialQuickTogglePage) * grid.perPage)
        mutableStateOf(when {
            tile == null -> start
            tile in state.keys -> state.aim(state.keys.indexOf(tile))
            else -> start.pick(tile)
        })
    }
    var focus by remember { mutableStateOf(tile?.let { board.preview.indexOf(it) to 0 }) }
    var flash by remember { mutableStateOf(tile) }
    var query by remember { mutableStateOf("") }
    var placed by remember { mutableStateOf(false) }
    var tray by remember { mutableStateOf(gridFirst) }
    var gridOpen by remember { mutableStateOf(gridFirst) }
    var preview by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    var append by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var retry by remember { mutableStateOf<(() -> Unit)?>(null) }
    var dragging by remember { mutableStateOf<Offset?>(null) }
    // Grid & labels keeps its own Undo, separate from tile edits.
    var layouts by remember { mutableStateOf(emptyList<fi.voima.thor.panel.model.PanelLayout>()) }
    var details by remember { mutableStateOf(false) }

    LaunchedEffect(s.tileOrder, s.availableTileKeys, s.revision, grid.perPage) {
        if (s.revision >= revision) {
            revision = s.revision
            board = board.sync(s.tileOrder, s.availableTileKeys, grid.perPage)
        } else board = board.sync(board.order, board.supported, grid.perPage)
    }
    LaunchedEffect(flash) { if (flash != null) { delay(1000); flash = null } }
    fun reveal(index: Int) {
        tray = false
        focus = index to ((focus?.second ?: 0) + 1)
    }
    fun cancel() {
        val key = board.selected
        board = board.cancel()
        dragging = null
        append = false
        message = ""
        reveal(board.keys.indexOf(key).takeIf { it >= 0 } ?: board.page * board.capacity)
    }
    fun back() {
        when {
            details -> details = false
            reset -> reset = false
            more -> more = false
            preview -> preview = false
            gridOpen -> { gridOpen = false; tray = false }
            board.placement != null || append -> cancel()
            query.isNotEmpty() -> query = ""
            tray -> tray = false
            else -> onClose()
        }
    }
    BackHandler { back() }
    fun turn(page: Int) {
        if (page !in 0 until board.pages) return
        val index = page * board.capacity
        board = board.aim(index)
        if (dragging == null) reveal(index)
    }
    fun commit(index: Int, result: String, undo: Boolean = false, change: () -> TileOrderState) {
        val next = try { change() } catch (_: RuntimeException) {
            message = "Could not save tiles"
            retry = { commit(index, result, undo, change) }
            return
        }
        retry = null
        revision = runtime.prefs.revision.value
        board = if (undo) board.undo().sync(next, board.supported, grid.perPage) else board.committed(next, index)
        val position = index.coerceIn(0, board.keys.lastIndex.coerceAtLeast(0))
        flash = board.keys.getOrNull(position)
        message = result
        reveal(position)
        // An open panel follows to the edited page; a hidden one stays hidden.
        runtime.requestQuickTogglePage(board.page)
    }
    fun editLayout(change: (fi.voima.thor.panel.model.PanelLayout) -> fi.voima.thor.panel.model.PanelLayout) {
        val before = runtime.layout.value
        if (runtime.updateLayout(change) != before) layouts = layouts + before
    }
    fun label(key: String) = PanelTile.fromKey(key)?.defaultLabel ?: key
    fun place(index: Int) {
        val key = board.selected ?: return
        val to = index.coerceIn(0, board.preview.lastIndex)
        val end = (to / board.capacity + 1) * board.capacity - 1
        val shifted = board.keys.getOrNull(end)?.takeIf { board.aim(to).preview.getOrNull(end + 1) == it }
        val result = "${label(key)} · Page ${to / board.capacity + 1}, position ${to % board.capacity + 1}" +
            (shifted?.let { " · ${label(it)} moved to page ${end / board.capacity + 2}" } ?: "")
        commit(to, result) { runtime.placeTile(key, to) }
    }
    fun remove(key: String) {
        if (key !in board.keys) return
        if (board.keys.size <= 1) { message = "Keep at least one tile"; return }
        commit(board.keys.indexOf(key), "${label(key)} removed") { runtime.setTileEnabled(key, false) }
    }
    fun choose(key: String) {
        message = ""
        if (placed) {
            board = board.cancel().aim(board.keys.indexOf(key))
            flash = key
            reveal(board.keys.indexOf(key))
        } else {
            board = board.pick(key)
            if (append) place(board.keys.size) else reveal(board.target ?: 0)
        }
        append = false
    }
    val edge = with(LocalDensity.current) { 24.dp.toPx() }
    val hover = dragging?.let { point ->
        hits.page(point) ?: when {
            point !in hits.board -> null
            point.x < hits.board.left + edge -> board.page - 1
            point.x > hits.board.right - edge -> board.page + 1
            else -> null
        }
    }
    LaunchedEffect(hover, board.page) {
        if (hover != null && hover != board.page) { delay(550); turn(hover) }
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val drop by rememberUpdatedState<(Offset?) -> Unit> { point ->
        if (dragging != null) {
            dragging = null
            val index = point?.let(hits::cell) ?: point?.let(hits::page)?.times(board.capacity)
            if (index == null) cancel() else place(index)
        }
    }
    val gestures = Modifier.onGloballyPositioned { origin = it.positionInRoot() }.pointerInput(Unit) {
        detectDragGesturesAfterLongPress(
            onDragStart = { local ->
                val point = local + origin
                val key = hits.cell(point)?.let(board.keys::getOrNull) ?: hits.tray.entries.find { point in it.value }?.key
                if (key != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    board = board.pick(key)
                    dragging = point
                }
            },
            onDragCancel = { drop(null) }, onDragEnd = { drop(dragging) },
        ) { change, _ ->
            if (dragging != null) {
                val point = change.position + origin
                dragging = point
                hits.cell(point)?.let { board = board.aim(it) }
            }
        }
    }
    val keys = Modifier.onPreviewKeyEvent { e ->
        val down = e.type == KeyEventType.KeyDown
        when (e.key) {
            Key.ButtonB, Key.Back, Key.Escape -> if (!down) back()
            Key.ButtonL1, Key.ButtonR1 -> if (down) turn(board.page + if (e.key == Key.ButtonR1) 1 else -1)
            else -> return@onPreviewKeyEvent false
        }
        true
    }
    // Only while focus is on the board: the D-pad aims a lifted tile and A places it. Elsewhere (footer, tray) they
    // move focus and press buttons as usual.
    val boardKeys = Modifier.onPreviewKeyEvent { e ->
        val down = e.type == KeyEventType.KeyDown
        val index = board.target
        when (e.key) {
            Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown -> {
                if (index == null) return@onPreviewKeyEvent false
                if (down) {
                    val delta = when (e.key) {
                        Key.DirectionLeft -> -1
                        Key.DirectionRight -> 1
                        Key.DirectionUp -> -grid.columns
                        else -> grid.columns
                    }
                    board = board.aim(index + delta)
                    reveal(board.target!!)
                }
            }
            Key.ButtonA, Key.DirectionCenter, Key.Enter -> {
                if (index == null) return@onPreviewKeyEvent false
                if (!down) place(index)
            }
            else -> return@onPreviewKeyEvent false
        }
        true
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Voima.Surface).then(keys).then(gestures).padding(horizontal = 12.dp)) {
        val compact = maxWidth < 680.dp || LocalDensity.current.fontScale > 1.35f
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).heightIn(min = 52.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SmallButton("Back", onClick = ::back)
                Txt("Edit tiles", style = VoimaType.Heading)
                if (gridOpen) SmallButton("Undo", enabled = layouts.isNotEmpty()) {
                    runtime.setLayout(layouts.last())
                    layouts = layouts.dropLast(1)
                    message = "Grid restored"
                } else SmallButton("Undo", enabled = board.history.isNotEmpty() && board.placement == null) {
                    val previous = board.undo()
                    commit(previous.page * board.capacity, "Tiles restored", true) { runtime.restoreTiles(previous.order, board.order) }
                }
                if (compact) SmallButton(if (tray) "Board" else "Available") { tray = !tray; gridOpen = false }
                SmallButton(if (gridOpen) "Tiles" else "Grid & labels") { gridOpen = !gridOpen; tray = gridOpen; preview = false }
                SmallButton("Show panel") {
                    runCatching { Assistant.showSettings(context) }.onFailure { details = true }
                }
                SmallButton("More") { more = !more }
            }
            if (details) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { DiagnosticsPage(panel) }
            } else Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!compact || !tray) Column(Modifier.weight(0.58f).fillMaxHeight()) {
                    if (preview) PanelPreview(300.dp, page = board.page)
                    else TileBoard(board, grid, live, hits, focus, flash, append, dragging != null, boardKeys, ::turn, { index ->
                        when {
                            // A new tile goes in before the tile the owner taps; a moved one lands on the tapped cell.
                            board.placement is ToggleEdit.Add ->
                                place(board.preview.getOrNull(index)?.let(board.keys::indexOf)?.takeIf { it >= 0 } ?: index)
                            board.placement != null -> place(index)
                            index == board.keys.size -> { append = true; tray = true; placed = false; gridOpen = false }
                            else -> { board = board.pick(board.keys[index]); reveal(index) }
                        }
                    }, ::remove) { key, index -> board = board.pick(key); place(index) }
                }
                if (!compact || tray) Column(Modifier.weight(0.42f).fillMaxHeight()) {
                    if (gridOpen) Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TileGridControls(layout, board.keys.size, ::editLayout)
                        SmallButton(if (preview) "Show board" else "Preview panel") { preview = !preview }
                    }
                    else TileTray(board, hits, query, { query = it }, placed, { placed = it }, ::choose)
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).horizontalScroll(rememberScrollState())
                .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val selected = board.selected
                when {
                    reset -> {
                        Txt("Restore default tiles? Grid and appearance stay the same.")
                        SmallButton("Cancel") { reset = false }
                        SmallButton("Reset") { reset = false; commit(0, "Default tiles restored") { runtime.resetTileOrder() } }
                    }
                    more -> {
                        SmallButton("Reset tiles") { more = false; reset = true }
                        SmallButton("Panel connection") { more = false; details = true }
                    }
                    retry != null -> { Txt(message); SmallButton("Retry") { retry?.invoke() } }
                    selected != null -> {
                        val adding = board.placement is ToggleEdit.Add
                        Txt("${if (adding) "Place" else "Move"} ${label(selected)} · Page ${board.page + 1}, position ${board.target!! % board.capacity + 1}")
                        if (adding) SmallButton("Add at end") { place(board.keys.size) }
                        else if (board.keys.size == 1) Txt("Keep at least one tile")
                        else SmallButton("Remove") { remove(selected) }
                        SmallButton("Cancel") { cancel() }
                        Txt("D-pad to move · A to place · B to cancel", style = VoimaType.Muted)
                    }
                    append -> { Txt("Choose a tile to add at the end"); SmallButton("Cancel") { cancel() } }
                    else -> {
                        Txt(count(board.keys.size, "tile") + " · " + count(board.pages, "page"), style = VoimaType.BodyStrong)
                        Txt(message.ifEmpty { "Select a tile to move · + to add · X to remove · L1/R1 for pages" }, style = VoimaType.Muted)
                    }
                }
            }
        }
    }
}

private fun count(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"
