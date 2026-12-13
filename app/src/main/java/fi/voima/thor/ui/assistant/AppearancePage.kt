package fi.voima.thor.ui.assistant

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.ColorSwatch
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.roundToInt

private enum class ThemeSource(val label: String) { STOCK("Stock"), CUSTOM("Custom") }

private val StockThemes = listOf(PanelThemeId.FOLLOW_SYSTEM, PanelThemeId.STOCK_LIGHT, PanelThemeId.STOCK_DARK)

private val PaletteThemes = PanelThemes.CUSTOM_THEME_IDS

internal fun themeLabel(themeId: Int): String = when (themeId) {
    PanelThemeId.FOLLOW_SYSTEM -> "Follow system"
    PanelThemeId.STOCK_LIGHT -> "Light"
    PanelThemeId.LEGACY_DARK, PanelThemeId.STOCK_DARK -> "Dark"
    PanelThemeId.DARK -> "Dark"
    PanelThemeId.DARK_OLED -> "Dark OLED"
    PanelThemeId.NORSE_FOREST -> "Norse forest"
    PanelThemeId.MJOLNIR_STEEL -> "Mjölnir steel"
    PanelThemeId.VALHALLA_SUNSET -> "Valhalla sunset"
    PanelThemeId.AURORA_BOREALIS -> "Aurora borealis"
    PanelThemeId.RETRO_PHOSPHOR -> "Retro phosphor"
    PanelThemeId.ROYAL_ASGARD -> "Royal Asgard"
    PanelThemeId.NIFLHEIM_DUSK -> "Niflheim dusk"
    else -> "Dark"
}

private fun hex(argb: Int) = String.format("#%06X", 0xFFFFFF and argb)

/** Look & theme settings for the Thor bottom-screen panel. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearancePage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val selected = if (s.themeId == PanelThemeId.LEGACY_DARK) PanelThemeId.STOCK_DARK else s.themeId
    val isStock = PanelThemeId.isStock(selected)
    val active = if (isStock) ThemeSource.STOCK else ThemeSource.CUSTOM

    var lastStock by rememberSaveable { mutableIntStateOf(if (isStock) selected else PanelThemeId.STOCK_DARK) }
    var lastCustom by rememberSaveable { mutableIntStateOf(if (!isStock) selected else PanelThemeId.DARK) }
    LaunchedEffect(selected) {
        if (isStock) lastStock = selected else lastCustom = selected
    }
    fun setTheme(id: Int) = panel.write { themeId = id }

    Section("Theme") {
        ChoiceRow(
            "Theme",
            null,
            ThemeSource.entries,
            active,
            { it.label },
        ) { src ->
            when (src) {
                ThemeSource.STOCK -> setTheme(lastStock)
                ThemeSource.CUSTOM -> setTheme(lastCustom)
            }
        }
        when (active) {
            ThemeSource.STOCK -> ChoiceRow(
                "Light or dark",
                null,
                StockThemes,
                selected,
                ::themeLabel,
            ) { setTheme(it) }
            ThemeSource.CUSTOM -> ChoiceRow(
                "Palette",
                null,
                PaletteThemes,
                selected,
                ::themeLabel,
            ) { setTheme(it) }
        }
        if (PanelThemeId.supportsCustomAccent(selected)) {
            AccentSettings(panel, s)
        }
    }

    Section("Transparency") {
        PercentStepper(
            "Background transparency",
            null,
            s.overlayTransparencyPercent,
            0,
            100,
        ) { v -> panel.write { overlayTransparencyPercent = v } }
        PercentStepper(
            "Card transparency",
            null,
            s.overlayCardTransparencyPercent,
            0,
            100,
        ) { v -> panel.write { overlayCardTransparencyPercent = v } }
        PercentStepper(
            "Blur",
            null,
            s.overlayBlurPercent,
            0,
            100,
        ) { v -> panel.write { overlayBlurPercent = v } }
    }
}

@Composable
private fun PercentStepper(label: String, detail: String?, value: Int, min: Int, max: Int, onSet: (Int) -> Unit) {
    Stepper(
        label,
        "$value%",
        detail,
        onDec = { (value - 5).coerceIn(min, max).let { if (it != value) onSet(it) } },
        onInc = { (value + 5).coerceIn(min, max).let { if (it != value) onSet(it) } },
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

    Txt("Accent colour", style = VoimaType.BodyStrong)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        presetColors.forEach { c ->
            ColorSwatch(c, selected = c.toArgb() == accent) { panel.write { customAccentArgb = c.toArgb() } }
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
    Stepper("Saturation", "${(sat * 100).roundToInt()}%", onDec = { sat = (sat - 0.02f).coerceIn(0f, 1f) }, onInc = { sat = (sat + 0.02f).coerceIn(0f, 1f) })
    Stepper("Brightness", "${(bri * 100).roundToInt()}%", onDec = { bri = (bri - 0.02f).coerceIn(0f, 1f) }, onInc = { bri = (bri + 0.02f).coerceIn(0f, 1f) })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton("Save colour") { onSave(working) }
        SecondaryButton("Undo changes") { hue = initHsv[0]; sat = initHsv[1]; bri = initHsv[2] }
        SecondaryButton("Close") { onCancel() }
    }
}
