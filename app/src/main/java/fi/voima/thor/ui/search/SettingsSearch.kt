package fi.voima.thor.ui.search

import fi.voima.thor.R
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.Dest
import java.text.Normalizer

/** One result: the setting's [name] and the [page] it leads to, in the player's language. */
internal class Found(val name: String, val page: String, val dest: Dest, val route: AppRoute, val sought: Sought?)

/**
 * Finds settings by their names and pages in every language of the app and by what players call them. Made when the search
 * opens and gone with it. Rows of Advanced settings lead to that switch while it is off and they are hidden.
 */
internal class SettingsSearch(advanced: Boolean, power: PowerSettings, settings: List<Setting> = allSettings()) {
    /**
     * [locked]: it leads to the Advanced settings switch. [needsMore]: it isn't always on its page, so another one that
     * fits as well goes first.
     */
    private class Entry(
        val found: Found, val locked: Boolean, val advanced: Boolean, val needsMore: Boolean,
        val names: List<List<String>>, val words: List<String>, val pages: List<String>,
    )

    private val entries: List<Entry>

    init {
        val offered = settings.filter { it.route.dest.offered }
        val texts = AppLanguage.entries.filter { it != AppLanguage.SYSTEM }.map { language ->
            Words.inLanguage(language) { offered.map { words(it.name()) to it.path().flatMap(::words) } }
        }
        entries = offered.mapIndexed { i, s ->
            val locked = !advanced && s.shownAnyway?.invoke(power) == false
            Entry(
                Found(
                    s.name(),
                    (if (locked) listOf(Dest.SYSTEM.label, str(R.string.advanced_settings)) else s.path()).joinToString(" > "),
                    s.route.dest,
                    if (locked) AppRoute(Dest.SYSTEM) else s.route,
                    when {
                        locked -> Sought(listOf(str(R.string.advanced_settings)))
                        s.isPage -> null
                        else -> Sought(listOf(s.name()) + s.behind.map { str(it) }, s.part)
                    },
                ),
                locked, s.shownAnyway != null, s.shownAnyway != null || s.behind.isNotEmpty(),
                texts.map { it[i].first }.distinct(), words(s.words), texts.flatMap { it[i].second }.distinct(),
            )
        }
    }

    /** The best first. Every word typed has to fit, and one typing mistake in a word is forgiven while nothing fits without. */
    fun find(typed: String): List<Found> {
        val asked = words(typed)
        if (asked.isEmpty()) return emptyList()
        val whole = asked.joinToString("")
        val scored = entries.mapNotNull { e -> score(e, asked, whole)?.let { it + later(e, asked.size) to e } }
            .sortedWith(compareBy({ it.first }, { it.second.needsMore }))
        val exact = scored.takeWhile { it.first < MISTAKE }
        return exact.ifEmpty { scored }.take(MOST).map { it.second.found }
    }

    /** What is a detail, or doesn't work at once, goes after what fits about as well. */
    private fun later(e: Entry, asked: Int): Int = when {
        // After every one that has each word whole, in its name or among its words.
        e.locked -> WHOLE_WORD * asked
        e.advanced -> 1
        e.found.sought?.part != null -> IN_THE_EDITOR
        else -> 0
    }

    private fun score(e: Entry, asked: List<String>, whole: String): Int? {
        if (e.names.any { it.joinToString("") == whole }) return 0
        // "dead zone" and "deadzone", "batterysaver" and "Battery saver".
        val joined = if (whole.length < SHORTEST_JOINED) null
        else if (e.names.any { it.joinToString("").startsWith(whole) }) 1
        else if (whole in e.words || asked.size > 1 && e.words.windowed(asked.size).any { it == asked }) WHOLE_WORD else null
        val single = asked.map { word(e, it) }.takeIf { null !in it }?.sumOf { it!! }
        return listOfNotNull(joined, single).minOrNull()
    }

    private fun word(e: Entry, asked: String): Int? = when {
        e.names.any { it.firstOrNull()?.startsWith(asked) == true } -> 1
        // Chinese has no spaces between its words, so a name is looked at whole.
        e.names.any { asked in it || isChinese(asked) && it.any { word -> asked in word } } -> 2
        asked in e.words || e.names.any { name -> name.any { it.startsWith(asked) } } -> WHOLE_WORD
        e.words.any { it.startsWith(asked) } -> 4
        asked.length > 1 && e.names.any { name -> name.any { asked in it } } || isChinese(asked) && e.words.any { asked in it } -> 5
        e.pages.any { it.startsWith(asked) || isChinese(asked) && asked in it } -> 6
        asked.length < (if (isChinese(asked)) 3 else 4) -> null
        e.names.any { name -> name.any { oneMistake(asked, it) } } -> MISTAKE
        e.words.any { oneMistake(asked, it) } -> MISTAKE + 1
        else -> null
    }

    private companion object {
        /** More than any search without a mistake adds up to. */
        const val MISTAKE = 100
        /** For a word that is one of those players use for it. */
        const val WHOLE_WORD = 3
        /** Of two that fit, what a page has goes before a detail inside Edit panel. */
        const val IN_THE_EDITOR = 3
        const val MOST = 20
        const val SHORTEST_JOINED = 4

        private val dropped = Regex("[\\p{M}'’\\-‐]")
        private val between = Regex("[^\\p{L}\\p{N}]+")

        /** "Wi-Fi" is "wifi", and "°C" is "c". */
        fun words(text: String): List<String> =
            Normalizer.normalize(text, Normalizer.Form.NFKD).replace(dropped, "").lowercase(java.util.Locale.ROOT).split(between).filter { it.isNotEmpty() }

        fun isChinese(word: String) = Character.UnicodeScript.of(word[0].code) == Character.UnicodeScript.HAN
    }
}

/**
 * Whether [typed] is the start of [word] but for one letter: missing, too many, another one, or two that changed places.
 */
internal fun oneMistake(typed: String, word: String): Boolean {
    var i = 0
    while (i < typed.length && i < word.length && typed[i] == word[i]) i++
    if (i == typed.length) return true
    if (i == word.length) return i == typed.length - 1
    // The first letter is rarely the wrong one, and without it nearly every short word fits another.
    if (i == 0) return false
    fun rest(t: Int, w: Int) = t <= typed.length && word.startsWith(typed.substring(t), w)
    return rest(i + 1, i + 1) || rest(i + 1, i) || rest(i, i + 1) ||
        i + 1 < typed.length && i + 1 < word.length && typed[i] == word[i + 1] && typed[i + 1] == word[i] && rest(i + 2, i + 2)
}
