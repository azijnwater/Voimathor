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
import androidx.compose.ui.unit.dp
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.panel.controls.PanelPrefs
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
    val settings = VoimaSettings.get(LocalContext.current)
    val app by settings.state.collectAsState()
    Section("") {
        ChoiceRow("App theme", options = AppTheme.entries, selected = app.appTheme, optionLabel = { it.label }) { theme ->
            settings.update { it.copy(appTheme = theme) }
        }
    }
    val selected = PanelThemeId.migrate(s.themeId)
    Section("Style") {
        Column(Modifier.padding(vertical = 10.dp)) {
            PanelStylePicker(s.panelStyle) { style -> panel.write { panelStyle = style } }
        }
    }
    Section("Theme") {
        Column(Modifier.padding(vertical = 10.dp)) {
            ThemeSwatchGrid(selected, s.customAccentArgb, onSelect = { id -> panel.write { themeId = id } })
        }
    }
    if (PanelThemeId.supportsCustomAccent(selected)) {
        Section("Accent colour") { AccentSettings(panel, s) }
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
        ToggleRow("Dim when idle", s.oledIdleAutoDim, "After 60 s without a touch") { v ->
            panel.write { oledIdleAutoDim = v }
        }
    }
}

@Composable
private fun WallpaperSettings(panel: PanelSettings) {
    Section("Wallpaper", Modifier.changeTarget("wallpaper")) { WallpaperRows(panel.runtime.prefs) }
}

/**
 * The panel photo's rows, shared by Bottom screen > Appearance and setup: pick one with the system photo picker, and
 * once there is one, Dim and blur and Remove. [beforeChange] runs before every change.
 */
@Composable
internal fun WallpaperRows(prefs: PanelPrefs, beforeChange: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rev by prefs.revision.collectAsState()
    val selected = remember(rev) { prefs.getLong(PanelWallpaper.VERSION, 0) != 0L }
    val soften = remember(rev) { prefs.getBoolean(PanelWallpaper.SOFTEN, true) }
    var saving by remember { mutableStateOf(false) }
    fun replace(uri: Uri?) {
        beforeChange()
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
            beforeChange()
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
        presetColors.forEach { c ->
            ColorSwatch(c, selected = c.toArgb() == accent) {
                editing = false
                panel.write { customAccentArgb = c.toArgb() }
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
