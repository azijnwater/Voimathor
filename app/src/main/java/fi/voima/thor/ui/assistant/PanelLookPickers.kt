package fi.voima.thor.ui.assistant

import fi.voima.thor.core.Thor
import fi.voima.thor.core.Feature
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import fi.voima.thor.panel.ui.WallpaperPreset
import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlin.math.ceil
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.panel.keyboard.KeyboardColours
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.ui.components.ColorSwatch
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Nunito
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

internal val PickShape = RoundedCornerShape(16.dp)

/** A picked card: a 2 dp accent border marks the choice; the focus mark stays the only tint. */
@Composable
internal fun Modifier.pickBorder(picked: Boolean) =
    border(if (picked) 2.dp else 1.dp, if (picked) Voima.Accent else Voima.Border.copy(alpha = 0.6f), PickShape)

/** The two panel styles as side-by-side cards, each lettered in its own font; stacked when narrow. */
@Composable
internal fun PanelStylePicker(selected: PanelStyle, onSelect: (PanelStyle) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 420.dp
        val cards: @Composable (Modifier) -> Unit = { m ->
            PanelStyle.entries.forEach { style -> StyleCard(style, style == selected, m) { onSelect(style) } }
        }
        if (stacked) {
            FocusStrip { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { cards(Modifier.fillMaxWidth()) } }
        } else {
            FocusStrip { Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) { cards(Modifier.weight(1f).fillMaxHeight()) } }
        }
    }
}

@Composable
private fun StyleCard(style: PanelStyle, picked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val family = if (style == PanelStyle.VOIMA) Nunito else FontFamily.Default
    val sample = TextStyle(fontFamily = family, fontSize = 15.sp, lineHeight = 19.sp, color = Voima.Text)
    Column(
        modifier
            .semantics { this.selected = picked }
            .focusClick(PickShape, role = Role.RadioButton, selected = picked, onClick = onClick)
            .background(Voima.Raised, PickShape)
            .pickBorder(picked)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.background(Voima.AccentFill, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 2.dp),
            ) {
                BasicText(
                    style.pick(str(R.string.t_60_hz_mode), str(R.string.t_60_hz)),
                    style = sample.copy(color = Voima.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                )
            }
            BasicText(style.label(str(if (Thor.has(Feature.LIGHTS)) R.string.stick_lights else R.string.bluetooth)), style = sample.copy(fontWeight = FontWeight.SemiBold))
        }
        Txt(style.title, style = VoimaType.BodyStrong)
    }
}

/** The width that fits [perRow] cards with 10 dp between them. FlowRow rounds the gaps up, and wraps the last card over one pixel. */
@Composable
private fun cardWidth(available: Dp, perRow: Int): Dp = with(LocalDensity.current) {
    ((available.roundToPx() - ceil(10.dp.toPx()).toInt() * (perRow - 1)) / perRow).toDp()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeSwatchGrid(
    group: PanelThemes.ThemeGroup,
    selected: Int,
    customAccentArgb: Int,
    customColors: CustomThemeColors,
    onSelect: (Int) -> Unit,
) {
    // As many swatches of at least 112 dp as fit, widened so every row spans the card.
    BoxWithConstraints {
        val perRow = ((maxWidth + 10.dp) / 122.dp).toInt().coerceAtLeast(1)
        val width = cardWidth(maxWidth, perRow)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(group.title, Modifier.padding(start = 4.dp, top = 4.dp), style = VoimaType.Caption)
            FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                maxItemsInEachRow = perRow) {
                group.ids.forEach { id -> ThemeSwatch(id, id == selected, customAccentArgb, customColors, width) { onSelect(id) } }
            }
        }
    }
}

/**
 * Every panel theme in one row that scrolls sideways, for setup and the keyboard: Left and Right on the D-pad walk through them all,
 * and focus starts at the picked one. Custom and One color show only once picked: their colours are set in Appearance.
 * With [panelTheme] the first choice is to look like the panel, which has that theme.
 */
@Composable
internal fun ThemeStrip(
    selected: Int,
    customAccentArgb: Int,
    customColors: CustomThemeColors = CustomThemeColors.DEFAULT,
    panelTheme: Int? = null,
    onSelect: (Int) -> Unit,
) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val ids = listOfNotNull(KeyboardColours.FOLLOW_PANEL.takeIf { panelTheme != null }) +
        PanelThemes.ALL_THEME_IDS.filter { it != PanelThemeId.CUSTOM && it != PanelThemeId.ONE_COLOUR || it == selected }
    var seen by remember { mutableStateOf(selected.takeIf { panelTheme == null }) }
    // In setup it opens at its left end, as a new panel has the last theme. Otherwise the picked theme is in view, one swatch in
    // from the edge, whoever picks it (a tap here or the panel).
    LaunchedEffect(selected) {
        if (selected == seen) return@LaunchedEffect
        seen = selected
        val index = ids.indexOf(selected).coerceAtLeast(0)
        val step = with(density) { (STRIP_SWATCH + 10.dp).roundToPx() }
        val view = snapshotFlow { scroll.viewportSize }.first { it > 0 }
        val left = step * index
        val target = when {
            left - step < scroll.value -> left - step
            left + 2 * step > scroll.value + view -> left + 2 * step - view
            else -> return@LaunchedEffect
        }
        scroll.scrollTo(target.coerceIn(0, scroll.maxValue))
    }
    FocusStrip(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ids.forEach { id ->
                val follows = id == KeyboardColours.FOLLOW_PANEL
                ThemeSwatch(
                    panelTheme.takeIf { follows } ?: id, id == selected, customAccentArgb, customColors, STRIP_SWATCH,
                    name = if (follows) str(R.string.follow_panel) else PanelThemes.name(id),
                ) { onSelect(id) }
            }
        }
    }
}

/** The keyboard's accent: the theme's own or one of the panel's. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeyboardAccentPicker(selected: Int, onSelect: (Int) -> Unit) {
    FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AccentCard(str(R.string.themes_own), selected == KeyboardColours.THEMES_OWN) { onSelect(KeyboardColours.THEMES_OWN) }
        PanelThemes.ACCENT_PRESETS.forEach { preset ->
            val name = preset.name
            ColorSwatch(preset.color, preset.argb == selected, Modifier.semantics { contentDescription = name }) { onSelect(preset.argb) }
        }
    }
}

@Composable
private fun AccentCard(title: String, picked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.height(44.dp)
            .semantics { this.selected = picked }
            .focusClick(PickShape, role = Role.RadioButton, selected = picked, onClick = onClick)
            .background(Voima.Raised, PickShape)
            .pickBorder(picked)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(title, style = if (picked) VoimaType.BodyStrong else VoimaType.Body, maxLines = 1)
    }
}

private val STRIP_SWATCH = 116.dp

@Composable
private fun ThemeSwatch(
    themeId: Int,
    picked: Boolean,
    customAccentArgb: Int,
    customColors: CustomThemeColors,
    width: Dp,
    modifier: Modifier = Modifier,
    name: String = PanelThemes.name(themeId),
    onClick: () -> Unit,
) {
    val dark = PanelThemes.resolve(themeId, systemDark = true, customAccentArgb = customAccentArgb, customColors = customColors)
    // Follow system shows its light half on the left, its dark half on the right.
    val light = if (themeId == PanelThemeId.FOLLOW_SYSTEM) PanelThemes.resolve(themeId, systemDark = false) else dark
    Column(
        modifier.width(width)
            .semantics { this.selected = picked }
            .focusClick(PickShape, role = Role.RadioButton, selected = picked, onClick = onClick)
            .background(Voima.Raised, PickShape)
            .pickBorder(picked)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().height(52.dp)
                .background(light.primaryBackground, RoundedCornerShape(10.dp))
                .drawBehind {
                    if (light !== dark) drawRect(dark.primaryBackground, Offset(size.width / 2f, 0f))
                }
                .padding(6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Column(
                    Modifier.weight(1f).height(40.dp).background(light.panelBackground, RoundedCornerShape(7.dp)).padding(6.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(Modifier.size(10.dp).background(light.accent, CircleShape))
                    Box(Modifier.fillMaxWidth().height(4.dp).background(light.primary, RoundedCornerShape(2.dp)))
                }
                Box(
                    Modifier.size(width = 22.dp, height = 40.dp).background(dark.panelBackground, RoundedCornerShape(7.dp)),
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(12.dp).background(dark.accent, RoundedCornerShape(4.dp))) }
            }
        }
        Txt(name, style = (if (picked) VoimaType.BodyStrong else VoimaType.Body).copy(fontSize = 14.sp), maxLines = 1)
    }
}

/** Voimathor's own wallpapers, as small pictures. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WallpaperPresets(selected: WallpaperPreset?, onSelect: (WallpaperPreset) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        val perRow = if (maxWidth < 420.dp) 3 else WallpaperPreset.entries.size
        val width = cardWidth(maxWidth, perRow)
        FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), maxItemsInEachRow = perRow) {
            WallpaperPreset.entries.forEach { preset ->
                val name = str(preset.label)
                Canvas(
                    Modifier.width(width).aspectRatio(1240f / 1080f)
                        .semantics { this.selected = preset == selected; contentDescription = name }
                        .focusClick(PickShape, role = Role.RadioButton, selected = preset == selected) { onSelect(preset) }
                        .pickBorder(preset == selected)
                        .padding(4.dp).clip(RoundedCornerShape(12.dp)),
                ) { with(preset) { draw() } }
            }
        }
    }
}

/** The panel fonts as cards, each lettered in its own font. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PanelFontPicker(selected: PanelFont, style: PanelStyle, onSelect: (PanelFont) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val perRow = ((maxWidth + 10.dp) / 150.dp).toInt().coerceIn(1, PanelFont.entries.size)
        val width = cardWidth(maxWidth, perRow)
        FocusFlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), maxItemsInEachRow = perRow) {
            PanelFont.entries.forEach { font ->
                FontCard(font, style, font == selected, Modifier.width(width).fillMaxRowHeight()) { onSelect(font) }
            }
        }
    }
}

@Composable
private fun FontCard(font: PanelFont, style: PanelStyle, picked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shown = font.resolve(style)
    val sample = TextStyle(fontFamily = shown.family ?: FontFamily.Default, color = Voima.Text)
    Column(
        modifier
            .semantics { this.selected = picked }
            .focusClick(PickShape, role = Role.RadioButton, selected = picked, onClick = onClick)
            .background(Voima.Raised, PickShape)
            .pickBorder(picked)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        BasicText("Aa 60", style = sample.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold), maxLines = 1)
        BasicText(font.title, style = sample.copy(fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold), maxLines = 2)
    }
}
