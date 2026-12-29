package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.keyboard.ClipboardClip
import fi.voima.thor.panel.keyboard.EmojiGroup
import fi.voima.thor.panel.keyboard.EnterAction
import fi.voima.thor.panel.keyboard.FieldKind
import fi.voima.thor.panel.keyboard.KeyAct
import fi.voima.thor.panel.keyboard.KeyActions
import fi.voima.thor.panel.keyboard.Scan
import fi.voima.thor.panel.keyboard.KeyboardLayouts
import fi.voima.thor.panel.keyboard.KeyTimer
import fi.voima.thor.panel.keyboard.KeyTouches
import fi.voima.thor.panel.keyboard.KeyboardLook
import fi.voima.thor.panel.keyboard.KeyboardMode
import fi.voima.thor.panel.keyboard.KeyboardView
import fi.voima.thor.panel.keyboard.PointerSink
import fi.voima.thor.panel.keyboard.TextFieldInfo
import fi.voima.thor.panel.keyboard.TouchpadGestures
import fi.voima.thor.panel.keyboard.TypeLayout
import fi.voima.thor.panel.keyboard.TypePage
import fi.voima.thor.panel.keyboard.Typist
import fi.voima.thor.panel.keyboard.TypingSink
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws the bottom screen's keyboard at the Thor's size and density. Skipped unless VOIMA_SHOTS names a directory. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class KeyboardRenderTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val sent = StringBuilder()
    private var holdNow: (() -> Unit)? = null

    private inner class Board(palette: PanelPalette, style: PanelStyle, font: PanelFont = PanelFont.STYLE) {
        constructor(theme: Int, style: PanelStyle) : this(PanelThemes.resolve(theme), style)

        val typist = Typist(object : TypingSink {
            override fun commit(text: String) { sent.append(text) }
            override fun deleteBefore(count: Int) = Unit
            override fun backspace(count: Int) = Unit
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        }) { refresh() }
        val touches = KeyTouches(typist, object : KeyActions {
            override fun mode(mode: KeyboardMode) = Unit
            override fun close() = Unit
            override fun key(scan: Int, down: Boolean) = Unit
            override fun button(button: Int, down: Boolean) = Unit
            override fun cursor(step: Int) = Unit
            override fun emojiGroup(group: EmojiGroup) = view.showEmojiGroup(group)
        }, object : KeyTimer {
            override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel { holdNow = block; return KeyTimer.Cancel { } }
        })
        val pad = TouchpadGestures(object : PointerSink {
            override fun move(dx: Int, dy: Int) = Unit
            override fun button(button: Int, down: Boolean) = Unit
            override fun wheel(horizontal: Boolean, steps: Int) = Unit
        })
        val view: KeyboardView = KeyboardView(ctx, KeyboardLook(ctx, palette, style, font), typist, { touches }, pad).apply {
            measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            layout(0, 0, 1240, 1080)
        }
        private fun refresh() { runCatching { view.refresh() } }

        fun press(x: Float, y: Float) {
            val t = SystemClock.uptimeMillis()
            view.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        }

        /** Shift tapped once, Ctrl twice, Fn once, and a letter down. */
        fun tapModifiers() {
            fun tap(scan: Int, at: Long) {
                val k = KeyboardLayouts.of(KeyboardMode.GAME, TypePage.LETTERS, FieldKind.NONE, false).keys.first { it.act == KeyAct.Modifier(scan) }
                touches.lastTime = at
                touches.down(9, k, k.centerX, at); touches.up(9, at)
            }
            tap(Scan.SHIFT, 1_000); tap(Scan.CTRL, 2_000); tap(Scan.CTRL, 2_100); tap(Scan.FN, 3_000)
            view.refresh()
            press(620f, 260f)
        }

        fun save(name: String) {
            val dir = File(System.getenv("VOIMA_SHOTS")!!, "keyboard").also { it.mkdirs() }
            val b = Bitmap.createBitmap(1240, 1080, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(b))
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** As the input method shows them for a field on the bottom screen, along the lower edge. */
    @Test fun lowKeys() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val dir = File(System.getenv("VOIMA_SHOTS")!!, "keyboard").also { it.mkdirs() }
        for (theme in listOf(PanelThemeId.STOCK_DARK, PanelThemeId.STOCK_LIGHT)) {
            val b = Board(theme, PanelStyle.AYN)
            val v = KeyboardView(ctx, KeyboardLook(ctx, PanelThemes.resolve(theme), PanelStyle.AYN, PanelFont.STYLE), b.typist, { b.touches }, b.pad, low = true)
            v.measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            assertEquals(Math.round(KeyboardLayouts.LOW_HEIGHT), v.measuredHeight)
            v.layout(0, 0, 1240, v.measuredHeight)
            fun save(name: String) {
                val pic = Bitmap.createBitmap(1240, v.height, Bitmap.Config.ARGB_8888)
                v.refresh(); v.draw(Canvas(pic))
                File(dir, "low-$theme-$name.png").outputStream().use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            b.typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEARCH), "")
            "wif".forEach { b.typist.type(it.toString()) }
            b.typist.suggest("wif", listOf("wifi", "wife", "with")); save("type")
            val t = SystemClock.uptimeMillis()
            v.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 560f, 140f, 0)); save("pressed")
            holdNow?.invoke(); save("hold"); b.touches.cancel()
            b.typist.start(TextFieldInfo(FieldKind.TEXT), ""); save("digits")
            v.typeLayout = TypeLayout.QWERTZ; save("qwertz")
            v.typeLayout = TypeLayout.AZERTY; save("azerty")
            v.typeLayout = TypeLayout.QWERTY
            b.typist.offerPaste(ClipboardClip("https://github.com/azijnwater/Voimathor", sensitive = false), fresh = true); save("paste")
            b.typist.offerPaste(ClipboardClip("secret", sensitive = true), fresh = true); save("paste-sensitive")
            b.typist.dismissPaste()
            b.typist.start(TextFieldInfo(FieldKind.TEXT, enter = EnterAction.SEND), "")
            b.typist.show(TypePage.EMOJI); v.showEmojiGroup(EmojiGroup.SMILEYS); save("emoji")
            b.typist.show(TypePage.SYMBOLS); save("symbols")
            b.typist.start(TextFieldInfo(FieldKind.NUMBER), ""); save("numbers")
        }
    }

    private fun all(tag: String, theme: Int, style: PanelStyle) {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val text = TextFieldInfo(FieldKind.TEXT, capSentences = true, suggest = true)
        Board(theme, style).apply {
            view.show(KeyboardMode.TYPE, false)
            typist.start(text, "I am ")
            "typng".forEach { typist.type(it.toString()) }
            typist.suggest("typng", listOf("typing", "tying", "type"))
            save("$tag-type"); press(650f, 330f); save("$tag-type-pressed"); holdNow?.invoke()
        }
        Board(theme, style).apply {
            view.show(KeyboardMode.TYPE, false)
            typist.start(text.copy(enter = EnterAction.SEARCH), ""); press(300f, 330f); holdNow?.invoke(); save("$tag-type-hold")
            touches.cancel(); typist.show(TypePage.SYMBOLS); save("$tag-symbols")
            typist.show(TypePage.MORE); save("$tag-more")
            typist.start(TextFieldInfo(FieldKind.EMAIL, enter = EnterAction.NEXT), ""); save("$tag-email")
            typist.start(TextFieldInfo(FieldKind.URL, enter = EnterAction.GO), ""); save("$tag-url")
            typist.start(TextFieldInfo(FieldKind.PASSWORD, enter = EnterAction.DONE), ""); typist.shiftDown(0); typist.shiftUp(); typist.shiftDown(100); typist.shiftUp()
            save("$tag-password")
            typist.offerPaste(ClipboardClip("hunter2", sensitive = true), fresh = true); save("$tag-paste-sensitive")
            typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEND), "")
            typist.offerPaste(ClipboardClip("https://github.com/azijnwater/Voimathor", sensitive = false), fresh = true); save("$tag-paste")
            typist.dismissPaste()
            view.typeLayout = TypeLayout.QWERTZ; save("$tag-qwertz")
            press(650f, 330f); holdNow?.invoke(); save("$tag-qwertz-hold"); touches.cancel()
            view.typeLayout = TypeLayout.AZERTY; save("$tag-azerty")
            press(70f, 330f); holdNow?.invoke(); save("$tag-azerty-hold"); touches.cancel()
            view.typeLayout = TypeLayout.QWERTY
            typist.onEmojiUsed = { view.recordEmoji(it) }
            typist.show(TypePage.EMOJI)
            view.showEmojiGroup(EmojiGroup.SMILEYS); save("$tag-emoji")
            listOf("🔥", "🎮", "⭐", "😂", "👍", "❤️").forEach { view.recordEmoji(it) }
            view.showEmojiGroup(EmojiGroup.RECENTS); save("$tag-emoji-recents")
            view.showEmojiGroup(EmojiGroup.PEOPLE)
            val grid = KeyboardLayouts.emojiGrid(low = false)
            press(grid[0] + 60f, grid[1] + 50f); holdNow?.invoke(); save("$tag-emoji-skin"); touches.cancel()
            typist.start(TextFieldInfo(FieldKind.PHONE, enter = EnterAction.DONE), ""); save("$tag-phone")
            typist.start(TextFieldInfo(FieldKind.DATE, enter = EnterAction.DONE), ""); save("$tag-date")
            view.show(KeyboardMode.GAME, false); save("$tag-game")
            tapModifiers(); save("$tag-game-chord")
            touches.cancel(); view.show(KeyboardMode.TOUCHPAD, false); save("$tag-touchpad")
        }
    }

    @Test fun darkAyn() = all("dark-ayn", PanelThemeId.STOCK_DARK, PanelStyle.AYN)
    @Test fun lightAyn() = all("light-ayn", PanelThemeId.STOCK_LIGHT, PanelStyle.AYN)
    @Test fun darkVoima() = all("dark-voima", PanelThemeId.DARK, PanelStyle.VOIMA)
    @Test fun lightVoima() = all("light-voima", PanelThemeId.VOIMATHOR, PanelStyle.VOIMA)

    @Test @Config(sdk = [33], qualifiers = "$SHOT_LANGUAGE-w620dp-h540dp-land-xhdpi")
    fun otherLanguage() = all(SHOT_LANGUAGE, PanelThemeId.STOCK_DARK, PanelStyle.VOIMA)

    private fun custom(background: Long, card: Long, text: Long, accent: Long) = PanelThemes.resolve(
        PanelThemeId.CUSTOM, customAccentArgb = accent.toInt(),
        customColors = CustomThemeColors(background.toInt(), card.toInt(), text.toInt()),
    )

    /** Every theme and font with an accent, a function key and a pop-up in one picture, and the two other layouts. */
    private fun sheet(tag: String, palette: PanelPalette, style: PanelStyle, font: PanelFont = PanelFont.STYLE) = Board(palette, style, font).apply {
        view.show(KeyboardMode.TYPE, false)
        typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.PREVIOUS), "")
        "typng".forEach { typist.type(it.toString()) }
        typist.suggest("typng", listOf("typing", "tying", "type"))
        save("sheet-$tag-1")
        press(300f, 330f); holdNow?.invoke(); save("sheet-$tag-2")
        touches.cancel(); view.show(KeyboardMode.GAME, false); tapModifiers(); save("sheet-$tag-3")
        touches.cancel(); typist.show(TypePage.SYMBOLS); view.show(KeyboardMode.TYPE, false); save("sheet-$tag-4")
    }

    @Test fun everyTheme() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        for (id in PanelThemes.ALL_THEME_IDS.filter { it != PanelThemeId.CUSTOM && it != PanelThemeId.FOLLOW_SYSTEM }) {
            sheet("theme-$id", PanelThemes.resolve(id), PanelStyle.VOIMA)
        }
        sheet("custom-dark", custom(0xFF101820, 0xFF101820, 0xFFF2AA4C, 0xFFF2AA4C), PanelStyle.VOIMA)
        sheet("custom-light", custom(0xFFFFFFFF, 0xFFFFF3D6, 0xFF3B2F2F, 0xFF00796B), PanelStyle.VOIMA)
        sheet("custom-mixed", custom(0xFF000000, 0xFFFFFFFF, 0xFF111111, 0xFFFFCA28), PanelStyle.VOIMA)
    }

    @Test fun everyFont() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        for (font in PanelFont.entries) sheet("font-${font.name.lowercase()}", PanelThemes.resolve(PanelThemeId.DARK), PanelStyle.AYN, font)
    }
}
