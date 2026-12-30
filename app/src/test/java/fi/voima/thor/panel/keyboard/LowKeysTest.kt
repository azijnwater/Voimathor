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
            assertEquals(KeyboardLayouts.type(page, kind, false, keyLayout = layout).keys.map { it.act }, low.keys.map { it.act })
            for (k in low.keys) {
                assertTrue("$page $k", k.y >= 0f && k.bottom <= KeyboardLayouts.LOW_HEIGHT)
                assertEquals(k, low.keyAt(k.centerX, k.y + k.h / 2))
                assertEquals("its upper edge", k, low.keyAt(k.centerX, k.y + 1f))
            }
        }
    }

    @Test fun russianLayoutHasEveryLetterAndTheVirtualKeyboardCanSendIt() {
        val russian = KeyboardLayouts.low(TypePage.LETTERS, FieldKind.TEXT, false, keyLayout = TypeLayout.RUSSIAN)
        val letters = russian.keys.filter { it.isLetter }.map { it.label.single() }.sorted()
        assertEquals((('а'..'я').toList() + 'ё').sorted(), letters)
        assertEquals("RU", russian.keys.single { it.act == KeyAct.SwitchLayout }.label)

        val virtual = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.NONE, false, keyLayout = TypeLayout.RUSSIAN)
        assertEquals("RU", virtual.keys.single { it.act == KeyAct.SwitchLayout }.label)
        assertTrue(virtual.keys.any { it.act == KeyAct.Text("й") })
        assertTrue(virtual.keys.none { it.act == KeyAct.Text("q") })

        val numbersRu = KeyboardLayouts.type(TypePage.NUMBERS, FieldKind.NUMBER, false, keyLayout = TypeLayout.RUSSIAN)
        assertEquals("абв", numbersRu.keys.single { it.act == KeyAct.Page(TypePage.LETTERS) }.label)
        val numbersEn = KeyboardLayouts.type(TypePage.NUMBERS, FieldKind.NUMBER, false, keyLayout = TypeLayout.QWERTY)
        assertEquals("abc", numbersEn.keys.single { it.act == KeyAct.Page(TypePage.LETTERS) }.label)
    }

    @Test fun aLetterShowsItsDigitOnlyWithoutADigitRow() {
        for (kind in listOf(FieldKind.TEXT, FieldKind.EMAIL, FieldKind.PASSWORD)) for (suggest in listOf(true, false)) {
            for (layout in listOf(KeyboardLayouts.type(TypePage.LETTERS, kind, suggest), KeyboardLayouts.low(TypePage.LETTERS, kind, suggest))) {
                val top = "qwertyuiop".map { c -> layout.keys.first { it.act == KeyAct.Text(c.toString()) } }
                val digits = "1234567890".map { it.toString() }
                assertEquals("$kind $suggest", if (suggest) digits else digits.map { null }, top.map(layout::hint))
                assertEquals("a hold gives it either way", digits, top.map { it.alternates.first() })
                assertNull(layout.hint(layout.keys.first { it.act == KeyAct.Text("a") }))
            }
        }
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
        assertEquals(KeyEvent.KEYCODE_Q, KeyCodes.of(Scan.Q))
        assertEquals(KeyEvent.KEYCODE_0, KeyCodes.of(Scan.of(')')!!.scan))
        assertNull(KeyCodes.of(Scan.HOME))
    }
}
