package fi.voima.thor.panel.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typing with overlapping thumbs, held keys, and letting go of all of them. */
class KeyTouchesTest {
    private class Field : TypingSink {
        val text = StringBuilder()
        val keys = mutableListOf<String>()
        val enters = mutableListOf<EnterAction>()
        override fun commit(text: String) { this.text.append(text) }
        override fun deleteBefore(count: Int) { text.setLength(text.length - count) }
        override fun backspace(count: Int) { if (text.isNotEmpty()) text.setLength(text.length - 1) }
        override fun enter(action: EnterAction) { enters += action }
        override fun key(scan: Int, down: Boolean) { keys += "$scan${if (down) "+" else "-"}" }
    }

    private class Timer : KeyTimer {
        var now = 0L
        private val due = mutableListOf<Triple<Long, Int, () -> Unit>>()
        private var n = 0
        override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel {
            val e = Triple(now + ms, n++, block)
            due += e
            return KeyTimer.Cancel { due -= e }
        }
        fun pass(ms: Long) {
            val end = now + ms
            while (true) {
                val e = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
                due -= e
                now = e.first
                e.third()
            }
            now = end
        }
    }

    private val field = Field()
    private val timer = Timer()
    private val closed = mutableListOf<String>()
    private val switched = mutableListOf<Boolean>()
    private val typist = Typist(field, TypingLayouts(switches = true), onSwitch = { switched += it })
    private val touches = KeyTouches(typist, object : KeyActions {
        override fun mode(mode: KeyboardMode) { closed += mode.name }
        override fun close() { closed += "close" }
        override fun key(scan: Int, down: Boolean) = field.key(scan, down)
        override fun button(button: Int, down: Boolean) { field.keys += "b$button${if (down) "+" else "-"}" }
        override fun cursor(step: Int) { field.keys += "cursor$step" }
        override fun swiped(path: SwipePath) { late += typist.awaitSwiped() }
    }, timer)

    /** Take the words of the swipes so far. */
    private val late = mutableListOf<(List<String>) -> Unit>()
    private var mode = KeyboardMode.TYPE
    private val layout get() = KeyboardLayouts.of(mode, typist.page, typist.field.kind, typist.field.suggest, keyLayout = typist.letterLayout, language = typist.languageLabel, extras = Extras(typist.pcKeys, typist.fn, typist.selecting))

    private fun start(info: TextFieldInfo = TextFieldInfo(FieldKind.TEXT), before: String = "") = typist.start(info, before)
    private fun key(label: String) = layout.keys.first { it.label == label || (it.act as? KeyAct.Text)?.text == label }
    private fun key(act: KeyAct) = layout.keys.first { it.act == act }
    private fun down(id: Int, k: Key, dx: Float = 0f, dy: Float = 0f) {
        val x = k.centerX + dx
        val y = k.y + k.h / 2 + dy
        touches.lastTime = timer.now
        touches.down(id, layout.keyAt(x, y)!!, x, timer.now) { layout.keyAt(x, y) }
    }
    private fun up(id: Int) { touches.lastTime = timer.now; touches.up(id, timer.now) }
    private fun tap(k: Key) { down(0, k); timer.pass(40); up(0); timer.pass(40) }
    private fun tap(s: String) = tap(key(s))

    @Test fun switchesLayoutWithoutLeavingTheTextField() {
        start()
        tap("EN")
        tap(key(KeyAct.Shift))
        tap("ё")
        tap("ъ")
        tap("?123")
        tap("RU")
        tap("a")

        assertEquals("Ёъa", field.text.toString())
        assertEquals(listOf(true, false), switched)

        tap("EN")
        start()
        tap("я")
        assertEquals("Ёъaя", field.text.toString())
    }

    @Test fun switchesBackToAzertyAfterTypingRussian() {
        start()
        typist.useLayouts(TypingLayouts(TypeLayout.AZERTY, switches = true))
        tap("EN")
        tap("я")
        tap("RU")

        assertEquals("я", field.text.toString())
        assertEquals(TypeLayout.AZERTY, typist.letterLayout)
        assertEquals(listOf(true, false), switched)
    }

    @Test fun aPasswordStartsInLatinAndItsSwitchIsForThatFieldOnly() {
        start()
        tap("EN")
        for (kind in listOf(FieldKind.PASSWORD, FieldKind.EMAIL)) {
            start(TextFieldInfo(kind))
            assertEquals("$kind", TypeLayout.QWERTY, typist.typingLayout)
            tap("EN")
            assertEquals("$kind", TypeLayout.RUSSIAN, typist.typingLayout)
            tap("RU")
        }
        assertEquals("what is remembered", listOf(true), switched)
        start()
        assertEquals(TypeLayout.RUSSIAN, typist.typingLayout)
    }

    @Test fun aWebAddressKeepsTheLanguageTypedLastAndItsSwitchIsRemembered() {
        start()
        tap("EN")
        start(TextFieldInfo(FieldKind.URL))
        tap("я")
        assertEquals("я", field.text.toString())
        tap("RU")
        assertEquals(listOf(true, false), switched)
        start()
        assertEquals(TypeLayout.QWERTY, typist.typingLayout)
    }

    @Test fun ctrlUsesVirtualKeyboardLettersAfterSwitchingToRussian() {
        start()
        tap("EN")
        tap("?123")
        tap(key(KeyAct.StickyCtrl))
        tap("a")
        tap("ф")

        assertEquals(listOf("29+", "30+", "30-", "29-"), field.keys)
        assertEquals("ф", field.text.toString())
        assertEquals(listOf(true), switched)
    }

    @Test fun anotherThumbTypesInTheNewLayoutBeforeTheSwitchKeyLifts() {
        start()
        down(0, key("EN"))
        down(1, key("q"))
        up(0)
        up(1)

        assertEquals("й", field.text.toString())
        assertEquals(listOf(true), switched)
    }

    @Test fun aSignUnderTheOtherThumbStaysThatSignThroughASwitch() {
        start()
        tap("?123")
        down(0, key("EN"))
        down(1, key("!"))
        up(0)
        up(1)

        assertEquals("!", field.text.toString())
        assertEquals(TypeLayout.RUSSIAN, typist.typingLayout)
    }

    @Test fun anotherThumbResumesRussianTypingAfterACtrlChord() {
        start()
        tap("EN")
        tap("?123")
        tap(key(KeyAct.StickyCtrl))
        down(0, key("a"))
        down(1, key("q"))
        up(0)
        up(1)

        assertEquals(listOf("29+", "30+", "30-", "29-"), field.keys)
        assertEquals("й", field.text.toString())
    }

    @Test fun typesRussianOnTheVirtualKeyboardWithoutAField() {
        start(TextFieldInfo(FieldKind.NONE))
        tap("EN")
        tap("й")
        down(0, key(KeyAct.Shift))
        down(1, key("ё"))
        up(1)
        up(0)

        // The virtual keyboard types Cyrillic through the keypad keys the daemon's key map fills in.
        assertEquals("", field.text.toString())
        assertEquals(listOf("56+", "72+", "72-", "56-", "42+", "56+", "82+", "82-", "56-", "42-"), field.keys)
        assertFalse(typist.upper)
        assertEquals(listOf(true), switched)
    }

    @Test fun overlappingRussianLettersOnTheVirtualKeyboardKeepBothLetters() {
        start(TextFieldInfo(FieldKind.NONE))
        tap("EN")
        // 'б' (Alt+55) and 'о' (55) share a scan code in either order; 'ч' (Alt+71) before 'т' (75) must release Alt first.
        down(0, key("б"))
        down(1, key("о"))
        up(0)
        up(1)
        down(0, key("о"))
        down(1, key("б"))
        up(0)
        up(1)
        down(0, key("ч"))
        down(1, key("т"))
        up(0)
        up(1)

        assertEquals(
            listOf(
                "56+", "55+", "55-", "56-", "55+", "55-",
                "55+", "55-", "56+", "55+", "55-", "56-",
                "56+", "71+", "71-", "56-", "75+", "75-",
            ),
            field.keys,
        )
    }

    @Test fun anotherThumbResumesRussianTypingAfterACtrlChordWithoutAField() {
        start(TextFieldInfo(FieldKind.NONE))
        tap("EN")
        tap("?123")
        tap(key(KeyAct.StickyCtrl))
        down(0, key("a"))
        down(1, key("й"))
        up(0)
        up(1)

        assertEquals(listOf("29+", "30+", "30-", "29-", "56+", "72+", "72-", "56-"), field.keys)
    }

    @Test fun overlappingSpaceAndSymbolKeepsThePressedSymbol() {
        start()
        tap("?123")
        down(0, key(KeyAct.Space))
        down(1, key("!"))
        up(0)
        up(1)

        assertEquals(" !", field.text.toString())
        assertEquals(TypePage.LETTERS, typist.page)
    }

    /** Two thumbs, each landing before the other has lifted. */
    private fun typeOverlapping(text: String) {
        var last = -1
        text.forEachIndexed { i, c ->
            val id = i % 2
            down(id, if (c == ' ') key(KeyAct.Space) else key(c.toString()))
            timer.pass(25)
            if (last >= 0) up(last)
            timer.pass(25)
            last = id
        }
        up(last)
    }

    @Test fun overlappingThumbsKeepEveryLetterInOrder() {
        start()
        val line = "the quick brown fox jumps over the lazy dog and all the other little animals"
        typeOverlapping(line)
        assertEquals(line, field.text.toString())
    }

    @Test fun aTouchBetweenKeysOrPastTheEdgeStillTypes() {
        start()
        val a = key("a")
        assertEquals("a", layout.keyAt(2f, a.y + 20f)!!.label)
        assertEquals("p", layout.keyAt(1239f, key("p").y + 60f)!!.label)
        val q = key("q"); val w = key("w")
        assertEquals("q", layout.keyAt((q.right + w.x) / 2 - 1f, q.y)!!.label)
        assertEquals("w", layout.keyAt((q.right + w.x) / 2 + 1f, q.y)!!.label)
        // From just over the strip to just under Space, every touch belongs to some key.
        val top = layout.keys.minOf { it.y }
        val bottom = layout.keys.maxOf { it.bottom }
        var y = top - KeyboardLayouts.REACH
        while (y <= bottom + KeyboardLayouts.REACH) {
            for (x in 0..1240 step 20) assertTrue("$x,$y", layout.keyAt(x.toFloat(), y) in layout.keys)
            y += 10f
        }
        // Further away a thumb only rests.
        for (x in 0..1240 step 20) {
            assertNull(layout.keyAt(x.toFloat(), top - KeyboardLayouts.REACH - 10f))
            assertNull(layout.keyAt(x.toFloat(), KeyboardLayouts.BAR_TOP - 10f))
        }
    }

    @Test fun aRollingThumbStaysOnItsKeyAndAClearMoveChangesIt() {
        start()
        val g = key("g"); val h = key("h")
        down(0, g)
        touches.move(0, g.right + 20f, g.y + 50f, layout)
        up(0)
        down(0, g)
        touches.move(0, h.centerX, h.y + 50f, layout)
        up(0)
        assertEquals("gh", field.text.toString())
    }

    @Test fun aHoldGivesTheDigitAndSlidingPicksAnAccent() {
        start()
        val e = key("e")
        down(0, e); timer.pass(KeyTouches.HOLD_MS); up(0)
        down(0, e); timer.pass(KeyTouches.HOLD_MS)
        touches.move(0, KeyTouches.alternatesLeft(e) + 1.5f * KeyTouches.ALTERNATE_WIDTH, e.y, layout)
        up(0)
        assertEquals("3é", field.text.toString())
    }

    @Test fun aHoldGivesTheSymbolAndSlidingPicksAnAccent() {
        start()
        val a = key("a")
        down(0, a); timer.pass(KeyTouches.HOLD_MS); up(0)
        down(0, a); timer.pass(KeyTouches.HOLD_MS)
        touches.move(0, a.centerX + KeyTouches.ALTERNATE_WIDTH, a.y, layout)
        up(0)
        down(0, key("m")); timer.pass(KeyTouches.HOLD_MS); up(0)
        assertEquals("@ä?", field.text.toString())
    }

    @Test fun aHoldThatTremblesGivesTheFirstSignOnEveryKey() {
        val wrong = mutableListOf<String>()
        for (kind in listOf(FieldKind.TEXT, FieldKind.EMAIL, FieldKind.URL)) {
            start(TextFieldInfo(kind, suggest = kind == FieldKind.TEXT))
            for (k in layout.keys) {
                if (k.alternates.isEmpty()) continue
                field.text.clear()
                down(0, k)
                touches.move(0, k.centerX - 6f, k.y + 20f, layout)
                timer.pass(KeyTouches.HOLD_MS)
                touches.move(0, k.centerX + 6f, k.y + 20f, layout)
                up(0)
                if (field.text.toString() != k.alternates.first()) wrong += "$kind ${k.label} gave ${field.text}"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun slidingInARowThatWasMovedLeftPicksWhatIsUnderTheFinger() {
        start()
        val o = key("o")
        down(0, o); timer.pass(KeyTouches.HOLD_MS)
        val left = KeyTouches.alternatesLeft(o)
        touches.move(0, left + 2.5f * KeyTouches.ALTERNATE_WIDTH, o.y, layout)
        assertEquals(2, touches.pressOf(0)!!.alternate)
        touches.move(0, left + 0.5f * KeyTouches.ALTERNATE_WIDTH, o.y, layout)
        assertEquals("back to the digit", 0, touches.pressOf(0)!!.alternate)
        // Once it slides, it also picks the sign over the place where it started.
        touches.move(0, o.centerX, o.y, layout)
        up(0)
        assertEquals(o.alternates[KeyTouches.alternateAt(o, o.centerX)], field.text.toString())
    }

    @Test fun everyRowOfAlternatesFitsTheScreen() {
        for (kind in FieldKind.entries) for (page in TypePage.entries) for (k in KeyboardLayouts.type(page, kind, false).keys) {
            if (k.alternates.isEmpty()) continue
            val left = KeyTouches.alternatesLeft(k)
            assertTrue(k.label, left >= 0 && left + k.alternates.size * KeyTouches.ALTERNATE_WIDTH <= KeyboardLayouts.WIDTH)
        }
    }

    @Test fun backspaceRepeatsWhileHeldAndStopsWithTheFinger() {
        start(before = "")
        typeOverlapping("abcdefghij")
        down(0, key(KeyAct.Backspace))
        assertEquals("abcdefghi", field.text.toString())
        timer.pass(KeyTouches.REPEAT_AFTER_MS + 2 * KeyTouches.REPEAT_EVERY_MS)
        up(0)
        timer.pass(1_000)
        assertEquals("abcdef", field.text.toString())
    }

    @Test fun slidingOnSpaceMovesTheCursorAndTypesNoSpace() {
        start()
        val s = key(KeyAct.Space)
        down(0, s)
        touches.move(0, s.centerX - 40f, s.y, layout)
        touches.move(0, s.centerX - 110f, s.y, layout)
        up(0)
        assertEquals(listOf("cursor-1", "cursor-1"), field.keys)
        assertEquals("", field.text.toString())
    }

    @Test fun aThumbThatSlipsOnSpaceStillTypesIt() {
        start()
        val s = key(KeyAct.Space)
        for (dx in listOf(31f, -38f, 55f)) {
            down(0, s)
            touches.move(0, s.centerX + dx, s.y, layout)
            up(0)
        }
        assertEquals(emptyList<String>(), field.keys)
        assertEquals("   ", field.text.toString())
    }

    @Test fun shiftHeldOverSeveralLettersEndsWithTheFinger() {
        start()
        down(5, key(KeyAct.Shift))
        tap("a"); tap("b")
        touches.up(5, timer.now)
        tap("c")
        assertEquals("ABc", field.text.toString())
        // Shift still down as the letter lands, as fast typists do.
        down(5, key(KeyAct.Shift)); down(1, key("d")); up(5); up(1); tap("e")
        assertEquals("ABcDe", field.text.toString())
    }

    @Test fun withoutAFieldLettersAreHeldKeys() {
        start(TextFieldInfo())
        down(0, key("w")); down(1, key("d"))
        assertEquals(listOf("17+", "32+"), field.keys)
        up(0); up(1)
        assertEquals(listOf("17+", "32+", "17-", "32-"), field.keys)
        assertEquals("", field.text.toString())
    }

    @Test fun aHeldLetterKeepsItsShiftFromTheNextKey() {
        start(TextFieldInfo())
        assertEquals(listOf("42+", "30+", "42-", "48+", "30-", "48-"), sent { tap(key(KeyAct.Shift)); down(0, key("a")); down(1, key("b")); up(0); up(1) })
        for ((act, scan) in listOf(KeyAct.Space to Scan.SPACE, KeyAct.Backspace to Scan.BACKSPACE, KeyAct.Enter to Scan.ENTER)) {
            timer.pass(1_000)
            assertEquals(listOf("42+", "30+", "42-", "$scan+", "$scan-", "30-"), sent { tap(key(KeyAct.Shift)); down(0, key("a")); down(1, key(act)); up(1); up(0) })
        }
        timer.pass(1_000)
        assertEquals(listOf("42+", "30+", "42-", "105+", "105-", "30-"), sent {
            tap(key(KeyAct.Shift)); down(0, key("a"))
            typist.show(TypePage.SYMBOLS)
            down(1, key(KeyAct.Code(Scan.LEFT))); up(1); up(0)
        })
        // A sign that needs Shift, and Ctrl.
        assertEquals(listOf("42+", "12+", "42-", "2+", "12-", "2-"), sent { down(0, key("_")); down(1, key("1")); up(0); up(1) })
        assertEquals(listOf("29+", "46+", "29-", "30+", "46-", "30-"), sent { tap(key(KeyAct.StickyCtrl)); down(0, key("c")); down(1, key("a")); up(0); up(1) })
    }

    @Test fun aLetterThatLiftsLeavesTheShiftOfTheNext() {
        start(TextFieldInfo())
        assertEquals(listOf("42+", "30+", "42-", "42+", "48+", "30-", "48-", "42-"), sent {
            down(5, key(KeyAct.Shift)); down(0, key("a")); down(1, key("b")); up(0); up(1); up(5)
        })
    }

    private fun game() { mode = KeyboardMode.GAME; start(TextFieldInfo()) }
    private fun modifier(scan: Int) = key(KeyAct.Modifier(scan))
    private fun sent(block: () -> Unit): List<String> { field.keys.clear(); block(); return field.keys.toList() }
    private val linger = KeyTouches.MODIFIER_LINGER_MS

    @Test fun gameHasEveryKeyAndFTurnsTheDigitsIntoFKeys() {
        game()
        val scans = layout.keys.mapNotNull { (it.act as? KeyAct.Code)?.scan }.toSet()
        for (c in 'a'..'z') assertTrue("$c", Scan.of(c)!!.scan in scans)
        for (c in '0'..'9') assertTrue("$c", Scan.of(c)!!.scan in scans)
        for (k in listOf(Scan.ESC, Scan.TAB, Scan.SPACE, Scan.ENTER, Scan.BACKSPACE, Scan.LEFT, Scan.UP, Scan.DOWN, Scan.RIGHT)) assertTrue("$k", k in scans)
        for (k in listOf(Scan.SHIFT, Scan.CTRL, Scan.ALT, Scan.FN)) modifier(k)
        val withFn = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, fn = true).keys.mapNotNull { (it.act as? KeyAct.Code)?.scan }
        assertTrue(withFn.containsAll(Scan.F))
        assertTrue(Scan.of('1')!!.scan !in withFn)
    }

    @Test fun gameKeysAreInsideTheScreenAndDontOverlap() {
        for (fn in listOf(false, true)) {
            val l = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false, fn)
            val boxes = l.keys.map { listOf(it.x, it.y, it.right, it.bottom) } + l.pads.map { listOf(it.x, it.y, it.x + it.w, it.y + it.h) }
            for ((i, a) in boxes.withIndex()) {
                assertTrue("$a", a[0] >= 0 && a[1] >= 0 && a[2] <= KeyboardLayouts.WIDTH && a[3] <= KeyboardLayouts.BAR_TOP)
                for (b in boxes.drop(i + 1)) assertTrue("$a $b", a[2] <= b[0] + 0.1f || b[2] <= a[0] + 0.1f || a[3] <= b[1] + 0.1f || b[3] <= a[1] + 0.1f)
            }
        }
    }

    @Test fun oneOrTwoTouchpadsHaveOnlyAMouseButtonUnderEachThumb() {
        val pages = listOf(false, true).map { KeyboardLayouts.of(KeyboardMode.TOUCHPAD, TypePage.LETTERS, FieldKind.NONE, false, twoPads = it) }
        for (page in pages) {
            assertEquals(listOf<KeyAct>(KeyAct.Mouse(0), KeyAct.Mouse(1)), page.keys.map { it.act })
            assertEquals("the buttons stay where they are", pages[0].keys, page.keys)
            val lowest = page.pads.maxOf { it.y + it.h }
            assertTrue(page.keys.all { it.y > lowest && it.bottom <= KeyboardLayouts.BAR_TOP })
            assertEquals("the arrow closes it", KeyAct.Close, page.keyAt(76f, 1040f)?.act)
        }
        val (left, strip, right) = pages[1].pads
        assertTrue("both move the arrow, each by itself", !left.scroll && !right.scroll && left.apart != right.apart)
        assertEquals(left.w, right.w, 0.1f)
        assertTrue("the strip that scrolls is between them", strip.scroll && strip.apart && left.x + left.w < strip.x && strip.x + strip.w < right.x)
        assertEquals("in the middle", KeyboardLayouts.WIDTH / 2, strip.x + strip.w / 2, 0.1f)
        assertEquals(strip, pages[1].padAt(620f, 400f))
        assertEquals(right, pages[1].padAt(900f, 400f))
        assertEquals(left, pages[1].padAt(300f, 400f))
    }

    @Test fun arrowsStayDownWithTheFingerAndSlidingChangesDirection() {
        game()
        val up = key(KeyAct.Code(Scan.UP)); val left = key(KeyAct.Code(Scan.LEFT))
        down(0, up); down(1, key("W"))
        assertEquals(listOf("103+", "17+"), field.keys)
        touches.move(0, left.centerX, left.y + 40f, layout)
        assertEquals(listOf("103+", "17+", "105+", "103-"), field.keys)
        up(1); up(0)
        assertEquals(listOf("17-", "105-"), field.keys.takeLast(2))
        // Letters don't slide: a hotkey stays the one that was pressed.
        assertEquals(listOf("17+", "17-"), sent { down(0, key("W")); touches.move(0, key("E").centerX, key("E").y + 40f, layout); up(0) })
    }

    @Test fun aTappedModifierGoesWithTheNextKeyOnly() {
        game()
        assertEquals(listOf("29+", "2+", "2-", "29-", "2+", "2-"), sent { tap(modifier(Scan.CTRL)); timer.pass(3_000); tap("1"); timer.pass(linger); tap("1") })
        assertFalse(touches.isHeld(KeyAct.Modifier(Scan.CTRL)))
        // The next key can come before Ctrl has gone, and doesn't get it.
        assertEquals(listOf("29+", "2+", "2-", "29-", "3+", "3-"), sent { tap(modifier(Scan.CTRL)); down(0, key("1")); up(0); down(0, key("2")); up(0) })
        // Two of them go together.
        assertEquals(listOf("29+", "42+", "2+", "2-", "29-", "42-"), sent { tap(modifier(Scan.CTRL)); tap(modifier(Scan.SHIFT)); tap("1"); timer.pass(linger) })
    }

    @Test fun aTappedModifierGoesWithTheNextClickAndAWholeDrag() {
        game()
        assertEquals(listOf("42+", "b1+", "b1-", "42-"), sent { tap(modifier(Scan.SHIFT)); tap(key(KeyAct.Mouse(1))); timer.pass(linger) })
        assertEquals(listOf("42+", "b0+", "b0-", "42-"), sent { tap(modifier(Scan.SHIFT)); touches.padButton(0, true); timer.pass(5_000); touches.padButton(0, false); timer.pass(linger) })
        // Zooming in between doesn't use it up.
        assertEquals(listOf("42+", "2+", "2-", "42-"), sent { tap(modifier(Scan.SHIFT)); touches.padWheel(); tap("1"); timer.pass(linger) })
    }

    @Test fun aHeldModifierIsAPlainKey() {
        game()
        assertEquals(listOf("29+", "2+", "2-", "3+", "3-", "29-"), sent { down(5, modifier(Scan.CTRL)); tap("1"); tap("2"); up(5) })
        assertEquals(listOf("42+", "42-"), sent { down(5, modifier(Scan.SHIFT)); timer.pass(KeyTouches.TAP_MS + 1); up(5) })
        assertEquals(listOf("29+", "29-"), sent { down(5, modifier(Scan.CTRL)); touches.padWheel(); timer.pass(50); up(5) })
    }

    @Test fun aDoubleTapKeepsAModifierUntilTheNextTapAndATapOnALitOneEndsIt() {
        game()
        val shift = modifier(Scan.SHIFT)
        assertEquals(listOf("42+", "2+", "2-", "3+", "3-", "42-"), sent {
            tap(shift); tap(shift)
            assertTrue(touches.isLocked(shift.act))
            tap("1"); timer.pass(1_000); tap("2"); timer.pass(1_000); tap(shift)
        })
        assertFalse(touches.isLocked(shift.act))
        assertEquals(listOf("42+", "42-"), sent { tap(shift); timer.pass(1_000); tap(shift) })
        // Shift, a key and Shift again in a hurry is two chords, not a double tap.
        assertEquals(listOf("42+", "2+", "2-", "3+", "3-", "42-"), sent { tap(shift); down(0, key("1")); up(0); down(0, shift); up(0); down(0, key("2")); up(0); timer.pass(linger) })
    }

    @Test fun fnIsNeverSentAndAnFKeyEndsAsItself() {
        game()
        assertEquals(listOf("63+", "63-"), sent {
            tap(modifier(Scan.FN))
            assertTrue(touches.fn)
            val f5 = KeyboardLayouts.of(mode, TypePage.LETTERS, FieldKind.NONE, false, touches.fn).keys.first { it.label == "F5" }
            touches.down(0, f5, f5.centerX, timer.now); touches.up(0, timer.now); timer.pass(linger)
        })
        assertFalse(touches.fn)
    }

    @Test fun aTapOnThePadLeavesAButtonThatAFingerHolds() {
        game()
        assertEquals(listOf("b0+", "b0-"), sent { down(0, key(KeyAct.Mouse(0))); touches.padButton(0, true); touches.padButton(0, false); up(0) })
    }

    @Test fun cancelLetsGoOfEverythingAndTypesNothing() {
        game()
        tap(modifier(Scan.CTRL)); tap(modifier(Scan.CTRL)); tap(modifier(Scan.ALT)); tap(modifier(Scan.FN))
        down(0, modifier(Scan.SHIFT)); down(1, key(KeyAct.Mouse(1))); down(2, key("W"))
        touches.cancel(); timer.pass(2_000)
        assertFalse(touches.fn)
        val open = HashSet<String>()
        field.keys.forEach { if (it.endsWith('+')) open += it.dropLast(1) else open -= it.dropLast(1) }
        assertTrue("$open", open.isEmpty())
        mode = KeyboardMode.TYPE
        start()
        down(0, key("a")); touches.cancel(); timer.pass(2_000); up(0)
        down(0, key(KeyAct.Backspace)); touches.cancel(); timer.pass(2_000)
        assertEquals("", field.text.toString())
    }

    @Test fun theBarNeedsATouchOnItAndActsOnce() {
        start()
        val close = layout.bar.last()
        assertNull(layout.keyAt(close.centerX, KeyboardLayouts.BAR_TOP - 1f))
        touches.down(0, close, close.centerX, 0); touches.down(1, key("a"), 0f, 0); touches.up(0, 0); touches.up(1, 0)
        assertEquals(listOf("close"), closed)
        assertEquals("a", field.text.toString())
    }

    @Test fun ctrlGoesWithTheNextLetterOnly() {
        start()
        typist.show(TypePage.SYMBOLS)
        tap(key(KeyAct.StickyCtrl))
        assertEquals(TypePage.LETTERS, typist.page)
        tap("a"); tap("b")
        assertEquals(listOf("29+", "30+", "30-", "29-"), field.keys)
        assertEquals("b", field.text.toString())
    }

    @Test fun ctrlGoesWithTheLetterHoweverLongItIsHeld() {
        start()
        for ((letter, scan) in listOf("v" to 47, "x" to 45, "a" to 30, "q" to Scan.Q)) {
            field.keys.clear()
            tap("?123")
            tap(key(KeyAct.StickyCtrl))
            down(0, key(letter)); timer.pass(KeyTouches.HOLD_MS); up(0)
            assertEquals(letter, listOf("29+", "$scan+", "$scan-", "29-"), field.keys)
        }
        assertEquals("", field.text.toString())
        down(0, key("v")); timer.pass(KeyTouches.HOLD_MS); up(0)
        assertEquals("the next letter has its sign again", ":", field.text.toString())
    }

    /** Keys without a place: what they do doesn't depend on where a layout puts them. */
    private fun loose(act: KeyAct) = Key(act, "", 0f, 0f, 100f, 100f)
    private val ctrl = loose(KeyAct.StickyCtrl)
    private val alt = loose(KeyAct.StickyAlt)
    private fun code(scan: Int) = loose(KeyAct.Code(scan))
    private fun press(id: Int, k: Key) = touches.down(id, k, k.centerX, timer.now)
    private fun tapLoose(k: Key) { press(0, k); timer.pass(40); up(0); timer.pass(40) }

    @Test fun ctrlAndAltGoWithTheNextKeyOnly() {
        for (kind in listOf(FieldKind.TEXT, FieldKind.PASSWORD, FieldKind.NONE)) {
            start(TextFieldInfo(kind))
            assertEquals("$kind", listOf("29+", "46+", "46-", "29-"), sent { tapLoose(ctrl); tap("c") })
            assertEquals("$kind", listOf("56+", "33+", "33-", "56-"), sent { tapLoose(alt); tap("f") })
            assertEquals("$kind", listOf("56+", "62+", "62-", "56-", "62+", "62-"), sent { tapLoose(alt); tapLoose(code(62)); tapLoose(code(62)) })
            assertEquals("$kind", listOf("29+", "56+", "111+", "111-", "56-", "29-"), sent { tapLoose(ctrl); tapLoose(alt); tapLoose(code(Scan.DELETE)) })
            for ((act, scan) in listOf(KeyAct.Enter to Scan.ENTER, KeyAct.Backspace to Scan.BACKSPACE, KeyAct.Space to Scan.SPACE)) {
                assertEquals("$kind $act", listOf("29+", "$scan+", "$scan-", "29-"), sent { tapLoose(ctrl); tap(key(act)) })
            }
            assertEquals("$kind, a second tap takes it back", emptyList<String>(), sent { tapLoose(ctrl); tapLoose(ctrl) })
            assertFalse(typist.chord)
        }
        assertEquals("", field.text.toString())
        assertEquals("nothing to suggest words for", "", typist.word)
    }

    @Test fun ctrlHeldGoesWithEveryKeyUntilTheFingerLifts() {
        for (kind in listOf(FieldKind.TEXT, FieldKind.NONE)) {
            start(TextFieldInfo(kind))
            assertEquals("$kind", listOf("29+", "46+", "46-", "29-", "29+", "47+", "47-", "29-"), sent { press(5, ctrl); tap("c"); tap("v"); up(5) })
            assertFalse("$kind", typist.ctrl)
        }
    }

    @Test fun theNextKeyDoesntGetTheCtrlOrAltOfTheLast() {
        start(TextFieldInfo())
        assertEquals(listOf("56+", "62+", "56-", "63+", "62-", "63-"), sent { tapLoose(alt); press(0, code(62)); press(1, code(63)); up(0); up(1) })
        typist.show(TypePage.SYMBOLS)
        val left = key(KeyAct.Code(Scan.LEFT)); val up = key(KeyAct.Code(Scan.UP)); val symbols = layout
        assertEquals("a slide to another arrow", listOf("29+", "105+", "29-", "103+", "105-", "103-"), sent {
            tapLoose(ctrl); press(0, left); touches.move(0, up.centerX, up.y + 10f, symbols); up(0)
        })
    }

    @Test fun ctrlAndAltEndWithThePageTheFieldAndTheKeyboard() {
        val ways = listOf<Pair<String, () -> Unit>>(
            "page" to { tap("?123") }, "language" to { tap(key(KeyAct.SwitchLayout)) }, "field" to { start(TextFieldInfo()) },
            "close" to { typist.forget() }, "another mode" to { touches.cancel() },
        )
        for ((name, leave) in ways) {
            start(TextFieldInfo())
            tapLoose(ctrl); tapLoose(alt)
            assertTrue(name, typist.ctrl && typist.alt)
            leave()
            assertFalse(name, typist.chord)
        }
        start(TextFieldInfo())
        tapLoose(ctrl); tap(key(KeyAct.Shift)); touches.cancel()
        mode = KeyboardMode.GAME
        assertEquals("Game doesn't get them", listOf("17+", "17-"), sent { tap("W") })
    }

    @Test fun shiftGoesWithAPcKeyButTheAutomaticCapitalDoesnt() {
        start(TextFieldInfo(FieldKind.TEXT, capSentences = true))
        assertTrue(typist.upper)
        assertEquals(listOf("105+", "105-"), sent { tapLoose(code(Scan.LEFT)) })
        assertEquals("held, it selects", listOf("42+", "105+", "105-", "42-"), sent { down(5, key(KeyAct.Shift)); tapLoose(code(Scan.LEFT)); up(5) })
        start(TextFieldInfo())
        timer.pass(1_000)
        assertEquals(listOf("42+", "15+", "15-", "42-", "15+", "15-"), sent { tap(key(KeyAct.Shift)); tapLoose(code(Scan.TAB)); tapLoose(code(Scan.TAB)) })
    }

    @Test fun thePcKeysAreOneTapAwayInEveryTextFieldAndAlwaysThereWithoutOne() {
        start(TextFieldInfo())
        assertEquals("two taps", listOf("29+", "46+", "46-", "29-"), sent { tap(key(KeyAct.StickyCtrl)); tap("c") })
        for (kind in listOf(FieldKind.TEXT, FieldKind.PASSWORD, FieldKind.URL)) {
            start(TextFieldInfo(kind))
            assertTrue("$kind", layout.keys.none { it.act == KeyAct.StickyCtrl })
            tap(key(KeyAct.PcKeys))
            assertEquals("$kind", listOf("29+", "46+", "46-", "29-", "29+", "47+", "47-", "29-"), sent {
                tap(key(KeyAct.StickyCtrl)); tap("c"); tap(key(KeyAct.StickyCtrl)); tap("v")
            })
            tap(key(KeyAct.StickyCtrl)); tap(key(KeyAct.StickyFn))
            tap(key(KeyAct.PcKeys))
            assertFalse("$kind, put away with what was on", typist.chord || typist.fn || typist.pcKeys)
            tap(key(KeyAct.PcKeys)); start(TextFieldInfo(kind))
            assertFalse("$kind, another field", typist.pcKeys)
        }
        // From the symbols it is lit over the letters too, until it is used.
        start()
        tap("?123"); tap(key(KeyAct.StickyCtrl))
        assertTrue(layout.keys.any { it.act == KeyAct.StickyCtrl })
        tap("c")
        assertTrue(layout.keys.none { it.act == KeyAct.StickyCtrl })
    }

    @Test fun fnGivesTheNextKeyOnlyAndFitsWithCtrlAndAlt() {
        for (kind in listOf(FieldKind.NONE, FieldKind.TEXT, FieldKind.PASSWORD)) {
            start(TextFieldInfo(kind))
            if (kind != FieldKind.NONE) tap(key(KeyAct.PcKeys))
            assertEquals("$kind", listOf("56+", "62+", "62-", "56-"), sent { tap(key(KeyAct.StickyAlt)); tap(key(KeyAct.StickyFn)); tap("F4") })
            assertTrue("$kind", layout.keys.any { it.label == "q" })
            assertEquals("$kind, held it stays", listOf("63+", "63-", "111+", "111-"), sent { down(5, key(KeyAct.StickyFn)); tap("F5"); tap("Del"); up(5) })
            assertFalse(typist.fn)
            assertEquals("$kind", Scan.F + listOf(Scan.LINE_START, Scan.LINE_END, Scan.PAGE_UP, Scan.PAGE_DOWN, Scan.INSERT, Scan.DELETE), run {
                tap(key(KeyAct.StickyFn))
                layout.keys.filter { it.role == KeyRole.KEY }.mapNotNull { (it.act as? KeyAct.Code)?.scan }
            })
            tap("m")
            assertFalse("$kind, a letter it has nothing for", typist.fn)
        }
    }

    @Test fun theArrowsSelectUntilSomethingIsTyped() {
        start(before = "knight")
        val left = KeyAct.Code(Scan.LEFT)
        assertEquals(listOf("42+", "105+", "105-", "42-", "42+", "105+", "105-", "42-"), sent { tap(key(KeyAct.Select)); tap(key(left)); tap(key(left)) })
        assertTrue("what is selected can be copied", layout.keys.any { it.act == KeyAct.Copy })
        tap("a")
        assertEquals(listOf("105+", "105-"), sent { tap(key(left)) })
        assertTrue(layout.keys.any { it.act == KeyAct.PasteNow })
        for (leave in listOf<() -> Unit>({ tap(key(KeyAct.Copy)) }, { tap("?123") }, { start() }, { touches.cancel() })) {
            start(); tap(key(KeyAct.Select)); leave()
            assertFalse(typist.selecting)
        }
    }

    @Test fun holdsSlidesAndRepeatsStayWithSwipingOn() {
        touches.swipeable = true
        start(before = "abcdef")
        field.text.append("abcdef")
        val e = key("e")
        down(0, e); timer.pass(KeyTouches.HOLD_MS)
        assertEquals("a still hold opens the signs", 0, touches.pressOf(0)!!.alternate)
        touches.move(0, e.centerX + 500f, e.centerY, layout)
        assertFalse("and stays a hold", touches.swiping)
        up(0)
        assertEquals("abcdef".length + 1, field.text.length)

        val space = key(KeyAct.Space)
        assertEquals(listOf("cursor1", "cursor1"), sent { down(0, space); for (dx in listOf(40f, 100f)) touches.move(0, space.centerX + dx, space.centerY, layout); up(0) })

        down(0, key(KeyAct.Backspace)); timer.pass(KeyTouches.REPEAT_AFTER_MS + 2 * KeyTouches.REPEAT_EVERY_MS)
        touches.move(0, e.centerX, e.centerY, layout)
        assertFalse(touches.swiping)
        up(0)
        assertEquals("abc", field.text.toString())
    }

    @Test fun aFingerOnBackspaceDuringASwipeTakesOnlyThatSwipe() {
        touches.swipeable = true
        start()
        val g = key("g")
        fun swipe() {
            down(0, g)
            for (dx in 1..9) touches.move(0, g.centerX + dx * 40f, g.centerY, layout)
        }
        swipe(); up(0)
        late[0](listOf("hello"))
        swipe()
        down(1, key(KeyAct.Backspace))
        up(1); up(0)
        late[1](listOf("there"))
        assertEquals("hello", field.text.toString())
        swipe(); up(0)
        late[2](listOf("you"))
        assertEquals("hello you", field.text.toString())
    }

    @Test fun arrowsAndTheCursorOnSpaceWaitForTheWordOfASwipe() {
        start(TextFieldInfo(FieldKind.TEXT, suggest = true), "to you")
        val found = typist.awaitSwiped()
        tap(key(KeyAct.Code(Scan.LEFT)))
        val space = key(KeyAct.Space)
        down(0, space); touches.move(0, space.centerX + 40f, space.centerY, layout); touches.move(0, space.centerX + 75f, space.centerY, layout); up(0)
        assertEquals("before the word", emptyList<String>(), field.keys)
        found(listOf("hello"))
        assertEquals(listOf("105+", "105-", "cursor1"), field.keys)
        assertFalse(touches.isHeld(KeyAct.Code(Scan.LEFT)))
    }

    @Test fun nothingStaysOfASwipeOnceSwipingGoesOff() {
        touches.swipeable = true
        start()
        val g = key("g")
        down(0, g)
        for (dx in 1..9) touches.move(0, g.centerX + dx * 40f, g.centerY, layout)
        assertTrue(touches.swiping)
        touches.swipeable = false
        assertFalse("the field went under the finger", touches.swiping)
        touches.move(0, g.centerX, g.centerY, layout)
        up(0)
        assertEquals("", field.text.toString())

        touches.swipeable = true
        down(0, g)
        for (dx in 1..9) touches.move(0, g.centerX + dx * 40f, g.centerY, layout)
        up(0)
        touches.swipeable = false
        assertTrue((touches.path.x + touches.path.y).all { it == 0f })
    }

    @Test fun copyEndsSelectingAlsoWhenALetterCameInBetween() {
        start(before = "knight")
        tap(key(KeyAct.Select))
        down(1, key(KeyAct.Copy)); down(2, key("a")); up(2); up(1)
        assertFalse(typist.selecting)
    }

    @Test fun ctrlAltAndFnEndAfterSpaceEnterAndBackspaceToo() {
        for (kind in listOf(FieldKind.NONE, FieldKind.TEXT, FieldKind.PASSWORD)) for (act in listOf(KeyAct.Space, KeyAct.Enter, KeyAct.Backspace)) {
            for (on in listOf(KeyAct.StickyCtrl, KeyAct.StickyAlt, KeyAct.StickyFn)) {
                start(TextFieldInfo(kind))
                if (kind != FieldKind.NONE) tap(key(KeyAct.PcKeys))
                tap(key(on)); tap(key(act))
                assertFalse("$kind, $on and $act", typist.chord || typist.fn)
            }
            start(TextFieldInfo(kind))
            if (kind != FieldKind.NONE) tap(key(KeyAct.PcKeys))
            down(5, key(KeyAct.StickyFn)); tap(key(act))
            assertTrue("$kind, held it stays for $act", typist.fn)
            up(5)
            assertFalse(typist.fn)
        }
    }

    @Test fun altSendsTheLatinLetterOfTheKeyInRussian() {
        typist.useLayouts(TypingLayouts(switches = true, russian = true))
        for (kind in listOf(FieldKind.TEXT, FieldKind.NONE)) {
            start(TextFieldInfo(kind))
            assertEquals("$kind", listOf("56+", "46+", "46-", "56-"), sent { tapLoose(alt); tap("c") })
            assertEquals("and Russian again", TypeLayout.RUSSIAN, typist.letterLayout)
        }
    }
}
