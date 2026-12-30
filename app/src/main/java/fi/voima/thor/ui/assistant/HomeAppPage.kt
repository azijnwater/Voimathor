package fi.voima.thor.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.dual.HomeApps
import fi.voima.thor.dual.ShortcutActions
import fi.voima.thor.ui.components.CheckChip
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.power.rememberInstalledApps
import fi.voima.thor.ui.screens.AppChoice
import fi.voima.thor.ui.theme.VoimaType

/** The name of [picked], or null when Android's own home opens on [display]: nothing is picked, or the app is gone. */
@Composable
internal fun homeAppName(picked: String?, display: Int): String? {
    val ctx = LocalContext.current
    return remember(picked, display) { picked?.takeIf { HomeApps.startOf(ctx, it, display) != null }?.let { ShortcutActions.appName(ctx, it) } }
}

/** What Home opens on one screen. The app of the [other] screen isn't offered: most apps run only once and would move. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeAppPage(picked: String?, other: String?, display: Int, onPick: (String?) -> Unit) {
    val name = homeAppName(picked, display)
    val apps = rememberInstalledApps(launchers = true)
    Section("") {
        Txt(str(R.string.home_shortcuts_open_it), style = VoimaType.Muted)
        FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CheckChip(str(R.string.androids_own), name == null) { onPick(null) }
            if (name != null) CheckChip(name, true) { onPick(picked) }
        }
        AppChoice(remember(apps, picked, other) { apps?.filter { it.packageName != other && (name == null || it.packageName != picked) } }) { onPick(it) }
    }
}
