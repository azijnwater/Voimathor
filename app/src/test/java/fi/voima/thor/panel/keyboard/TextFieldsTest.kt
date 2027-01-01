package fi.voima.thor.panel.keyboard

import android.text.InputType as T
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFieldsTest {
    private fun text(variation: Int = 0, flags: Int = 0) = TextFields.of(T.TYPE_CLASS_TEXT or variation or flags, 0)

    @Test fun everyPasswordFieldIsSecretAndNeverGetsWords() {
        for (v in listOf(T.TYPE_TEXT_VARIATION_PASSWORD, T.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, T.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            val field = text(v, T.TYPE_TEXT_FLAG_AUTO_CORRECT or T.TYPE_TEXT_FLAG_CAP_SENTENCES)
            assertTrue(field.secret)
            assertFalse(field.suggest)
            assertFalse(field.capSentences)
        }
        assertTrue(TextFields.of(T.TYPE_CLASS_NUMBER or T.TYPE_NUMBER_VARIATION_PASSWORD, 0).secret)
    }

    @Test fun addressesAndNumbersGetTheirOwnLayoutWithoutWords() {
        assertEquals(FieldKind.EMAIL, text(T.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS).kind)
        assertEquals(FieldKind.URL, text(T.TYPE_TEXT_VARIATION_URI).kind)
        assertEquals(FieldKind.PHONE, TextFields.of(T.TYPE_CLASS_PHONE, 0).kind)
        assertEquals(FieldKind.DATE, TextFields.of(T.TYPE_CLASS_DATETIME, 0).kind)
        assertFalse(text(T.TYPE_TEXT_VARIATION_URI).suggest)
    }

    @Test fun aFieldThatWantsNoSuggestionsGetsNone() {
        assertTrue(text().suggest)
        assertFalse(text(flags = T.TYPE_TEXT_FLAG_NO_SUGGESTIONS).suggest)
        assertFalse(text(T.TYPE_TEXT_VARIATION_FILTER).suggest)
    }

    @Test fun capitalsOnlyWhereTheFieldAsksForThem() {
        assertFalse(text().capSentences)
        assertTrue(text(flags = T.TYPE_TEXT_FLAG_CAP_SENTENCES).capSentences)
        assertTrue(text(flags = T.TYPE_TEXT_FLAG_CAP_WORDS).capWords)
        assertTrue(text(flags = T.TYPE_TEXT_FLAG_CAP_CHARACTERS).capAll)
    }

    @Test fun enterSaysWhatItDoesUnlessTheFieldWantsNewLines() {
        assertEquals(EnterAction.SEARCH, TextFields.of(T.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH).enter)
        assertEquals(EnterAction.NEXT, TextFields.of(T.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_NEXT).enter)
        assertEquals(
            EnterAction.NEW_LINE,
            TextFields.of(T.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION).enter,
        )
    }

    @Test fun emailPasswordsAndAsciiFieldsStartInLatinAndWebAddressesDoNot() {
        for (v in listOf(T.TYPE_TEXT_VARIATION_PASSWORD, T.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)) assertTrue(text(v).startsLatin)
        assertTrue(TextFields.of(T.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_FORCE_ASCII).startsLatin)
        assertFalse(text(T.TYPE_TEXT_VARIATION_URI).startsLatin)
        assertFalse(text().startsLatin)
        assertFalse(TextFields.of(null).startsLatin)
    }

    @Test fun somethingThatIsNoTextFieldTakesNoText() {
        assertFalse(TextFields.of(null).takesText)
        assertFalse(TextFields.of(T.TYPE_NULL, 0).takesText)
    }
}
