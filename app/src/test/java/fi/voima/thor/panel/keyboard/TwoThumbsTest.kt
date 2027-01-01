package fi.voima.thor.panel.keyboard

import android.app.Application
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.root.KeyboardRecord
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real view, touchpad, buttons and pointer together, with touches as Android sends them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TwoThumbsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private inner class Page(touch: Boolean, two: Boolean) {
        val log = ArrayList<String>()
        val mouse = HashSet<Int>()
        var fingerDown = false

        /** How far the arrow went, every button that went down, and the steps of the wheel. */
        var gone = 0 to 0
        val clicks = ArrayList<Int>()
        var wheel = 0
        private val later = LinkedHashMap<Any, () -> Unit>()
        private val timer = object : KeyTimer {
            override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel {
                val id = Any()
                later[id] = block
                return KeyTimer.Cancel { later.remove(id) }
            }
        }
        val pointer = if (!touch) null else TouchPointer({ TouchPointer.Screen(1920, 1080, Surface.ROTATION_0) }, timer, { type, a, b ->
            fingerDown = type == KeyboardRecord.TOUCH
            log += if (fingerDown) "$a,$b" else "up"
        }, { _, _ -> })
        private val typing = object : TypingSink {
            override fun commit(text: String) = Unit
            override fun deleteBefore(count: Int) = Unit
            override fun backspace(count: Int) = Unit
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        }
        private val actions = object : KeyActions {
            override fun mode(mode: KeyboardMode) = Unit
            override fun close() = Unit
            override fun key(scan: Int, down: Boolean) = Unit
            override fun cursor(step: Int) = Unit
            override fun button(button: Int, down: Boolean) {
                if (down) clicks += button
                if (pointer != null) pointer.button(button, down)
                else assertEquals("every down has its up", true, if (down) mouse.add(button) else mouse.remove(button))
            }
        }
        private val typist = Typist(typing)
        private val touches = KeyTouches(typist, actions, timer)
        private val pad = TouchpadGestures(object : PointerSink {
            override fun move(dx: Int, dy: Int) {
                gone = gone.first + dx to gone.second + dy
                pointer?.move(dx.toFloat(), dy.toFloat())
            }
            override fun button(button: Int, down: Boolean) = touches.padButton(button, down)
            override fun wheel(horizontal: Boolean, steps: Int) {
                wheel += steps
                touches.padWheel()
            }
            override fun swipe(dx: Float, dy: Float) { pointer?.swipe(dx, dy, apart = two) }
            override fun swipeEnd() { pointer?.swipeEnd() }
        }).apply { touchMode = touch }
        val view = KeyboardView(app, KeyboardLook(app, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.DEFAULT), typist, { touches }, pad).apply {
            show(KeyboardMode.TOUCHPAD, animate = false)
            layout(0, 0, 1240, 1080)
            twoPads = two
        }
        val at = LinkedHashMap<Int, Pair<Float, Float>>()
        var now = 0L

        fun timePasses() { while (later.isNotEmpty()) later.keys.first().let { later.remove(it)!!() } }

        private fun send(action: Int, id: Int, flags: Int = 0) {
            val ids = at.keys.toList()
            val index = ids.indexOf(id)
            val masked = when {
                action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_CANCEL || ids.size == 1 -> action
                action == MotionEvent.ACTION_DOWN -> MotionEvent.ACTION_POINTER_DOWN or (index shl 8)
                else -> MotionEvent.ACTION_POINTER_UP or (index shl 8)
            }
            val props = ids.map { PointerProperties().apply { this.id = it } }.toTypedArray()
            val coords = ids.map { PointerCoords().apply { x = at.getValue(it).first; y = at.getValue(it).second } }.toTypedArray()
            view.onTouchEvent(MotionEvent.obtain(0, now, masked, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, flags))
        }

        fun down(id: Int, x: Float, y: Float) { at[id] = x to y; send(MotionEvent.ACTION_DOWN, id) }
        fun move(id: Int, x: Float, y: Float) { at[id] = x to y; send(MotionEvent.ACTION_MOVE, id) }
        fun up(id: Int) { send(MotionEvent.ACTION_UP, id); at.remove(id) }

        /** Android takes this one finger away and leaves the others. */
        fun takenAway(id: Int) { send(MotionEvent.ACTION_UP, id, MotionEvent.FLAG_CANCELED); at.remove(id) }

        /** Moves these fingers by so much, all in one event. */
        fun slide(dx: Float, dy: Float, vararg ids: Int) {
            now += 10
            for (id in ids) at[id] = at.getValue(id).let { it.first + dx to it.second + dy }
            send(MotionEvent.ACTION_MOVE, ids[0])
        }

        /** A mouse button or touch mode's finger is down. */
        val holds get() = if (pointer != null) fingerDown else mouse.isNotEmpty()

        /** A tap, and the finger comes back at once and stays: that holds the button. */
        fun tapAndHold(id: Int, x: Float, y: Float) {
            now += 1_000; down(id, x, y)
            now += 50; up(id)
            now += 100; down(id, x, y)
            timePasses()
        }

        fun cancel() { send(MotionEvent.ACTION_CANCEL, at.keys.first()); at.clear() }
    }

    @Test fun nothingStaysPressedInAnyOrder() {
        for (touch in listOf(true, false)) for (two in listOf(true, false)) for (seed in 0 until 1_500) {
            val r = Random(seed)
            val p = Page(touch, two)
            repeat(60) {
                p.now += r.nextLong(5, 200)
                val id = r.nextInt(4)
                val x = r.nextInt(30, 1210).toFloat()
                // The bar has the arrow and the modes, so the fingers land above it and may slide over it.
                when (r.nextInt(12)) {
                    0, 1, 2, 3 -> if (id in p.at) p.up(id) else p.down(id, x, r.nextInt(30, 950).toFloat())
                    4 -> if (p.at.isNotEmpty() && r.nextInt(4) == 0) p.cancel()
                    5, 6 -> p.timePasses()
                    else -> if (id in p.at) p.move(id, x, r.nextInt(0, 1080).toFloat())
                }
            }
            p.at.keys.toList().forEach { p.now += 10; p.up(it) }
            p.timePasses()
            val case = "touch $touch, two $two, seed $seed"
            assertEquals(case, false, p.fingerDown)
            assertEquals(case, emptySet<Int>(), p.mouse)
        }
    }

    private val modes = listOf(false, true)
    private val sides = listOf(300f to 900f, 900f to 300f)

    /** Where touch mode's finger lands when the arrow went so far from the middle. */
    private fun touchX(gone: Int) = ((0.5f + gone * TouchPointer.SPEED / 1920) * KeyboardRecord.TOUCH_MAX).roundToInt()

    @Test fun bothTouchpadsMoveTheArrowAloneAndTogether() {
        for (touch in modes) for ((one, other) in sides) {
            val p = Page(touch, two = true)
            p.down(0, one, 300f)
            p.slide(100f, 0f, 0)
            assertEquals("alone", 115 to 0, p.gone)
            p.down(1, other, 300f)
            assertEquals("landing doesn't move it", 115 to 0, p.gone)
            p.slide(20f, 60f, 0, 1)
            assertEquals("each adds its own way", 161 to 138, p.gone)
            p.up(0)
            assertEquals("nor does lifting", 161 to 138, p.gone)
            p.slide(0f, -20f, 1)
            assertEquals(161 to 115, p.gone)
            p.up(1)
            p.timePasses()
            assertEquals("no click, scroll or touch", Triple(emptyList<Int>(), 0, emptyList<String>()), Triple(p.clicks, p.wheel, p.log))
        }
    }

    /** By the mouse button's key, or by a tap and hold on either touchpad. */
    @Test fun oneThumbHoldsTheButtonWhileTheOtherDrags() {
        for (touch in modes) for (holder in listOf("key", "left", "right")) for (holderFirst in modes) {
            val case = "touch $touch, held on $holder, holder lifts first $holderFirst"
            val other = if (holder == "right") 300f else 900f
            val p = Page(touch, two = true)
            when (holder) {
                "key" -> { p.down(0, 300f, 900f); p.timePasses() }
                "left" -> p.tapAndHold(0, 300f, 300f)
                else -> p.tapAndHold(0, 900f, 300f)
            }
            assertEquals(case, true, p.holds)
            p.log.clear()
            p.now += 400; p.down(1, other, 300f)
            p.slide(100f, 0f, 1)
            assertEquals(case, 115 to 0, p.gone)
            assertEquals(case, true, p.holds)
            if (touch) assertEquals("$case: the finger goes along", listOf("${touchX(115)},16384"), p.log)
            if (holderFirst) {
                p.up(0)
                assertEquals("$case: it lets go", false, p.holds)
                p.log.clear()
                p.slide(50f, 0f, 1); p.up(1)
                p.timePasses()
                assertEquals("$case: the arrow goes on without it", emptyList<String>(), p.log)
            } else {
                p.up(1)
                assertEquals("$case: it still holds", true, p.holds)
                p.now += 400; p.down(1, other, 300f)
                p.now += 50; p.up(1)
                assertEquals("$case: also after a tap on the other", true, p.holds)
                p.now += 400; p.up(0)
            }
            p.timePasses()
            assertEquals(case, false, p.holds)
        }
    }

    @Test fun onlyTwoFingersOnTheSameTouchpadScrollOrRightClick() {
        for ((one, other) in sides) {
            val p = Page(touch = false, two = true)
            p.down(0, one, 300f); p.down(1, other, 300f)
            p.now += 50; p.up(0); p.up(1)
            assertEquals("a tap with each thumb", listOf(0, 0), p.clicks)
            p.clicks.clear()

            // Now with a thumb on the other touchpad all the time.
            p.now += 1_000; p.down(1, other, 300f)
            p.now += 1_000; p.down(0, one, 300f); p.down(2, one + 100f, 300f)
            p.now += 50; p.up(0); p.up(2)
            assertEquals("two fingers tap", listOf(1), p.clicks)
            p.now += 1_000; p.down(0, one, 300f); p.down(2, one + 100f, 300f)
            p.slide(0f, 200f, 0, 2)
            assertEquals("two fingers scroll", 4, p.wheel)
            assertEquals(0 to 0, p.gone)
            p.slide(100f, 0f, 1)
            assertEquals("and the thumb still moves the arrow", 115 to 0, p.gone)
            assertEquals(4, p.wheel)
        }
    }

    @Test fun aTapOnOneTouchpadWhileTheOtherMovesClicksWhereTheArrowIs() {
        for (touch in modes) for ((one, other) in sides) {
            val p = Page(touch, two = true)
            p.down(0, one, 300f)
            p.slide(100f, 0f, 0)
            p.down(1, other, 300f)
            p.slide(10f, 0f, 0)
            p.up(1)
            assertEquals(listOf(0), p.clicks)
            val there = p.gone.first
            p.slide(100f, 0f, 0)
            assertEquals("the arrow goes on", there + 115, p.gone.first)
            p.timePasses()
            assertEquals("one touch, not dragged along", if (touch) listOf("${touchX(there)},16384", "up") else emptyList(), p.log)
            assertEquals(false, p.holds)
        }
    }

    @Test fun aFingerThatIsTakenAwayClicksNothingAndLeavesTheOther() {
        for (touch in modes) for ((one, other) in sides) {
            val p = Page(touch, two = true)
            p.down(0, one, 300f)
            p.slide(100f, 0f, 0)
            p.down(1, other, 300f)
            p.now += 50; p.takenAway(1)
            assertEquals("not a tap", emptyList<Int>(), p.clicks)
            assertEquals(115 to 0, p.gone)
            p.slide(100f, 0f, 0)
            assertEquals(230 to 0, p.gone)
            p.up(0)

            p.tapAndHold(1, other, 300f)
            assertEquals(true, p.holds)
            p.takenAway(1)
            p.timePasses()
            assertEquals("a held button goes up", false, p.holds)
        }
    }

    /** The page closes, its mode changes or Android takes the touch, and the fingers are still on the glass. */
    @Test fun lettingGoEndsWhatBothTouchpadsDo() {
        for (touch in modes) for (byAndroid in modes) for ((one, other) in sides) {
            val p = Page(touch, two = true)
            p.tapAndHold(0, one, 300f)
            p.down(1, other, 300f); p.down(2, other + 100f, 300f)
            p.slide(0f, 100f, 0)
            p.slide(0f, 100f, 1, 2)
            assertEquals(true, p.holds)
            if (byAndroid) p.cancel() else p.view.release()
            assertEquals(false, p.holds)
            p.timePasses()
            val before = listOf(p.gone, p.wheel, p.clicks.size, p.log.size)
            if (!byAndroid) { p.slide(80f, 80f, 0, 1, 2); p.now += 20; for (id in 0..2) p.up(id) }
            p.timePasses()
            assertEquals("nothing more happens", before, listOf(p.gone, p.wheel, p.clicks.size, p.log.size))
        }
    }

    private fun scrolledOnTheLeft() = Page(touch = true, two = true).apply {
        down(0, 200f, 300f); down(3, 400f, 300f)
        now = 100; slide(0f, 200f, 0, 3)
        assertEquals("they scroll and the arrow stays", 0 to 0, gone)
        assertEquals(true, fingerDown)
    }

    @Test fun theOtherTouchpadMovesTheArrowDuringAScrollButNotTheFinger() {
        val p = scrolledOnTheLeft()
        val finger = p.log.last()
        p.down(1, 900f, 300f)
        p.log.clear()
        p.slide(100f, 0f, 1)
        assertEquals(115 to 0, p.gone)
        // Every event has the resting fingers too, so their place is sent again.
        assertEquals(listOf(finger), p.log.distinct())
    }

    /** Two fingers scrolled on the left one and rest. The right thumb taps once, then they lift, which always moves them a little. */
    @Test fun oneTapIsOneTapWhileTheOtherHandRests() {
        val p = scrolledOnTheLeft()
        p.now = 500; p.down(1, 900f, 300f)
        p.now = 550; p.up(1)
        p.timePasses()
        assertEquals("the tap", "up", p.log.last())
        p.log.clear()
        p.now = 800; p.slide(0f, 1f, 0, 3)
        p.now = 820; p.up(0); p.up(3)
        p.timePasses()
        assertEquals("nothing more touches the game", emptyList<String>(), p.log)
    }

    /** An app scrolls from about 18 px on, and anything shorter is a tap to it. */
    @Test fun aShortMoveAfterATapScrollsOrDoesNothing() {
        for (units in 1..40) {
            val p = scrolledOnTheLeft()
            p.now = 500; p.down(1, 900f, 300f)
            p.now = 550; p.up(1)
            p.timePasses()
            p.log.clear()
            repeat(units) { p.slide(0f, 1f, 0, 3) }
            p.up(0); p.up(3)
            p.timePasses()
            val far = p.log.filter { it != "up" }.maxOfOrNull { (it.substringAfter(',').toInt() - 16384) * 1080f / KeyboardRecord.TOUCH_MAX }
            assertEquals("$units units move the finger", units >= 14, far != null)
            assertEquals("$units units: $far px", false, far != null && far < 18.4f)
        }
    }

    /** Two fingers scroll on the right one while those on the left rest, which then tremble for a while. */
    @Test fun aTremblingHandNeverTapsAfterTheOtherScrolled() {
        val p = scrolledOnTheLeft()
        p.now = 500; p.down(1, 800f, 300f); p.down(2, 1000f, 300f)
        p.slide(0f, 100f, 1, 2)
        p.now = 900; p.up(1); p.up(2)
        p.timePasses()
        assertEquals("the scroll", "up", p.log.last())
        p.log.clear()
        repeat(40) { p.now += 50; p.slide(0f, if (it % 2 == 0) 1f else -1f, 0, 3) }
        p.up(0); p.up(3)
        p.timePasses()
        assertEquals("nothing more touches the game", emptyList<String>(), p.log)
    }
}
