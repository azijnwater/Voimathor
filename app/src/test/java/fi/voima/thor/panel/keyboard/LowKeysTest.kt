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
        for ((page, kind) in pages) {
            val low = KeyboardLayouts.low(page, kind, suggest = false)
            assertEquals(KeyboardLayouts.type(page, kind, false).keys.map { it.act }, low.keys.map { it.act })
            for (k in low.keys) {
                assertTrue("$page $k", k.y >= 0f && k.bottom <= KeyboardLayouts.LOW_HEIGHT)
                assertEquals(k, low.keyAt(k.centerX, k.y + k.h / 2))
                assertEquals("its upper edge", k, low.keyAt(k.centerX, k.y + 1f))
            }
        }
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
            if (act is KeyAct.Text) act.text.singleOrNull()?.let(Scan::of)?.let { assertNotNull("$act", KeyCodes.of(it.first)) }
        }
        assertEquals(KeyEvent.KEYCODE_Q, KeyCodes.of(Scan.Q))
        assertEquals(KeyEvent.KEYCODE_0, KeyCodes.of(Scan.of(')')!!.first))
        assertNull(KeyCodes.of(Scan.HOME))
    }
}
