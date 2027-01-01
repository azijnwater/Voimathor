package fi.voima.thor.panel.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** Reads what a text field wants from what Android tells an input method about it. */
internal object TextFields {
    fun of(info: EditorInfo?): TextFieldInfo = if (info == null) TextFieldInfo() else of(info.inputType, info.imeOptions)

    fun of(inputType: Int, imeOptions: Int): TextFieldInfo {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val kind = when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> when (variation) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> FieldKind.PASSWORD
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> FieldKind.EMAIL
                InputType.TYPE_TEXT_VARIATION_URI -> FieldKind.URL
                else -> FieldKind.TEXT
            }
            InputType.TYPE_CLASS_NUMBER ->
                if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) FieldKind.NUMBER_PASSWORD else FieldKind.NUMBER
            InputType.TYPE_CLASS_DATETIME -> FieldKind.DATE
            InputType.TYPE_CLASS_PHONE -> FieldKind.PHONE
            else -> FieldKind.NONE
        }
        val text = kind == FieldKind.TEXT
        fun flag(f: Int) = text && inputType and f != 0
        return TextFieldInfo(
            kind = kind,
            capSentences = flag(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES),
            capWords = flag(InputType.TYPE_TEXT_FLAG_CAP_WORDS),
            capAll = flag(InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS),
            suggest = text && !flag(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) && variation != InputType.TYPE_TEXT_VARIATION_FILTER,
            enter = enterOf(imeOptions),
            lines = flag(InputType.TYPE_TEXT_FLAG_MULTI_LINE) || flag(InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE),
            asciiOnly = imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII != 0,
        )
    }

    private fun enterOf(imeOptions: Int): EnterAction {
        if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return EnterAction.NEW_LINE
        return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> EnterAction.GO
            EditorInfo.IME_ACTION_SEARCH -> EnterAction.SEARCH
            EditorInfo.IME_ACTION_SEND -> EnterAction.SEND
            EditorInfo.IME_ACTION_NEXT -> EnterAction.NEXT
            EditorInfo.IME_ACTION_DONE -> EnterAction.DONE
            EditorInfo.IME_ACTION_PREVIOUS -> EnterAction.PREVIOUS
            else -> EnterAction.NEW_LINE
        }
    }
}
