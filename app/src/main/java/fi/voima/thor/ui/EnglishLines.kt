package fi.voima.thor.ui

import androidx.annotation.ArrayRes
import fi.voima.thor.core.Words
import fi.voima.thor.core.listed

/**
 * Lines kept in English, in the player's language: the sleep log, power's problems and why an update failed. They are kept
 * in English so a bug report reads the same everywhere. A line that isn't in [list] shows as it is.
 */
internal class EnglishLines(@ArrayRes list: Int) {
    private class Line(val english: Regex, val shown: String)

    private val known = Words.pairs(list).filter { (english, shown) -> english != shown }.map { (english, shown) ->
        Line(Regex(english.split(PLACE).joinToString("(.+)") { Regex.escape(it) }), shown)
    }

    fun of(line: String): String {
        if (known.isEmpty()) return line
        for (k in known) {
            val m = k.english.matchEntire(line) ?: continue
            return PLACE.replace(k.shown) { p -> names(m.groupValues[p.groupValues[1].toInt()]) }
        }
        return line
    }

    /** "Wi-Fi, Battery Saver": each name on its own. */
    private fun names(text: String) = listed(text.split(", ").map(::of))

    private companion object {
        val PLACE = Regex("%(\\d)\\\$s")
    }
}
