package fi.voima.thor.ui.assistant

import fi.voima.thor.panel.overlay.Toasts
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.theme.AccentPreset
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.ui.screens.changeTarget
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ColorSwatch
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun themeLabel(themeId: Int): String = PanelThemes.name(themeId)

private fun hex(argb: Int) = String.format("#%06X", 0xFFFFFF and argb)

/** Look & theme settings for the Thor bottom-screen panel. */
@Composable
internal fun AppearancePage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val selected = PanelThemeId.migrate(s.themeId)
    Section("Style") {
        Column(Modifier.padding(vertical = 10.dp)) {
            PanelStylePicker(s.panelStyle) { style -> panel.write { panelStyle = style } }
        }
    }
    Section("Font") {
        Column(Modifier.padding(vertical = 10.dp)) {
            PanelFontPicker(s.panelFont, s.panelStyle) { font -> panel.write { panelFont = font } }
        }
    }
    Section("Theme") {
        Column(Modifier.padding(vertical = 10.dp)) {
            PanelThemes.THEME_GROUPS.forEach { group ->
                ThemeSwatchGrid(group, selected, s.customAccentArgb, s.customThemeColors) { id ->
                    panel.write { themeId = id }
                }
                if (selected in group.ids && PanelThemeId.supportsCustomAccent(selected)) {
                    if (selected == PanelThemeId.CUSTOM) CustomColorSettings(panel, s)
                    Txt("Accent colour", Modifier.padding(top = 10.dp), style = VoimaType.BodyStrong)
                    Txt("Shared by Custom, Dark and Dark OLED.", style = VoimaType.Muted)
                    AccentSettings(panel, s)
                }
            }
        }
    }
    val prefs = panel.runtime.prefs
    val wallpaper = prefs.getLong(PanelWallpaper.VERSION, 0) != 0L
    val soften = wallpaper && prefs.getBoolean(PanelWallpaper.SOFTEN, true)
    WallpaperSettings(panel)
    Section("Transparency and blur") {
        PercentStepper("Background transparency", s.overlayTransparencyPercent) { v ->
            panel.write { overlayTransparencyPercent = v }
        }
        val blurEnabled = if (wallpaper) soften else s.overlayTransparencyPercent > 0
        PercentStepper(
            "Background blur",
            s.overlayBlurPercent,
            enabled = blurEnabled,
            detail = when {
                blurEnabled -> null
                wallpaper -> "Turn on Dim and blur to soften the photo."
                else -> "Raise background transparency to see blur."
            },
        ) { v -> panel.write { overlayBlurPercent = v } }
        PercentStepper("Card transparency", s.overlayCardTransparencyPercent, detail = "Dialogs stay opaque.") { v ->
            panel.write { overlayCardTransparencyPercent = v }
        }
    }
    Section("OLED protection") {
        ToggleRow("Pixel shift", s.oledPixelShift, "Moves the panel a few pixels while open") { v ->
            panel.write { oledPixelShift = v }
        }
        ToggleRow("Dim when idle", s.oledIdleAutoDim, "Dims after 60 seconds. The first touch only wakes the panel.") { v ->
            panel.write { oledIdleAutoDim = v }
        }
    }
}

@Composable
private fun WallpaperSettings(panel: PanelSettings) {
    Section("Wallpaper", Modifier.changeTarget("wallpaper")) { WallpaperRows(panel.runtime.prefs) }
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
                Toasts.show(context, "Couldn’t update wallpaper")
            } finally {
                saving = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> if (uri != null) replace(uri) }
    SettingRow(
        if (saving) "Saving wallpaper…" else "Panel photo",
        onClick = if (saving) null else ({ picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }),
    ) { ActionPill(if (selected) "Change" else "Choose") }
    if (selected) {
        ToggleRow("Dim and blur", soften, "Keep text clear over busy photos.") {
            prefs.putBoolean(PanelWallpaper.SOFTEN, it)
        }
        SettingRow("Remove wallpaper", onClick = if (saving) null else ({ replace(null) }))
    }
}

@Composable
private fun PercentStepper(
    label: String,
    value: Int,
    enabled: Boolean = true,
    detail: String? = null,
    onSet: (Int) -> Unit,
) {
    Stepper(
        label, "$value%", detail, enabled,
        onDec = { if (value > 0) onSet((value - 5).coerceAtLeast(0)) },
        onInc = { if (value < 100) onSet((value + 5).coerceAtMost(100)) },
    )
}

/**
 * The Custom theme's background, card and text swatches, with a note in place when a pick won't read: text the panel
 * swaps for white or ink, or an accent that is faint on the cards.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomColorSettings(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val colors = s.customThemeColors
    SwatchRow("Background", PanelThemes.CUSTOM_BACKGROUNDS, colors.background) { argb ->
        panel.write { customThemeColors = colors.copy(background = argb) }
    }
    SwatchRow("Cards", PanelThemes.CUSTOM_CARDS, colors.card) { argb ->
        panel.write { customThemeColors = colors.copy(card = argb) }
    }
    SwatchRow("Text", PanelThemes.CUSTOM_TEXTS, colors.text) { argb ->
        panel.write { customThemeColors = colors.copy(text = argb) }
    }
    customColorNotes(colors, s.customAccentArgb).forEach { Txt(it, Modifier.padding(vertical = 6.dp), style = VoimaType.Muted) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SwatchRow(label: String, swatches: List<AccentPreset>, picked: Int, onPick: (Int) -> Unit) {
    Txt(label, Modifier.padding(top = 10.dp), style = VoimaType.BodyStrong)
    FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        swatches.forEach { swatch ->
            ColorSwatch(swatch.color, selected = swatch.argb == picked, modifier = Modifier.semantics { contentDescription = "$label ${swatch.name}" }) {
                onPick(swatch.argb)
            }
        }
    }
}

/** What the Custom theme changes or can't help: the notes under its swatches. */
internal fun customColorNotes(colors: CustomThemeColors, accentArgb: Int): List<String> {
    val card = Color(colors.card)
    val palette = PanelThemes.resolve(PanelThemeId.CUSTOM, customAccentArgb = accentArgb, customColors = colors)
    return listOfNotNull(
        "This text is hard to read on these cards, so the panel uses ${if (palette.primary == Color.White) "white" else "dark"} text."
            .takeIf { palette.primary.toArgb() != colors.text },
        "The accent is faint on these cards. Pick a ${if (palette.isDark) "lighter" else "darker"} one below."
            .takeIf { PanelThemes.contrast(palette.accent, card) < PanelThemes.MIN_ACCENT_CONTRAST },
    )
}

/** Accent presets plus the custom colour editor (hue, saturation, brightness). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccentSettings(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val accent = s.customAccentArgb
    val presetColors = remember { PanelThemes.ACCENT_PRESETS.map { it.color } }
    var customSwatch by rememberSaveable { mutableIntStateOf(accent) }
    LaunchedEffect(accent) { if (Color(accent) !in presetColors) customSwatch = accent }
    var editing by rememberSaveable { mutableStateOf(false) }

    FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelThemes.ACCENT_PRESETS.forEach { preset ->
            ColorSwatch(preset.color, selected = preset.argb == accent,
                modifier = Modifier.semantics { contentDescription = "Accent ${preset.name}" }) {
                editing = false
                panel.write { customAccentArgb = preset.argb }
            }
        }
    }
    val isCustom = accent == customSwatch && Color(accent) !in presetColors
    SettingRow(
        "Custom colour",
        hex(customSwatch),
        onClick = { editing = !editing },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) { ColorSwatch(Color(customSwatch), selected = isCustom, size = 28.dp) }
    }
    if (editing) {
        AccentEditor(initial = customSwatch, onCancel = { editing = false }) { argb ->
            customSwatch = argb
            panel.write { customAccentArgb = argb }
            editing = false
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccentEditor(initial: Int, onCancel: () -> Unit, onSave: (Int) -> Unit) {
    val initHsv = remember(initial) { FloatArray(3).also { AndroidColor.colorToHSV(initial, it) } }
    var hue by rememberSaveable(initial) { mutableFloatStateOf(initHsv[0]) }
    var sat by rememberSaveable(initial) { mutableFloatStateOf(initHsv[1]) }
    var bri by rememberSaveable(initial) { mutableFloatStateOf(initHsv[2]) }
    val working = AndroidColor.HSVToColor(floatArrayOf(hue, sat, bri))
    val changed = working != initial

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        ColorSwatch(Color(working), selected = true, size = 48.dp)
        Txt(if (changed) "${hex(working)} (was ${hex(initial)})" else hex(working), style = VoimaType.Metric)
    }
    Stepper("Hue", "${hue.roundToInt()}°", onDec = { hue = (hue - 5f).coerceIn(0f, 360f) }, onInc = { hue = (hue + 5f).coerceIn(0f, 360f) })
    Stepper("Saturation", percent((sat * 100).roundToInt()), onDec = { sat = (sat - 0.02f).coerceIn(0f, 1f) }, onInc = { sat = (sat + 0.02f).coerceIn(0f, 1f) })
    Stepper("Brightness", percent((bri * 100).roundToInt()), onDec = { bri = (bri - 0.02f).coerceIn(0f, 1f) }, onInc = { bri = (bri + 0.02f).coerceIn(0f, 1f) })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton("Save colour") { onSave(working) }
        SecondaryButton("Undo changes") { hue = initHsv[0]; sat = initHsv[1]; bri = initHsv[2] }
        SecondaryButton("Close") { onCancel() }
    }
}
