package fi.voima.thor.panel.keyboard

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Type's keys for a text field on the bottom screen: without the bar, in half the height. */
class LowKeysTest {
    private val pages = TypePage.entries.flatMap { page -> FieldKind.entries.map { page to it } }

    @Test fun everyKeyFitsAndIsFoundWhereItIsDrawn() {
        for ((page, kind) in pages) for (layout in TypeLayout.entries) {
            val low = KeyboardLayouts.low(page, kind, suggest = false, keyLayout = layout)
            // The same rows, with one over them in place of two; emoji has a key because the signs under the keys are missing.
            fun rows(keys: List<Key>) = keys.filter { it.role != KeyRole.BAR && it.role != KeyRole.SLIM }.map { it.act } - KeyAct.Page(TypePage.EMOJI)
            assertEquals(rows(KeyboardLayouts.type(page, kind, false, keyLayout = layout).keys), rows(low.keys))
            assertEquals(1, low.keys.filter { it.role == KeyRole.BAR }.distinctBy { it.y }.size)
            for (k in low.keys) {
                assertTrue("$page $k", k.y >= 0f && k.bottom <= KeyboardLayouts.LOW_HEIGHT)
                assertEquals(k, low.keyAt(k.centerX, k.y + k.h / 2))
                assertEquals("its upper edge", k, low.keyAt(k.centerX, k.y + 1f))
            }
        }
    }

    @Test fun russianLayoutHasEveryLetterAndTheVirtualKeyboardCanSendIt() {
        val russian = KeyboardLayouts.low(TypePage.LETTERS, FieldKind.TEXT, false, keyLayout = TypeLayout.RUSSIAN, language = "RU")
        val letters = russian.keys.filter { it.isLetter }.map { it.label.single() }.sorted()
        assertEquals((('а'..'я').toList() + 'ё').sorted(), letters)
        assertEquals("RU", russian.keys.single { it.act == KeyAct.SwitchLayout }.label)

        val virtual = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.RUSSIAN, language = "RU")
        assertEquals("RU", virtual.keys.single { it.act == KeyAct.SwitchLayout }.label)
        assertTrue(virtual.keys.any { it.act == KeyAct.Text("й") })
        assertTrue(virtual.keys.none { it.act == KeyAct.Text("q") })

        val numbersRu = KeyboardLayouts.type(TypePage.NUMBERS, FieldKind.NUMBER, false, keyLayout = TypeLayout.RUSSIAN)
        assertEquals("абв", numbersRu.keys.single { it.act == KeyAct.Page(TypePage.LETTERS) }.label)
        val numbersEn = KeyboardLayouts.type(TypePage.NUMBERS, FieldKind.NUMBER, false, keyLayout = TypeLayout.QWERTY)
        assertEquals("abc", numbersEn.keys.single { it.act == KeyAct.Page(TypePage.LETTERS) }.label)
    }

    @Test fun spaceKeepsItsWidthWithoutTheLanguageKey() {
        for ((page, kind) in pages - (pages.filter { it.first == TypePage.NUMBERS || it.first == TypePage.EMOJI }).toSet()) {
            fun keys(language: String?) = KeyboardLayouts.type(page, kind, false, language = language).keys
            val without = keys(null)
            val with = keys("EN")
            fun space(keys: List<Key>) = keys.single { it.act == KeyAct.Space }
            assertTrue("$page $kind", without.none { it.act == KeyAct.SwitchLayout })
            val switch = with.single { it.act == KeyAct.SwitchLayout }
            assertEquals("it takes Space's left end", space(without).x, switch.x, 0.01f)
            assertEquals(space(without).right, space(with).right, 0.01f)
            assertEquals(without.filter { it.act != KeyAct.Space }, with.filter { it.act != KeyAct.Space && it.act != KeyAct.SwitchLayout })
        }
    }

    @Test fun aLetterShowsItsSymbolAndItsDigitOnlyWithoutADigitRow() {
        for (kind in listOf(FieldKind.TEXT, FieldKind.EMAIL, FieldKind.PASSWORD)) for (suggest in listOf(true, false)) {
            for (layout in listOf(KeyboardLayouts.type(TypePage.LETTERS, kind, suggest), KeyboardLayouts.low(TypePage.LETTERS, kind, suggest))) {
                val top = "qwertyuiop".map { c -> layout.keys.first { it.act == KeyAct.Text(c.toString()) } }
                val digits = "1234567890".map { it.toString() }
                assertEquals("$kind $suggest", if (suggest) digits else digits.map { null }, top.map(layout::hint))
                assertEquals("a hold gives it either way", digits, top.map { it.alternates.first() })
                assertEquals("@", layout.hint(layout.keys.first { it.act == KeyAct.Text("a") }))
            }
        }
        val virtual = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.NONE, false)
        assertTrue("without a field a held letter is a held key", virtual.keys.all { virtual.hint(it) == null })
    }

    @Test fun theAppKeepsAboutHalfTheScreen() {
        assertTrue(KeyboardLayouts.LOW_HEIGHT < KeyboardLayouts.HEIGHT * 0.55f)
    }

    @Test fun everyKeyItCanSendHasAnAndroidCode() {
        for ((page, kind) in pages) for (k in KeyboardLayouts.low(page, kind, false).keys) {
            val act = k.act
            if (act is KeyAct.Code) assertNotNull("$act", KeyCodes.of(act.scan))
            if (act is KeyAct.Text) act.text.singleOrNull()?.let(Scan::of)?.let { assertNotNull("$act", KeyCodes.of(it.scan)) }
        }
        val pcKeys = listOf(Scan.ALT, Scan.F.first(), Scan.F.last(), Scan.LINE_START, Scan.LINE_END, Scan.PAGE_UP, Scan.PAGE_DOWN, Scan.INSERT, Scan.DELETE)
        assertEquals(
            listOf(
                KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_F1, KeyEvent.KEYCODE_F12, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_INSERT, KeyEvent.KEYCODE_FORWARD_DEL,
            ),
            pcKeys.map(KeyCodes::of),
        )
        assertEquals(KeyEvent.KEYCODE_Q, KeyCodes.of(Scan.Q))
        assertEquals(KeyEvent.KEYCODE_0, KeyCodes.of(Scan.of(')')!!.scan))
        assertNull("Android's own Home", KeyCodes.of(172))
    }
}
