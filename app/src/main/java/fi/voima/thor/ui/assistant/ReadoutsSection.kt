package fi.voima.thor.ui.assistant

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Thermostat
import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.runtime.Composable
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.advanced

/** On Bottom screen: the panel's temperature unit; with Advanced settings, how it measures fps and CPU speed. */
@Composable
internal fun ReadoutsSection(panel: PanelSettings, s: PanelSettingsSnapshot) {
    Section(str(R.string.readouts)) {
        if (advanced()) {
            ToggleRow(str(R.string.measure_the_games_own_fps), s.accurateGameFps, detail = str(R.string.off_counts_every_frame_the_screen_draws), icon = Icons.Rounded.Speed) { v ->
                panel.write { accurateGameFps = v }
            }
            ChoiceRow(
                str(R.string.cpu_speed_readout),
                null,
                listOf(false, true),
                s.cpuFreqScalingMode,
                { if (it) str(R.string.current_limit) else str(R.string.chip_maximum) },
                icon = Icons.Rounded.Memory,
            ) { v -> panel.write { cpuFreqScalingMode = v } }
        }
        ChoiceRow(
            str(R.string.temperature_unit),
            null,
            listOf(false, true),
            s.tempFahrenheit,
            { if (it) str(R.string.fahrenheit) else str(R.string.celsius) },
            icon = Icons.Rounded.Thermostat,
        ) { v -> panel.write { tempFahrenheit = v } }
    }
}
