package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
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

internal fun tileSpot(key: String, active: List<String>, supported: Set<String>, perPage: Int): TileSpot {
    if (key !in supported) return TileSpot.Unsupported
    val index = active.indexOf(key)
    if (index < 0) return TileSpot.Off
    val per = perPage.coerceAtLeast(1)
    return TileSpot.On(index / per + 1, index % per + 1)
}

/** A tile's place on the panel, with the way to it: Show in editor when placed, Add to panel when not. */
@Composable
internal fun TileLocatorRow(key: String, s: PanelSettingsSnapshot, layout: PanelLayout, locate: (String) -> Unit) {
    val name = PanelTile.fromKey(key)?.defaultLabel ?: key
    when (val spot = tileSpot(key, QuickToggleModel(s).activeKeys, s.availableTileKeys, layout.perPage)) {
        is TileSpot.On -> SettingRow("$name tile", "Page ${spot.page}, position ${spot.position} on the panel") {
            SmallButton("Show in editor") { locate(key) }
        }
        TileSpot.Off -> SettingRow("$name tile", "Not on the panel") { SmallButton("Add to panel") { locate(key) } }
        TileSpot.Unsupported -> SettingRow("$name tile", "Not available on this device")
    }
}

internal fun screenshotTargetLabel(t: ScreenshotTarget) = when (t) {
    ScreenshotTarget.TOP -> "Top screen"
    ScreenshotTarget.BOTTOM -> "Bottom screen"
    ScreenshotTarget.BOTH -> "Both screens"
    ScreenshotTarget.ASK -> "Ask every time"
}

/** Which display the panel's Screenshot tile captures, and whether two screens become one image. */
@Composable
internal fun ScreenshotSection(panel: PanelSettings, s: PanelSettingsSnapshot, layout: PanelLayout, locate: (String) -> Unit) {
    val target = ScreenshotTarget.fromValue(s.screenshotTargetMode)
    Section("Screenshots") {
        ChoiceRow(
            "Screenshot captures",
            if (target == ScreenshotTarget.ASK) "The controller shortcut captures the top screen." else null,
            ScreenshotTarget.entries,
            target,
            ::screenshotTargetLabel,
        ) { v ->
            panel.write { screenshotTargetMode = v.value }
        }
        // Joining only means something when both screens can be captured.
        val joins = target == ScreenshotTarget.BOTH || target == ScreenshotTarget.ASK
        ToggleRow(
            "Join both screens",
            s.screenshotCombineBoth,
            enabled = joins,
            detail = if (joins) "One image instead of two when capturing both screens." else "Choose Both screens or Ask every time to join them.",
        ) { v -> panel.write { screenshotCombineBoth = v } }
        TileLocatorRow(PanelTile.SCREENSHOT.key, s, layout, locate)
    }
}
