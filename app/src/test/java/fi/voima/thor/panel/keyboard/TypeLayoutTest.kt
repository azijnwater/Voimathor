package fi.voima.thor.panel.keyboard

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TypeLayoutTest {
    private fun letterRows(layout: KeyboardLayout): List<String> = layout.keys
        .filter { it.isLetter }
        .groupBy { it.y }
        .entries
        .sortedBy { it.key }
        .map { (_, row) -> row.sortedBy { it.x }.joinToString("") { it.label } }

    @Test fun qwertzAndAzertyHaveExpectedLetterOrderAndAll26Letters() {
        val expected = mapOf(
            TypeLayout.QWERTY to listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"),
            TypeLayout.QWERTZ to listOf("qwertzuiop", "asdfghjkl", "yxcvbnm"),
            TypeLayout.AZERTY to listOf("azertyuiop", "qsdfghjklm", "wxcvbn"),
        )
        for ((typeLayout, rows) in expected) {
            val full = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true, keyLayout = typeLayout)
            val low = KeyboardLayouts.low(TypePage.LETTERS, FieldKind.TEXT, suggest = true, keyLayout = typeLayout)
            for (board in listOf(full, low)) {
                assertEquals("$typeLayout", rows, letterRows(board))
                assertEquals(('a'..'z').toSet(), rows.joinToString("").toSet())
                // Every key fits inside the screen and matches hit-testing at its center.
                for (k in board.keys) {
                    assertTrue("$typeLayout $k", k.x >= 0f && k.right <= KeyboardLayouts.WIDTH)
                    assertEquals(k, board.keyAt(k.centerX, k.y + k.h / 2))
                }
            }
        }
    }

    @Test fun heldDigitsAndAccentsFollowTheLayout() {
        val qwertz = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true, keyLayout = TypeLayout.QWERTZ)
        val qzTop = "qwertzuiop".map { c -> qwertz.keys.first { it.act == KeyAct.Text(c.toString()) } }
        assertEquals("1234567890".map { it.toString() }, qzTop.map(qwertz::hint))
        assertEquals("6", qwertz.keys.first { it.label == "z" }.alternates.first())
        assertTrue("ž" in qwertz.keys.first { it.label == "z" }.alternates)
        assertEquals("y is on row 2 in QWERTZ", "*", qwertz.hint(qwertz.keys.first { it.label == "y" }))
        assertEquals(listOf("@", "ä"), qwertz.keys.first { it.label == "a" }.alternates.take(2))
        assertTrue("ě" in qwertz.keys.first { it.label == "e" }.alternates)
        assertEquals(listOf("'", "č"), qwertz.keys.first { it.label == "c" }.alternates.take(2))

        val azerty = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true, keyLayout = TypeLayout.AZERTY)
        val azTop = "azertyuiop".map { c -> azerty.keys.first { it.act == KeyAct.Text(c.toString()) } }
        assertEquals("1234567890".map { it.toString() }, azTop.map(azerty::hint))
        assertEquals(listOf("1", "à", "â"), azerty.keys.first { it.label == "a" }.alternates.take(3))
        assertEquals("2", azerty.keys.first { it.label == "z" }.alternates.first())
        assertEquals("q is on row 1 in AZERTY", "@", azerty.hint(azerty.keys.first { it.label == "q" }))
        assertEquals(listOf("'", "ç"), azerty.keys.first { it.label == "c" }.alternates.take(2))
    }

    @Test fun aHeldLetterGivesTheSignOfItsPlaceOnTheSymbolPage() {
        val symbols = KeyboardLayouts.type(TypePage.SYMBOLS, FieldKind.TEXT, suggest = true).keys.filter { it.act is KeyAct.Text }
        for (typeLayout in TypeLayout.entries - TypeLayout.AUTO) {
            val letters = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true, keyLayout = typeLayout)
            for ((y, row) in letters.keys.filter { it.isLetter }.groupBy { it.y }) {
                val signs = symbols.filter { it.y == y }.map { it.label }
                val held = row.map { it.alternates.firstOrNull() }
                assertEquals("$typeLayout", List(row.size) { signs.getOrNull(it) }, held)
                assertEquals("the key shows what a hold gives", held, row.map(letters::hint))
            }
        }
    }

    @Test fun anAddressFieldShowsNoSignTwice() {
        for (kind in listOf(FieldKind.EMAIL, FieldKind.URL)) for (page in listOf(TypePage.LETTERS, TypePage.SYMBOLS, TypePage.MORE)) {
            val signs = KeyboardLayouts.type(page, kind, suggest = false).keys.mapNotNull { (it.act as? KeyAct.Text)?.text }
            assertEquals("$kind $page", signs.distinct(), signs)
            assertEquals("$kind $page", 1, signs.count { it == ".com" })
        }
    }

    @Test fun russianHasItsDigitsAndTheRareLettersOnAHold() {
        val russian = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true, keyLayout = TypeLayout.RUSSIAN)
        fun held(c: Char) = russian.keys.first { it.label == c.toString() }.alternates
        assertEquals("1234567890".map { it.toString() }, "йцукенгшщз".map { held(it).first() })
        assertEquals(listOf("5", "ё"), held('е'))
        assertEquals(listOf("?", "ъ"), held('ь'))
    }

    @Test fun everyAlternateRowFitsInAllLayouts() {
        for (typeLayout in TypeLayout.entries) {
            for (kind in FieldKind.entries) {
                val layout = KeyboardLayouts.type(TypePage.LETTERS, kind, suggest = true, keyLayout = typeLayout)
                for (k in layout.keys) {
                    if (k.alternates.isEmpty()) continue
                    val left = KeyTouches.alternatesLeft(k)
                    assertTrue(
                        "$typeLayout ${k.label}",
                        left >= 0 && left + k.alternates.size * KeyTouches.ALTERNATE_WIDTH <= KeyboardLayouts.WIDTH,
                    )
                }
            }
        }
    }

    @Test fun everyLetterOfThePlayersLanguageCanBeTyped() {
        val alphabets = mapOf(
            "hu" to "áéíóöőúüű", "hr" to "čćđšž", "bs" to "čćđšž", "sk" to "áäčďéíĺľňóôŕšťúýž", "cs" to "áčďéěíňóřšťúůýž", "de" to "äöüß",
            "sl" to "čšž", "sq" to "çë", "fr" to "àâæçéèêëîïôœùûüÿ", "pl" to "ąćęłńóśźż", "tr" to "çğıöşü", "ro" to "ăâîșț", "lt" to "ąčęėįšųūž",
        )
        val missing = alphabets.mapValues { (tag, letters) ->
            val layout = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true, keyLayout = TypeLayout.forLocale(Locale.forLanguageTag(tag)))
            letters.filter { letter -> layout.keys.none { "$letter" in it.alternates } }
        }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, String>(), missing)
    }

    @Test fun gameModeStaysUsQwertyRegardlessOfTypeLayout() {
        val base = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.QWERTY).keys
        val qwertz = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.QWERTZ).keys
        val azerty = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.AZERTY).keys
        assertEquals(base, qwertz)
        assertEquals(base, azerty)
        assertEquals(base, KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.RUSSIAN, language = "RU").keys)
    }

    private fun locales(vararg tags: String) = tags.map(Locale::forLanguageTag)

    @Test fun followSystemLooksAtTheFirstLanguageAndTheKeyOverrulesIt() {
        assertEquals(TypeLayout.QWERTY, TypingLayouts.of(TypeLayout.AUTO, TypeLayout.AUTO, true, locales("en-US")).now)
        fun of(last: Boolean?, vararg tags: String) = TypingLayouts.of(TypeLayout.AUTO, TypeLayout.AUTO, last, locales(*tags)).now
        assertEquals(TypeLayout.AZERTY, of(null, "fr-FR", "ru-RU"))
        assertEquals(TypeLayout.RUSSIAN, of(null, "ru-RU", "de-DE"))
        assertEquals(TypeLayout.RUSSIAN, of(true, "fr-FR", "ru-RU"))
        assertEquals("the player's own Latin letters", TypeLayout.QWERTZ, of(false, "ru-RU", "de-DE"))
        assertEquals(TypeLayout.QWERTY, of(false, "ru-RU"))
    }

    @Test fun theLanguageKeyIsOnlyForPlayersOfRussian() {
        fun of(choice: TypeLayout, vararg tags: String) = TypingLayouts.of(choice, TypeLayout.AUTO, null, locales(*tags))
        for (choice in TypeLayout.entries - TypeLayout.RUSSIAN) {
            assertEquals("$choice", false, of(choice, "en-US", "de-DE").switches)
            assertEquals("$choice", true, of(choice, "en-US", "ru-RU").switches)
        }
        assertEquals(true, of(TypeLayout.RUSSIAN, "en-US").switches)
        assertEquals("EN", of(TypeLayout.AUTO, "ru-RU").latinLabel)
        assertEquals("DE", of(TypeLayout.AUTO, "ru-RU", "de-DE").latinLabel)
        assertEquals("FR", of(TypeLayout.AUTO, "fr-FR", "ru-RU").latinLabel)
        assertEquals("EN", of(TypeLayout.AUTO, "zh-CN", "ru-RU").latinLabel)
    }

    @Test fun followSystemPicksLayoutFromLocale() {
        assertEquals(TypeLayout.QWERTZ, TypeLayout.AUTO.resolve(Locale.GERMANY))
        assertEquals(TypeLayout.QWERTZ, TypeLayout.AUTO.resolve(Locale("cs", "CZ")))
        assertEquals(TypeLayout.QWERTZ, TypeLayout.AUTO.resolve(Locale("sk", "SK")))
        assertEquals(TypeLayout.QWERTZ, TypeLayout.AUTO.resolve(Locale("hu", "HU")))
        assertEquals(TypeLayout.AZERTY, TypeLayout.AUTO.resolve(Locale.FRANCE))
        assertEquals(TypeLayout.RUSSIAN, TypeLayout.AUTO.resolve(Locale.forLanguageTag("ru-RU")))
        assertEquals(TypeLayout.AZERTY, TypeLayout.AUTO.resolve(Locale("nl", "BE")))
        assertEquals(TypeLayout.QWERTY, TypeLayout.AUTO.resolve(Locale("nl", "NL")))
        assertEquals(TypeLayout.QWERTY, TypeLayout.AUTO.resolve(Locale.US))
        assertEquals(TypeLayout.QWERTY, TypeLayout.AUTO.resolve(Locale.SIMPLIFIED_CHINESE))
        assertEquals(TypeLayout.QWERTZ, TypeLayout.QWERTZ.resolve(Locale.US))
        assertEquals(TypeLayout.AUTO, TypeLayout.fromId("unknown"))
        assertEquals(TypeLayout.AZERTY, TypeLayout.fromId("azerty"))
    }
}
