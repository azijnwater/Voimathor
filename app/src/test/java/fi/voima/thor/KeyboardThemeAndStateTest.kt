package fi.voima.thor

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.keyboard.EnterAction
import fi.voima.thor.panel.keyboard.KeyActions
import fi.voima.thor.panel.keyboard.KeyTimer
import fi.voima.thor.panel.keyboard.KeyTouches
import fi.voima.thor.panel.keyboard.KeyboardLook
import fi.voima.thor.panel.keyboard.KeyboardMode
import fi.voima.thor.panel.keyboard.KeyboardView
import fi.voima.thor.panel.keyboard.PointerSink
import fi.voima.thor.panel.keyboard.TouchpadGestures
import fi.voima.thor.panel.keyboard.Typist
import fi.voima.thor.panel.keyboard.TypingSink
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardThemeAndStateTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun custom(background: Long, card: Long, text: Long, accent: Long) = PanelThemes.resolve(
        PanelThemeId.CUSTOM,
        customAccentArgb = accent.toInt(),
        customColors = CustomThemeColors(background.toInt(), card.toInt(), text.toInt()),
    )

    @Test fun aThemeChangeKeepsTheLayoutAndTheKeysThatAreDown() {
        val typist = Typist(object : TypingSink {
            override fun commit(text: String) = Unit
            override fun deleteBefore(count: Int) = Unit
            override fun backspace(count: Int) = Unit
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        }) {}
        val touches = KeyTouches(typist, object : KeyActions {
            override fun mode(mode: KeyboardMode) = Unit
            override fun close() = Unit
            override fun key(scan: Int, down: Boolean) = Unit
            override fun button(button: Int, down: Boolean) = Unit
            override fun cursor(step: Int) = Unit
        }, object : KeyTimer {
            override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel = KeyTimer.Cancel { }
        })
        val pad = TouchpadGestures(object : PointerSink {
            override fun move(dx: Int, dy: Int) = Unit
            override fun button(button: Int, down: Boolean) = Unit
            override fun wheel(horizontal: Boolean, steps: Int) = Unit
        })
        val view = KeyboardView(ctx, KeyboardLook(ctx, PanelThemes.resolve(PanelThemeId.STOCK_DARK), PanelStyle.AYN, PanelFont.STYLE), typist, { touches }, pad).apply {
            measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            layout(0, 0, 1240, 1080)
        }
        view.show(KeyboardMode.GAME, false)
        val t = SystemClock.uptimeMillis()
        view.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 300f, 400f, 0))
        val down = touches.pressed.map { it.key }
        view.look = KeyboardLook(ctx, PanelThemes.resolve(PanelThemeId.STOCK_LIGHT), PanelStyle.VOIMA, PanelFont.FREDOKA)
        assertEquals(KeyboardMode.GAME, view.mode)
        assertTrue(down.isNotEmpty())
        assertEquals(down, touches.pressed.map { it.key })
    }

    @Test fun everyThemeKeepsItsTextReadableAndItsKeysVisible() {
        val palettes = PanelThemes.ALL_THEME_IDS.map { PanelThemes.resolve(it) } +
            custom(0xFF101820, 0xFF101820, 0xFFF2AA4C, 0xFFF2AA4C) +
            custom(0xFFFFFFFF, 0xFFFFF3D6, 0xFF3B2F2F, 0xFF00796B) +
            custom(0xFF000000, 0xFFFFFFFF, 0xFF111111, 0xFFFFCA28)
        for (p in palettes) {
            val look = KeyboardLook(ctx, p, PanelStyle.VOIMA, PanelFont.STYLE)
            fun ratio(a: Int, b: Int) = PanelThemes.contrast(Color(a), Color(b))
            for ((text, on) in listOf(
                look.text to look.key, look.onFunction to look.function, look.onPopup to look.popup,
                look.onSurface to look.surface, look.onBackground to look.background,
            )) assertTrue("${p.id}: ${ratio(text, on)}", ratio(text, on) >= 4.5f)
            if (look.border == null) for (c in listOf(look.key, look.function)) {
                assertTrue("${p.id}: edge ${ratio(c, look.background)}", ratio(c, look.background) >= 1.12f)
            }
        }
    }
}
