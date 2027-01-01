package fi.voima.thor.panel.keyboard

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardViewTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val log = ArrayList<Int>()
    private var later: () -> Unit = {}
    private val sink = object : TypingSink, KeyActions, KeyTimer, PointerSink {
        override fun commit(text: String) = Unit
        override fun deleteBefore(count: Int) = Unit
        override fun backspace(count: Int) = Unit
        override fun enter(action: EnterAction) = Unit
        override fun key(scan: Int, down: Boolean) = Unit
        override fun mode(mode: KeyboardMode) = Unit
        override fun close() = Unit
        override fun button(button: Int, down: Boolean) = Unit
        override fun cursor(step: Int) = Unit
        override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel {
            later = block
            return KeyTimer.Cancel { }
        }
        override fun move(dx: Int, dy: Int) = Unit
        override fun wheel(horizontal: Boolean, steps: Int) { log += steps }
    }

    /** The keyboard makes a view for each opening and keeps the touchpad. */
    private val pad = TouchpadGestures(sink)

    private fun scrollIn(mode: KeyboardMode): Int {
        val typist = Typist(sink)
        val touches = KeyTouches(typist, sink, sink)
        val look = KeyboardLook(app, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.DEFAULT)
        KeyboardView(app, look, typist, { touches }, pad).show(mode, animate = false)
        log.clear()
        pad.down(0, 1150f, 300f, 0, scroll = true)
        pad.move(0, 1150f, 100f)
        pad.up(0, 100)
        return log.single()
    }

    private fun typing(theme: Int = PanelThemeId.STOCK_DARK): Pair<KeyboardView, Typist> {
        var view: KeyboardView? = null
        val typist = Typist(sink) { view?.refresh() }
        val touches = KeyTouches(typist, sink, sink) { view?.refresh() }
        touches.swipeable = true
        typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true), "kni")
        val look = KeyboardLook(app, PanelThemes.resolve(theme), PanelStyle.AYN, PanelFont.DEFAULT)
        val v = KeyboardView(app, look, typist, { touches }, pad).apply {
            show(KeyboardMode.TYPE, animate = false)
            layout(0, 0, 1240, 1080)
        }
        view = v
        return v to typist
    }

    private fun KeyboardView.picture(): Bitmap = Bitmap.createBitmap(1240, 1080, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
    private fun KeyboardView.drawAll() { picture() }
    private val KeyboardView.dirtyLayers get() = (0 until childCount).count { getChildAt(it).isDirty }

    @Test fun aPressDrawsOnlyItsOwnPieceAgain() {
        val (v, typist) = typing()
        v.drawAll()
        val g = v.keys.first { it.label == "g" }
        v.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, g.centerX, g.centerY, 0))
        assertFalse("the keys stay as they are", v.isDirty)
        assertEquals(1, v.dirtyLayers)
        v.drawAll()
        v.refresh()
        assertFalse("nothing changed", v.isDirty)
        assertEquals(0, v.dirtyLayers)
        v.onTouchEvent(MotionEvent.obtain(0, 40, MotionEvent.ACTION_UP, g.centerX, g.centerY, 0))
        assertFalse("a typed letter changes the line over them", v.isDirty)
        assertEquals("knig", typist.line)
        v.drawAll()
        typist.shiftDown(1_000)
        assertTrue("Shift changes every letter", v.isDirty)
    }

    @Test fun aSwipeDrawsOnlyItsPathAndOnlyAsItGetsFarther() {
        val (v, typist) = typing()
        val g = v.keys.first { it.label == "g" }
        fun touch(action: Int, dx: Float) = v.onTouchEvent(MotionEvent.obtain(0, 0, action, g.centerX + dx, g.centerY, 0))
        v.drawAll()
        touch(MotionEvent.ACTION_DOWN, 0f)
        for (dx in 1..9) touch(MotionEvent.ACTION_MOVE, dx * 40f)
        assertFalse("the keys stay as they are", v.isDirty)
        v.drawAll()
        touch(MotionEvent.ACTION_MOVE, 400f)
        assertFalse(v.isDirty)
        assertEquals(1, v.dirtyLayers)
        v.drawAll()
        touch(MotionEvent.ACTION_MOVE, 402f)
        assertEquals("a finger that rests", 0, v.dirtyLayers)
        touch(MotionEvent.ACTION_UP, 402f)
        assertFalse(v.isDirty)
        assertEquals("the path goes", 1, v.dirtyLayers)
        assertEquals("and no letter is typed", "kni", typist.line)
    }

    @Test fun theControllersHighlightDrawsOnlyItsOwnPieceAndFollowsItsKey() {
        val (v, typist) = typing()
        val h = v.keys.first { it.label == "h" }
        v.drawAll()
        v.marks = KeyMarks(v.keys.first { it.label == "g" })
        v.drawAll()
        v.marks = KeyMarks(h)
        assertFalse(v.isDirty)
        assertEquals(1, v.dirtyLayers)
        v.marks = KeyMarks(h, signs = true)
        assertTrue("the signs are on every key", v.isDirty)
        typist.show(TypePage.SYMBOLS)
        assertEquals("a key that isn't there has no highlight, and the mark stays for when it is back", h, v.marks.key)
        v.drawAll()
    }

    @Test fun theHighlightIsInTheRowOfItsKey() {
        val (v, typist) = typing()
        val rowOf = HashMap<Float, Float>()
        for (kind in listOf(FieldKind.EMAIL, FieldKind.URL)) for (page in listOf(TypePage.LETTERS, TypePage.SYMBOLS, TypePage.MORE)) {
            typist.start(TextFieldInfo(kind), "")
            typist.show(page)
            for (k in v.keys) {
                v.marks = KeyMarks(k)
                assertEquals("$kind $page $k", rowOf.getOrPut(k.y) { v.getChildAt(1).translationY }, v.getChildAt(1).translationY)
            }
        }
        assertEquals("each row has a place of its own", rowOf.size, rowOf.values.toSet().size)
    }

    /** What the layers write, the one on top last, each with its colour. */
    private fun KeyboardView.written(): List<Pair<String, Int>> {
        val words = ArrayList<Pair<String, Int>>()
        draw(object : Canvas(Bitmap.createBitmap(1240, 1080, Bitmap.Config.ARGB_8888)) {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) { words += text to paint.color }
        })
        return words
    }

    private fun KeyboardView.touch(k: Key, action: Int) = onTouchEvent(MotionEvent.obtain(0, 0, action, k.centerX, k.centerY, 0))

    @Test fun aKeyThatChangesTheKeysLeavesNoLabelOnTheNewOnes() {
        val (v, typist) = typing()
        fun has(label: String) = v.written().any { it.first == label }
        val symbols = v.keys.first { it.label == "?123" }
        v.touch(symbols, MotionEvent.ACTION_DOWN)
        assertEquals(TypePage.SYMBOLS, typist.page)
        assertFalse("?123 on abc", has("?123"))
        v.touch(symbols, MotionEvent.ACTION_UP)

        val apostrophe = v.keys.first { it.label == "'" }
        v.touch(apostrophe, MotionEvent.ACTION_DOWN)
        v.touch(apostrophe, MotionEvent.ACTION_UP)
        assertEquals(TypePage.LETTERS, typist.page)
        assertFalse("the sign on a letter", has("'"))

        typist.start(TextFieldInfo(), "")
        typist.stickyDown(Scan.FN)
        typist.stickyUp(Scan.FN)
        v.touch(v.keys.first { it.label == "F5" }, MotionEvent.ACTION_DOWN)
        assertFalse("F5 on t", has("F5"))
    }

    @Test fun aHighlightedDigitOrWordHasTheColourForItsPatch() {
        val (v, typist) = typing()
        fun top(label: String) = v.written().last { it.first == label }.second
        typist.suggest("kni", listOf("knit", "knife", "knight"))
        v.marks = KeyMarks(v.keys.first { it.act == KeyAct.Suggestion(1) })
        assertEquals(v.look.onLitBackground, top("knife"))
        assertEquals("the others stay quiet", v.look.quiet, top("knight"))
        typist.start(TextFieldInfo(FieldKind.URL), "")
        v.marks = KeyMarks(v.keys.first { it.label == "5" })
        assertEquals(v.look.onLitBackground, top("5"))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theCapitalOverAFingerStaysOneAsItGoes() {
        val (v, typist) = typing()
        typist.start(TextFieldInfo(FieldKind.TEXT, capSentences = true), "")
        val g = v.keys.first { it.label == "g" }
        v.touch(g, MotionEvent.ACTION_DOWN)
        v.touch(g, MotionEvent.ACTION_UP)
        assertEquals("G", typist.line)
        assertEquals("in the line and over the finger", 2, v.written().count { it.first == "G" })
        v.touch(g, MotionEvent.ACTION_DOWN)
        assertEquals("the next one is small", 1, v.written().count { it.first == "G" })
    }

    /** Near the edge the row of tones is moved left, so another one than the first is over the finger. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aHeldEmojiKeepsItsFirstToneWhileTheFingerTrembles() {
        val (v, typist) = typing()
        val used = ArrayList<String>()
        typist.onEmojiUsed = { used += it }
        typist.show(TypePage.EMOJI)
        v.showEmojiGroup(EmojiGroup.PEOPLE)
        val grid = KeyboardLayouts.emojiGrid(low = false)
        fun touch(action: Int, dx: Float = 0f) = v.onTouchEvent(MotionEvent.obtain(0, 0, action, grid[2] - 60f + dx, grid[1] + 50f, 0))
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        touch(MotionEvent.ACTION_DOWN)
        later()
        touch(MotionEvent.ACTION_MOVE, 3f)
        touch(MotionEvent.ACTION_UP, 3f)
        assertEquals("a hold gives the same as a tap", used[0], used[1])
    }

    @Test fun nothingStaysDownWhenTheSecondTouchpadComes() {
        val typist = Typist(sink)
        val touches = KeyTouches(typist, sink, sink)
        val look = KeyboardLook(app, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.DEFAULT)
        val v = KeyboardView(app, look, typist, { touches }, pad).apply {
            show(KeyboardMode.TOUCHPAD, animate = false)
            layout(0, 0, 1240, 1080)
        }
        v.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 300f, 900f, 0))
        assertTrue(touches.isHeld(KeyAct.Mouse(0)))
        v.twoPads = true
        assertFalse(touches.isHeld(KeyAct.Mouse(0)))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theSignsOfAHoldCastAShadowInALightTheme() {
        val (v, _) = typing(PanelThemeId.STOCK_LIGHT)
        val g = v.keys.first { it.label == "g" }
        fun under(b: Bitmap) = Color.luminance(b.getPixel(KeyTouches.alternatesLeft(g).toInt() + 60, g.y.toInt() - 6))
        val before = under(v.picture())
        v.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, g.centerX, g.centerY, 0))
        later()
        val now = under(v.picture())
        assertTrue("$before, with the signs $now", now < before - 0.05f)
    }

    /** Setup makes it away from the main thread. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thePictureOfTheKeyboardIsTheSameFromAnotherThread() {
        val look = KeyboardLook(app, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.DEFAULT)
        val other = Executors.newSingleThreadExecutor()
        val there = other.submit<Bitmap> { keyboardPicture(app, look, 577) }.get()
        other.shutdown()
        assertTrue(there.sameAs(keyboardPicture(app, look, 577)))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thePictureOfTheKeyboardHasTheChosenLettersAndPlace() {
        val look = KeyboardLook(app, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.DEFAULT)
        val plain = keyboardPicture(app, look, 577)
        val placed = keyboardPicture(app, look, 577, place = KeyPlace.FULL)
        assertFalse("the letters", plain.sameAs(keyboardPicture(app, look, 577, TypeLayout.AZERTY)))
        assertFalse("the place", plain.sameAs(placed))
    }

    @Test fun theTouchpadScrollsTheSameWayAfterAGame() {
        val fresh = scrollIn(KeyboardMode.TOUCHPAD)
        assertEquals(-fresh, scrollIn(KeyboardMode.GAME))
        assertEquals(fresh, scrollIn(KeyboardMode.TOUCHPAD))
    }
}
