package fi.voima.thor

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils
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
import fi.voima.thor.panel.theme.PanelPalette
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

    private val palettes = PanelThemes.ALL_THEME_IDS.map { PanelThemes.resolve(it) } +
        custom(0xFF101820, 0xFF101820, 0xFFF2AA4C, 0xFFF2AA4C) +
        custom(0xFFFFFFFF, 0xFFFFF3D6, 0xFF3B2F2F, 0xFF00796B) +
        custom(0xFF000000, 0xFFFFFFFF, 0xFF111111, 0xFFFFCA28) +
        custom(0xFFFFFFFF, 0xFF202020, 0xFFEEEEEE, 0xFF1565C0)

    @Test fun everyThemeKeepsItsTextReadableAndItsKeysVisible() = readable(palettes)

    @Test fun everyThemeIsReadableWithEveryAccentOfTheKeyboardsOwn() =
        readable(palettes.flatMap { p -> PanelThemes.ACCENT_PRESETS.map { PanelThemes.withAccent(p, it.color) } })

    private fun readable(palettes: List<PanelPalette>) {
        val weak = mutableListOf<String>()
        for ((i, p) in palettes.withIndex()) {
            val look = KeyboardLook(ctx, p, PanelStyle.VOIMA, PanelFont.STYLE)
            fun ratio(a: Int, b: Int) = PanelThemes.contrast(Color(a), Color(b))
            fun reads(what: String, ink: Int, on: Int, least: Float = 4.5f) {
                if (ratio(ink, on) < least) weak += "theme ${p.id} ($i), $what: ${ratio(ink, on)}"
            }
            reads("letter", look.text, look.surface)
            reads("letter at the lower edge", look.text, look.surfaceEnd)
            reads("sign", look.sign, look.function)
            reads("sign at the lower edge", look.sign, ColorUtils.compositeColors(look.tint, look.surfaceEnd), 3.5f)
            for (on in listOf(look.surfaceTop, look.surface, look.surfaceEnd)) reads("lit key", look.onLit, ColorUtils.compositeColors(look.lit, on), 4f)
            reads("sign of a hold", look.onPopup, look.popup)
            reads("sign beside the letter over a finger", look.hint, look.popup)
            reads("picked sign of a hold", look.onAccent, look.accent, 4f)
            reads("digit or word", look.quiet, look.background)
            reads("first word", look.onBackground, look.background)
            reads("copied text", look.onBackground, ColorUtils.compositeColors(look.tint, look.background))
            reads("lit key on the background", look.onLitBackground, ColorUtils.compositeColors(look.lit, look.background), 3.5f)
            reads("sign along the edge", look.faint, look.background, 2.8f)
            reads("chosen sign along the edge", look.signOnBackground, look.background, 3.5f)
            if (look.border == null) reads("edge", look.surface, look.background, 1.12f)
        }
        assertEquals("too weak", emptyList<String>(), weak)
    }
}
