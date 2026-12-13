package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow

/** "Opens on": the last page the panel showed, or always one page. */
internal enum class OpensOn(val label: String) { LAST("Last page"), MODE("Mode"), SETTINGS("Settings") }

internal fun opensOn(rememberLastTab: Boolean, layout: PanelLayout): OpensOn = when {
    rememberLastTab -> OpensOn.LAST
    !layout.modePageShown || layout.startPage == StartPage.SETTINGS -> OpensOn.SETTINGS
    else -> OpensOn.MODE
}

/** One column or row more or fewer than the panel shows now, within what fits with the parts that are on. */
internal fun PanelLayout.stepColumns(delta: Int) = copy(columns = (shownColumns + delta).coerceIn(PanelLayout.MIN_COLUMNS, maxColumns))
internal fun PanelLayout.stepRows(delta: Int) = copy(rows = (shownRows + delta).coerceIn(PanelLayout.MIN_ROWS, maxRows))

/**
 * Bottom screen > Layout: which parts of the panel show and how big its toggle grid is. The panel redraws as each
 * row changes.
 */
@Composable
internal fun LayoutPage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val layout by panel.runtime.layout.collectAsState()
    fun edit(change: (PanelLayout) -> PanelLayout) = panel.runtime.updateLayout(change)

    Section("Settings page") {
        Stepper("Columns", "${layout.shownColumns}", onDec = { edit { it.stepColumns(-1) } }, onInc = { edit { it.stepColumns(1) } })
        Stepper("Rows", "${layout.shownRows}", onDec = { edit { it.stepRows(-1) } }, onInc = { edit { it.stepRows(1) } })
        ToggleRow("Toggle names", layout.toggleNames) { v -> edit { it.copy(toggleNames = v) } }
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

    Section("Mode page") {
        ToggleRow("Display modes", layout.displayModes) { v -> edit { it.copy(displayModes = v) } }
        if (layout.displayModes) {
            ToggleRow("Swap screens button", s.showSwapScreensButton) { v -> panel.write { showSwapScreensButton = v } }
        }
        ToggleRow("Brightness", layout.brightness) { v -> edit { it.copy(brightness = v) } }
        if (layout.brightness) {
            ToggleRow("Stick light slider", s.showLedBrightnessSlider) { v -> panel.write { showLedBrightnessSlider = v } }
        }
        ToggleRow("Volume", layout.volume) { v -> edit { it.copy(volume = v) } }
    }

    Section("Panel") {
        val modes = if (layout.modePageShown) OpensOn.entries else listOf(OpensOn.LAST, OpensOn.SETTINGS)
        ChoiceRow("Opens on", null, modes, opensOn(s.rememberLastTab, layout), { it.label }) { v ->
            panel.write { rememberLastTab = (v == OpensOn.LAST) }
            if (v != OpensOn.LAST) {
                edit { it.copy(startPage = if (v == OpensOn.SETTINGS) StartPage.SETTINGS else StartPage.MODE) }
            }
        }
        ToggleRow("Recent apps button", s.showTasksButton) { v -> panel.write { showTasksButton = v } }
        ToggleRow("Edit button", s.showEditButton) { v -> panel.write { showEditButton = v } }
    }
}
