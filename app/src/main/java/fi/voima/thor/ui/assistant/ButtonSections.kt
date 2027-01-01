package fi.voima.thor.ui.assistant

import androidx.compose.foundation.layout.Box
import fi.voima.thor.core.Thor
import fi.voima.thor.core.Feature
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Launch
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Height
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VerticalSplit
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.keyboard.KeyPlace
import fi.voima.thor.panel.keyboard.KeyboardMode
import fi.voima.thor.panel.keyboard.KeyboardView
import fi.voima.thor.panel.keyboard.Swiper
import fi.voima.thor.ui.components.CheckChip
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.search.soughtAs
import fi.voima.thor.ui.theme.VoimaType
import androidx.compose.ui.platform.LocalConfiguration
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
@OptIn(ExperimentalLayoutApi::class)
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
        Txt(str(R.string.shown), style = VoimaType.Label)
        FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            KeyboardMode.entries.forEach { mode ->
                val on = mode in s.keyboardModes
                CheckChip(str(KeyboardView.title(mode)), on) {
                    val next = if (on) s.keyboardModes - mode else s.keyboardModes + mode
                    // One always stays, or the Keyboard tile would open nothing.
                    if (next.isNotEmpty()) panel.write { keyboardModes = next }
                }
            }
        }
        // Without Type the keyboard never opens for a text field, and the letters have no order to pick.
        if (KeyboardMode.TYPE in s.keyboardModes) {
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
            ChoiceRow(str(R.string.position), null, KeyPlace.entries, s.keyboardPlace, { it.label }, icon = Icons.Rounded.Height) { v ->
                panel.write { keyboardPlace = v }
            }
            val english = remember(LocalConfiguration.current) { Swiper.isEnglish(TypeLayout.systemLocales(ctx)) }
            val swipeNote = str(if (english) R.string.english_for_now else R.string.needs_english_as_the_thors_language)
            ToggleRow(str(R.string.swipe_typing), s.keyboardSwipe, detail = swipeNote, icon = Icons.Rounded.Gesture) { v ->
                panel.write { keyboardSwipe = v }
            }
            ToggleRow(str(R.string.vibrate_on_key_press), s.keyboardVibrate, icon = Icons.Rounded.Vibration) { v ->
                panel.write { keyboardVibrate = v }
            }
            ToggleRow(str(R.string.type_with_the_controller), s.keyboardController, icon = Icons.Rounded.Gamepad) { v ->
                panel.write { keyboardController = v }
            }
        }
        if (KeyboardMode.TOUCHPAD in s.keyboardModes) {
            ChoiceRow(
                str(R.string.keyboard_touchpad),
                null,
                listOf(false, true),
                s.touchpadTouches,
                { str(if (it) R.string.touchpad_touch else R.string.touchpad_mouse) },
                icon = Icons.Rounded.TouchApp,
            ) { v -> panel.write { touchpadTouches = v } }
            ChoiceRow(
                str(R.string.number_of_touchpads),
                null,
                listOf(false, true),
                s.twoTouchpads,
                { str(if (it) R.string.touchpads_two else R.string.touchpads_one) },
                icon = Icons.Rounded.VerticalSplit,
            ) { v -> panel.write { twoTouchpads = v } }
        }
        val colours = s.keyboardColours
        Txt(str(R.string.theme), style = VoimaType.Label)
        Box(Modifier.soughtAs(str(R.string.theme))) {
            ThemeStrip(colours.theme, s.customAccentArgb, s.customThemeColors, panelTheme = s.themeId) { v ->
                panel.write { keyboardColours = keyboardColours.copy(theme = v) }
            }
        }
        Txt(str(R.string.accent), style = VoimaType.Label)
        Box(Modifier.soughtAs(str(R.string.accent))) {
            KeyboardAccentPicker(colours.accent) { v -> panel.write { keyboardColours = keyboardColours.copy(accent = v) } }
        }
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
