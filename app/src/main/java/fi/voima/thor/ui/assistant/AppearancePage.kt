package fi.voima.thor.ui.assistant

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Opacity
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.ui.graphics.vector.ImageVector
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.panel.overlay.Toasts
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.lights.Rgb
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.WallpaperPreset
import fi.voima.thor.ui.NO_FILE_PICKER
import fi.voima.thor.ui.lights.ColourPicker
import fi.voima.thor.ui.openOther
import fi.voima.thor.ui.screens.changeTarget
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ColorSwatch
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun themeLabel(themeId: Int): String = PanelThemes.name(themeId)

/** Look & theme settings for the Thor bottom-screen panel. */
@Composable
internal fun AppearancePage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val context = LocalContext.current
    val selected = PanelThemeId.migrate(s.themeId)
    Section(str(R.string.style)) {
        Column(Modifier.padding(vertical = 10.dp)) {
            PanelStylePicker(s.panelStyle) { style -> panel.write { panelStyle = style } }
        }
    }
    Section(str(R.string.font)) {
        Column(Modifier.padding(vertical = 10.dp)) {
            PanelFontPicker(s.panelFont, s.panelStyle) { font -> panel.write { panelFont = font } }
        }
    }
    Section(str(R.string.theme)) {
        Column(Modifier.padding(vertical = 10.dp)) {
            PanelThemes.THEME_GROUPS.forEach { group ->
                ThemeSwatchGrid(group, selected, s.customAccentArgb, s.customThemeColors) { id ->
                    panel.write { themeId = id }
                }
                if (selected in group.ids && (PanelThemeId.supportsCustomAccent(selected) || selected == PanelThemeId.ONE_COLOUR)) {
                    ThemeColours(panel, s, selected)
                }
            }
        }
    }
    val prefs = panel.runtime.prefs
    val wallpaper = prefs.getLong(PanelWallpaper.VERSION, 0) != 0L
    val soften = wallpaper && prefs.getBoolean(PanelWallpaper.SOFTEN, true)
    WallpaperSettings(panel)
    Section(str(R.string.transparency_and_blur)) {
        PercentStepper(str(R.string.background_transparency), s.overlayTransparencyPercent, icon = Icons.Rounded.Opacity) { v ->
            panel.write { overlayTransparencyPercent = v }
        }
        val blurEnabled = if (wallpaper) soften else s.overlayTransparencyPercent > 0
        PercentStepper(
            str(R.string.background_blur),
            s.overlayBlurPercent,
            enabled = blurEnabled,
            icon = Icons.Rounded.BlurOn,
        ) { v -> panel.write { overlayBlurPercent = v } }
        PercentStepper(str(R.string.card_transparency), s.overlayCardTransparencyPercent, icon = Icons.Rounded.Layers) { v ->
            panel.write { overlayCardTransparencyPercent = v }
        }
    }
    Section(str(R.string.oled_protection)) {
        ToggleRow(str(R.string.pixel_shift), s.oledPixelShift, icon = Icons.Rounded.Grain) { v ->
            panel.write { oledPixelShift = v }
        }
        ToggleRow(str(R.string.dim_when_idle), s.oledIdleAutoDim, icon = Icons.Rounded.BrightnessLow) { v ->
            panel.write { oledIdleAutoDim = v }
        }
        // The AYN button is the way back, so this needs it.
        if (s.replaceStock) {
            ToggleRow(str(R.string.bottom_screen_off_when_idle), s.bottomOffWhenIdle, icon = Icons.Rounded.VisibilityOff) { v ->
                panel.write { bottomOffWhenIdle = v }
            }
        }
    }
}

@Composable
private fun WallpaperSettings(panel: PanelSettings) {
    Section(str(R.string.wallpaper), Modifier.changeTarget("wallpaper")) { WallpaperRows(panel.runtime.prefs) }
}

@Composable
private fun WallpaperRows(prefs: PanelPrefs) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rev by prefs.revision.collectAsState()
    val selected = remember(rev) { prefs.getLong(PanelWallpaper.VERSION, 0) != 0L }
    val soften = remember(rev) { prefs.getBoolean(PanelWallpaper.SOFTEN, true) }
    var saving by remember { mutableStateOf(false) }
    fun replace(uri: Uri?) {
        saving = true
        scope.launch {
            try {
                PanelWallpaper.replace(context, prefs, uri)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toasts.show(context, str(R.string.couldnt_update_wallpaper))
            } finally {
                saving = false
            }
        }
    }
    val preset = remember(rev) { WallpaperPreset.of(prefs.getLong(PanelWallpaper.VERSION, 0)) }
    WallpaperPresets(preset) { scope.launch(prefs.writeDispatcher) { PanelWallpaper.pick(context, prefs, it) } }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> if (uri != null) replace(uri) }
    SettingRow(
        if (saving) str(R.string.saving_wallpaper) else str(R.string.panel_photo),
        onClick = if (saving) null else ({
            context.openOther(NO_FILE_PICKER) { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
        }),
        icon = Icons.Rounded.Wallpaper,
    ) { ActionPill(if (selected && preset == null) str(R.string.change) else str(R.string.choose)) }
    if (selected) {
        ToggleRow(str(R.string.dim_and_blur), soften, icon = Icons.Rounded.BlurOn) {
            prefs.putBoolean(PanelWallpaper.SOFTEN, it)
        }
        SettingRow(str(R.string.remove_wallpaper), onClick = if (saving) null else ({ replace(null) }), icon = Icons.Rounded.Delete)
    }
}

@Composable
private fun PercentStepper(
    label: String,
    value: Int,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onSet: (Int) -> Unit,
) {
    Stepper(
        label, "$value%", null, enabled, icon,
        onDec = { if (value > 0) onSet((value - 5).coerceAtLeast(0)) },
        onInc = { if (value < 100) onSet((value + 5).coerceAtMost(100)) },
    )
}

/** The colours a theme lets the player choose, each with the colour picker under its row. */
@Composable
private fun ThemeColours(panel: PanelSettings, s: PanelSettingsSnapshot, theme: Int) {
    var open by rememberSaveable { mutableStateOf<Int?>(null) }

    @Composable
    fun row(@StringRes title: Int, argb: Int, set: (Int) -> Unit) {
        val focus = remember { FocusRequester() }
        Box(Modifier.focusRequester(focus)) {
            SettingRow(str(title), onClick = { open = if (open == title) null else title }) {
                ColorSwatch(Color(argb), selected = open == title, size = 30.dp)
            }
        }
        if (open == title) {
            ColourPicker(
                Rgb.of(argb), emptyList(), forScreen = true,
                onPick = { set(0xFF000000.toInt() or (it.r shl 16) or (it.g shl 8) or it.b) },
            ) {
                runCatching { focus.requestFocus() }
                open = null
            }
        }
    }

    val colours = s.customThemeColors
    Column(Modifier.padding(top = 10.dp)) {
        if (theme == PanelThemeId.CUSTOM) {
            row(R.string.background, colours.background) { panel.write { customThemeColors = customThemeColors.copy(background = it) } }
            row(R.string.cards, colours.card) { panel.write { customThemeColors = customThemeColors.copy(card = it) } }
            row(R.string.text, colours.text) { panel.write { customThemeColors = customThemeColors.copy(text = it) } }
        }
        if (theme == PanelThemeId.ONE_COLOUR) {
            row(R.string.colour, colours.tint) { panel.write { customThemeColors = customThemeColors.copy(tint = it) } }
        } else {
            row(R.string.accent, s.customAccentArgb) { panel.write { customAccentArgb = it } }
        }
    }
}
