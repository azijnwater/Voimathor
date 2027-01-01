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
import fi.voima.thor.panel.keyboard.KeyMarks
import fi.voima.thor.panel.keyboard.PadMark
import fi.voima.thor.panel.keyboard.Scan
import fi.voima.thor.panel.keyboard.KeyboardLayouts
import fi.voima.thor.panel.keyboard.KeyPlace
import fi.voima.thor.panel.keyboard.KeyTimer
import fi.voima.thor.panel.keyboard.KeyTouches
import fi.voima.thor.panel.keyboard.KeyboardLook
import fi.voima.thor.panel.keyboard.KeyboardMode
import fi.voima.thor.panel.keyboard.KeyboardView
import fi.voima.thor.panel.keyboard.PointerArrow
import fi.voima.thor.panel.keyboard.PointerSink
import fi.voima.thor.panel.keyboard.TextFieldInfo
import fi.voima.thor.panel.keyboard.TouchpadGestures
import fi.voima.thor.panel.keyboard.TypeLayout
import fi.voima.thor.panel.keyboard.TypingLayouts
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
        }) { refresh() }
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

    /** A finger on its way through "hello", and the words once it lifted. */
    @Test fun swipe() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        for (theme in listOf(PanelThemeId.STOCK_DARK, PanelThemeId.STOCK_LIGHT)) Board(theme, PanelStyle.AYN).apply {
            val name = "swipe-$theme"
            view.show(KeyboardMode.TYPE, false)
            typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEND), "Oh")
            touches.swipeable = true
            val word = "hello".map { c -> KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true).keys.first { it.label == "$c" } }
            press(word[0].centerX, word[0].centerY)
            val t = SystemClock.uptimeMillis()
            for ((a, b) in word.zipWithNext()) for (i in 1..12) {
                view.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, a.centerX + (b.centerX - a.centerX) * i / 12, a.centerY + (b.centerY - a.centerY) * i / 12, 0))
            }
            save(name)
            touches.cancel()
            typist.awaitSwiped()(listOf("hello", "hells", "hero"))
            save("$name-word")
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
            v.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 990f, 340f, 0)); holdNow?.invoke(); save("hold-symbol"); b.touches.cancel()
            b.typist.start(TextFieldInfo(FieldKind.TEXT), ""); save("digits")
            b.typist.useLayouts(TypingLayouts(TypeLayout.QWERTZ)); save("qwertz")
            b.typist.useLayouts(TypingLayouts(TypeLayout.AZERTY)); save("azerty")
            b.typist.useLayouts(TypingLayouts(switches = true, russian = true))
            b.typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true), ""); save("russian")
            b.typist.shiftDown(0); b.typist.shiftUp(); save("russian-capitals"); b.typist.shiftDown(1_000); b.typist.shiftUp()
            b.typist.useLayouts(TypingLayouts(TypeLayout.QWERTY))
            b.typist.offerPaste(ClipboardClip("https://github.com/azijnwater/Voimathor", sensitive = false), fresh = true); save("paste")
            b.typist.offerPaste(ClipboardClip("secret", sensitive = true), fresh = true); save("paste-sensitive")
            b.typist.dismissPaste()
            b.typist.start(TextFieldInfo(FieldKind.TEXT, enter = EnterAction.SEND), "")
            b.typist.show(TypePage.EMOJI); v.showEmojiGroup(EmojiGroup.SMILEYS); save("emoji")
            b.typist.show(TypePage.SYMBOLS); save("symbols")
            b.typist.start(TextFieldInfo(FieldKind.NUMBER), ""); save("numbers")
        }
    }

    /** Touch mode's arrow at its size on the top screen, over dark and light. */
    @Test fun pointer() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val dir = File(System.getenv("VOIMA_SHOTS")!!, "keyboard").also { it.mkdirs() }
        val arrow = PointerArrow(ctx, 1080 / 480f)
        val pic = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pic)
        for (ground in listOf(android.graphics.Color.BLACK, android.graphics.Color.WHITE)) {
            canvas.save(); canvas.clipRect(0, 0, 60, 60); canvas.drawColor(ground); canvas.translate(14f, 6f); arrow.draw(canvas); canvas.restore()
            canvas.translate(60f, 0f)
        }
        File(dir, "pointer.png").outputStream().use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun all(tag: String, theme: Int, style: PanelStyle) {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val text = TextFieldInfo(FieldKind.TEXT, capSentences = true, suggest = true)
        Board(theme, style).apply {
            view.show(KeyboardMode.TYPE, false)
            typist.start(text, "I am ")
            "typng".forEach { typist.type(it.toString()) }
            typist.suggest("typng", listOf("typing", "tying", "type"))
            save("$tag-type"); press(650f, 420f); save("$tag-type-pressed"); holdNow?.invoke()
        }
        Board(theme, style).apply {
            view.show(KeyboardMode.TYPE, false)
            typist.start(text.copy(enter = EnterAction.SEARCH), ""); press(300f, 420f); holdNow?.invoke(); save("$tag-type-hold")
            touches.cancel(); press(130f, 560f); holdNow?.invoke(); save("$tag-type-hold-symbol")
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
            typist.switchSelecting(); save("$tag-select"); typist.switchSelecting()
            typist.switchPcKeys(); typist.stickyDown(Scan.CTRL); typist.stickyUp(Scan.CTRL); save("$tag-pc-in-field")
            typist.start(TextFieldInfo(), ""); save("$tag-pc")
            typist.stickyDown(Scan.FN); typist.stickyUp(Scan.FN); save("$tag-pc-fn")
            typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEND), "")
            typist.useLayouts(TypingLayouts(TypeLayout.QWERTZ)); save("$tag-qwertz")
            press(650f, 420f); holdNow?.invoke(); save("$tag-qwertz-hold"); touches.cancel()
            typist.useLayouts(TypingLayouts(TypeLayout.AZERTY)); save("$tag-azerty")
            press(70f, 420f); holdNow?.invoke(); save("$tag-azerty-hold"); touches.cancel()
            typist.useLayouts(TypingLayouts(switches = true, russian = true)); save("$tag-russian")
            press(470f, 420f); holdNow?.invoke(); save("$tag-russian-hold"); touches.cancel()
            typist.shiftDown(0); typist.shiftUp(); save("$tag-russian-capitals"); typist.shiftDown(1_000); typist.shiftUp()
            typist.switchLayout(); save("$tag-russian-latin")
            typist.start(TextFieldInfo(FieldKind.EMAIL), ""); save("$tag-russian-email")
            typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEND), "")
            typist.useLayouts(TypingLayouts(TypeLayout.QWERTY))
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
            view.twoPads = true; save("$tag-touchpad-two")
        }
    }

    /** The buttons at the keys they press, with the highlight on a letter, and on the low keys on one that has a button. */
    @Test fun controller() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val buttons = mapOf(KeyAct.Backspace to "B", KeyAct.Space to "Y", KeyAct.Shift to "L1", KeyAct.Page(TypePage.SYMBOLS) to "L2", KeyAct.Enter to "Start")
        fun KeyboardView.mark(on: KeyAct) {
            val key = keys.first { it.act == on }
            padMark = PadMark(key, buttons) {}
            marks = KeyMarks(key, signs = true)
        }
        for ((name, theme) in listOf("dark" to PanelThemeId.DARK, "light" to PanelThemeId.VOIMATHOR)) Board(theme, PanelStyle.VOIMA).apply {
            typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEARCH), "")
            view.show(KeyboardMode.TYPE, false)
            view.mark(KeyAct.Text("g"))
            save("controller-$name")
            view.mark(KeyAct.Shift)
            typist.shiftDown(0); typist.shiftUp(); typist.shiftDown(100); typist.shiftUp()
            save("controller-capitals-$name")
            typist.shiftDown(1_000); typist.shiftUp()
            view.mark(KeyAct.Enter)
            save("controller-enter-$name")
            val low = KeyboardView(ctx, KeyboardLook(ctx, PanelThemes.resolve(theme), PanelStyle.VOIMA, PanelFont.STYLE), typist, { touches }, pad, low = true)
            low.measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            low.layout(0, 0, 1240, low.measuredHeight)
            low.mark(KeyAct.Backspace)
            val b = Bitmap.createBitmap(1240, low.height, Bitmap.Config.ARGB_8888)
            low.draw(Canvas(b))
            File(System.getenv("VOIMA_SHOTS")!!, "keyboard/controller-low-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun shownModes() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        Board(PanelThemeId.DARK, PanelStyle.VOIMA).apply {
            typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true), "")
            view.modes = listOf(KeyboardMode.TYPE)
            view.show(KeyboardMode.TYPE, false)
            save("modes-type-only")
            view.modes = listOf(KeyboardMode.TYPE, KeyboardMode.TOUCHPAD)
            view.show(KeyboardMode.TYPE, false)
            save("modes-type-touchpad")
            view.modes = listOf(KeyboardMode.GAME)
            view.show(KeyboardMode.GAME, false)
            save("modes-game-only")
        }
    }

    @Test fun places() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        for (theme in listOf(PanelThemeId.STOCK_DARK, PanelThemeId.STOCK_LIGHT)) Board(theme, PanelStyle.AYN).apply {
            view.show(KeyboardMode.TYPE, false)
            for (place in listOf(KeyPlace.BOTTOM, KeyPlace.FULL)) {
                view.place = place
                typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEARCH), "The Legend of Zelda")
                typist.suggest("Zelda", listOf("Zelda", "Zelda:", "Zelda's")); save("place-$theme-${place.id}")
                press(560f, 500f); save("place-$theme-${place.id}-pressed"); touches.cancel()
                typist.show(TypePage.SYMBOLS); save("place-$theme-${place.id}-symbols")
                typist.show(TypePage.EMOJI); view.showEmojiGroup(EmojiGroup.SMILEYS); save("place-$theme-${place.id}-emoji")
                typist.start(TextFieldInfo(FieldKind.NUMBER), ""); save("place-$theme-${place.id}-numbers")
            }
        }
    }

    /** The keys for a field on the bottom screen with Whole screen: over the app, down to Android's own row of 110 px. */
    @Test fun lowKeysOverTheApp() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val dir = File(System.getenv("VOIMA_SHOTS")!!, "keyboard").also { it.mkdirs() }
        for (theme in listOf(PanelThemeId.STOCK_DARK, PanelThemeId.STOCK_LIGHT)) {
            val b = Board(theme, PanelStyle.AYN)
            val v = KeyboardView(ctx, KeyboardLook(ctx, PanelThemes.resolve(theme), PanelStyle.AYN, PanelFont.STYLE), b.typist, { b.touches }, b.pad, low = true)
            v.place = KeyPlace.FULL
            fun save(name: String) {
                v.refresh()
                v.measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(970, View.MeasureSpec.AT_MOST))
                v.layout(0, 0, 1240, v.measuredHeight)
                val pic = Bitmap.createBitmap(1240, v.height, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(pic))
                File(dir, "low-full-$theme-$name.png").outputStream().use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            b.typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEARCH), "The Legend of Zelda")
            b.typist.suggest("Zelda", listOf("Zelda", "Zelda:", "Zelda's")); save("type")
            b.typist.start(TextFieldInfo(FieldKind.TEXT, enter = EnterAction.SEND), "A long line that goes on and on until it no longer fits in the room for it"); save("long")
            b.typist.show(TypePage.EMOJI); save("emoji")
            b.typist.start(TextFieldInfo(FieldKind.PASSWORD), ""); save("password")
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
        press(300f, 420f); holdNow?.invoke(); save("sheet-$tag-2")
        touches.cancel(); view.show(KeyboardMode.GAME, false); tapModifiers(); save("sheet-$tag-3")
        touches.cancel(); typist.show(TypePage.SYMBOLS); view.show(KeyboardMode.TYPE, false); save("sheet-$tag-4")
        typist.useLayouts(TypingLayouts(switches = true, russian = true)); typist.show(TypePage.LETTERS); save("sheet-$tag-russian")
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

    /** What is pressed, on or chosen with no surface under it, where the cards and the background are far apart. */
    @Test fun straightOnTheBackground() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        for ((tag, palette) in listOf(
            "white-on-black" to custom(0xFF000000, 0xFFFFFFFF, 0xFF111111, 0xFFFFCA28),
            "black-on-white" to custom(0xFFFFFFFF, 0xFF202020, 0xFFEEEEEE, 0xFF1565C0),
        )) Board(palette, PanelStyle.VOIMA).apply {
            view.show(KeyboardMode.TYPE, false)
            typist.start(TextFieldInfo(FieldKind.TEXT), "")
            val five = view.keys.first { it.act == KeyAct.Text("5") }
            press(five.centerX, five.centerY); save("ground-$tag-digit"); touches.cancel()
            val low = KeyboardView(ctx, KeyboardLook(ctx, palette, PanelStyle.VOIMA, PanelFont.STYLE), typist, { touches }, pad, low = true)
            low.measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            low.layout(0, 0, 1240, low.measuredHeight)
            fun saveLow(name: String) {
                val pic = Bitmap.createBitmap(1240, low.height, Bitmap.Config.ARGB_8888)
                low.refresh(); low.draw(Canvas(pic))
                File(System.getenv("VOIMA_SHOTS")!!, "keyboard/ground-$tag-$name.png").outputStream().use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            typist.stickyDown(Scan.CTRL); typist.stickyUp(Scan.CTRL); saveLow("ctrl")
            typist.show(TypePage.EMOJI); low.showEmojiGroup(EmojiGroup.SMILEYS); saveLow("emoji")
        }
    }

    @Test fun everyFont() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        for (font in PanelFont.entries) sheet("font-${font.name.lowercase()}", PanelThemes.resolve(PanelThemeId.DARK), PanelStyle.AYN, font)
    }

    @Test fun pixelFont() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        sheet("pixel", PanelThemes.resolve(PanelThemeId.DARK), PanelStyle.VOIMA, PanelFont.PIXELIFY)
        Board(PanelThemes.resolve(PanelThemeId.STOCK_LIGHT), PanelStyle.AYN, PanelFont.PIXELIFY).apply {
            view.show(KeyboardMode.TYPE, false)
            typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true, enter = EnterAction.SEARCH), ""); save("pixel-light-letters")
            typist.useLayouts(TypingLayouts(switches = true, russian = true)); typist.shiftDown(0); typist.shiftUp(); save("pixel-light-russian")
        }
    }

    /** The keyboard's own accents: one of the panel's on a theme that has another. */
    @Test fun ownAccents() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val pink = PanelThemes.ACCENT_PRESETS.last().color
        for (id in listOf(PanelThemeId.STOCK_LIGHT, PanelThemeId.FOREST)) sheet("own-$id", PanelThemes.withAccent(PanelThemes.resolve(id), pink), PanelStyle.VOIMA).apply {
            view.show(KeyboardMode.TOUCHPAD, false); save("own-$id-touchpad")
            view.twoPads = true; save("own-$id-touchpad-two")
        }
    }
}
