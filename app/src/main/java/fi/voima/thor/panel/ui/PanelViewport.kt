package fi.voima.thor.panel.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelStyle
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.ReadOnlyComposable
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.theme.ThorMetrics

/** Active [PanelPalette] provided inside [PanelViewport]. */
val LocalPanelPalette = staticCompositionLocalOf<PanelPalette> { PanelThemes.STOCK_DARK }

/** Active [PanelStyle] provided inside [PanelViewport]. */
val LocalPanelStyle = staticCompositionLocalOf { PanelStyle.AYN }

/** The font the panel draws in, resolved for its style (never [PanelFont.STYLE]). */
val LocalPanelFont = staticCompositionLocalOf { PanelFont.ROBOTO }

/** [text] in the active panel style's letter case (see [PanelStyle.label]). */
@Composable
@ReadOnlyComposable
fun panelLabel(text: String): String = LocalPanelStyle.current.label(text)

internal val LocalPanelCardColor = staticCompositionLocalOf<Color> { PanelThemes.STOCK_DARK.panelBackground }

/** Active normalized density (`min(w, h) / 720`, clamped to `>= 0.5`). */
val LocalPanelNormalizedDensity = staticCompositionLocalOf<Float> {
    ThorMetrics.normalizedDensity(
        ThorMetrics.THOR_BOTTOM_WIDTH_PX,
        ThorMetrics.THOR_BOTTOM_HEIGHT_PX,
    )
}

/** Converts a raw Thor design dp (at 369 dpi) into canonical 720-dp units (`× 1.5375`). */
val Float.tdp: Dp
    get() = (this * ThorMetrics.THOR_DP_TO_CANONICAL).dp

/** Converts a raw Thor design dp integer into canonical 720-dp units (`× 1.5375`). */
val Int.tdp: Dp
    get() = (this * ThorMetrics.THOR_DP_TO_CANONICAL).dp

/** Converts a raw Thor design sp into canonical 720-dp units (`× 1.5375`, with `fontScale = 1.0`). */
val Float.tsp: TextUnit
    get() = (this * ThorMetrics.THOR_DP_TO_CANONICAL).sp

/** Converts a raw Thor design sp integer into canonical 720-dp units (`× 1.5375`). */
val Int.tsp: TextUnit
    get() = (this * ThorMetrics.THOR_DP_TO_CANONICAL).sp

/**
 * Establishes the canonical 720-dp virtual coordinate space (`fontScale = 1.0`) for the
 * Thor bottom-screen panel and constrains content width to `1044` canonical dp (`720 × 1.45`).
 */
@Composable
fun PanelViewport(
    palette: PanelPalette,
    modifier: Modifier = Modifier,
    style: PanelStyle = PanelStyle.AYN,
    font: PanelFont = PanelFont.DEFAULT,
    cardAlpha: Float = 1f,
    content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        val widthPx = if (constraints.hasBoundedWidth && constraints.maxWidth > 0) {
            constraints.maxWidth
        } else {
            ThorMetrics.THOR_BOTTOM_WIDTH_PX
        }
        val heightPx = if (constraints.hasBoundedHeight && constraints.maxHeight > 0) {
            constraints.maxHeight
        } else {
            ThorMetrics.THOR_BOTTOM_HEIGHT_PX
        }
        val normalizedDensity = ThorMetrics.normalizedDensity(widthPx, heightPx)
        val shown = font.resolve(style)
        val canonicalHeightDp = heightPx / normalizedDensity
        val maxContentWidthDp = ThorMetrics.maxContentWidthCanonicalDp(canonicalHeightDp).dp

        CompositionLocalProvider(
            // The pixel font is wide: at full size, words that fit in Roboto break on tiles and beside the sliders.
            LocalDensity provides Density(density = normalizedDensity, fontScale = if (shown == PanelFont.PIXELIFY) 0.9f else 1.0f),
            LocalPanelPalette provides palette,
            LocalPanelStyle provides style,
            LocalPanelFont provides shown,
            // Roboto is the system font; bundled fonts get tabular figures so changing numbers don't jitter.
            LocalTextStyle provides (
                LocalTextStyle.current.copy(textDirection = TextDirection.Ltr).let { base ->
                    shown.family?.let { base.copy(fontFamily = it, fontFeatureSettings = "tnum") } ?: base
                }
            ),
            LocalPanelCardColor provides palette.panelBackground.copy(alpha = cardAlpha),
            LocalPanelNormalizedDensity provides normalizedDensity,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = maxContentWidthDp),
                contentAlignment = Alignment.Center,
            ) {
                content()
            }
        }
    }
}
