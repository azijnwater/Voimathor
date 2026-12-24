package fi.voima.thor.ui.assistant

import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.runtime.Composable
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.power.AppToggles
import fi.voima.thor.ui.power.InstalledApp
import fi.voima.thor.ui.power.rememberInstalledApps
import fi.voima.thor.ui.theme.VoimaType

/** Swap Screens is on the panel, as a tile or as the Swap button of the screen modes. */
internal fun swapOnPanel(s: PanelSettingsSnapshot, layout: PanelLayout): Boolean =
    PanelTile.SWAP_SCREENS.key in QuickToggleModel(s).activeKeys || s.showSwapScreensButton && PanelPart.SCREENS in layout

/** The value beside Swap Screens on the Bottom screen page. */
internal fun stayingSummary(stay: Set<String>): String = when (stay.size) {
    0 -> str(R.string.moves_every_app)
    1 -> str(R.string.one_app_stays)
    else -> str(R.string.x_apps_stay, stay.size)
}

/** The apps Swap Screens leaves where they are. */
@Composable
internal fun SwapScreensPage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    SwapScreensContent(rememberInstalledApps(), s.swapStayApps) { stay -> panel.write { swapStayApps = stay } }
}

@Composable
internal fun SwapScreensContent(apps: List<InstalledApp>?, stay: Set<String>, onChange: (Set<String>) -> Unit) {
    Section(str(R.string.apps_that_stay_where_they_are)) {
        if (apps == null) {
            Txt(str(R.string.loading_apps), style = VoimaType.Muted)
            return@Section
        }
        Txt(str(R.string.pick_your_game_launcher_to_keep_it_on_its), style = VoimaType.Muted)
        AppToggles(apps, stay) { pkg, on -> onChange(if (on) stay + pkg else stay - pkg) }
    }
}
