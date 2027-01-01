package fi.voima.thor.panel.keyboard

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.inputmethodservice.InputMethodService
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Type in the middle, at the bottom or over the whole screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyPlaceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val typed = StringBuilder()
    private val sink = object : TypingSink, KeyActions, KeyTimer, PointerSink {
        override fun commit(text: String) { typed.append(text) }
        override fun deleteBefore(count: Int) = Unit
        override fun backspace(count: Int) = Unit
        override fun enter(action: EnterAction) = Unit
        override fun key(scan: Int, down: Boolean) = Unit
        override fun mode(mode: KeyboardMode) = Unit
        override fun close() = Unit
        override fun button(button: Int, down: Boolean) = Unit
        override fun cursor(step: Int) = Unit
        override fun after(ms: Long, block: () -> Unit) = KeyTimer.Cancel { }
        override fun move(dx: Int, dy: Int) = Unit
        override fun wheel(horizontal: Boolean, steps: Int) = Unit
    }
    private val typist = Typist(sink)
    private val touches = KeyTouches(typist, sink, sink)
    private val text = TextFieldInfo(FieldKind.TEXT, suggest = true)

    private fun view(low: Boolean) = KeyboardView(
        app, KeyboardLook(app, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.DEFAULT),
        typist, { touches }, TouchpadGestures(sink), low,
    )

    /** As the input method's window lays it out, over Android's own row. */
    private fun KeyboardView.fit() {
        refresh()
        measure(MeasureSpec.makeMeasureSpec(1240, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(970, MeasureSpec.AT_MOST))
        layout(0, 0, 1240, measuredHeight)
    }

    private fun View.tap(x: Float, y: Float): String {
        typed.clear()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) onTouchEvent(MotionEvent.obtain(0, 0, action, x, y, 0))
        return typed.toString()
    }

    @Test fun nothingStoredOrNothingKnownStaysInTheMiddle() {
        assertEquals(KeyPlace.MIDDLE, KeyPlace.fromId(null))
        assertEquals(KeyPlace.MIDDLE, KeyPlace.fromId("left"))
        assertEquals(KeyPlace.FULL, KeyPlace.fromId("full"))
    }

    @Test fun everyKeyIsFoundWhereItIsDrawn() {
        for (fit in KeyPlace.entries.map { it.fit } + KeyFit.overTheApp(970f)) {
            for (page in TypePage.entries) for (kind in FieldKind.entries) for (suggest in listOf(true, false)) {
                val middle = KeyboardLayouts.type(page, kind, suggest)
                val placed = fit.of(middle)
                assertEquals(middle.keys.map { it.act }, placed.keys.map { it.act })
                assertEquals(middle.keys.map { it.x to it.w }, placed.keys.map { it.x to it.w })
                assertEquals(fit.bottom, placed.keys.maxOf { it.bottom }, 0.1f)
                assertTrue(placed.keys.minOf { it.y } >= 0f && fit.bottom <= KeyboardLayouts.BAR_TOP)
                for (k in placed.keys) for (y in listOf(k.y + 1f, k.y + k.h / 2, k.bottom - 1f)) assertEquals(k, placed.keyAt(k.centerX, y))
            }
        }
    }

    @Test fun aThumbThatSlipsOffTheLastRowStillHitsItAndTheSignsStayInReach() {
        for (place in KeyPlace.entries) {
            val placed = place.fit.of(KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, true))
            for (k in placed.keys.filter { it.bottom > place.fit.bottom - 1f }) for (under in 1..27) {
                assertEquals("$place, $under under ${k.act}", k, placed.keyAt(k.centerX, k.bottom + under))
            }
            for (s in placed.bar) for (y in listOf(s.centerY - 20f, s.centerY, KeyboardLayouts.HEIGHT - 1f)) for (x in listOf(s.x + 1f, s.centerX, s.right - 1f)) {
                assertEquals("$place, the sign ${s.act} at $x, $y", s, placed.keyAt(x, y))
            }
        }
        val game = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false)
        for (s in game.bar) assertEquals("under Game nothing changes", s, game.keyAt(s.centerX, KeyboardLayouts.BAR_TOP + 1f))
    }

    @Test fun atTheBottomTheKeysKeepTheirSizeAndOnTheWholeScreenTheyGrow() {
        val middle = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, true)
        assertEquals(middle.keys.map { it.h }, KeyPlace.BOTTOM.fit.of(middle).keys.map { it.h })
        val full = KeyPlace.FULL.fit.of(middle).keys
        assertEquals("the strip", middle.keys.first().h, full.first().h, 0f)
        assertEquals(196f, full.last().h, 1f)
    }

    @Test fun aTouchLandsOnTheKeyAtItsNewPlace() {
        typist.start(text, "")
        val v = view(low = false).apply { show(KeyboardMode.TYPE, animate = false) }
        v.measure(MeasureSpec.makeMeasureSpec(1240, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY))
        v.layout(0, 0, 1240, 1080)
        assertEquals("a", v.tap(70f, 540f))
        v.place = KeyPlace.BOTTOM
        assertEquals("q", v.tap(70f, 540f))
        v.place = KeyPlace.FULL
        assertEquals("a", v.tap(70f, 540f))
    }

    @Test fun aFieldOnTheBottomScreenGivesItsAppsRoomToTheKeysOnlyWithWholeScreen() {
        typist.start(text, "")
        val v = view(low = true)
        for (place in listOf(KeyPlace.MIDDLE, KeyPlace.BOTTOM)) {
            v.place = place
            v.fit()
            assertEquals(Math.round(KeyboardLayouts.LOW_HEIGHT), v.height)
            assertFalse(v.coversApp)
        }
        v.place = KeyPlace.FULL
        v.fit()
        assertEquals(970, v.height)
        assertTrue(v.coversApp)
        assertEquals("the comma behind m", ",", v.tap(1043f, 760f))
    }

    @Test fun aTapOnTheTypedTextTypesAndPicksNothing() {
        val v = view(low = true).apply { place = KeyPlace.FULL }
        typist.start(TextFieldInfo(FieldKind.URL), "")
        v.fit()
        for (y in listOf(75f, 90f, 106f)) assertEquals("a digit at $y", "", v.tap(560f, y))
        assertEquals("the digit itself", "5", v.tap(560f, 120f))

        typist.start(text, "The Zeld")
        typist.suggest("Zeld", listOf("Zeldas", "Zelda", "Zeal"))
        v.fit()
        for (y in listOf(75f, 90f, 106f)) assertEquals("a word at $y", "", v.tap(560f, y))
        assertEquals("the word itself", "Zelda ", v.tap(560f, 120f))
    }

    @Test fun aPasswordKeepsItsFieldInSight() {
        val v = view(low = true).apply { place = KeyPlace.FULL }
        for (kind in listOf(FieldKind.PASSWORD, FieldKind.NUMBER_PASSWORD, FieldKind.NONE)) {
            typist.start(text, "")
            v.fit()
            assertEquals(970, v.height)
            typist.start(TextFieldInfo(kind), "")
            v.fit()
            assertEquals("$kind", Math.round(KeyboardLayouts.LOW_HEIGHT), v.height)
        }
    }

    /** How a player finds out that a hold gives it, without a sign on every key. */
    @Test fun theLetterOverAFingerShowsTheSignAHoldGives() {
        typist.useLayouts(TypingLayouts(switches = true, russian = true))
        typist.start(text, "")
        val v = view(low = true)
        fun drawn(): Set<String> {
            val words = mutableSetOf<String>()
            v.draw(object : Canvas(Bitmap.createBitmap(1240, 970, Bitmap.Config.ARGB_8888)) {
                override fun drawText(text: String, x: Float, y: Float, paint: Paint) { words += text }
            })
            return words
        }
        for (place in listOf(KeyPlace.MIDDLE, KeyPlace.FULL)) {
            v.place = place
            v.fit()
            assertFalse("$place", "@" in drawn())
            val key = v.keys.first { it.label == "ё" }
            v.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, key.centerX, key.centerY, 0))
            v.refresh()
            assertTrue("$place", "@" in drawn())
            v.release()
        }
    }

    @Test fun theLineAboveTheKeysIsTheOneTheCursorIsIn() {
        typist.start(text, "Dear Zelda,\nI am")
        assertEquals("I am", typist.line)
        typist.type("p")
        assertEquals("I amp", typist.line)
        typist.start(TextFieldInfo(FieldKind.PASSWORD), "secret")
        typist.type("p")
        assertEquals("", typist.line)
    }

    /** The dark theme by the clock or another font size: Android empties the input method's window. */
    @Test fun theLowKeysAreBackInTheWindowAfterAndroidMadeItAgain() {
        val host = KeyboardHost(app, PanelRuntime.get(app), isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        try {
            val ime = Robolectric.buildService(KeyboardIme::class.java).create().get()
            fun window() = ReflectionHelpers.getField<Any>(ime, "mInputFrame")
            fun open() {
                // Android does this as it shows the window, right before it tells about the field.
                ReflectionHelpers.callInstanceMethod<Any?>(ime, "initialize")
                ime.onStartInputView(EditorInfo(), false)
            }
            fun keysAreIn() = ReflectionHelpers.getField<View>(ime, "keys").parent === window()
            open()
            assertTrue("the first time", keysAreIn())
            for (showing in listOf(false, true)) {
                if (!showing) ime.onFinishInputView(true)
                val before = window()
                ReflectionHelpers.callInstanceMethod<Any?>(ime, "resetStateForNewConfiguration")
                assertTrue("made again", before !== window())
                open()
                assertTrue("showing at the change: $showing", keysAreIn())
            }
        } finally {
            host.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun theAppUnderKeysOverTheWholeScreenIsNotPushedAway() {
        val ime = Robolectric.buildService(KeyboardIme::class.java).create().get()
        val decor = ime.window.window!!.decorView
        decor.layout(0, 0, 1240, 1080)
        val v = view(low = true).apply { place = KeyPlace.FULL }
        ReflectionHelpers.setField(ime, "keys", v)
        typist.start(text, "")
        v.fit()
        val insets = InputMethodService.Insets()
        ime.onComputeInsets(insets)
        assertEquals(decor.height, insets.contentTopInsets)
        assertEquals(decor.height, insets.visibleTopInsets)
        assertEquals(InputMethodService.Insets.TOUCHABLE_INSETS_FRAME, insets.touchableInsets)
    }
}
