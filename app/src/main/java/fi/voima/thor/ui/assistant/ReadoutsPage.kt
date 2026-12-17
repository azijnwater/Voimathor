package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.ToggleRow

internal fun readoutsSummary(s: PanelSettingsSnapshot) = if (s.tempFahrenheit) "Fahrenheit" else "Celsius"

/** Bottom screen > Readouts: how the panel measures and labels what it shows. */
@Composable
internal fun ReadoutsPage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    Section("Readouts") {
        ToggleRow("Measure the game's own fps", s.accurateGameFps, detail = "Off counts every frame the screen draws.") { v ->
            panel.write { accurateGameFps = v }
        }
        ChoiceRow(
            "CPU speed readout",
            null,
            listOf(false, true),
            s.cpuFreqScalingMode,
            { if (it) "Current limit" else "Chip maximum" },
        ) { v -> panel.write { cpuFreqScalingMode = v } }
        ChoiceRow(
            "Temperature unit",
            null,
            listOf(false, true),
            s.tempFahrenheit,
            { if (it) "Fahrenheit" else "Celsius" },
        ) { v -> panel.write { tempFahrenheit = v } }
    }
}
