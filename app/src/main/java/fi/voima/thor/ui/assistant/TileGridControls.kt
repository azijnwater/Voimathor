package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType

/** One column or row more or fewer than the panel shows now, within what fits with the parts that are on. */
internal fun PanelLayout.stepColumns(delta: Int) =
    if (delta > 0 && shownColumns == maxColumns) this
    else copy(columns = (shownColumns + delta).coerceIn(PanelLayout.MIN_COLUMNS, maxColumns))
internal fun PanelLayout.stepRows(delta: Int) =
    if (delta > 0 && shownRows == maxRows) this
    else copy(rows = (shownRows + delta).coerceIn(PanelLayout.MIN_ROWS, maxRows))

/** Icons-only tiles are offered from [PanelLayout.ICONS_ONLY_MIN_COLUMNS] columns; below that names always show. */
internal val PanelLayout.canHideNames: Boolean
    get() = toggleNames && shownColumns >= PanelLayout.ICONS_ONLY_MIN_COLUMNS

/** Whether the tile-names switch is offered: from 5 columns, or while names are off so they can come back. */
internal val PanelLayout.namesSwitchShown: Boolean
    get() = canHideNames || !toggleNames

/** What to turn off for another column, or null while there is room or nothing else limits it. */
internal fun columnLimit(l: PanelLayout): String? = when {
    l.shownColumns < l.maxColumns -> null
    l.fpsCard -> "Hide the FPS card for more columns"
    l.canHideNames -> "Hide tile names for more columns"
    else -> null
}

/** What to turn off for another row, or null while there is room or nothing else limits it. */
internal fun rowLimit(l: PanelLayout): String? = when {
    l.shownRows < l.maxRows -> null
    l.readouts == Readouts.FULL ->
        if (l.canHideNames) "Shorten Temperature and load or hide tile names for more rows"
        else "Shorten Temperature and load for more rows"
    l.readouts == Readouts.OFF -> if (l.canHideNames) "Hide tile names for more rows" else null
    // One line to off frees a row only without names.
    !l.namesShown -> "Turn off Temperature and load for more rows"
    l.canHideNames -> "Turn off Temperature and load and hide tile names for more rows"
    else -> null
}

/** A stored size larger than what shows comes back once there is room again; say so instead of hiding it. */
private fun kept(stored: Int, shown: Int, noun: String) = if (stored > shown) " · $stored $noun saved for when there is room" else ""

/** The Settings page's capacity and what it means for [tiles] tiles. */
internal fun gridSummary(l: PanelLayout, tiles: Int): String {
    val pages = TileOrder.pageCount(tiles, l.perPage)
    return "${l.shownColumns} × ${l.shownRows} · ${l.perPage} tiles per page · " + if (pages == 1) "1 page" else "$pages pages"
}

/**
 * The tile grid's size and the parts that share the Settings page with it. Shared by Bottom screen > Layout and the
 * tile editor's Grid & labels, so both explain the same limits. [tiles] is how many tiles are on the panel.
 */
@Composable
internal fun TileGridControls(layout: PanelLayout, tiles: Int, edit: ((PanelLayout) -> PanelLayout) -> Unit) {
    Txt(gridSummary(layout, tiles), style = VoimaType.BodyStrong)
    Stepper(
        "Columns", layout.shownColumns.toString(),
        (columnLimit(layout) ?: "Up to ${layout.maxColumns}") + kept(layout.columns, layout.shownColumns, "columns"),
        onDec = { edit { it.stepColumns(-1) } },
        onInc = { edit { it.stepColumns(1) } },
    )
    Stepper(
        "Rows", layout.shownRows.toString(),
        (rowLimit(layout) ?: "Up to ${layout.maxRows}") + kept(layout.rows, layout.shownRows, "rows"),
        onDec = { edit { it.stepRows(-1) } },
        onInc = { edit { it.stepRows(1) } },
    )
    if (layout.namesSwitchShown) {
        ToggleRow(
            "Tile names",
            layout.toggleNames,
            if (!layout.toggleNames && layout.namesShown) "Names show below 5 columns" else null,
        ) { v -> edit { it.copy(toggleNames = v) } }
    }
    ToggleRow("FPS and refresh rate", layout.fpsCard) { v -> edit { it.copy(fpsCard = v) } }
    ChoiceRow(
        "Temperature and load",
        null,
        Readouts.entries,
        layout.readouts,
        {
            when (it) {
                Readouts.FULL -> "Full"
                Readouts.LINE -> "One line"
                Readouts.OFF -> "Off"
            }
        },
    ) { v -> edit { it.copy(readouts = v) } }
}
