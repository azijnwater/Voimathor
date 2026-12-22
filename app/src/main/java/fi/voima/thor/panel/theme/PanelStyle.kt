package fi.voima.thor.panel.theme

import fi.voima.thor.core.str
import androidx.annotation.StringRes
import fi.voima.thor.R

/**
 * How the bottom panel draws its words. Both styles share one layout and the same theme list
 * ([PanelThemes.THEME_GROUPS]); a style changes only the font, letter case and small details.
 *
 * Persisted as [id] under `panel_style` and in backups.
 */
enum class PanelStyle(val id: Int, @StringRes private val titleRes: Int) {
    /** AYN's stock panel: Roboto, Title Case, ALL CAPS captions. */
    AYN(0, R.string.ayn_style),

    /** Voimathor's panel: Nunito, sentence case, the app's look. */
    VOIMA(1, R.string.voima_style),
    ;

    val title: String get() = str(titleRes)


    /** [ayn] as written (Title Case) in AYN Style, sentence case in Voima Style. */
    fun label(ayn: String): String = if (this == VOIMA) sentenceCase(ayn) else ayn

    /** [ayn] in AYN Style, [voima] in Voima Style, for words that differ by more than case. */
    fun pick(ayn: String, voima: String): String = if (this == VOIMA) voima else ayn

    companion object {
        fun fromId(id: Int): PanelStyle = entries.firstOrNull { it.id == id } ?: AYN

        /**
         * The style a device starts with: AYN Style for someone who already finished setup (an upgrade
         * must not change their panel), Voima Style for a fresh install, where setup offers both.
         */
        fun initial(onboardingDone: Boolean): PanelStyle = if (onboardingDone) AYN else VOIMA

        /** Proper nouns and units that keep their capital inside a sentence. */
        private val KEEP = setOf(
            "Thor", "Thor's", "AYN", "Voimathor", "Voima", "Android", "Bluetooth", "Nintendo", "Xbox", "Odin",
            // Units keep their capital too.
            "Hz", "Wh",
        )

        /**
         * Title Case to sentence case: every word after the first loses its leading capital, unless it is a
         * proper noun or not a plain capitalised word (acronyms such as FPS, units such as MHz, "Wi-Fi", "80%").
         */
        fun sentenceCase(text: String): String {
            var first = true
            return text.split(' ').joinToString(" ") { word ->
                val out = if (!first && word.isPlainCapitalised() && word !in KEEP) {
                    word.replaceFirstChar { it.lowercaseChar() }
                } else {
                    word
                }
                if (word.any { it.isLetterOrDigit() }) first = false
                out
            }
        }

        /** "Stock dark" to "Stock Dark", for app names shown on the panel; [label] turns them back in Voima Style. */
        fun titleCase(text: String): String = text.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }

        private fun String.isPlainCapitalised(): Boolean =
            length >= 2 && this[0].isUpperCase() && drop(1).all { it.isLowerCase() || it == '\'' || it == '’' }
    }
}
