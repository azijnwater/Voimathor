package fi.voima.thor.ui.assistant

import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.screens.changeTarget

/**
 * On Bottom screen: the small extras on the panel a player may not want. Each one off also stops its reads, so a
 * hidden extra costs nothing. What its parts show is chosen in Edit panel.
 */
@Composable
internal fun ShowOnPanelSection(panel: PanelSettings, s: PanelSettingsSnapshot) {
    Section(str(R.string.show_on_the_panel), Modifier.changeTarget("panel-extras")) {
        ToggleRow(str(R.string.network_speed), s.showNetworkSpeed) { v -> panel.write { showNetworkSpeed = v } }
        ToggleRow(str(R.string.battery_time_left), s.showBatteryTimeLeft) { v -> panel.write { showBatteryTimeLeft = v } }
        if (advanced()) {
            ToggleRow(str(R.string.bluetooth_and_wi_fi_icons), s.showConnectionIcons) { v -> panel.write { showConnectionIcons = v } }
        }
    }
}
