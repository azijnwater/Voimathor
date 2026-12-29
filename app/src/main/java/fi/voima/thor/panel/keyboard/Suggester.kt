package fi.voima.thor.panel.keyboard

import android.content.Context
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager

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
        val manager = context.getSystemService(TextServicesManager::class.java)
        if (layout == TypingLayout.ENGLISH) {
            manager?.newSpellCheckerSession(null, null, this, true)
        } else {
            manager?.takeIf { it.isSpellCheckerEnabled }?.newSpellCheckerSession(null, layout.locale, this, false)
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

    private companion object {
        const val LIMIT = 3
        const val SHORTEST = 2
    }
}
