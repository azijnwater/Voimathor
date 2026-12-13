package fi.voima.thor.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import fi.voima.thor.update.UpdateAction
import fi.voima.thor.update.UpdateState
import fi.voima.thor.update.Updater
import fi.voima.thor.update.Version
import fi.voima.thor.update.row
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

/** The Updates section bound to the app's [Updater]. */
@Composable
fun UpdatesSection() {
    val updater = Updater.get(LocalContext.current)
    val state by updater.state.collectAsState()
    val auto by updater.autoUpdate.collectAsState()
    UpdatesSection(updater.installed, state, auto, updater::act, updater::setAutoUpdate)
}

@Composable
fun UpdatesSection(
    installed: Version,
    state: UpdateState,
    autoUpdate: Boolean,
    onAction: (UpdateAction) -> Unit,
    onAutoUpdate: (Boolean) -> Unit,
) {
    Section("Updates") {
        SettingRow("Version") { Txt(installed.toString(), style = VoimaType.BodyStrong) }
        val row = state.row()
        // Always focusable, so focus stays here while a check or download runs.
        SettingRow(row.title, row.detail, onClick = { row.action?.let(onAction) }) {
            when {
                row.progress != null -> Txt(row.progress, style = VoimaType.BodyStrong.copy(color = Voima.Muted))
                row.action != null -> ActionPill(row.action.label, accent = row.action != UpdateAction.CHECK)
            }
        }
        if (state != UpdateState.Off) ToggleRow("Install updates automatically", autoUpdate) { onAutoUpdate(it) }
    }
}
