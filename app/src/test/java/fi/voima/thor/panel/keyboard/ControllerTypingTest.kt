package fi.voima.thor.panel.keyboard

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import fi.voima.thor.core.settings.ButtonLook
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.ui.components.FaceButtons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the controller types, and above all what it leaves to the game. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ControllerTypingTest {
    private val text = StringBuilder()
    private val enters = mutableListOf<EnterAction>()
    private val sink = object : TypingSink {
        override fun commit(text: String) { this@ControllerTypingTest.text.append(text) }
        override fun deleteBefore(count: Int) { text.setLength(text.length - count) }
        override fun backspace(count: Int) { if (text.isNotEmpty()) text.setLength(text.length - 1) }
        override fun enter(action: EnterAction) { enters += action }
        override fun key(scan: Int, down: Boolean) = Unit
    }
    private val actions = object : KeyActions {
        override fun mode(mode: KeyboardMode) = Unit
        override fun close() = Unit
        override fun key(scan: Int, down: Boolean) = Unit
        override fun button(button: Int, down: Boolean) = Unit
        override fun cursor(step: Int) = Unit
        override fun swiped(path: SwipePath) { found = typist.awaitSwiped() }
    }

    /** Takes the words of the last swipe. */
    private var found: (List<String>) -> Unit = {}

    private var now = 1_000L
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    private val timer = object : KeyTimer {
        override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel {
            val e = now + ms to block
            due += e
            return KeyTimer.Cancel { due -= e }
        }
    }

    private fun pass(ms: Long) {
        val end = now + ms
        while (true) {
            val e = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
            due -= e
            now = e.first
            e.second()
        }
        now = end
    }

    private var types = true
    private var face = FaceButtons()
    private var mark: PadMark? = null
    private val typist = Typist(sink).apply { start(TextFieldInfo(FieldKind.TEXT), "x") }
    private val touches = KeyTouches(typist, actions, timer)
    private val layout get() = KeyboardLayouts.of(KeyboardMode.TYPE, typist.page, typist.field.kind, typist.field.suggest, keyLayout = typist.letterLayout, language = typist.languageLabel)
    private var keys: List<Key>? = null
    private fun fresh() = ControllerTyping(typist, touches, timer, { face }, { keys ?: layout.keys }, { types }, { mark = it })
    private var pad = fresh()

    private val a = KeyEvent.KEYCODE_BUTTON_A
    private val b = KeyEvent.KEYCODE_BUTTON_B
    private val y = KeyEvent.KEYCODE_BUTTON_Y
    private val l1 = KeyEvent.KEYCODE_BUTTON_L1
    private val l2 = KeyEvent.KEYCODE_BUTTON_L2
    private val start = KeyEvent.KEYCODE_BUTTON_START
    private val left = KeyEvent.KEYCODE_DPAD_LEFT
    private val right = KeyEvent.KEYCODE_DPAD_RIGHT
    private val up = KeyEvent.KEYCODE_DPAD_UP
    private val down = KeyEvent.KEYCODE_DPAD_DOWN

    private fun press(code: Int, repeat: Boolean = false, device: Int = 1) = pad.key(device, code, down = true, repeat = repeat, canceled = false, now = now)
    private fun release(code: Int, canceled: Boolean = false, device: Int = 1) = pad.key(device, code, down = false, repeat = false, canceled = canceled, now = now)
    private fun tap(vararg codes: Int) = codes.forEach { press(it); pass(40); release(it); pass(40) }
    private fun stick(x: Float, y: Float = 0f, hatX: Float = 0f, l2: Float = 0f, device: Int = 1) = pad.axes(device, x, y, hatX, 0f, l2, now)
    private val on: String? get() = mark?.key?.label

    /** Shows the highlight and brings it to the letter [to] of the middle or the upper row. */
    private fun standOn(to: String) {
        tap(right)
        if (layout.keys.first { it.label == to }.y < mark!!.key!!.y) tap(up)
        repeat(12) { if (on != to) tap(if (mark!!.key!!.centerX < layout.keys.first { it.label == to }.centerX) right else left) }
        assertEquals(to, on)
    }

    @Test fun theFirstPushOnlyShowsWhereItTypes() {
        assertNull(mark)
        tap(a)
        assertNotNull(on)
        assertEquals("", text.toString())
        val first = on!!
        tap(a)
        assertEquals(first, text.toString())
    }

    @Test fun theDpadMovesOverTheLettersAndStopsAtTheEdge() {
        standOn("g")
        tap(right)
        assertEquals("h", on)
        tap(left, left)
        assertEquals("f", on)
        press(left)
        repeat(20) { press(left, repeat = true) }
        release(left)
        assertEquals("a", on)
    }

    @Test fun overSpaceAndBackItEndsAtTheSameLetter() {
        standOn("g")
        tap(down)
        val below = on
        tap(down)
        assertEquals(KeyAct.Space, mark!!.key!!.act)
        tap(up)
        assertEquals(below, on)
        tap(up)
        assertEquals("g", on)
    }

    @Test fun theButtonsDeleteSpaceShiftAndConfirm() {
        standOn("g")
        tap(a, y, a, b)
        assertEquals("g ", text.toString())
        press(l1)
        tap(a)
        release(l1)
        tap(a)
        assertEquals("g Gg", text.toString())
        press(b)
        repeat(3) { press(b, repeat = true) }
        release(b)
        assertEquals("", text.toString())
        tap(l2)
        assertEquals(TypePage.SYMBOLS, typist.page)
        pad.follow()
        assertTrue(mark!!.key!! in layout.keys)
        tap(l2)
        assertEquals(TypePage.LETTERS, typist.page)
    }

    @Test fun startConfirmsOnlyAsItGoesUp() {
        press(start)
        assertTrue(enters.isEmpty())
        release(start)
        assertEquals(1, enters.size)
        press(start)
        assertFalse("Select is the app's", press(KeyEvent.KEYCODE_BUTTON_SELECT))
        release(start)
        assertEquals("with another button it is no confirm", 1, enters.size)
        press(start)
        release(start, canceled = true)
        assertEquals(1, enters.size)
    }

    @Test fun heldAOffersTheSignsOfTheLetter() {
        standOn("e")
        val signs = mark!!.key!!.alternates
        press(a)
        pass(KeyTouches.HOLD_MS + 10)
        tap(right)
        assertEquals("the highlight stays", "e", on)
        release(a)
        assertEquals(signs[1], text.toString())
    }

    @Test fun movingOnWithADownTypesTheLetterFirst() {
        standOn("g")
        press(a)
        press(right)
        assertEquals("g", text.toString())
        assertEquals("h", on)
        release(right)
        release(a)
        assertEquals("once", "g", text.toString())
    }

    @Test fun aTouchHidesItAndItComesBackAtTheSamePlace() {
        standOn("d")
        mark!!.onTouch()
        assertNull(mark)
        tap(right)
        assertEquals("d", on)
    }

    /** A finger draws over the letters, and is still down after it. */
    private fun swipe() {
        touches.swipeable = true
        val g = layout.keys.first { it.label == "g" }
        touches.down(0, g, g.centerX, now)
        for (i in 1..9) touches.move(0, g.centerX + i * 40f, g.centerY, layout)
    }

    @Test fun theButtonsWaitForASwipedWordInOrder() {
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        swipe()
        touches.up(0, now)
        standOn("g")
        tap(a, a, b, y)
        press(l1)
        tap(a)
        release(l1)
        tap(a, start)
        assertEquals("", text.toString())
        assertTrue(enters.isEmpty())
        found(listOf("hello"))
        assertEquals("hello g Gg", text.toString())
        assertEquals(1, enters.size)
    }

    @Test fun aButtonDuringASwipeEndsItAndDeleteTakesOnlyThatWord() {
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        standOn("g")
        tap(a)
        swipe()
        assertTrue(touches.swiping)
        tap(b)
        assertFalse(touches.swiping)
        touches.up(0, now)
        found(listOf("hello"))
        assertEquals("g", text.toString())
    }

    @Test fun aFingerDrawsNoWordWhileAButtonTypes() {
        standOn("g")
        for (button in listOf(a, l1)) {
            press(button)
            swipe()
            assertFalse(touches.swiping)
            touches.cancelPointer(0)
            release(button)
        }
    }

    @Test fun theButtonsDoWhatTheySendWhateverIsPrintedOnThem() {
        standOn("g")
        for (style in listOf(ControllerStyle.ODIN, ControllerStyle.XBOX)) for (look in ButtonLook.entries) {
            face = FaceButtons(look, style)
            val case = "$look print, $style"
            tap(a, a)
            assertEquals(case, "gg", text.toString())
            tap(b)
            assertEquals(case, "g", text.toString())
            tap(b)
            assertEquals(case, "", text.toString())
            tap(right)
            tap(left)
            assertEquals(case, face.name(FaceButtons.B), mark!!.buttons[KeyAct.Backspace])
            assertEquals(case, face.name(FaceButtons.Y), mark!!.buttons[KeyAct.Space])
        }
    }

    @Test fun theHintsShowThePrintOfTheButtonThatDoesIt() {
        standOn("g")
        face = FaceButtons(ButtonLook.NINTENDO, ControllerStyle.XBOX)
        tap(right)
        assertEquals("A", mark!!.buttons[KeyAct.Backspace])
        assertEquals("X", mark!!.buttons[KeyAct.Space])
        face = FaceButtons(ButtonLook.PLAYSTATION, ControllerStyle.XBOX)
        tap(right)
        assertEquals("○", mark!!.buttons[KeyAct.Backspace])
        assertEquals("△", mark!!.buttons[KeyAct.Space])
    }

    @Test fun whatDoesNotTypeGoesToTheApp() {
        listOf(KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BACK).forEach {
            assertFalse(press(it))
            assertFalse(release(it))
        }
        types = false
        assertFalse(press(a))
        assertFalse(release(a))
        assertFalse(stick(1f))
        assertNull(mark)
    }

    @Test fun aPressTheAppHadStaysTheAppsAndOursStaysOurs() {
        types = false
        assertFalse(press(b))
        types = true
        assertFalse("its repeat", press(b, repeat = true))
        assertFalse("its release", release(b))

        standOn("g")
        assertTrue(press(a))
        types = false
        pad.rest()
        assertTrue(pad.holding)
        assertTrue("its repeat", press(a, repeat = true))
        assertTrue("its release", release(a))
        assertEquals("", text.toString())
        assertFalse(pad.holding)
        assertFalse("the next press", press(a))
    }

    @Test fun aReleaseThatNeverComesBlocksNothing() {
        standOn("g")
        press(a)
        types = false
        pad.rest()
        assertTrue(pad.holds(listOf(FaceButtons.A)))
        pass(ControllerTyping.HELD_MS)
        assertFalse("a shortcut works again", pad.holds(listOf(FaceButtons.A)))
        assertFalse("the next press is the app's", press(a))
        assertFalse(release(a))
    }

    @Test fun theStickMovesAndRepeatsUntilTheEdgeAndThenNothingRuns() {
        standOn("g")
        assertFalse("at rest it goes on to the app", stick(0f))
        assertTrue(stick(0.9f))
        assertEquals("h", on)
        pass(ControllerTyping.REPEAT_AFTER_MS)
        assertEquals("j", on)
        pass(5_000)
        assertTrue("nothing is left to run", due.isEmpty())
        assertFalse("let go: the app hears it", stick(0.05f))
        assertTrue(stick(-0.9f))
        assertFalse(stick(0f))
        assertTrue(due.isEmpty())
    }

    @Test fun aStickThatWasPushedBeforeIsTheAppsUntilItWasAtRest() {
        assertFalse(stick(1f))
        assertFalse(stick(0.98f))
        assertNull(mark)
        assertFalse(stick(0f))
        assertTrue(stick(0.9f))
        assertNotNull(mark)
    }

    @Test fun typingThatEndsStopsTheStick() {
        standOn("a")
        stick(0f)
        stick(0.9f)
        types = false
        val at = on
        pass(2_000)
        assertEquals(at, on)
        assertTrue(due.isEmpty())
    }

    @Test fun aStickHeldAsTypingEndsIsNoPushInTheGame() {
        standOn("a")
        assertTrue(stick(0.4f))
        assertTrue(stick(0.9f))
        types = false
        pad.rest()
        assertTrue("still the same push", stick(0.8f))
        assertTrue(pad.holding)
        assertFalse("let go", stick(0.1f))
        assertFalse(pad.holding)
        assertFalse("the next push is the game's", stick(0.9f))

        types = true
        stick(0f)
        assertTrue(stick(0.9f))
        types = false
        pad.rest()
        pass(ControllerTyping.HELD_MS)
        assertFalse("a stick that never comes to rest isn't kept from the game", stick(0.9f))
    }

    @Test fun aDpadOrL2ThatComesTwiceCountsOnce() {
        standOn("g")
        press(right)
        stick(0f, hatX = 1f)
        assertEquals("h", on)
        release(right)
        stick(0f)
        press(l2)
        stick(0f, l2 = 1f)
        assertEquals(TypePage.SYMBOLS, typist.page)
        release(l2)
        assertFalse(stick(0f))
        stick(0f, l2 = 1f)
        press(l2)
        assertEquals(TypePage.LETTERS, typist.page)
    }

    /** The axis first: the push moves once, and then only the key's repeats do. */
    @Test fun aDpadHeldAsKeyAndAxisRepeatsOnce() {
        keys = List(200) { Key(KeyAct.Text("k$it"), "k$it", it * 10f, 500f, 10f, 100f) }
        fun steps(both: Boolean): Int {
            pad = fresh()
            tap(right)
            val from = mark!!.key!!.x
            if (both) stick(0f, hatX = 1f)
            press(right)
            pass(400)
            repeat(12) { press(right, repeat = true); pass(50) }
            release(right)
            stick(0f)
            return ((mark!!.key!!.x - from) / 10f).toInt()
        }
        assertEquals(13, steps(both = false))
        assertEquals(13, steps(both = true))
    }

    @Test fun l2HeldFromBeforeIsTheAppsUntilItIsLetGo() {
        assertFalse(stick(0f, l2 = 1f))
        assertFalse(stick(0f, l2 = 0.7f))
        assertEquals(TypePage.LETTERS, typist.page)
        assertFalse(stick(0f))
        assertTrue(stick(0f, l2 = 1f))
        assertEquals(TypePage.SYMBOLS, typist.page)
    }

    @Test fun theAxisOfAnL2ThatIsUsedAsAKeyIsUsedToo() {
        assertTrue(press(l2))
        assertFalse("another controller's isn't", stick(0f, l2 = 1f, device = 2))
        assertTrue("already pulled in its first event", stick(0f, l2 = 1f))
        assertEquals(TypePage.SYMBOLS, typist.page)
        assertTrue(release(l2))
        assertTrue(stick(0f, l2 = 0.4f))
        assertFalse(stick(0f))
        assertEquals(TypePage.SYMBOLS, typist.page)
    }

    @Test fun aStickAtRestOnAnotherControllerChangesNothing() {
        keys = List(200) { Key(KeyAct.Text("k$it"), "k$it", it * 10f, 500f, 10f, 100f) }
        tap(right)
        val from = mark!!.key!!.x
        stick(0f)
        repeat(20) {
            assertTrue(stick(0.9f))
            assertFalse(stick(0f, device = 2))
            pass(10)
        }
        assertEquals("one step in 200 ms", 10f, mark!!.key!!.x - from)
        types = false
        pad.rest()
        assertFalse(stick(0f, device = 2))
        assertTrue("the pushed one is still kept from the app", stick(0.9f))
    }

    /** Along each row to both ends, from the top row to the bottom one, on every page. */
    @Test fun everyKeyCanBeReachedAndASidewaysStepStaysInItsRow() {
        val bad = mutableListOf<String>()
        for (low in listOf(false, true)) for (page in TypePage.entries) for (kind in FieldKind.entries - FieldKind.NONE)
            for (letters in listOf(TypeLayout.QWERTY, TypeLayout.AZERTY, TypeLayout.RUSSIAN)) for (extras in listOf(Extras(), Extras(pc = true, fn = true)))
                for (paste in listOf(false, true)) {
                    val name = "low=$low $page $kind $letters fn=${extras.fn} paste=$paste"
                    val language = if (letters == TypeLayout.RUSSIAN) "RU" else null
                    val words = kind == FieldKind.TEXT
                    keys = if (low) KeyboardLayouts.low(page, kind, words, paste, letters, language, extras).keys
                    else KeyboardLayouts.type(page, kind, words, paste, letters, language, extras = extras).keys
                    pad = fresh()
                    tap(left)
                    val seen = HashSet<Key>()
                    fun go(way: Int) {
                        val y = mark!!.key!!.centerY
                        tap(way)
                        seen += mark!!.key!!
                        if ((way == left || way == right) && mark!!.key!!.centerY != y) bad += "$name leaves its row"
                    }
                    repeat(9) { go(up) }
                    repeat(9) {
                        repeat(14) { go(left) }
                        repeat(14) { go(right) }
                        go(down)
                    }
                    val missed = keys!!.filter { it !in seen && it.act !is KeyAct.Suggestion }
                    if (missed.isNotEmpty()) bad += "$name misses ${missed.map { it.act }}"
                }
        assertEquals("", bad.distinct().take(20).joinToString("\n"))
    }

    @Test fun backspaceUnderAStopsWithWhateverEndsIt() {
        for (end in listOf("release", "touch", "rest", "move")) {
            due.clear()
            types = true
            pad = fresh()
            text.append("x".repeat(500))
            tap(right)
            repeat(14) { tap(right) }
            assertEquals(KeyAct.Backspace, mark!!.key!!.act)
            val before = text.length
            press(a)
            pass(1_000)
            assertTrue("$end repeats", text.length < before - 5)
            when (end) {
                "release" -> release(a)
                "touch" -> {
                    mark!!.onTouch()
                    touches.down(0, layout.keys.first { it.act == KeyAct.Shift }, 0f, now)
                    touches.up(0, now)
                    release(a)
                }
                "rest" -> {
                    types = false
                    pad.rest()
                }
                else -> press(left)
            }
            val at = text.length
            pass(2_000)
            assertEquals(end, at, text.length)
        }
    }

    @Test fun onlyAShortcutOfTypingButtonsIsNone() {
        assertTrue(ControllerTyping.types(listOf(310, FaceButtons.A)))
        assertFalse(ControllerTyping.types(listOf(310, 311)))
        assertFalse(ControllerTyping.types(listOf(FaceButtons.X)))
        assertFalse(ControllerTyping.types(emptyList()))
    }

    @Test fun theArrowsOfAKeyboardAreNoController() {
        fun arrow(source: Int) = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, right, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source)
        assertFalse(ControllerTyping.isController(arrow(InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD)))
        assertTrue(ControllerTyping.isController(arrow(InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_GAMEPAD)))
    }
}
