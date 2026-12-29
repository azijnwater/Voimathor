package fi.voima.thor.ui.assistant

import fi.voima.thor.core.Thor
import fi.voima.thor.core.Feature
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Launch
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.platform.LocalContext
import fi.voima.thor.R
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.str
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import fi.voima.thor.panel.keyboard.TypeLayout
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.screens.changeTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Opens on": the last page the panel showed, or always one page. */
internal enum class OpensOn(@StringRes private val labelRes: Int) {
    LAST(R.string.last_page), MODE(R.string.mode), SETTINGS(R.string.settings);

    val label: String get() = str(labelRes)
}

internal fun opensOn(rememberLastTab: Boolean, layout: PanelLayout): OpensOn = when {
    !layout.modePageShown -> OpensOn.SETTINGS
    rememberLastTab -> OpensOn.LAST
    layout.startPage == StartPage.SETTINGS -> OpensOn.SETTINGS
    else -> OpensOn.MODE
}

/** On Bottom screen: whether the AYN button opens this panel and where it opens; with Advanced settings, the panel's buttons. */
@Composable
internal fun ButtonSections(panel: PanelSettings, s: PanelSettingsSnapshot, layout: PanelLayout, connected: Boolean) {
    val scope = rememberCoroutineScope()
    var switching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val controlsEnabled = (!Thor.has(Feature.STOCK_TAKEOVER) || s.replaceStock) && !switching
    val ctx = LocalContext.current
    val otherPanel = remember { Conflict.PANEL.installed(ctx) }
    val needsPanel = if (!Thor.has(Feature.STOCK_TAKEOVER) || s.replaceStock) null else str(R.string.use_this_panel_for_the_ayn_button_first)

    if (Thor.has(Feature.STOCK_TAKEOVER)) Section(str(R.string.ayn_button), Modifier.changeTarget("ayn-button")) {
        ToggleRow(
            str(R.string.use_this_panel_for_the_ayn_button),
            s.replaceStock,
            enabled = !switching,
            detail = when {
                switching -> str(R.string.switching_panels)
                failed && !connected -> str(R.string.the_switch_didnt_go_through_try_reconnect)
                failed || (connected && s.replaceStock != panel.stockDisabled) -> str(R.string.the_switch_didnt_go_through_try_again)
                !s.replaceStock -> str(R.string.the_ayn_button_opens_the_stock_panel)
                otherPanel -> str(R.string.another_bottom_screen_app_is_installed_let)
                else -> null
            },
            icon = Icons.Rounded.Gamepad,
        ) { replace ->
            switching = true
            scope.launch {
                try {
                    failed = !withContext(Dispatchers.IO) { panel.runtime.applyReplaceStock(replace) }
                    panel.refreshStatus()
                } finally {
                    switching = false
                }
            }
        }
    }

    if (Thor.has(Feature.KEYBOARD)) Section(str(R.string.keyboard)) {
        ToggleRow(
            str(R.string.use_it_for_every_text_field),
            s.keyboardForTextFields,
            detail = needsPanel ?: str(R.string.in_place_of_androids_keyboard),
            enabled = controlsEnabled,
            icon = Icons.Rounded.Keyboard,
        ) { v -> panel.write { keyboardForTextFields = v } }
        ChoiceRow(
            str(R.string.layout),
            null,
            TypeLayout.entries,
            s.keyboardLayout,
            { it.label },
            icon = Icons.Rounded.Language,
        ) { v -> panel.write { keyboardLayout = v } }
    }

    Section(str(R.string.opening)) {
        if (layout.modePageShown) {
            ChoiceRow(str(R.string.opens_on), null, OpensOn.entries, opensOn(s.rememberLastTab, layout), { it.label }, icon = Icons.AutoMirrored.Rounded.Launch) { v ->
                if (v != OpensOn.LAST) {
                    panel.runtime.updateLayout { it.copy(startPage = if (v == OpensOn.SETTINGS) StartPage.SETTINGS else StartPage.MODE) }
                }
                panel.write { rememberLastTab = v == OpensOn.LAST }
            }
        } else {
            SettingRow(str(R.string.opens_on_settings), str(R.string.the_mode_page_is_empty_so_the_panel_has), icon = Icons.Rounded.Settings)
        }
        ToggleRow(str(R.string.reopen_on_the_last_tile_page), s.rememberLastQuickTogglePage, icon = Icons.Rounded.History) { v ->
            panel.write { rememberLastQuickTogglePage = v }
        }
    }

    if (advanced()) Section(str(R.string.panel_buttons)) {
        if (Thor.has(Feature.RECENTS)) ToggleRow(str(R.string.recent_apps_button), s.showTasksButton, icon = Icons.Rounded.Apps) { v -> panel.write { showTasksButton = v } }
        ToggleRow(str(R.string.edit_button), s.showEditButton, detail = str(R.string.opens_edit_panel_from_the_panel), icon = Icons.Rounded.Edit) { v -> panel.write { showEditButton = v } }
    }
}
