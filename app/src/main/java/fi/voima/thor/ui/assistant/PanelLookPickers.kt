package fi.voima.thor.ui.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.sp
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Nunito
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

private val PickShape = RoundedCornerShape(16.dp)

/** A picked card: a 2 dp accent border marks the choice; the focus mark stays the only tint. */
private fun Modifier.pickBorder(picked: Boolean) =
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
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { cards(Modifier.fillMaxWidth()) }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { cards(Modifier.weight(1f)) }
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
            .focusClick(PickShape, role = Role.RadioButton, onClick = onClick)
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
                    style.pick("60 HZ MODE", "60 Hz"),
                    style = sample.copy(color = Voima.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                )
            }
            BasicText(style.label("Stick Lights"), style = sample.copy(fontWeight = FontWeight.SemiBold))
        }
        Txt(style.title, style = VoimaType.BodyStrong)
        Txt(style.description, style = VoimaType.Muted)
    }
}

/**
 * Every panel theme as a small panel preview with its name, in [PanelThemes.THEME_GROUPS]. [compact] drops the group
 * captions, for the setup step.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeSwatchGrid(
    selected: Int,
    customAccentArgb: Int,
    onSelect: (Int) -> Unit,
    groups: List<PanelThemes.ThemeGroup> = PanelThemes.THEME_GROUPS,
    showGroupTitles: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        groups.forEach { group ->
            if (showGroupTitles) BasicText(group.title, Modifier.padding(start = 4.dp, top = 4.dp), style = VoimaType.Caption)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                group.ids.forEach { id -> ThemeSwatch(id, id == selected, customAccentArgb) { onSelect(id) } }
            }
        }
    }
}

@Composable
private fun ThemeSwatch(themeId: Int, picked: Boolean, customAccentArgb: Int, onClick: () -> Unit) {
    val dark = PanelThemes.resolve(themeId, systemDark = true, customAccentArgb = customAccentArgb)
    // Follow system shows its light half on the left, its dark half on the right.
    val light = if (themeId == PanelThemeId.FOLLOW_SYSTEM) PanelThemes.resolve(themeId, systemDark = false) else dark
    Column(
        Modifier.width(112.dp)
            .semantics { this.selected = picked }
            .focusClick(PickShape, role = Role.RadioButton, onClick = onClick)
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
        Txt(PanelThemes.name(themeId), style = (if (picked) VoimaType.BodyStrong else VoimaType.Body).copy(fontSize = 14.sp), maxLines = 1)
    }
}
