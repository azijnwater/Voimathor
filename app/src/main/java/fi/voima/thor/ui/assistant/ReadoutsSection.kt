package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.advanced

/** On Bottom screen: the panel's temperature unit; with Advanced settings, how it measures fps and CPU speed. */
@Composable
internal fun ReadoutsSection(panel: PanelSettings, s: PanelSettingsSnapshot) {
    Section("Readouts") {
        if (advanced()) {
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
        }
        ChoiceRow(
            "Temperature unit",
            null,
            listOf(false, true),
            s.tempFahrenheit,
            { if (it) "Fahrenheit" else "Celsius" },
        ) { v -> panel.write { tempFahrenheit = v } }
    }
}
