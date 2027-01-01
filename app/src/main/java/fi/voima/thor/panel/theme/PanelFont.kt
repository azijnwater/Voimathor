package fi.voima.thor.panel.theme

import fi.voima.thor.core.str
import fi.voima.thor.core.variableFont
import androidx.annotation.StringRes
import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font as PlatformFont
import android.graphics.fonts.FontFamily as PlatformFamily
import androidx.annotation.FontRes
import androidx.compose.ui.text.font.FontFamily
import fi.voima.thor.R
import java.util.concurrent.ConcurrentHashMap

/**
 * The bottom panel's font, on top of its [PanelStyle]. Bundled fonts are variable and SIL OFL 1.1 (NOTICE.md); nothing
 * loads until the open panel draws text in one. Persisted as [id] under `panel_font` and in backups.
 */
enum class PanelFont(val id: Int, @StringRes private val titleRes: Int, @FontRes private val res: Int?, private val weight: (Int) -> Int = { it }) {
    /** Roboto in AYN Style, Nunito in Voima Style. */
    STYLE(0, R.string.styles_own, null),
    ROBOTO(1, R.string.roboto, null),
    /** Drawn as heavy as the app draws it: at Roboto's weights it looks thin. */
    NUNITO(2, R.string.nunito, R.font.nunito, { minOf(it + 200, 900) }),
    /** Its bold runs together at panel sizes, so it stays under semibold. */
    FREDOKA(3, R.string.fredoka, R.font.fredoka, { 400 + (it - 400) * 3 / 8 }),
    ATKINSON(4, R.string.atkinson_hyperlegible, R.font.atkinson_hyperlegible),
    /** Pixel letters. Its figures were taken out, as they are hard to tell apart, so Android's show. Its boldest is 700. */
    PIXELIFY(5, R.string.pixelify_sans, R.font.pixelify_sans, { minOf(it, 700) }),
    ;

    val title: String get() = str(titleRes)


    /** The font [style] draws in with this choice: [STYLE] resolves to the style's own. */
    fun resolve(style: PanelStyle): PanelFont = if (this != STYLE) this else if (style == PanelStyle.VOIMA) NUNITO else ROBOTO

    /** The Compose family, or null for the system font (Roboto). Call on a resolved font. */
    val family: FontFamily? by lazy {
        res?.let { r ->
            FontFamily(WEIGHTS.map { w -> variableFont(r, w, weight(w)) })
        }
    }

    private val typefaces = ConcurrentHashMap<Int, Typeface>()

    /**
     * A platform typeface at [bold], for text drawn on a canvas; the system sans-serif when not bundled or unreadable.
     * Made once and kept: Android never frees a font's copy of its file.
     */
    fun typeface(context: Context, bold: Int): Typeface {
        val r = res ?: return Typeface.create(Typeface.SANS_SERIF, bold, false)
        val drawn = typefaces[bold] ?: synchronized(typefaces) {
            typefaces[bold] ?: load(context, r, bold)?.also { typefaces[bold] = it }
        }
        return drawn ?: Typeface.create(Typeface.SANS_SERIF, bold, false)
    }

    private fun load(context: Context, @FontRes r: Int, bold: Int): Typeface? =
        runCatching {
            // A variable font takes its weight from the axis: Typeface.create would leave it at its lightest.
            val font = PlatformFont.Builder(context.resources, r).setWeight(bold).setFontVariationSettings("'wght' ${weight(bold)}").build()
            Typeface.CustomFallbackBuilder(PlatformFamily.Builder(font).build()).setStyle(font.style).build()
        }.getOrNull()

    companion object {
        val DEFAULT = STYLE
        private val WEIGHTS = listOf(400, 500, 600, 700, 800)

        fun fromId(id: Int): PanelFont = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}
