package fi.voima.thor.panel.keyboard

import android.content.Context
import androidx.compose.ui.graphics.Color
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.ThorPanelUiState

/** The keyboard's own theme and accent, from the panel's lists. By default it looks like the panel. */
data class KeyboardColours(val theme: Int = FOLLOW_PANEL, val accent: Int = THEMES_OWN) {
    fun palette(panel: ThorPanelUiState): PanelPalette {
        val own =
            if (theme == FOLLOW_PANEL) panel.palette
            else PanelThemes.resolve(theme, panel.systemDark, panel.customAccentArgb, panel.customColors)
        return if (isColour(accent)) PanelThemes.withAccent(own, Color(accent)) else own
    }

    companion object {
        const val FOLLOW_PANEL = 0

        /** In the place of a colour. Every real one is opaque, so it can't be one. */
        const val THEMES_OWN = 0

        /** Was a rainbow for a while, so it can still be stored or in a backup. */
        private const val ONCE_A_RAINBOW = 1

        private fun isColour(accent: Int) = accent ushr 24 == 0xFF

        /** A theme or accent of a later version is null. */
        fun knownTheme(id: Int): Int? = id.takeIf { it == FOLLOW_PANEL || it in PanelThemes.ALL_THEME_IDS }
        fun knownAccent(accent: Int): Int? = if (accent == ONCE_A_RAINBOW) THEMES_OWN else accent.takeIf { it == THEMES_OWN || isColour(it) }
    }
}

/** The keyboard as it looks beside a panel with [panel]'s theme, style and font. */
fun keyboardLook(context: Context, panel: ThorPanelUiState, colours: KeyboardColours) =
    KeyboardLook(context, colours.palette(panel), panel.style, panel.font)
