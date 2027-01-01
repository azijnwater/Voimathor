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
    /** The app asks for letters it can send as ASCII. */
    val asciiOnly: Boolean = false,
) {
    /** Letters go into the field as text. Without a field they are keys of the virtual keyboard. */
    val takesText: Boolean get() = kind != FieldKind.NONE

    /** A finger can swipe words. An app that wants no suggestions still takes words, and a web address field is where people search. */
    val swipes: Boolean get() = kind == FieldKind.TEXT || kind == FieldKind.URL
    val secret: Boolean get() = kind == FieldKind.PASSWORD || kind == FieldKind.NUMBER_PASSWORD

    /** What goes in is rarely Russian, whatever was typed last. A web address field is where people search, so not that one. */
    val startsLatin: Boolean get() = secret || asciiOnly || kind == FieldKind.EMAIL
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

    /** Whether the app can get this key. A character without one goes in as text. */
    fun hasKey(scan: Int): Boolean = true
}

enum class ShiftState { OFF, ONCE, CAPS }

/**
 * What typing means: capitals, pages, double space, picking a word. It keeps the last few words before the
 * cursor in memory for that, never those of a password, and drops them with the field.
 */
class Typist(
    private val sink: TypingSink,
    private var layouts: TypingLayouts = TypingLayouts(),
    private val onSwitch: (russian: Boolean) -> Unit = {},
    private val onChange: () -> Unit = {},
) {
    var field = TextFieldInfo()
        private set
    var page = TypePage.LETTERS
        private set
    var shift = ShiftState.OFF
        private set

    /** Ctrl, Alt or Fn: [on] for the next key, or for every key as long as a finger holds it. */
    private class Sticky {
        var on = false
        var held = false
        var used = false
    }

    private val sticky = mapOf(Scan.CTRL to Sticky(), Scan.ALT to Sticky(), Scan.FN to Sticky())
    val ctrl: Boolean get() = sticky.getValue(Scan.CTRL).on
    val alt: Boolean get() = sticky.getValue(Scan.ALT).on

    /** The letters are F1 to F12 and the like for the next key. */
    val fn: Boolean get() = sticky.getValue(Scan.FN).on

    private var pcOpen = false

    /** The PC keys show in a text field too: asked for, or because one of them is on. */
    val pcKeys: Boolean get() = pcOpen || chord || fn

    /** The arrows select. */
    var selecting = false
        private set

    /** The next key goes with Ctrl, Alt or both. */
    val chord: Boolean get() = ctrl || alt

    var suggestions: List<String> = emptyList()
        private set
    var typingLayout = layouts.now
        private set

    /** Ctrl and Alt combinations use the labels of the virtual keyboard's keys. */
    val letterLayout: TypeLayout get() = if (chord || fn) layouts.latin else typingLayout

    /** What the key that switches the language says; null for a player who has no use for it. */
    val languageLabel: String? get() = if (!layouts.switches) null else if (typingLayout == TypeLayout.RUSSIAN) "RU" else layouts.latinLabel

    /** The text copied last, while offered in the strip. Cleared on paste, dismiss, typing, or close. */
    var paste: ClipboardClip? = null
        private set
    private var pasteDismissed = false

    /** Called when an emoji is picked, so the view can remember recent emojis. */
    var onEmojiUsed: ((String) -> Unit)? = null

    private var before = ""

    /** There may be more in the field in front of [before]. */
    private var cut = false

    /** Set while the app is asked for what is in front of the cursor. */
    private var asking: Any? = null
    private var shiftHeld = false
    private var shiftUsed = false
    private var lastShiftAt = NEVER
    private var lastSpaceAt = NEVER

    /** The Shift, Ctrl and Alt that are down for the key held last. */
    private var heldModifiers = emptyList<Int>()

    /** The word goes on behind the cursor, so a picked word would break it in two. */
    var insideWord = false
        private set

    /** The word in front of the cursor was swiped, so another word gets a space of its own. */
    var swiped = false
        private set

    /** How long that is. [word] also has what stands right before it, such as an opening quote. */
    private var swipedLength = 0

    /** A swipe whose word isn't found yet, a question to the app, or a key after one: nothing to [run] until its turn can come. */
    private class Later(val isSwipe: Boolean = false, var run: (() -> Unit)? = null)

    /** Swipes, questions and the keys after them, in order. Goes with the field, so a late word never lands in the next one. */
    private val later = ArrayDeque<Later>()
    private var catchingUp = false

    /** The word the cursor is right behind. */
    val word: String get() = before.takeLastWhile(::inWord)

    /** What is remembered of the line the cursor is in, up to the cursor. */
    val line: String get() = before.substringAfterLast('\n')
    val upper: Boolean get() = shift != ShiftState.OFF || shiftHeld

    fun start(info: TextFieldInfo, textBefore: String, textAfter: String = "") {
        dropWaiting()
        field = info
        typingLayout = layoutFor(info)
        cursorAt(textAfter)
        keep(if (info.secret) "" else textBefore)
        page = KeyboardLayouts.firstPage(info.kind)
        shift = ShiftState.OFF
        pcOpen = false
        dropChord()
        clearSuggestions()
        paste = null
        pasteDismissed = false
        lastSpaceAt = NEVER
        autoShift()
        onChange()
    }

    /** The cursor moved by itself or something is selected, so no word may be taken back or replaced. [textBefore] tells where it is. */
    fun cursorMoved() {
        swiped = false
        clearSuggestions()
    }

    /** The cursor moved or the app changed the text, so what we remember no longer holds. */
    fun textBefore(text: String, textAfter: String = "") {
        if (field.secret) return
        cursorAt(textAfter)
        // Some apps set the text again after each change.
        val same = !insideWord && text.takeLastWhile(::inWord) == word
        val wasSwiped = swiped
        keep(text)
        if (same) swiped = wasSwiped else clearSuggestions()
        autoShift()
        onChange()
    }

    // Typing doesn't change what is behind the cursor, so this holds until the cursor moves by itself.
    private fun cursorAt(textAfter: String) {
        insideWord = textAfter.firstOrNull()?.let(::inWord) == true
    }

    /** What waits is for the field before this one. */
    fun dropWaiting() {
        if (later.isEmpty()) return
        later.clear()
        // Its release may have been among them.
        shiftHeld = false
    }

    fun forget() {
        dropWaiting()
        keep("")
        paste = null
        pasteDismissed = false
        dropChord()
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
        if (!waits { paste(clip) }) paste(clip)
    }

    private fun paste(clip: ClipboardClip) {
        typing()
        lastSpaceAt = NEVER
        if (field.takesText) {
            sink.commit(clip.text)
            if (!clip.sensitive) remember(clip.text)
        }
        clearSuggestions()
        autoShift()
        onChange()
    }

    /** Something goes into the field: the copied text is no longer offered, and nothing is being selected. */
    private fun typing() {
        paste = null
        pasteDismissed = true
        selecting = false
        swiped = false
    }

    fun dismissPaste() {
        if (paste == null && pasteDismissed) return
        typing()
        onChange()
    }

    fun show(page: TypePage) {
        if (page == TypePage.EMOJI && field.kind != FieldKind.TEXT) return
        this.page = page
        dropChord()
        onChange()
    }

    fun switchLayout() {
        val russian = typingLayout != TypeLayout.RUSSIAN
        page = TypePage.LETTERS
        // In a field that starts in Latin it is for that field only.
        if (!field.startsLatin) {
            layouts = layouts.copy(russian = russian)
            onSwitch(russian)
        }
        show(if (russian) TypeLayout.RUSSIAN else layouts.latin)
    }

    fun useLayouts(next: TypingLayouts) {
        if (layouts == next) return
        layouts = next
        show(layoutFor(field))
    }

    private fun layoutFor(info: TextFieldInfo) = if (info.startsLatin) layouts.latin else layouts.now

    private fun show(layout: TypeLayout) {
        typingLayout = layout
        dropChord()
        lastSpaceAt = NEVER
        clearSuggestions()
        onChange()
    }

    /** Inserts an emoji into a normal text field. Never goes to games or restricted fields. */
    fun emoji(glyph: String) {
        if (field.kind != FieldKind.TEXT || waits { emoji(glyph) }) return
        typing()
        lastSpaceAt = NEVER
        sink.commit(glyph)
        remember(glyph)
        onEmojiUsed?.invoke(glyph)
        clearSuggestions()
        autoShift()
        onChange()
    }

    fun type(text: String) {
        if (waits { type(text) }) return
        var capital = upper
        if (swiped && !chord && text[0].isLetterOrDigit()) {
            spaceFirst()
            capital = capital || upper
        }
        val out = if (capital) text.uppercase() else text
        typing()
        lastSpaceAt = NEVER
        lastShiftAt = NEVER
        if (chord) {
            combine(text.singleOrNull()?.lowercaseChar()?.let(Scan::of)?.scan)
            return
        }
        if (field.takesText) {
            sink.commit(out)
            remember(out)
        } else {
            out.forEach(::tap)
        }
        // A letter Fn has nothing for uses it up all the same.
        useChord()
        if (shiftHeld) shiftUsed = true
        // An apostrophe is part of a word, so the letters are needed again.
        if (out == "'" && page != TypePage.NUMBERS) page = TypePage.LETTERS
        if (shift == ShiftState.ONCE) shift = ShiftState.OFF
        clearSuggestions()
        autoShift()
        onChange()
    }

    /**
     * Takes the words for a path, likeliest first or none, and has to be called for every path: until then the keys typed after it
     * wait, so that a full stop right after a swipe comes behind its word.
     */
    fun awaitSwiped(): (List<String>) -> Unit {
        val swipe = Later(isSwipe = true)
        later += swipe
        // They are for the word in front of this one.
        clearSuggestions()
        return { words ->
            swipe.run = { if (words.isNotEmpty() && !insideWord) putSwiped(words) }
            catchUp()
        }
    }

    /** Asks the app what is in front of the cursor, for a key that takes more than one letter. The keys after it wait for the answer. */
    private fun ask(then: (String?) -> Unit) {
        val answer = Later()
        later.addFirst(answer)
        sink.textBefore { text ->
            answer.run = { then(text) }
            catchUp()
        }
    }

    private fun catchUp() {
        if (catchingUp) return
        catchingUp = true
        while (later.firstOrNull()?.run != null) later.removeFirst().run?.invoke()
        catchingUp = false
    }

    /** Whether [key] has to wait for the word of a swipe or an answer of the app before it. */
    fun waits(key: () -> Unit): Boolean {
        if (later.isEmpty() || catchingUp) return false
        later += Later(run = key)
        return true
    }

    private fun putSwiped(words: List<String>) {
        var capital = upper
        // An apostrophe that ends a word: dogs' house. One behind a space opens a quote.
        if (before.trimEnd('\'').lastOrNull()?.isLetterOrDigit() == true || before.lastOrNull()?.let { it in ".,!?;:…)%" } == true) {
            spaceFirst()
            capital = capital || upper
        }
        val cased = words.map { if (shift == ShiftState.CAPS || capital && field.capAll) it.uppercase() else if (capital) it.replaceFirstChar(Char::uppercase) else it }
        typing()
        lastSpaceAt = NEVER
        useShift()
        sink.commit(cased[0])
        remember(cased[0])
        suggestions = cased.drop(1)
        swiped = true
        swipedLength = cased[0].length
        autoShift()
        onChange()
    }

    private fun spaceFirst() {
        sink.commit(" ")
        remember(" ")
        autoShift()
    }

    /** A character currently held down on the virtual keyboard. */
    class HeldKey(val scan: Int, val usesAlt: Boolean, val release: () -> Unit)

    /** Holds a character's key down on the virtual keyboard, for as long as the finger does. Null when it has none. */
    fun hold(text: String, beforeDown: (scan: Int, usesAlt: Boolean) -> Unit = { _, _ -> }): HeldKey? {
        val key = Scan.of((if (upper) text.uppercase() else text).singleOrNull() ?: return null) ?: return null
        if (!sink.hasKey(key.scan)) return null
        typing()
        beforeDown(key.scan, key.alt)
        val letGo = holdModifiers(key.shift, key.alt)
        sink.key(key.scan, true)
        useShift()
        onChange()
        return HeldKey(key.scan, key.alt) {
            sink.key(key.scan, false)
            letGo()
        }
    }

    /**
     * Shift for a key that isn't a character, such as Tab or F10. In a text field a lit Shift is mostly the capital that comes by
     * itself, so there it has to be held. An arrow that selects is an arrow with Shift.
     */
    private fun shiftsKeys(): Boolean = shiftHeld || selecting || shift == ShiftState.ONCE && !field.takesText

    /** Shift, Ctrl and Alt go down for the next key. Returns what lets go of them once that key is up. */
    fun holdModifiers(withShift: Boolean = shiftsKeys(), withAlt: Boolean = false): () -> Unit {
        letGoOfModifiers()
        val modifiers = listOfNotNull(Scan.CTRL.takeIf { ctrl }, Scan.SHIFT.takeIf { withShift }, Scan.ALT.takeIf { withAlt || alt })
        useChord()
        if (withShift) useShift()
        modifiers.forEach { sink.key(it, true) }
        heldModifiers = modifiers
        return { if (heldModifiers === modifiers) letGoOfModifiers() }
    }

    /** The next key goes down before the last one is up, and must not get the Shift, Ctrl or Alt of that one. */
    private fun letGoOfModifiers() {
        heldModifiers.asReversed().forEach { sink.key(it, false) }
        heldModifiers = emptyList()
    }

    private fun useShift() {
        if (shiftHeld) shiftUsed = true
        if (shift == ShiftState.ONCE) shift = ShiftState.OFF
        lastShiftAt = NEVER
    }

    private fun useChord() = sticky.values.forEach {
        it.used = it.on && it.held
        it.on = it.used
    }

    fun space(now: Long) {
        if (waits { space(now) }) return
        val twice = now - lastSpaceAt <= DOUBLE_MS
        lastSpaceAt = if (chord) NEVER else now
        typing()
        if (chord) {
            combine(Scan.SPACE)
            return
        }
        useChord()
        if (!field.takesText) {
            tap(' ')
            return
        }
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
        // Right after a swipe it takes that word, also one that isn't there yet.
        if (!catchingUp && later.lastOrNull()?.let { it.isSwipe && it.run == null } == true) {
            later.removeLast()
            return
        }
        if (waits { backspace() }) return
        lastSpaceAt = NEVER
        val wrongWord = if (swiped) before.takeLast(swipedLength) else ""
        typing()
        if (chord) {
            combine(Scan.BACKSPACE)
            return
        }
        useChord()
        if (field.takesText) {
            // A field with a limit drops a word or an emoji without telling, and what was there before it must stay.
            if (wrongWord.length > 1 || lastCharacter() > 1) ask { text -> deleteLast(wrongWord, text) } else deleteLast(wrongWord, null)
            return
        }
        letGoOfModifiers()
        sink.key(Scan.BACKSPACE, true)
        sink.key(Scan.BACKSPACE, false)
        clearSuggestions()
        autoShift()
        onChange()
    }

    /** Deletes [wrongWord] if the field ends with it, otherwise one character. */
    private fun deleteLast(wrongWord: String, inField: String?) {
        if (inField != null) keep(inField)
        val takesWord = wrongWord.isNotEmpty() && before.endsWith(wrongWord)
        val last = if (takesWord) wrongWord.length else lastCharacter()
        if (takesWord) sink.deleteBefore(last) else sink.backspace(last)
        before = before.dropLast(last)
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
        if (waits { enter() }) return
        lastSpaceAt = NEVER
        typing()
        clearSuggestions()
        if (chord) {
            combine(Scan.ENTER)
            return
        }
        useChord()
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
        if (waits { shiftDown(now) }) return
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
        if (waits { shiftUp() }) return
        shiftHeld = false
        // Held while typing, Shift was for those letters only.
        if (shiftUsed && shift != ShiftState.CAPS) {
            shift = ShiftState.OFF
            lastShiftAt = NEVER
        }
        shiftUsed = false
        onChange()
    }

    /** Ctrl, Alt or Fn goes down: on, or off again when it was on. */
    fun stickyDown(scan: Int) {
        val key = sticky.getValue(scan)
        key.on = !key.on
        key.held = true
        key.used = false
        // Mostly it goes with a letter: Ctrl and A, C, V.
        if (key.on) page = TypePage.LETTERS
        onChange()
    }

    fun stickyUp(scan: Int) {
        val key = sticky.getValue(scan)
        key.held = false
        if (key.used) key.on = false
        key.used = false
        onChange()
    }

    /** Shows the PC keys in a text field, or puts them away with everything that was on. */
    fun switchPcKeys() {
        pcOpen = !pcKeys
        dropChord()
        onChange()
    }

    fun switchSelecting() {
        selecting = !selecting
        onChange()
    }

    fun endSelecting() {
        selecting = false
        onChange()
    }

    private fun dropChord() {
        selecting = false
        sticky.values.forEach {
            it.on = false
            it.held = false
            it.used = false
        }
    }

    /** Every finger is off without typing, for example for Game, whose keys must not get what was tapped in Type. */
    fun cancel() {
        dropChord()
        autoShift()
    }

    /**
     * Offers [words] for [forWord], unless more was typed since. Nothing replaces a word by itself: the spell checker knows
     * one language, and would turn names and every other language into it.
     */
    fun suggest(forWord: String, words: List<String>) {
        if (!field.suggest || swiped || later.isNotEmpty() || insideWord || forWord != word || forWord.isEmpty()) return
        suggestions = words
        onChange()
    }

    fun pick(index: Int) {
        val picked = suggestions.getOrNull(index) ?: return
        if (waits { pick(index) }) return
        val swipedWord = if (swiped) before.takeLast(swipedLength) else null
        typing()
        val asTyped = before
        // A field with a limit drops letters without a word, so only what is really in it may go.
        ask { text -> if (before == asTyped) replaceWord(picked, text, swipedWord) }
    }

    private fun replaceWord(picked: String, inField: String?, swipedWord: String?) {
        if (inField != null) keep(inField)
        val typed = swipedWord ?: word
        // Not there: a full field refused the swiped word, so the one in front of the cursor is the player's own.
        if (before.endsWith(typed)) {
            sink.deleteBefore(typed.length)
            val text = if (swipedWord != null) picked else "$picked "
            sink.commit(text)
            before = before.dropLast(typed.length)
            remember(text)
            swiped = swipedWord != null
            swipedLength = picked.length
        }
        clearSuggestions()
        autoShift()
        onChange()
    }

    /** How many UTF-16 chars the last grapheme cluster takes, including multi-part ZWJ, flag, keycap and skin-tone emojis. */
    private fun lastCharacter(): Int = lastGraphemeLength(before)

    /** Taps a key with Ctrl and Alt. A character without a key only uses them up. */
    private fun combine(scan: Int?) {
        if (scan == null) {
            useChord()
        } else {
            val letGo = holdModifiers()
            sink.key(scan, true)
            sink.key(scan, false)
            letGo()
        }
        onChange()
    }

    private fun tap(c: Char) {
        val key = Scan.of(c) ?: return
        letGoOfModifiers()
        if (!sink.hasKey(key.scan)) {
            sink.commit(c.toString())
            return
        }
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
        swiped = false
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
