package fi.voima.thor.panel.keyboard

import android.app.Application
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which of Type, Game and Touchpad show, and the bar that switches between them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardModesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val all = KeyboardMode.entries

    @Test fun nothingStoredOrNothingKnownShowsAllThree() {
        assertEquals(all, KeyboardMode.parse(null))
        assertEquals(all, KeyboardMode.parse(""))
        assertEquals(all, KeyboardMode.parse("keyboard,mouse"))
        assertEquals(listOf(KeyboardMode.TYPE, KeyboardMode.TOUCHPAD), KeyboardMode.parse("touchpad, type"))
        assertEquals("type,touchpad", KeyboardMode.store(setOf(KeyboardMode.TOUCHPAD, KeyboardMode.TYPE)))
    }

    @Test fun theBarHasOneSignPerShownModeInTheMiddle() {
        val three = KeyboardLayouts.bar(all)
        val two = KeyboardLayouts.bar(listOf(KeyboardMode.TYPE, KeyboardMode.TOUCHPAD))
        assertEquals(4, three.size)
        assertEquals(3, two.size)
        // In the middle under the keys, each as wide with two as with three.
        for (bar in listOf(three, two)) assertEquals(KeyboardLayouts.WIDTH / 2, (bar.first().x + bar[bar.size - 2].right) / 2, 0.1f)
        assertEquals(three.first().w, two.first().w, 0.01f)
        assertEquals(listOf(KeyboardMode.TYPE, KeyboardMode.TOUCHPAD), two.mapNotNull { (it.act as? KeyAct.Mode)?.mode })
    }

    @Test fun withOneModeOnlyTheArrowIsLeftAndTheRestOfItsStripClosesNothing() {
        val bar = KeyboardLayouts.bar(listOf(KeyboardMode.TYPE))
        assertEquals(listOf(KeyAct.Close), bar.map { it.act })
        val layout = KeyboardLayouts.of(KeyboardMode.TYPE, TypePage.LETTERS, FieldKind.TEXT, suggest = true, modes = listOf(KeyboardMode.TYPE))
        assertNull(layout.keyAt(620f, 1040f))
        assertEquals(KeyAct.Close, layout.keyAt(76f, 1040f)?.act)
        // With all three only what is right at a sign counts, so a thumb that slips off Space closes nothing.
        val full = KeyboardLayouts.of(KeyboardMode.TYPE, TypePage.LETTERS, FieldKind.TEXT, suggest = true)
        assertEquals(
            listOf(KeyAct.Close, null, KeyAct.Mode(KeyboardMode.TYPE), KeyAct.Mode(KeyboardMode.TOUCHPAD), null, KeyAct.Page(TypePage.EMOJI)),
            listOf(20f, 300f, 500f, 740f, 940f, 1230f).map { full.keyAt(it, 1040f)?.act },
        )
    }

    @Test fun aHiddenModeIsNeverWhereItOpens() {
        val noType = listOf(KeyboardMode.GAME, KeyboardMode.TOUCHPAD)
        assertEquals(KeyboardMode.TOUCHPAD, KeyboardLayouts.startMode(textField = true, keyboardAsked = false, isGame = false, shown = noType))
        assertEquals(KeyboardMode.GAME, KeyboardLayouts.startMode(textField = true, keyboardAsked = true, isGame = true, shown = noType))
        val onlyType = listOf(KeyboardMode.TYPE)
        assertEquals(KeyboardMode.TYPE, KeyboardLayouts.startMode(textField = false, keyboardAsked = false, isGame = true, shown = onlyType))
        assertEquals(KeyboardMode.GAME, KeyboardLayouts.startMode(textField = false, keyboardAsked = false, isGame = false, shown = listOf(KeyboardMode.TYPE, KeyboardMode.GAME)))
    }

    @Test fun withTypeHiddenTextFieldsStayWithThePlayersOwnKeyboard() {
        val runtime = PanelRuntime.get(app)
        val before = runtime.keyboardForTextFields to runtime.keyboardModes
        try {
            runtime.keyboardForTextFields = true
            runtime.keyboardModes = listOf(KeyboardMode.GAME, KeyboardMode.TOUCHPAD)
            assertFalse(runtime.keyboardTakesTextFields)
            runtime.keyboardModes = listOf(KeyboardMode.TYPE)
            assertTrue(runtime.keyboardTakesTextFields)
        } finally {
            runtime.keyboardForTextFields = before.first
            runtime.keyboardModes = before.second
        }
    }

    private val sink = object : TypingSink, KeyActions, KeyTimer, PointerSink {
        val closed = ArrayList<Unit>()
        var onBackspace = {}
        override fun commit(text: String) = Unit
        override fun deleteBefore(count: Int) = Unit
        override fun backspace(count: Int) = onBackspace()
        override fun enter(action: EnterAction) = Unit
        override fun key(scan: Int, down: Boolean) = Unit
        override fun mode(mode: KeyboardMode) = Unit
        override fun close() { closed += Unit }
        override fun button(button: Int, down: Boolean) = Unit
        override fun cursor(step: Int) = Unit
        override fun after(ms: Long, block: () -> Unit) = KeyTimer.Cancel { }
        override fun move(dx: Int, dy: Int) = Unit
        override fun wheel(horizontal: Boolean, steps: Int) = Unit
    }

    @Test fun aViewWithOneModeLeftClosesOnlyFromTheArrow() {
        val typist = Typist(sink)
        val touches = KeyTouches(typist, sink, sink)
        val look = KeyboardLook(app, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.DEFAULT)
        val v = KeyboardView(app, look, typist, { touches }, TouchpadGestures(sink)).apply {
            modes = listOf(KeyboardMode.TOUCHPAD)
            show(KeyboardMode.TOUCHPAD, animate = false)
            measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            layout(0, 0, 1240, 1080)
        }
        fun tap(x: Float, y: Float) {
            val t = SystemClock.uptimeMillis()
            v.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
            v.onTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
        }
        tap(620f, 1040f)
        assertTrue(sink.closed.isEmpty())
        tap(76f, 1040f)
        assertEquals(1, sink.closed.size)
    }

    @Test fun vibrationIsOffByDefaultAndPlaysOnlyForTypeKeys() {
        val runtime = PanelRuntime.get(app)
        assertFalse(runtime.keyboardVibrate)
        val realVibrator = app.getSystemService(Vibrator::class.java)
        val vibrator = shadowOf(realVibrator)
        vibrator.setSupportedPrimitives(listOf(VibrationEffect.Composition.PRIMITIVE_TICK))

        val typist = Typist(sink)
        typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true), "")
        val touches = KeyTouches(typist, sink, sink)
        val look = KeyboardLook(app, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.DEFAULT)
        val v = KeyboardView(app, look, typist, { touches }, TouchpadGestures(sink)).apply {
            show(KeyboardMode.TYPE, animate = false)
            measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            layout(0, 0, 1240, 1080)
        }
        val letterKey = KeyboardLayouts.of(KeyboardMode.TYPE, TypePage.LETTERS, FieldKind.TEXT, suggest = true)
            .keys.first { it.act == KeyAct.Text("a") }
        val emptySuggestion = KeyboardLayouts.of(KeyboardMode.TYPE, TypePage.LETTERS, FieldKind.TEXT, suggest = true)
            .keys.first { it.act == KeyAct.Suggestion(0) }
        fun press(x: Float, y: Float) {
            val t = SystemClock.uptimeMillis()
            v.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
            v.onTouchEvent(MotionEvent.obtain(t, t + 30, MotionEvent.ACTION_UP, x, y, 0))
        }

        // Off by default: no vibration on letter press.
        press(letterKey.centerX, letterKey.y + letterKey.h / 2)
        assertFalse(vibrator.isVibrating)

        // Turned on: letter in Type vibrates as Android's touch vibration.
        v.vibrate = true
        press(letterKey.centerX, letterKey.y + letterKey.h / 2)
        assertTrue(vibrator.isVibrating)
        val attrs = vibrator.vibrationAttributesFromLastVibration as VibrationAttributes
        assertEquals(VibrationAttributes.USAGE_TOUCH, attrs.usage)

        // The key is handled before Android is asked to vibrate.
        realVibrator.cancel()
        val backspace = KeyboardLayouts.of(KeyboardMode.TYPE, TypePage.LETTERS, FieldKind.TEXT, suggest = true)
            .keys.first { it.act == KeyAct.Backspace }
        var vibratedFirst: Boolean? = null
        sink.onBackspace = { vibratedFirst = vibrator.isVibrating }
        press(backspace.centerX, backspace.y + backspace.h / 2)
        assertEquals(false, vibratedFirst)
        assertTrue(vibrator.isVibrating)

        // Empty suggestion slot and bar close arrow never vibrate.
        realVibrator.cancel()
        press(emptySuggestion.centerX, emptySuggestion.y + emptySuggestion.h / 2)
        assertFalse(vibrator.isVibrating)
        press(76f, 1040f)
        assertFalse(vibrator.isVibrating)

        // Game mode never vibrates.
        v.show(KeyboardMode.GAME, animate = false)
        val gameKey = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false)
            .keys.first { it.act == KeyAct.Code(Scan.SPACE) }
        press(gameKey.centerX, gameKey.y + gameKey.h / 2)
        assertFalse(vibrator.isVibrating)

        // Low keys (bottom-screen text field) also vibrate when enabled.
        val low = KeyboardView(app, look, typist, { touches }, TouchpadGestures(sink), low = true).apply {
            vibrate = true
            measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            layout(0, 0, 1240, measuredHeight)
        }
        val lowA = KeyboardLayouts.low(TypePage.LETTERS, FieldKind.TEXT, suggest = true).keys.first { it.act == KeyAct.Text("a") }
        val t = SystemClock.uptimeMillis()
        low.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, lowA.centerX, lowA.y + lowA.h / 2, 0))
        assertTrue(vibrator.isVibrating)
    }
}
