package fi.voima.thor.panel.keyboard

/** What the Enter key says and does. */
enum class EnterAction { NEW_LINE, GO, SEARCH, SEND, NEXT, DONE, PREVIOUS }

/** The text field on the top screen, without anything that is in it. */
data class TextFieldInfo(
    val kind: FieldKind = FieldKind.NONE,
    val capSentences: Boolean = false,
    val capWords: Boolean = false,
    val capAll: Boolean = false,
    /** The field takes suggestions: never a password, an address or one that asked for none. */
    val suggest: Boolean = false,
    val enter: EnterAction = EnterAction.NEW_LINE,
    /** The field holds several lines, so a new line is text and not a key. */
    val lines: Boolean = false,
) {
    /** Letters go into the field as text. Without a field they are keys of the virtual keyboard. */
    val takesText: Boolean get() = kind != FieldKind.NONE
    val secret: Boolean get() = kind == FieldKind.PASSWORD || kind == FieldKind.NUMBER_PASSWORD
}

/** Where typing ends up. */
interface TypingSink {
    fun commit(text: String)

    /** Removes [count] characters before the cursor. */
    fun deleteBefore(count: Int)

    /** Removes what is selected, or the last character, which takes [count] chars; 0 when what is there isn't known. */
    fun backspace(count: Int)
    fun enter(action: EnterAction)

    /** Hands over the text before the cursor as the app has it now, or null when it doesn't say. */
    fun textBefore(then: (String?) -> Unit) = then(null)

    /** A key of the virtual keyboard. */
    fun key(scan: Int, down: Boolean)
}

enum class ShiftState { OFF, ONCE, CAPS }

/**
 * What typing means: capitals, pages, double space, picking a word. It keeps the last few words before the
 * cursor in memory for that, never those of a password, and drops them with the field.
 */
class Typist(
    private val sink: TypingSink,
    initialLayout: TypeLayout = TypeLayout.QWERTY,
    private val onLayoutChange: (TypeLayout) -> Unit = {},
    private val onChange: () -> Unit = {},
) {
    var field = TextFieldInfo()
        private set
    var page = TypePage.LETTERS
        private set
    var shift = ShiftState.OFF
        private set
    var ctrl = false
        private set
    var suggestions: List<String> = emptyList()
        private set
    var typingLayout = initialLayout
        private set

    /** Ctrl combinations use the labels of the virtual keyboard's keys. */
    val letterLayout: TypeLayout get() = if (ctrl && typingLayout == TypeLayout.RUSSIAN) latinLayout else typingLayout
    private var latinLayout = initialLayout.takeUnless { it == TypeLayout.RUSSIAN } ?: TypeLayout.QWERTY

    /** The text copied last, while offered in the strip. Cleared on paste, dismiss, typing, or close. */
    var paste: ClipboardClip? = null
        private set
    private var pasteDismissed = false

    /** Called when an emoji is picked, so the view can remember recent emojis. */
    var onEmojiUsed: ((String) -> Unit)? = null

    /** What was typed and what the player picked for it. Backspace right after that gives the typed word back. */
    private var undo: Pair<String, String>? = null
    private var before = ""

    /** There may be more in the field in front of [before]. */
    private var cut = false

    /** Set while the app is asked for what is in front of the cursor. */
    private var asking: Any? = null
    private var shiftHeld = false
    private var shiftUsed = false
    private var lastShiftAt = NEVER
    private var lastSpaceAt = NEVER

    /** The Shift and Ctrl that are down for the letter held last. */
    private var heldModifiers = emptyList<Int>()

    /** The word goes on behind the cursor, so a picked word would break it in two. */
    var insideWord = false
        private set

    /** The word the cursor is right behind. */
    val word: String get() = before.takeLastWhile(::inWord)
    val upper: Boolean get() = shift != ShiftState.OFF || shiftHeld

    fun start(info: TextFieldInfo, textBefore: String, textAfter: String = "") {
        field = info
        cursorAt(textAfter)
        keep(if (info.secret) "" else textBefore)
        page = KeyboardLayouts.firstPage(info.kind)
        shift = ShiftState.OFF
        ctrl = false
        clearSuggestions()
        paste = null
        pasteDismissed = false
        undo = null
        lastSpaceAt = NEVER
        autoShift()
        onChange()
    }

    /** The cursor moved or the app changed the text, so what we remember no longer holds. */
    fun textBefore(text: String, textAfter: String = "") {
        if (field.secret) return
        cursorAt(textAfter)
        keep(text)
        undo = null
        clearSuggestions()
        autoShift()
        onChange()
    }

    // Typing doesn't change what is behind the cursor, so this holds until the cursor moves by itself.
    private fun cursorAt(textAfter: String) {
        insideWord = textAfter.firstOrNull()?.let(::inWord) == true
    }

    fun forget() {
        keep("")
        undo = null
        paste = null
        pasteDismissed = false
        clearSuggestions()
    }

    /** Offers [clip] in the strip. Ignored once typing started or it was dismissed, unless [fresh] is true. */
    fun offerPaste(clip: ClipboardClip?, fresh: Boolean = false) {
        if (!field.takesText) {
            if (paste != null) {
                paste = null
                onChange()
            }
            return
        }
        if (clip == null) {
            if (paste != null) {
                paste = null
                onChange()
            }
            return
        }
        if (!fresh && pasteDismissed) return
        pasteDismissed = false
        if (paste != clip) {
            paste = clip
            onChange()
        }
    }

    fun paste() {
        val clip = paste ?: return
        paste = null
        pasteDismissed = true
        undo = null
        lastSpaceAt = NEVER
        if (field.takesText) {
            sink.commit(clip.text)
            if (!clip.sensitive) remember(clip.text)
        }
        clearSuggestions()
        autoShift()
        onChange()
    }

    fun dismissPaste() {
        if (paste == null && pasteDismissed) return
        paste = null
        pasteDismissed = true
        onChange()
    }

    fun show(page: TypePage) {
        if (page == TypePage.EMOJI && field.kind != FieldKind.TEXT) return
        this.page = page
        onChange()
    }

    fun switchLayout() {
        val next = if (typingLayout == TypeLayout.RUSSIAN) latinLayout else TypeLayout.RUSSIAN
        page = TypePage.LETTERS
        useLayout(next)
        onLayoutChange(next)
    }

    fun useLayout(layout: TypeLayout) {
        if (typingLayout == layout) return
        typingLayout = layout
        if (layout != TypeLayout.RUSSIAN) latinLayout = layout
        ctrl = false
        undo = null
        lastSpaceAt = NEVER
        clearSuggestions()
        onChange()
    }

    /** Inserts an emoji into a normal text field. Never goes to games or restricted fields. */
    fun emoji(glyph: String) {
        if (field.kind != FieldKind.TEXT) return
        paste = null
        pasteDismissed = true
        undo = null
        lastSpaceAt = NEVER
        sink.commit(glyph)
        remember(glyph)
        onEmojiUsed?.invoke(glyph)
        clearSuggestions()
        autoShift()
        onChange()
    }

    fun type(text: String) {
        val out = if (upper) text.uppercase() else text
        paste = null
        pasteDismissed = true
        undo = null
        lastSpaceAt = NEVER
        lastShiftAt = NEVER
        if (ctrl) {
            combine(text)
            return
        }
        if (field.takesText) {
            sink.commit(out)
            remember(out)
        } else {
            out.forEach(::tap)
        }
        if (shiftHeld) shiftUsed = true
        // An apostrophe is part of a word, so the letters are needed again.
        if (out == "'" && page != TypePage.NUMBERS) page = TypePage.LETTERS
        if (shift == ShiftState.ONCE) shift = ShiftState.OFF
        clearSuggestions()
        autoShift()
        onChange()
    }

    /** A character currently held down on the virtual keyboard. */
    class HeldKey(val scan: Int, val usesAlt: Boolean, val release: () -> Unit)

    /** Holds a character's key down on the virtual keyboard, for as long as the finger does. Null when it has none. */
    fun hold(text: String, beforeDown: (scan: Int, usesAlt: Boolean) -> Unit = { _, _ -> }): HeldKey? {
        val key = Scan.of((if (upper) text.uppercase() else text).singleOrNull() ?: return null) ?: return null
        paste = null
        pasteDismissed = true
        val withCtrl = ctrl
        beforeDown(key.scan, key.alt)
        letGoOfModifiers()
        val modifiers = listOfNotNull(Scan.CTRL.takeIf { withCtrl }, Scan.SHIFT.takeIf { key.shift }, Scan.ALT.takeIf { key.alt })
        modifiers.forEach { sink.key(it, true) }
        heldModifiers = modifiers
        sink.key(key.scan, true)
        if (shiftHeld) shiftUsed = true
        if (shift == ShiftState.ONCE) shift = ShiftState.OFF
        lastShiftAt = NEVER
        ctrl = false
        onChange()
        return HeldKey(key.scan, key.alt) {
            sink.key(key.scan, false)
            if (heldModifiers === modifiers) letGoOfModifiers()
        }
    }

    /** The next key goes down before the last letter is up, and must not get the Shift or Ctrl of that one. */
    fun letGoOfModifiers() {
        heldModifiers.asReversed().forEach { sink.key(it, false) }
        heldModifiers = emptyList()
    }

    fun space(now: Long) {
        val twice = now - lastSpaceAt <= DOUBLE_MS
        lastSpaceAt = now
        ctrl = false
        paste = null
        pasteDismissed = true
        if (!field.takesText) {
            tap(' ')
            return
        }
        undo = null
        when {
            twice && field.kind == FieldKind.TEXT && before.endsWith(' ') && before.dropLast(1).lastOrNull()?.let(::endsWord) == true -> {
                sink.deleteBefore(1)
                sink.commit(". ")
                before = before.dropLast(1)
                remember(". ")
                lastSpaceAt = NEVER
            }
            else -> {
                sink.commit(" ")
                remember(" ")
            }
        }
        if (page == TypePage.SYMBOLS || page == TypePage.MORE) page = TypePage.LETTERS
        clearSuggestions()
        autoShift()
        onChange()
    }

    fun backspace() {
        lastSpaceAt = NEVER
        paste = null
        pasteDismissed = true
        val taken = undo
        undo = null
        if (taken != null && before.endsWith(taken.second)) {
            sink.deleteBefore(taken.second.length)
            sink.commit(taken.first)
            before = before.dropLast(taken.second.length)
            remember(taken.first)
        } else if (field.takesText) {
            val last = lastCharacter()
            sink.backspace(last)
            before = before.dropLast(last)
        } else {
            letGoOfModifiers()
            sink.key(Scan.BACKSPACE, true)
            sink.key(Scan.BACKSPACE, false)
        }
        clearSuggestions()
        autoShift()
        onChange()
        if (cut && before.length < FEW) readMore()
    }

    /** Deleting used up what is remembered. The answer is of use only if nothing changed meanwhile. */
    private fun readMore() {
        if (asking != null) return
        val short = before
        val mine = Any()
        asking = mine
        sink.textBefore { text ->
            if (asking !== mine) return@textBefore
            asking = null
            if (before != short) {
                if (cut && before.length < FEW) readMore()
            } else if (text != null && text.endsWith(short)) {
                val was = word
                keep(text)
                if (word != was) clearSuggestions()
                autoShift()
                onChange()
            }
        }
    }

    fun enter() {
        undo = null
        lastSpaceAt = NEVER
        paste = null
        pasteDismissed = true
        clearSuggestions()
        if (!field.takesText) {
            letGoOfModifiers()
            sink.key(Scan.ENTER, true)
            sink.key(Scan.ENTER, false)
            return
        }
        sink.enter(field.enter)
        if (field.enter == EnterAction.NEW_LINE) remember("\n")
        autoShift()
        onChange()
    }

    fun shiftDown(now: Long) {
        shiftHeld = true
        shiftUsed = false
        shift = when {
            shift == ShiftState.CAPS -> ShiftState.OFF
            now - lastShiftAt <= DOUBLE_SHIFT_MS -> ShiftState.CAPS
            shift == ShiftState.ONCE -> ShiftState.OFF
            else -> ShiftState.ONCE
        }
        lastShiftAt = now
        onChange()
    }

    fun shiftUp() {
        shiftHeld = false
        // Held while typing, Shift was for those letters only.
        if (shiftUsed && shift != ShiftState.CAPS) {
            shift = ShiftState.OFF
            lastShiftAt = NEVER
        }
        shiftUsed = false
        onChange()
    }

    fun toggleCtrl() {
        ctrl = !ctrl
        // Ctrl goes with a letter: Ctrl and A, C, V.
        if (ctrl) page = TypePage.LETTERS
        onChange()
    }

    /**
     * Offers [words] for [forWord], unless more was typed since. Nothing replaces a word by itself: the spell checker knows
     * one language, and would turn names and every other language into it.
     */
    fun suggest(forWord: String, words: List<String>) {
        if (!field.suggest || insideWord || forWord != word || forWord.isEmpty()) return
        suggestions = words
        onChange()
    }

    fun pick(index: Int) {
        val picked = suggestions.getOrNull(index) ?: return
        paste = null
        pasteDismissed = true
        val asTyped = before
        val on = field
        // A field with a limit drops letters without a word, so only what is really in it may go.
        sink.textBefore { text -> if (before == asTyped && field == on) replaceWord(picked, text) }
    }

    private fun replaceWord(picked: String, inField: String?) {
        if (inField != null) keep(inField)
        val typed = word
        sink.deleteBefore(typed.length)
        sink.commit("$picked ")
        before = before.dropLast(typed.length)
        remember("$picked ")
        undo = typed to "$picked "
        clearSuggestions()
        autoShift()
        onChange()
    }

    /** How many UTF-16 chars the last grapheme cluster takes, including multi-part ZWJ, flag, keycap and skin-tone emojis. */
    private fun lastCharacter(): Int = lastGraphemeLength(before)

    private fun combine(text: String) {
        ctrl = false
        val key = text.singleOrNull()?.lowercaseChar()?.let(Scan::of)?.scan
        if (key != null) {
            sink.key(Scan.CTRL, true)
            sink.key(key, true)
            sink.key(key, false)
            sink.key(Scan.CTRL, false)
        }
        onChange()
    }

    private fun tap(c: Char) {
        val key = Scan.of(c) ?: return
        letGoOfModifiers()
        if (key.shift) sink.key(Scan.SHIFT, true)
        if (key.alt) sink.key(Scan.ALT, true)
        sink.key(key.scan, true)
        sink.key(key.scan, false)
        if (key.alt) sink.key(Scan.ALT, false)
        if (key.shift) sink.key(Scan.SHIFT, false)
    }

    private fun remember(text: String) {
        if (field.secret) return
        if (before.length + text.length > KEEP) cut = true
        before = (before + text).takeLast(KEEP)
    }

    private fun keep(text: String) {
        before = text.takeLast(KEEP)
        cut = text.length >= KEEP
        asking = null
    }

    private fun clearSuggestions() {
        suggestions = emptyList()
    }

    private fun autoShift() {
        if (shift == ShiftState.CAPS || shiftHeld) return
        shift = if (wantsCapital()) ShiftState.ONCE else ShiftState.OFF
    }

    private fun wantsCapital(): Boolean {
        if (!field.takesText || field.secret) return false
        if (field.capAll) return true
        val text = before
        if (text.isEmpty()) return !cut && (field.capWords || field.capSentences)
        if (field.capWords && text.last().isWhitespace()) return true
        if (!field.capSentences) return false
        if (text.isBlank() && !cut) return true
        if (!text.last().isWhitespace()) return false
        if (text.trimEnd(' ').endsWith('\n')) return true
        return text.trimEnd().trimEnd('"', '\'', ')', '”', '’').lastOrNull() in SENTENCE_ENDS
    }

    private fun inWord(c: Char) = c.isLetter() || c == '\''

    private fun endsWord(c: Char) = c.isLetterOrDigit() || c in ")]\"'%”’"

    companion object {
        const val DOUBLE_MS = 700L
        const val DOUBLE_SHIFT_MS = 350L

        /** As much as the host reads from a field. */
        const val KEEP = 80

        /** With fewer characters left than this, the field is read again. */
        private const val FEW = 20
        private const val NEVER = Long.MIN_VALUE / 2
        private val SENTENCE_ENDS = setOf('.', '!', '?', '…')

        /**
         * UTF-16 length of the last extended grapheme cluster in [text]: handles surrogate pairs, variation selectors,
         * combining marks, keycaps, Fitzpatrick skin tones, subdivision tag sequences, regional-indicator flag pairs,
         * and multi-part ZWJ emoji sequences.
         */
        internal fun lastGraphemeLength(text: String): Int {
            val len = text.length
            if (len == 0) return 0
            if (len >= 2 && text[len - 1] == '\n' && text[len - 2] == '\r') return 2
            var i = len
            while (i > 0) {
                while (i > 0) {
                    val cp = Character.codePointBefore(text, i)
                    if (!isClusterExtender(cp)) break
                    i -= Character.charCount(cp)
                }
                if (i == 0) break
                val base = Character.codePointBefore(text, i)
                i -= Character.charCount(base)
                if (isRegionalIndicator(base)) {
                    var riCount = 1
                    var scan = i
                    while (scan > 0) {
                        val prev = Character.codePointBefore(text, scan)
                        if (!isRegionalIndicator(prev)) break
                        riCount++
                        scan -= Character.charCount(prev)
                    }
                    if (riCount % 2 == 0 && i > 0) {
                        i -= Character.charCount(Character.codePointBefore(text, i))
                    }
                }
                if (i > 0 && Character.codePointBefore(text, i) == ZWJ) {
                    val beforeZwj = i - 1
                    if (beforeZwj > 0) {
                        i = beforeZwj
                        continue
                    }
                }
                break
            }
            return len - i
        }

        private const val ZWJ = 0x200D

        private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

        private fun isClusterExtender(cp: Int): Boolean =
            cp == 0xFE0E ||
                cp == 0xFE0F ||
                cp in 0x1F3FB..0x1F3FF ||
                cp in 0xE0020..0xE007F ||
                Character.getType(cp).let {
                    it == Character.NON_SPACING_MARK.toInt() ||
                        it == Character.ENCLOSING_MARK.toInt() ||
                        it == Character.COMBINING_SPACING_MARK.toInt()
                }
    }
}
