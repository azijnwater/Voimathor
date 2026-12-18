package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.screens.changeTarget

/**
 * On Bottom screen: the small extras on the panel a player may not want. Each one off also stops its reads, so a
 * hidden extra costs nothing. The FPS card and the readouts are sized with the tiles, in Grid & labels.
 */
@Composable
internal fun ShowOnPanelSection(panel: PanelSettings, s: PanelSettingsSnapshot, layout: PanelLayout) {
    Section("Show on the panel", Modifier.changeTarget("panel-extras")) {
        ToggleRow("Network speed", s.showNetworkSpeed) { v -> panel.write { showNetworkSpeed = v } }
        ToggleRow("Battery time left", s.showBatteryTimeLeft) { v -> panel.write { showBatteryTimeLeft = v } }
        ToggleRow(
            "Frame time graph",
            s.showFrameTimeGraph,
            if (layout.fpsCard) null else "Shows when FPS and refresh rate is on in Grid & labels.",
        ) { v -> panel.write { showFrameTimeGraph = v } }
        if (advanced()) {
            ToggleRow("Bluetooth and Wi-Fi icons", s.showConnectionIcons) { v -> panel.write { showConnectionIcons = v } }
        }
    }
}
