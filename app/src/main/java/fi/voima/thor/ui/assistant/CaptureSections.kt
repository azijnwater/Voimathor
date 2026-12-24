package fi.voima.thor.ui.assistant

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Splitscreen
import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.runtime.Composable
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.ToggleRow

/** Where a tile sits on the panel, as an owner would look for it: page and position count from 1. */
internal sealed interface TileSpot {
    data class On(val page: Int, val position: Int) : TileSpot
    data object Off : TileSpot
    data object Unsupported : TileSpot
}

internal fun tileSpot(key: String, pages: List<List<String>>, supported: Set<String>): TileSpot {
    if (key !in supported) return TileSpot.Unsupported
    val page = pages.indexOfFirst { key in it }
    return if (page < 0) TileSpot.Off else TileSpot.On(page + 1, pages[page].indexOf(key) + 1)
}

/** A tile's place on the panel, with the way to it: Show in editor when placed, Add to panel when not. */
@Composable
internal fun TileLocatorRow(key: String, s: PanelSettingsSnapshot, layout: PanelLayout, locate: (String) -> Unit) {
    val name = PanelTile.fromKey(key)?.defaultLabel ?: key
    val pages = TileOrder.pages(s.tileOrder, QuickToggleModel(s).activeKeys, layout.perPage)
    when (val spot = tileSpot(key, pages, s.availableTileKeys)) {
        is TileSpot.On -> SettingRow(str(R.string.x_tile, name), str(R.string.page_x_position_x_on_the_panel, spot.page, spot.position), icon = Icons.Rounded.Dashboard) {
            SmallButton(str(R.string.show_in_editor)) { locate(key) }
        }
        TileSpot.Off -> SettingRow(str(R.string.x_tile, name), str(R.string.not_on_the_panel), icon = Icons.Rounded.Dashboard) { SmallButton(str(R.string.add_to_panel)) { locate(key) } }
        TileSpot.Unsupported -> SettingRow(str(R.string.x_tile, name), str(R.string.not_available_on_this_device), icon = Icons.Rounded.Dashboard)
    }
}

internal fun screenshotTargetLabel(t: ScreenshotTarget) = when (t) {
    ScreenshotTarget.TOP -> str(R.string.top_screen)
    ScreenshotTarget.BOTTOM -> str(R.string.bottom_screen)
    ScreenshotTarget.BOTH -> str(R.string.both_screens)
    ScreenshotTarget.ASK -> str(R.string.ask_every_time)
}

/** Which display the panel's Screenshot tile captures, and whether two screens become one image. */
@Composable
internal fun ScreenshotSection(panel: PanelSettings, s: PanelSettingsSnapshot, layout: PanelLayout, locate: (String) -> Unit) {
    val target = ScreenshotTarget.fromValue(s.screenshotTargetMode)
    Section(str(R.string.screenshots)) {
        ChoiceRow(
            str(R.string.screenshot_captures),
            if (target == ScreenshotTarget.ASK) str(R.string.the_controller_shortcut_captures_the_top) else null,
            ScreenshotTarget.entries,
            target,
            ::screenshotTargetLabel,
            icon = Icons.Rounded.Screenshot,
        ) { v ->
            panel.write { screenshotTargetMode = v.value }
        }
        // Joining only means something when both screens can be captured.
        val joins = target == ScreenshotTarget.BOTH || target == ScreenshotTarget.ASK
        ToggleRow(
            str(R.string.join_both_screens_2),
            s.screenshotCombineBoth,
            enabled = joins,
            detail = if (joins) str(R.string.one_image_instead_of_two_when_capturing) else str(R.string.choose_both_screens_or_ask_every_time_to),
            icon = Icons.Rounded.Splitscreen,
        ) { v -> panel.write { screenshotCombineBoth = v } }
        TileLocatorRow(PanelTile.SCREENSHOT.key, s, layout, locate)
    }
}
