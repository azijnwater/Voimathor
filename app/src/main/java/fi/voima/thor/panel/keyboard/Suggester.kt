package fi.voima.thor.panel.keyboard

import android.app.LocaleManager
import android.content.Context
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import java.util.Locale

/**
 * Word suggestions from the spell checker the player has switched on in Android, which runs on the Thor. It gets the
 * word being typed and nothing else, and only from fields that allow suggestions.
 */
internal class Suggester(
    context: Context,
    val layout: TypingLayout,
    private val onWords: (word: String, words: List<String>) -> Unit,
) : SpellCheckerSession.SpellCheckerSessionListener {
    private val session: SpellCheckerSession? = runCatching {
        val manager = context.getSystemService(TextServicesManager::class.java)?.takeIf { it.isSpellCheckerEnabled }
        val locale = sessionLocale(layout, systemLocales(context))
        if (locale == null) {
            manager?.newSpellCheckerSession(null, null, this, true)
        } else {
            manager?.newSpellCheckerSession(null, locale, this, false)
        }
    }.getOrNull()
    private var asked = ""
    private var number = 0

    fun ask(word: String) {
        if (word == asked) return
        asked = word
        number++
        if (word.length < SHORTEST) return
        runCatching { session?.getSentenceSuggestions(arrayOf(TextInfo(word, number, number)), LIMIT) }
    }

    fun close() {
        asked = ""
        runCatching { session?.close() }
    }

    override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
        val all = results?.firstOrNull() ?: return
        for (i in 0 until all.suggestionsCount) {
            val info = all.getSuggestionsInfoAt(i) ?: continue
            if (info.sequence != number && info.cookie != number) continue
            val words = (0 until info.suggestionsCount).mapNotNull { info.getSuggestionAt(it) }.filter { it.isNotBlank() && it != asked }
            onWords(asked, words.take(LIMIT))
            return
        }
    }

    @Deprecated("Android calls onGetSentenceSuggestions instead")
    override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) = Unit

    internal companion object {
        const val LIMIT = 3
        const val SHORTEST = 2

        /**
         * Locale for the spell checker, or null to follow Android's spell-checker language setting.
         * Latin keeps Android's setting on Latin-script systems (e.g. Dutch, German), but asks for English explicitly
         * when the system's primary language has its own layout (e.g. Russian).
         */
        fun sessionLocale(layout: TypingLayout, systemLocales: List<Locale>): Locale? {
            if (layout != TypingLayout.ENGLISH) return layout.locale
            val primary = TypingLayout.fromId(systemLocales.firstOrNull()?.language)
            return if (primary != null && primary != TypingLayout.ENGLISH) layout.locale else null
        }

        private fun systemLocales(context: Context): List<Locale> {
            val locales = context.getSystemService(LocaleManager::class.java)?.systemLocales ?: return emptyList()
            return List(locales.size()) { locales[it] }
        }
    }
}
