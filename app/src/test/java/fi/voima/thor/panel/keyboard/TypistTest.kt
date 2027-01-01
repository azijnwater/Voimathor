package fi.voima.thor.panel.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TypistTest {
    private val out = StringBuilder()
    private val keys = mutableListOf<Int>()
    private val typist = Typist(object : TypingSink {
        override fun commit(text: String) { if (out.length + text.length <= limit) out.append(text) }
        override fun deleteBefore(count: Int) { out.setLength(out.length - count) }
        override fun backspace(count: Int) { if (out.isNotEmpty()) out.setLength(out.length - maxOf(1, count)) }
        override fun textBefore(then: (String?) -> Unit) {
            reads++
            val answer = { then(out.takeLast(80).toString()) }
            if (slow) waiting += answer else answer()
        }
        override fun enter(action: EnterAction) { if (action == EnterAction.NEW_LINE) out.append('\n') }
        override fun key(scan: Int, down: Boolean) { if (down) keys += scan }
    })
    private var now = 10_000L
    private var limit = Int.MAX_VALUE
    private var reads = 0

    /** The app takes its time: its answers wait in [waiting]. */
    private var slow = false
    private val waiting = mutableListOf<() -> Unit>()
    private val sentences = TextFieldInfo(FieldKind.TEXT, capSentences = true, suggest = true)

    private fun write(s: String, gap: Long = 1_000) = s.forEach { now += gap; if (it == ' ') typist.space(now) else typist.type(it.toString()) }

    @Test fun refreshesTheLayoutWithoutChangingTheFieldsPage() {
        typist.start(TextFieldInfo(FieldKind.NUMBER), "")
        typist.useLayouts(TypingLayouts(switches = true, russian = true))

        assertEquals(TypeLayout.RUSSIAN, typist.letterLayout)
        assertEquals(TypePage.NUMBERS, typist.page)
    }

    @Test fun aSentenceStartsWithACapital() {
        typist.start(sentences, "")
        write("hello there. how are you? fine")
        assertEquals("Hello there. How are you? Fine", out.toString())
        typist.enter()
        write("next")
        assertTrue(out.endsWith("\nNext"))
    }

    @Test fun aWordPickedInAFullFieldLeavesTheTextInFrontOfIt() {
        out.append("see you ")
        limit = 15
        typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true), out.toString())
        write("recievee")
        assertEquals("the field refused the last letter", "see you recieve", out.toString())
        limit = 16
        typist.suggest("recievee", listOf("receive"))
        typist.pick(0)
        assertEquals("see you receive ", out.toString())
    }

    @Test fun backspaceTakesAWholeEmoji() {
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        typist.type("a"); typist.type("\uD83D\uDE00")
        typist.backspace()
        assertEquals("a", out.toString())
        typist.backspace()
        assertEquals("", out.toString())
    }

    @Test fun onlyFieldsThatAskGetCapitals() {
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        write("a. b")
        assertEquals("a. b", out.toString())
        out.clear()
        typist.start(TextFieldInfo(FieldKind.TEXT, capWords = true), "")
        write("ab cd")
        assertEquals("Ab Cd", out.toString())
        typist.start(sentences, "Go on, ")
        assertFalse(typist.upper)
        typist.start(sentences, "She said \"no.\" ")
        assertTrue(typist.upper)
    }

    @Test fun twoQuickSpacesMakeAFullStop() {
        typist.start(sentences, "")
        write("yes")
        now += 1_000; typist.space(now); now += 200; typist.space(now)
        write("no")
        assertEquals("Yes. No", out.toString())
        // Not after a full stop, and not slowly.
        write(". "); now += 100; typist.space(now)
        assertEquals("Yes. No.  ", out.toString())
        out.clear()
        typist.start(TextFieldInfo(FieldKind.EMAIL), "")
        write("a"); typist.space(now); typist.space(now)
        assertEquals("a  ", out.toString())
    }

    @Test fun shiftTapsGiveOneCapitalOrCaps() {
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        fun tapShift(at: Long) { typist.shiftDown(at); typist.shiftUp() }
        tapShift(0); write("ab")
        tapShift(10_000); tapShift(10_200)
        assertEquals(ShiftState.CAPS, typist.shift)
        write("cd")
        tapShift(20_000); write("e")
        assertEquals("AbCDe", out.toString())
        // One tap takes an automatic capital away.
        out.clear(); typist.start(sentences, ""); tapShift(30_000); write("x")
        assertEquals("x", out.toString())
    }

    @Test fun shiftALetterAndShiftInAHurryAreTwoCapitals() {
        fun tapShift(at: Long) { typist.shiftDown(at); typist.shiftUp() }
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        tapShift(0); typist.type("j"); tapShift(300)
        assertEquals(ShiftState.ONCE, typist.shift)
        typist.type("f"); tapShift(600); typist.type("k"); typist.type("x")
        assertEquals("JFKx", out.toString())
    }

    @Test fun withoutAFieldShiftALetterAndShiftAreTwoCapitalsToo() {
        typist.start(TextFieldInfo(), "")
        typist.shiftDown(0); typist.shiftUp()
        typist.hold("j")!!.release()
        typist.shiftDown(300); typist.shiftUp()
        assertEquals(ShiftState.ONCE, typist.shift)
    }

    @Test fun deletingALongTextGivesNoCapitalInTheMiddle() {
        for (info in listOf(sentences, sentences.copy(capSentences = false, capWords = true))) {
            // Both what is left and what is remembered end inside a word.
            out.clear(); out.append("word ".repeat(24).trimEnd())
            typist.start(info, out.toString())
            repeat(80) { typist.backspace() }
            assertEquals(39, out.length)
            assertFalse(typist.upper)
            assertEquals("the whole word", "word", typist.word)
            while (out.isNotEmpty()) typist.backspace()
            assertTrue("the start of the field", typist.upper)
        }
    }

    @Test fun aSlowAppIsAskedOnceAtATimeForWhatIsLeft() {
        slow = true
        out.append("word ".repeat(24).trimEnd())
        typist.start(sentences, out.toString())
        repeat(90) { typist.backspace() }
        assertFalse("nothing is known yet", typist.upper)
        assertEquals("asked at once", 1, reads)
        while (waiting.isNotEmpty()) waiting.removeAt(0)()
        assertEquals("the first answer came too late", 2, reads)
        assertEquals("word", typist.word)
        assertFalse(typist.upper)
    }

    @Test fun aShortTextIsNeverReadAgain() {
        typist.start(sentences, "")
        write("a short line. and one more")
        while (out.isNotEmpty()) typist.backspace()
        assertEquals(0, reads)
        assertTrue(typist.upper)
    }

    @Test fun suggestionsFollowTheWordTheyWereMadeFor() {
        typist.start(sentences, "")
        write("teh")
        typist.suggest("te", listOf("tea"))
        assertTrue(typist.suggestions.isEmpty())
        typist.suggest("Teh", listOf("The", "Ten"))
        assertEquals(listOf("The", "Ten"), typist.suggestions)
        typist.pick(0)
        assertEquals("The ", out.toString())
    }

    @Test fun backspaceAfterAPickedWordTakesOnlyItsSpace() {
        typist.start(sentences, "")
        write("improv")
        typist.suggest("Improv", listOf("Improvement"))
        typist.pick(0)
        typist.backspace()
        assertEquals("Improvement", out.toString())
        assertEquals("Improvement", typist.word)
        write("s")
        assertEquals("Improvements", out.toString())
    }

    private fun swipe(vararg words: String) = typist.awaitSwiped()(words.toList())

    @Test fun aSwipedWordGetsItsSpaceAndCapital() {
        typist.start(sentences, "")
        swipe("hello", "jello")
        assertEquals("Hello", out.toString())
        assertEquals(listOf("Jello"), typist.suggestions)
        swipe("there")
        write(".")
        swipe("how")
        write("s")
        assertEquals("Hello there. How s", out.toString())
        write(" ")
        repeat(2) { typist.shiftDown(20_000L + it * 100); typist.shiftUp() }
        swipe("now")
        assertEquals("Hello there. How s NOW", out.toString())
    }

    @Test fun backspaceRightAfterASwipeTakesTheWholeWord() {
        typist.start(sentences, "")
        swipe("see"); swipe("knights")
        typist.backspace()
        assertEquals("See ", out.toString())
        swipe("you")
        assertEquals("See you", out.toString())
        write(" "); typist.backspace(); typist.backspace()
        assertEquals("after anything else it takes one letter", "See yo", out.toString())
    }

    @Test fun anotherWordForASwipeTakesItsPlace() {
        typist.start(sentences, "")
        swipe("hello", "jello")
        typist.suggest("Hello", listOf("Help"))
        assertEquals("the spell checker has no say", listOf("Jello"), typist.suggestions)
        typist.pick(0)
        swipe("there")
        assertEquals("Jello there", out.toString())
    }

    @Test fun anApostropheInFrontOfASwipedWordIsNotPartOfIt() {
        out.append("the dogs'")
        typist.start(sentences, out.toString())
        swipe("house")
        assertEquals("the dogs' house", out.toString())
        out.setLength(0)
        out.append("he said '")
        typist.start(sentences, out.toString())
        swipe("hello", "jello")
        assertEquals("he said 'hello", out.toString())
        typist.pick(0)
        assertEquals("he said 'jello", out.toString())
        typist.backspace()
        assertEquals("he said '", out.toString())
    }

    @Test fun keysWaitUntilThePickedWordIsIn() {
        typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true), "")
        write("helo")
        typist.suggest("helo", listOf("hello"))
        slow = true
        typist.pick(0)
        write("w"); typist.backspace(); write("a")
        while (waiting.isNotEmpty()) waiting.removeAt(0)()
        assertEquals("hello a", out.toString())
    }

    @Test fun backspacesWaitUntilTheFieldToldAboutTheSwipedWord() {
        typist.start(sentences, "")
        swipe("see"); swipe("knights")
        slow = true
        repeat(3) { typist.backspace() }
        while (waiting.isNotEmpty()) waiting.removeAt(0)()
        assertEquals("Se", out.toString())
    }

    @Test fun aFieldInCapitalsGetsASwipedWordInCapitals() {
        typist.start(TextFieldInfo(FieldKind.TEXT, capAll = true, suggest = true), "")
        swipe("hello", "jello")
        assertEquals("HELLO", out.toString())
        assertEquals(listOf("JELLO"), typist.suggestions)
    }

    @Test fun keysTypedBeforeTheWordIsFoundComeAfterIt() {
        typist.start(sentences, "")
        val first = typist.awaitSwiped()
        write(".")
        val second = typist.awaitSwiped()
        typist.shiftDown(30_000); typist.shiftUp()
        write("a b"); typist.backspace(); typist.enter()
        assertEquals("", out.toString())
        first(listOf("hello"))
        assertEquals("Hello.", out.toString())
        second(listOf("there"))
        assertEquals("Hello. There A \n", out.toString())
        write("x")
        assertEquals("Hello. There A \nX", out.toString())
    }

    @Test fun aPathWithoutAWordLosesNoKeys() {
        typist.start(sentences, "")
        val nothing = typist.awaitSwiped()
        write("a")
        nothing(emptyList())
        assertEquals("A", out.toString())
    }

    @Test fun backspaceBeforeTheWordIsFoundTakesOnlyThatWord() {
        typist.start(sentences, "")
        swipe("hello")
        val late = typist.awaitSwiped()
        typist.backspace()
        late(listOf("there"))
        assertEquals("Hello", out.toString())
        write(".")
        assertEquals("Hello.", out.toString())
    }

    @Test fun aSwipedWordForAnotherFieldIsDropped() {
        out.append("A")
        typist.start(sentences, "A")
        val forTheLastField = typist.awaitSwiped()
        write("b")
        typist.start(sentences, "A")
        forTheLastField(listOf("hello"))
        val closed = typist.awaitSwiped()
        typist.forget()
        closed(listOf("hello"))
        assertEquals("A", out.toString())
    }

    @Test fun spaceNeverChangesTheWord() {
        typist.start(sentences, "")
        write("deze")
        typist.suggest("Deze", listOf("Deserve", "Daze"))
        write(" ")
        assertEquals("Deze ", out.toString())
        assertTrue(typist.suggestions.isEmpty())
        typist.backspace()
        assertEquals("Deze", out.toString())
    }

    @Test fun aPasswordIsNeitherKeptNorChanged() {
        typist.start(TextFieldInfo(FieldKind.PASSWORD, suggest = false), "secret")
        assertEquals("", typist.word)
        write("abc"); typist.textBefore("abc")
        assertEquals("", typist.word)
        typist.suggest("abc", listOf("abd"))
        assertTrue(typist.suggestions.isEmpty())
        typist.space(now); typist.space(now + 10)
        assertEquals("abc  ", out.toString())
        assertFalse(typist.upper)
        // No part of the object still holds it.
        val held = Typist::class.java.declaredFields.map { it.isAccessible = true; it.get(typist)?.toString().orEmpty() }
        assertFalse(held.any { "abc" in it || "secret" in it })
    }

    @Test fun symbolsReturnToLettersAfterASpace() {
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        typist.show(TypePage.SYMBOLS); write("5"); assertEquals(TypePage.SYMBOLS, typist.page)
        write(" "); assertEquals(TypePage.LETTERS, typist.page)
        typist.show(TypePage.SYMBOLS); write("'"); assertEquals(TypePage.LETTERS, typist.page)
        typist.start(TextFieldInfo(FieldKind.PHONE), "")
        assertEquals(TypePage.NUMBERS, typist.page)
    }

    @Test fun everyUsCharacterHasAKeyAndQNeverUsesTheRealOne() {
        for (c in ' '..'~') assertTrue("$c", Scan.of(c) != null)
        assertEquals(ScanKey(Scan.Q), Scan.of('q'))
        assertEquals(ScanKey(Scan.Q, shift = true), Scan.of('Q'))
        val scans = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false).keys.mapNotNull { (it.act as? KeyAct.Code)?.scan }
        assertFalse(16 in scans)
    }

    @Test fun everyRussianLetterHasAKeyAwayFromTheEnglishLetters() {
        val letters = ('а'..'я').toList() + 'ё'
        val lower = letters.associateWith { Scan.of(it)!! }
        assertEquals(letters.size, lower.values.map { it.scan to it.alt }.distinct().size)
        val english = (('a'..'z') + ('0'..'9')).map { Scan.of(it)!!.scan }.toSet()
        assertTrue(lower.values.none { it.scan in english })
        assertTrue("NUMPAD_ENTER (96) is treated as Enter by Android views", lower.values.none { it.scan == 96 })
        for (c in letters) {
            assertFalse(lower.getValue(c).shift)
            assertEquals(lower.getValue(c).copy(shift = true), Scan.of(c.uppercaseChar())!!)
        }
        assertEquals(14, lower.values.count { it.alt })
    }

    @Test fun suggesterUsesEnglishLocaleWhenSystemLanguageIsRussian() {
        val russian = Locale.forLanguageTag("ru-RU")
        assertEquals(Locale.forLanguageTag("ru"), Suggester.sessionLocale(TypeLayout.RUSSIAN, listOf(Locale.US)))
        assertEquals(Locale.ENGLISH, Suggester.sessionLocale(TypeLayout.QWERTY, listOf(russian, Locale.US)))
        assertEquals(Locale.GERMANY, Suggester.sessionLocale(TypeLayout.QWERTZ, listOf(russian, Locale.GERMANY)))
        assertNull(Suggester.sessionLocale(TypeLayout.QWERTY, listOf(Locale.US, russian)))
        assertNull(Suggester.sessionLocale(TypeLayout.QWERTY, listOf(Locale.GERMAN, russian)))
    }

    @Test fun itStartsAsWhatThePlayerNeeds() {
        assertEquals(KeyboardMode.TYPE, KeyboardLayouts.startMode(textField = true, keyboardAsked = false, isGame = false))
        assertEquals(KeyboardMode.GAME, KeyboardLayouts.startMode(textField = false, keyboardAsked = false, isGame = true))
        assertEquals(KeyboardMode.GAME, KeyboardLayouts.startMode(textField = true, keyboardAsked = false, isGame = true))
        assertEquals(KeyboardMode.TYPE, KeyboardLayouts.startMode(textField = true, keyboardAsked = true, isGame = true))
        assertEquals(KeyboardMode.TOUCHPAD, KeyboardLayouts.startMode(textField = false, keyboardAsked = false, isGame = false))
    }
}
