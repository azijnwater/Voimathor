package fi.voima.thor.panel.keyboard

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardViewTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val log = ArrayList<Int>()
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
        override fun after(ms: Long, block: () -> Unit) = KeyTimer.Cancel { }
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

    @Test fun theTouchpadScrollsTheSameWayAfterAGame() {
        val fresh = scrollIn(KeyboardMode.TOUCHPAD)
        assertEquals(-fresh, scrollIn(KeyboardMode.GAME))
        assertEquals(fresh, scrollIn(KeyboardMode.TOUCHPAD))
    }
}
