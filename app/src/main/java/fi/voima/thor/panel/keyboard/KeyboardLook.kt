package fi.voima.thor.panel.keyboard

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemes

/** A theme, style and font of the panel, as the keyboard draws them. */
class KeyboardLook(context: Context, palette: PanelPalette, private val style: PanelStyle, font: PanelFont) {
    val dark = palette.isDark
    private val ground = palette.primaryBackground.copy(alpha = 1f)
    private val accentColor = palette.accent.copy(alpha = 1f)

    /** The panel's card outline, in the themes whose cards need one to show. */
    val border: Int? = palette.cardBorder?.toArgb()

    private val card = palette.panelBackground.copy(alpha = 1f)
    private val face =
        if (dark) edge(lerp(lerp(card, Color.White, 0.055f), accentColor, 0.07f), palette.primary)
        else maxOf(card, palette.fifth.copy(alpha = 1f), compareBy { it.luminance() })

    private val inkColor = PanelThemes.readableText(if (dark) Color(0xFFE9E9EE) else lerp(palette.primary, Color.Black, 0.1f), face)
    private val tintAlpha = if (dark) 0.125f else 0.08f
    private val tinted = lerp(face, accentColor, tintAlpha)
    private val signColor = accentOn(tinted, if (dark) 5f else 4.5f)
    private val quietColor = PanelThemes.mutedText(palette.onBackground().secondary, ground)
    private val raisedColor = if (dark) lerp(face, Color.White, 0.10f) else Color.White
    private val litAlpha = if (dark) 0.46f else 0.20f

    val background = ground.toArgb()
    val onBackground = palette.onBackground().primary.toArgb()

    /** Straight on the background: the words that aren't the first one, and the digits. */
    val quiet = quietColor.toArgb()

    /** The signs along the lower edge, fainter than [quiet]: they are for once in a while. */
    val faint = lerp(quietColor, ground, 0.25f).toArgb()

    /** What the keys lie on, from its upper to its lower edge. Light cards on a dark background would turn grey with some of it. */
    val surface = face.toArgb()
    val surfaceTop = (if (dark) lerp(face, Color.White, 0.035f) else lerp(face, Color.White, 0.6f)).toArgb()
    val surfaceEnd = (if (dark) lerp(face, Color.Black, 0.10f) else lerp(face, lerp(accentColor, if (ground.luminance() < 0.4f) face else ground, 0.8f), 0.28f)).toArgb()
    val text = inkColor.toArgb()

    /** Under every key that isn't a letter, and under the slim bar. */
    val tint = accentColor.copy(alpha = tintAlpha).toArgb()
    val barTint = accentColor.copy(alpha = tintAlpha * if (dark) 0.6f else 0.95f).toArgb()

    /** The surface with the tint on it, as one colour. */
    val function = tinted.toArgb()

    /** The accent as a sign on [function], lighter or darker only as far as it needs to be read. */
    val sign = signColor.toArgb()

    /** Under a finger, and under a key that is on. */
    val lit = accentColor.copy(alpha = litAlpha).toArgb()
    private val onLitColor = PanelThemes.readableText(if (dark) Color.White else inkColor, lerp(face, accentColor, litAlpha))
    val onLit = onLitColor.toArgb()

    /** [onLit] and [sign] for what has no surface under it. They differ only in a custom theme whose cards are far from its background. */
    val onLitBackground = lerp(ground, accentColor, litAlpha)
        .let { if (PanelThemes.contrast(onLitColor, it) >= MIN_SIGN) onLitColor else PanelThemes.readableText(onLitColor, it) }.toArgb()
    val signOnBackground = (if (PanelThemes.contrast(signColor, ground) >= MIN_SIGN) signColor else accentOn(ground, 4.5f)).toArgb()

    val accent = accentColor.toArgb()
    val accentTop = lerp(accentColor, Color.White, 0.11f).toArgb()
    val accentEnd = lerp(accentColor, Color.Black, 0.03f).toArgb()
    val onAccent = palette.onAccent.copy(alpha = 1f).toArgb()

    /** The letter over a finger and the row a hold shows. */
    val popup = raisedColor.toArgb()
    val onPopup = PanelThemes.readableText(signColor, raisedColor).toArgb()
    val hint = PanelThemes.mutedText(Color(onPopup), raisedColor).toArgb()

    val regular: Typeface = font.resolve(style).typeface(context, 400)
    val bold: Typeface = font.resolve(style).typeface(context, 600)
    fun label(text: String) = style.label(text)

    /**
     * The accent, lighter or darker only as far as it needs to be read on [under]. A custom theme can have light cards on a dark
     * background, so that is asked of what is really under it.
     */
    private fun accentOn(under: Color, least: Float): Color {
        val away = if (PanelThemes.contrast(under, Color.White) > PanelThemes.contrast(under, Color.Black)) Color.White else Color.Black
        return (0..20).map { lerp(accentColor, away, it * 0.05f) }.firstOrNull { PanelThemes.contrast(it, under) >= least } ?: away
    }

    /** [color], eased toward [ink] only as far as its edge needs to show on the background. An outline shows it already. */
    private fun edge(color: Color, ink: Color): Color {
        if (border != null) return color
        return (0..20).map { lerp(color, ink, it * 0.02f) }.firstOrNull { PanelThemes.contrast(it, ground) >= MIN_EDGE } ?: color
    }

    private companion object {
        /** What the panel's own cards have on their background in its dark themes. */
        const val MIN_EDGE = 1.12f
        const val MIN_SIGN = 3.5f
    }
}
