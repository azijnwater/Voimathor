package fi.voima.thor.panel.theme

import android.content.Context
import android.graphics.Typeface
import androidx.annotation.FontRes
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.res.ResourcesCompat
import fi.voima.thor.R

/**
 * The bottom panel's font, on top of its [PanelStyle]. Bundled fonts are variable and SIL OFL 1.1 (NOTICE.md); nothing
 * loads until the open panel draws text in one. Persisted as [id] under `panel_font` and in backups.
 */
enum class PanelFont(val id: Int, val title: String, val description: String, @FontRes private val res: Int?) {
    /** Roboto in AYN Style, Nunito in Voima Style. */
    STYLE(0, "Style’s own", "Changes with the style", null),
    ROBOTO(1, "Roboto", "AYN’s own", null),
    NUNITO(2, "Nunito", "Rounded", R.font.nunito),
    FREDOKA(3, "Fredoka", "Playful", R.font.fredoka),
    ATKINSON(4, "Atkinson Hyperlegible", "Easiest to read", R.font.atkinson_hyperlegible),
    ;

    /** The font [style] draws in with this choice: [STYLE] resolves to the style's own. */
    fun resolve(style: PanelStyle): PanelFont = if (this != STYLE) this else if (style == PanelStyle.VOIMA) NUNITO else ROBOTO

    /** The Compose family, or null for the system font (Roboto). Call on a resolved font. */
    @OptIn(ExperimentalTextApi::class)
    val family: FontFamily? by lazy {
        res?.let { r ->
            FontFamily(WEIGHTS.map { w -> Font(r, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w))) })
        }
    }

    /** A platform typeface at [weight], for text drawn on a canvas; the system sans-serif when not bundled or unreadable. */
    fun typeface(context: Context, weight: Int): Typeface {
        val base = res?.let { runCatching { ResourcesCompat.getFont(context, it) }.getOrNull() } ?: Typeface.SANS_SERIF
        return Typeface.create(base, weight, false)
    }

    companion object {
        val DEFAULT = STYLE
        private val WEIGHTS = listOf(400, 500, 600, 700, 800)

        fun fromId(id: Int): PanelFont = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}
