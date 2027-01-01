package fi.voima.thor.panel.keyboard

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertNull("y is on row 2 in QWERTZ", qwertz.hint(qwertz.keys.first { it.label == "y" }))
        assertEquals("ä", qwertz.keys.first { it.label == "a" }.alternates.first())
        assertTrue("ě" in qwertz.keys.first { it.label == "e" }.alternates)
        assertEquals("č", qwertz.keys.first { it.label == "c" }.alternates.first())

        val azerty = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true, keyLayout = TypeLayout.AZERTY)
        val azTop = "azertyuiop".map { c -> azerty.keys.first { it.act == KeyAct.Text(c.toString()) } }
        assertEquals("1234567890".map { it.toString() }, azTop.map(azerty::hint))
        assertEquals(listOf("1", "à", "â"), azerty.keys.first { it.label == "a" }.alternates.take(3))
        assertEquals("2", azerty.keys.first { it.label == "z" }.alternates.first())
        assertNull("q is on row 1 in AZERTY", azerty.hint(azerty.keys.first { it.label == "q" }))
        assertEquals("ç", azerty.keys.first { it.label == "c" }.alternates.first())
    }

    @Test fun everyAlternateRowFitsInAllLayouts() {
        for (typeLayout in listOf(TypeLayout.QWERTY, TypeLayout.QWERTZ, TypeLayout.AZERTY)) {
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

    @Test fun gameModeStaysUsQwertyRegardlessOfTypeLayout() {
        val base = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.QWERTY).keys
        val qwertz = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.QWERTZ).keys
        val azerty = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.AZERTY).keys
        assertEquals(base, qwertz)
        assertEquals(base, azerty)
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
