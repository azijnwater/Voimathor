package fi.voima.thor.ui.sleep

import fi.voima.thor.R
import fi.voima.thor.core.Words
import fi.voima.thor.core.str

/**
 * The sleep log in the player's language. The log itself is kept in English, so a bug report reads the same everywhere;
 * a line this doesn't know shows as it is.
 */
internal class SleepLogText(lines: List<Pair<String, String>> = Words.pairs(R.array.sleep_log)) {
    private class Line(val english: Regex, val shown: String)

    private val known = lines.filter { (english, shown) -> english != shown }.map { (english, shown) ->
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
    private fun names(text: String) = text.split(", ").joinToString(str(R.string.list_separator)) { of(it) }

    private companion object {
        val PLACE = Regex("%(\\d)\\\$s")
    }
}
