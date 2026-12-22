package fi.voima.thor.ui.assistant

import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.rowsToBuild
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
    var query by rememberSaveable { mutableStateOf("") }
    // Chosen apps first, in the order the page opened with: a row that moved when switched would take the focus along.
    val first = remember { stay }
    Section(str(R.string.apps_that_stay_where_they_are)) {
        if (apps == null) {
            Txt(str(R.string.loading_apps), style = VoimaType.Muted)
            return@Section
        }
        Txt(str(R.string.pick_your_game_launcher_to_keep_it_on_its), style = VoimaType.Muted)
        TextInputRow(str(R.string.search), query, placeholder = str(R.string.app_name_hint)) { query = it }
        val q = query.trim()
        val shown = remember(apps, q) {
            apps.filter { it.label.contains(q, ignoreCase = true) }.sortedByDescending { it.packageName in first }
        }
        shown.take(rowsToBuild(shown.size, shown)).forEach { app ->
            key(app.packageName) {
                ToggleRow(app.label, app.packageName in stay, app = app.packageName) { on ->
                    onChange(if (on) stay + app.packageName else stay - app.packageName)
                }
            }
        }
        if (shown.isEmpty()) Txt(str(R.string.no_app_called_x, q), style = VoimaType.Muted)
    }
}
