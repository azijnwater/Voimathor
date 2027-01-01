package fi.voima.thor.panel.keyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RenderNode
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What opening, a press and a letter take. Only the ratio between two builds means something: this isn't a Thor. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class KeyboardCostTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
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
        override fun wheel(horizontal: Boolean, steps: Int) = Unit
    }

    @Test(timeout = 120_000) fun cost() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val pixels = Canvas(Bitmap.createBitmap(1240, 1080, Bitmap.Config.ARGB_8888))
        val report = StringBuilder()
        // The first swipe waits for the words. The first time is with nothing warmed up, as on a Thor.
        val keys = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true).keys
        val loads = List(5) {
            val from = System.nanoTime()
            SwipeMatcher(ctx.assets.open("words/en.txt").bufferedReader().use { it.readLines() }, keys)
            (System.nanoTime() - from) / 1000
        }
        report.append("loading the words for swiping: $loads us\n")
        // The first pays for loading everything. On the Thor the app only records a picture, and its graphics chip fills in the pixels.
        cost({ it(pixels) }, "warm-up", StringBuilder())
        val node = RenderNode("keys").apply { setPosition(0, 0, 1240, 1080) }
        cost({ draw -> draw(node.beginRecording()); node.endRecording() }, "recorded", report)
        cost({ it(pixels) }, "every pixel on the processor", report)
        val dir = File(System.getenv("VOIMA_SHOTS")!!, "keyboard").also { it.mkdirs() }
        File(dir, "cost.txt").writeText(report.toString())
    }

    private fun cost(picture: ((Canvas) -> Unit) -> Unit, name: String, report: StringBuilder) {
        var view: KeyboardView? = null
        var surfaces = KeySurfaces()
        val typist = Typist(sink) { view?.refresh() }
        val touches = KeyTouches(typist, sink, sink) { view?.refresh() }
        typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEARCH), "")
        fun newLook() = KeyboardLook(ctx, PanelThemes.resolve(PanelThemeId.DARK), PanelStyle.VOIMA, PanelFont.STYLE)
        var look = newLook()
        fun open() = KeyboardView(ctx, look, typist, { touches }, TouchpadGestures(sink), surfaces = surfaces).also {
            view = it
            it.show(KeyboardMode.TYPE, false)
            it.measure(MeasureSpec.makeMeasureSpec(1240, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY))
            it.layout(0, 0, 1240, 1080)
            picture(it::draw)
        }
        // What is drawn again is only what asked for it.
        fun changed() = picture { canvas ->
            val v: View = view!!
            // A swipe's layer scales the canvas, and the pixels have only one for all of them.
            fun drawn(part: View) = canvas.save().let { part.draw(canvas); canvas.restoreToCount(it) }
            if (v.isDirty) drawn(v) else (v as? ViewGroup)?.run { for (i in 0 until childCount) getChildAt(i).let { if (it.isDirty) drawn(it) } }
        }
        // A pressed key stays for a moment, so the same one again would draw nothing.
        var x = 620f
        fun touch(action: Int) {
            if (action == MotionEvent.ACTION_DOWN) x = 1040f - x
            view!!.onTouchEvent(MotionEvent.obtain(0, 0, action, x, 560f, 0))
        }
        fun each(times: Int, what: () -> Unit): Long {
            val from = System.nanoTime()
            repeat(times) { what() }
            return (System.nanoTime() - from) / times / 1000
        }
        // Making views is slow here until it has been done a few thousand times, which says nothing about the keyboard.
        repeat(if (name == "recorded") 4_000 else 40) { open() }
        val opened = each(40) { open() }
        val parts = listOf<Pair<String, () -> Unit>>(
            "keys" to { KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true) },
            "view" to { view = KeyboardView(ctx, look, typist, { touches }, TouchpadGestures(sink), surfaces = surfaces) },
            "mode" to { view!!.show(KeyboardMode.TOUCHPAD, false); view!!.show(KeyboardMode.TYPE, false) },
            "place" to { view!!.layout(0, 0, 1200, 1080); view!!.layout(0, 0, 1240, 1080) },
        ).joinToString { (part, what) -> "$part ${each(60, what)}" }
        open()
        val made = each(20) { surfaces = KeySurfaces(); look = newLook(); open() }
        val whole = each(60) { picture(view!!::draw) }
        // The first letter of a sentence turns Shift off, which draws every letter; the others don't.
        var pressed = 0L
        var typed = 0L
        for (round in 0..1) {
            pressed = 0
            typed = 0
            repeat(100) {
                pressed += each(1) { touch(MotionEvent.ACTION_DOWN); changed() }
                typed += each(1) { touch(MotionEvent.ACTION_UP); changed() }
            }
        }
        // A swipe back and forth over the letters, as long as a long word.
        touches.swipeable = true
        var at = 0
        fun swipe(action: Int) = view!!.onTouchEvent(MotionEvent.obtain(0, 0, action, 100f + 30 * (at++ % 34), 560f, 0))
        swipe(MotionEvent.ACTION_DOWN)
        repeat(100) { swipe(MotionEvent.ACTION_MOVE); changed() }
        val moved = each(300) { swipe(MotionEvent.ACTION_MOVE); changed() }
        swipe(MotionEvent.ACTION_UP)
        touches.swipeable = false
        report.append("$name: opening $opened us ($parts), the very first $made us, the whole picture $whole us, a press ${pressed / 100} us, its letter ${typed / 100} us, a step of a swipe $moved us\n")
    }
}
