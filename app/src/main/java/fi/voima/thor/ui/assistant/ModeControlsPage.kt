package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.ToggleRow

/** The hub row's summary: how many of the Mode page's three controls show. */
internal fun modeSummary(l: PanelLayout): String {
    val shown = listOf(l.displayModes, l.brightness, l.volume).count { it }
    return if (shown == 0) "Hidden" else if (shown == 1) "1 control" else "$shown controls"
}

/** Bottom screen > Mode controls: what the panel's Mode page holds. The panel redraws as each row changes. */
@Composable
internal fun ModeControlsPage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val layout by panel.runtime.layout.collectAsState()
    fun edit(change: (PanelLayout) -> PanelLayout) = panel.runtime.updateLayout(change)

    Section("Mode page") {
        if (!layout.modePageShown) {
            SettingRow("Mode page hidden", "The panel shows only Settings, its tiles. Turn a control on to bring Mode back.")
        }
        ToggleRow("Display modes", layout.displayModes) { v -> edit { it.copy(displayModes = v) } }
        if (layout.displayModes) {
            ToggleRow("Swap screens button", s.showSwapScreensButton) { v -> panel.write { showSwapScreensButton = v } }
            ToggleRow("Confirm before switching to Top only", s.showCloseBottomScreenTip) { v ->
                panel.write { noMoreCloseTip = !v }
            }
        }
        ToggleRow("Brightness", layout.brightness) { v -> edit { it.copy(brightness = v) } }
        if (layout.brightness) {
            ToggleRow("Stick light slider", s.showLedBrightnessSlider) { v -> panel.write { showLedBrightnessSlider = v } }
        }
        ToggleRow("Volume", layout.volume) { v -> edit { it.copy(volume = v) } }
    }
}
