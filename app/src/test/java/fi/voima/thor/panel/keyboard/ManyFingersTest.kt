package fi.voima.thor.panel.keyboard

import android.content.Context
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Up to three fingers at random on the real view, the same ones on every run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class ManyFingersTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val look = KeyboardLook(app, PanelThemes.resolve(PanelThemeId.DARK), PanelStyle.VOIMA, PanelFont.STYLE)

    private inner class Hands(kind: FieldKind, seed: Int) : TypingSink, KeyActions, KeyTimer, PointerSink {
        val random = Random(seed)
        val text = StringBuilder()
        val down = HashMap<Int, Int>()
        val due = ArrayList<Pair<Long, () -> Unit>>()
        private var now = 0L
        private val fingers = LinkedHashMap<Int, Pair<Float, Float>>()

        override fun commit(text: String) { this.text.append(text) }
        override fun deleteBefore(count: Int) = text.setLength(maxOf(0, text.length - count))
        override fun backspace(count: Int) = text.setLength(maxOf(0, text.length - 1))
        override fun enter(action: EnterAction) = Unit
        override fun key(scan: Int, down: Boolean) {
            val times = (this.down[scan] ?: 0) + if (down) 1 else -1
            assertEquals("key $scan goes down and up in turn", if (down) 1 else 0, times)
            this.down[scan] = times
        }
        override fun mode(mode: KeyboardMode) = Unit
        override fun close() = Unit
        override fun button(button: Int, down: Boolean) = Unit
        override fun cursor(step: Int) = Unit
        override fun move(dx: Int, dy: Int) = Unit
        override fun wheel(horizontal: Boolean, steps: Int) = Unit
        override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel {
            val entry = now + ms to block
            due += entry
            return KeyTimer.Cancel { due.remove(entry) }
        }

        val typist: Typist = Typist(this) { view.refresh() }
        private val touches: KeyTouches = KeyTouches(typist, this, this) { view.refresh() }
        val view: KeyboardView = KeyboardView(app, look, typist, { touches }, TouchpadGestures(this))

        init {
            view.show(KeyboardMode.TYPE, animate = false)
            view.layout(0, 0, 1240, 1080)
            typist.start(TextFieldInfo(kind), "")
        }

        fun pass(ms: Long) {
            val until = now + ms
            while (true) {
                val next = due.filter { it.first <= until }.minByOrNull { it.first } ?: break
                due.remove(next)
                now = next.first
                next.second()
            }
            now = until
        }

        private fun send(action: Int, finger: Int) {
            val ids = fingers.keys.map { MotionEvent.PointerProperties().apply { id = it } }.toTypedArray()
            val at = fingers.values.map { (atX, atY) -> MotionEvent.PointerCoords().apply { x = atX; y = atY } }.toTypedArray()
            val index = fingers.keys.indexOf(finger) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            val event = MotionEvent.obtain(0, now, action or index, fingers.size, ids, at, 0, 0, 1f, 1f, 0, 0, 0, 0)
            view.onTouchEvent(event)
            event.recycle()
        }

        fun wantsToLand() = fingers.size < 3 && (fingers.isEmpty() || random.nextInt(3) > 0)
        fun land(x: Float, y: Float) {
            val finger = (0..2).first { it !in fingers }
            fingers[finger] = x to y
            send(if (fingers.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, finger)
        }
        fun slideOne() {
            fingers[fingers.keys.random(random)] = random.nextInt(0, 1240).toFloat() to random.nextInt(150, 990).toFloat()
            send(MotionEvent.ACTION_MOVE, fingers.keys.first())
        }
        fun liftOne() {
            val finger = fingers.keys.random(random)
            send(if (fingers.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, finger)
            fingers -= finger
        }
        fun liftAll() { while (fingers.isNotEmpty()) liftOne() }
    }

    @Test fun fastTypingKeepsEveryLetterInTheOrderTheFingersLanded() {
        for (kind in listOf(FieldKind.TEXT, FieldKind.PASSWORD)) for (seed in 0..30) {
            val hands = Hands(kind, seed)
            val expected = StringBuilder()
            repeat(200) {
                if (hands.wantsToLand()) {
                    val key = hands.view.keys.filter { it.isLetter }.random(hands.random)
                    expected.append(key.label)
                    hands.land(key.centerX + hands.random.nextInt(-20, 20), key.centerY + hands.random.nextInt(-20, 20))
                } else {
                    hands.liftOne()
                }
                hands.pass(hands.random.nextLong(5, 60))
            }
            hands.liftAll()
            assertEquals("$kind $seed", expected.toString(), hands.text.toString())
        }
    }

    @Test fun nothingStaysDownOnceEveryFingerIsOffOrTheKeyboardCloses() {
        for (kind in listOf(FieldKind.TEXT, FieldKind.PASSWORD, FieldKind.NONE, FieldKind.URL)) for (seed in 0..60) for (closes in listOf(false, true)) {
            val hands = Hands(kind, seed)
            repeat(250) {
                when {
                    hands.wantsToLand() -> hands.view.keys.random(hands.random).let { hands.land(it.centerX, it.centerY) }
                    hands.random.nextInt(3) == 0 -> hands.slideOne()
                    else -> hands.liftOne()
                }
                hands.pass(if (hands.random.nextInt(8) == 0) 500 else hands.random.nextLong(5, 80))
            }
            if (closes) hands.view.release() else hands.liftAll()
            hands.pass(1_000)
            val run = "$kind $seed closes=$closes"
            assertEquals("$run, still down", emptyMap<Int, Int>(), hands.down.filterValues { it != 0 })
            assertEquals("$run, timers", 0, hands.due.size)
            if (closes) assertFalse("$run, still on", hands.typist.chord || hands.typist.fn || hands.typist.selecting)
        }
    }
}
