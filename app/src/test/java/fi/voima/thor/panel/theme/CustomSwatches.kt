package fi.voima.thor.panel.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

data class Swatch(val name: String, val color: Color) {
    val argb: Int get() = color.toArgb()
}

/** Colours for the Custom theme in tests: dark and light ones of each kind. */
object CustomSwatches {
    /** Backgrounds for the Custom theme, dark ones first. */
    val BACKGROUNDS: List<Swatch> = listOf(
        Swatch("Black", Color(0xFF000000)),
        Swatch("Graphite", Color(0xFF121214)),
        Swatch("Navy", Color(0xFF0A1628)),
        Swatch("Pine", Color(0xFF0E2419)),
        Swatch("Plum", Color(0xFF1C0F2B)),
        Swatch("Wine", Color(0xFF2B1222)),
        Swatch("Stone", Color(0xFFE6E6E3)),
        Swatch("Sand", Color(0xFFEAE0CC)),
    )

    /** Card colours for the Custom theme, dark ones first. */
    val CARDS: List<Swatch> = listOf(
        Swatch("Black", Color(0xFF000000)),
        Swatch("Charcoal", Color(0xFF1E1E21)),
        Swatch("Slate", Color(0xFF2E3640)),
        Swatch("Moss", Color(0xFF163526)),
        Swatch("Violet", Color(0xFF2A1748)),
        Swatch("Berry", Color(0xFF3E1B30)),
        Swatch("White", Color(0xFFFAFAF8)),
        Swatch("Cream", Color(0xFFFAF3E3)),
    )

    /** Text colours for the Custom theme: light ones for dark cards, dark ones for light cards. */
    val TEXTS: List<Swatch> = listOf(
        Swatch("White", Color(0xFFFFFFFF)),
        Swatch("Soft white", Color(0xFFE2E4EA)),
        Swatch("Mint", Color(0xFFD6F5E3)),
        Swatch("Peach", Color(0xFFFFE3D6)),
        Swatch("Ink", Color(0xFF141414)),
        Swatch("Brown", Color(0xFF2B2416)),
    )
}
