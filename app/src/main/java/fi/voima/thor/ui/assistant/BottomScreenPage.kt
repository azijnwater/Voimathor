package fi.voima.thor.ui.assistant

import fi.voima.thor.core.Feature
import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.Thor
import fi.voima.thor.core.listed
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.focusOnReturn
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.rememberChild
import fi.voima.thor.ui.screens.changeTarget
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.launch

enum class AssistantTab(@StringRes private val labelRes: Int) {
    EDIT_PANEL(R.string.edit_panel),
    APPEARANCE(R.string.appearance),
    SWAP_SCREENS(R.string.swap_screens),
    HOME_TOP(R.string.home_app_on_the_top_screen),
    HOME_BOTTOM(R.string.home_app_on_the_bottom_screen);

    val label: String get() = str(labelRes)
}

/**
 * "Bottom screen": the panel at a glance with its tile actions first, then everything else that shapes it on this one
 * page; only Appearance (themes, wallpaper) and the tile editor open on their own.
 * Reads and writes [PanelSettings] in-process so every change reflects on the panel immediately.
 */
@Composable
fun BottomScreenPage() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val nav = LocalNav.current
    val panel = remember { PanelSettings(ctx) }
    val snap = panel.snapshot()
    var child by rememberChild()
    val open = AssistantTab.entries.find { it.name == child }

    LifecycleResumeEffect(panel) {
        val job = scope.launch { runCatching { panel.refreshOnResume() } }
        onPauseOrDispose { job.cancel() }
    }

    if (open != AssistantTab.EDIT_PANEL) ShowPanelAlong(panel.runtime)

    if (open != null) {
        if (open != AssistantTab.EDIT_PANEL) SubPageHeader(str(R.string.bottom_screen), open.label) { child = null }
        when (open) {
            AssistantTab.APPEARANCE -> AppearancePage(panel, snap)
            AssistantTab.SWAP_SCREENS -> SwapScreensPage(panel, snap)
            AssistantTab.HOME_TOP -> HomeAppPage(snap.homeAppTop, other = snap.homeAppBottom, Thor.TOP_DISPLAY) { app ->
                panel.write { homeAppTop = app }
                child = null
            }
            AssistantTab.HOME_BOTTOM -> HomeAppPage(snap.homeAppBottom, other = snap.homeAppTop, Thor.BOTTOM_DISPLAY) { app ->
                panel.write { homeAppBottom = app }
                child = null
            }
            AssistantTab.EDIT_PANEL -> PanelEditorPage(panel, snap, tile = nav?.route?.key) { child = null }
        }
        return
    }
    val layout by panel.runtime.layout.collectAsStateWithLifecycle()
    val connected = panel.connectionStatus()
    PanelCard(panel, snap, layout, connected) { child = it.name }
    Section("") {
        NavRow(
            AssistantTab.APPEARANCE.label,
            icon = Icons.Rounded.Palette,
            value = listed(listOf(snap.panelStyle.title, themeLabel(PanelThemeId.migrate(snap.themeId)))),
            modifier = Modifier.focusOnReturn(AssistantTab.APPEARANCE.name),
        ) { child = AssistantTab.APPEARANCE.name }
        if (swapOnPanel(snap, layout)) {
            NavRow(
                AssistantTab.SWAP_SCREENS.label,
                icon = Icons.Rounded.SwapVert,
                value = stayingSummary(snap.swapStayApps),
                modifier = Modifier.focusOnReturn(AssistantTab.SWAP_SCREENS.name),
            ) { child = AssistantTab.SWAP_SCREENS.name }
        }
        if (Thor.has(Feature.SHORTCUTS)) listOf(
            Triple(AssistantTab.HOME_TOP, snap.homeAppTop, Thor.TOP_DISPLAY),
            Triple(AssistantTab.HOME_BOTTOM, snap.homeAppBottom, Thor.BOTTOM_DISPLAY),
        ).forEach { (tab, picked, display) ->
            NavRow(
                tab.label,
                icon = Icons.Rounded.Home,
                value = homeAppName(picked, display) ?: str(R.string.androids_own),
                modifier = Modifier.focusOnReturn(tab.name).run { if (tab == AssistantTab.HOME_TOP) changeTarget("home-apps") else this },
            ) { child = tab.name }
        }
        if (Thor.has(Feature.RECENTS)) ToggleRow(str(R.string.replace_androids_recent_apps), snap.replaceAndroidsRecents, icon = Icons.Rounded.FilterNone) { on -> panel.write { replaceAndroidsRecents = on } }
    }
    MediaSettings(panel, snap.revision)
    ShowOnPanelSection(panel, snap)
    ButtonSections(panel, snap, layout, connected)
    ReadoutsSection(panel, snap)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PanelCard(
    panel: PanelSettings,
    s: PanelSettingsSnapshot,
    layout: PanelLayout,
    connected: Boolean,
    open: (AssistantTab) -> Unit,
) {
    val reconnect = rememberReconnector(panel)
    val tiles = QuickToggleModel(s).activeKeys.size
    val pages = TileOrder.pages(s.tileOrder, QuickToggleModel(s).activeKeys, layout.perPage).size
    // Preview beside the actions on the top screen; above them on the narrow bottom screen.
    val compact = compactWidth()
    Section("") {
        val body: @Composable (Modifier) -> Unit = { m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt(str(R.string.your_panel), style = VoimaType.Heading)
                // The connection is a status line under the title; Reconnect joins the actions only when needed.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusDot(if (connected) Status.OK else Status.WARN)
                    Txt(
                        str(
                            if (connected) R.string.x_on_x else R.string.x_on_x_panel_not_connected,
                            plural(R.plurals.tiles, tiles), plural(R.plurals.pages, pages),
                        ),
                        style = VoimaType.Muted,
                    )
                }
                FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(str(R.string.edit_panel), Modifier.focusOnReturn(AssistantTab.EDIT_PANEL.name)) { open(AssistantTab.EDIT_PANEL) }
                    if (!connected) {
                        SecondaryButton(if (reconnect.busy) str(R.string.reconnecting) else str(R.string.reconnect)) { if (!reconnect.busy) reconnect.run() }
                    }
                }
            }
        }
        if (compact) {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PanelPreview(width = 200.dp, blurPercent = s.overlayBlurPercent)
                body(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                PanelPreview(width = 200.dp, blurPercent = s.overlayBlurPercent)
                body(Modifier.weight(1f))
            }
        }
    }
}
