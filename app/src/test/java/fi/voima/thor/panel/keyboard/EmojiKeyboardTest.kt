package fi.voima.thor.panel.keyboard

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EmojiKeyboardTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun clearRecents() {
        app.getSharedPreferences("voima_emoji", Application.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun emojiKeyAppearsOnlyInTextFields() {
        for (kind in FieldKind.entries) {
            val emoji = KeyAct.Page(TypePage.EMOJI)
            assertEquals("kind=$kind", kind == FieldKind.TEXT, KeyboardLayouts.type(TypePage.LETTERS, kind, suggest = true).bar.any { it.act == emoji })
            assertEquals("low, kind=$kind", kind == FieldKind.TEXT, KeyboardLayouts.low(TypePage.LETTERS, kind, suggest = true).keys.any { it.act == emoji })
        }
    }

    @Test fun emojiPageAndCommitBlockedOutsideTextFields() {
        val out = StringBuilder()
        val keys = mutableListOf<Int>()
        val typist = Typist(object : TypingSink {
            override fun commit(text: String) { out.append(text) }
            override fun deleteBefore(count: Int) = Unit
            override fun backspace(count: Int) = Unit
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) { if (down) keys += scan }
        })
        for (kind in FieldKind.entries.filter { it != FieldKind.TEXT }) {
            typist.start(TextFieldInfo(kind), "")
            typist.show(TypePage.EMOJI)
            assertFalse("kind=$kind", typist.page == TypePage.EMOJI)
            typist.emoji("😀")
            assertEquals("kind=$kind", "", out.toString())
            assertTrue("kind=$kind", keys.isEmpty())
        }
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        typist.show(TypePage.EMOJI)
        assertEquals(TypePage.EMOJI, typist.page)
        typist.emoji("🦭")
        assertEquals("🦭", out.toString())
    }

    @Test fun backspaceDeletesWholeMultiPartEmojis() {
        val samples = listOf(
            "😀",
            "👍🏽",
            "❤️",
            "✌️",
            "1️⃣",
            "👨‍👩‍👧‍👦",
            "🧑🏽‍🤝‍🧑🏻",
            "🏳️‍🌈",
            "🏴󠁧󠁢󠁥󠁮󠁧󠁿",
        )
        val out = StringBuilder()
        val typist = Typist(object : TypingSink {
            override fun commit(text: String) { out.append(text) }
            override fun deleteBefore(count: Int) { out.setLength(out.length - count) }
            override fun backspace(count: Int) { out.setLength(out.length - maxOf(1, count)) }
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        })
        for (emoji in samples) {
            out.clear()
            typist.start(TextFieldInfo(FieldKind.TEXT), "")
            typist.type("x")
            typist.emoji(emoji)
            assertEquals("x$emoji", out.toString())
            typist.backspace()
            assertEquals("failed for $emoji", "x", out.toString())
        }

        // Two flags in a row: Backspace removes only the last flag pair.
        out.clear()
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        typist.emoji("🇳🇱")
        typist.emoji("🇩🇪")
        typist.backspace()
        assertEquals("🇳🇱", out.toString())
        typist.backspace()
        assertEquals("", out.toString())
    }

    @Test fun catalogFiltersUnsupportedGlyphsAndBuildsSkinTones() {
        val raw = """
            #smileys
            😀 🥰
            #people
            👍* ✌️*
        """.trimIndent()
        val supported = setOf("😀", "👍", "👍🏻", "👍🏿", "✌️", "✌🏻")
        val catalog = EmojiCatalog.parse(raw) { it in supported }
        assertEquals(listOf("😀"), catalog.items(EmojiGroup.SMILEYS, emptyList()).map { it.glyph })
        val people = catalog.items(EmojiGroup.PEOPLE, emptyList())
        assertEquals(listOf("👍", "✌️"), people.map { it.glyph })
        assertEquals(listOf("👍", "👍🏻", "👍🏿"), people[0].skinTones)
        assertEquals(listOf("✌️", "✌🏻"), people[1].skinTones)
    }

    @Test fun catalogAssetLoadsAllGroupsAndRecentsStayOrdered() {
        val catalog = EmojiCatalog.load(app)
        for (group in EmojiGroup.entries.filter { it != EmojiGroup.RECENTS }) {
            assertTrue("group $group should not be empty", catalog.items(group, emptyList()).isNotEmpty())
        }
        val recents = EmojiRecents(app)
        assertTrue(recents.list().isEmpty())
        recents.record("😀")
        recents.record("🦭")
        recents.record("😀")
        assertEquals(listOf("😀", "🦭"), recents.list())
        // Persisted across a fresh reader.
        assertEquals(listOf("😀", "🦭"), EmojiRecents(app).list())
        // Capped at LIMIT.
        repeat(40) { i -> recents.record("e$i") }
        assertEquals(EmojiRecents.LIMIT, recents.list().size)
        assertEquals("e39", recents.list().first())
    }

    /** The low keys stay with the input method while the full keyboard is used. */
    @Test fun theLastUsedEmojisOfBothKeyboardsAreKept() {
        val low = EmojiRecents(app)
        val full = EmojiRecents(app)
        low.record("😀")
        full.record("🦭")
        low.record("👍")
        assertEquals(listOf("👍", "🦭", "😀"), full.list())
    }

    @Test fun emojiCatalogLoadsLazilyOnlyWhenEmojiPageOpensAndSupportsTapHoldAndScroll() {
        val out = StringBuilder()
        var holdNow: (() -> Unit)? = null
        lateinit var view: KeyboardView
        val typist = Typist(object : TypingSink {
            override fun commit(text: String) { out.append(text) }
            override fun deleteBefore(count: Int) = Unit
            override fun backspace(count: Int) = Unit
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        }) { runCatching { view.refresh() } }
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
        view = KeyboardView(
            app,
            KeyboardLook(app, PanelThemes.resolve(PanelThemeId.DARK), PanelStyle.VOIMA, PanelFont.STYLE),
            typist,
            { touches },
            pad,
        ).apply {
            measure(View.MeasureSpec.makeMeasureSpec(1240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            layout(0, 0, 1240, 1080)
        }
        typist.onEmojiUsed = { view.recordEmoji(it) }
        view.show(KeyboardMode.TYPE, animate = false)
        typist.start(TextFieldInfo(FieldKind.TEXT), "")

        assertNull("catalog must stay unloaded before opening emojis", ReflectionHelpers.getField<EmojiCatalog?>(view, "emojiCatalog"))

        typist.show(TypePage.EMOJI)
        assertNotNull("catalog loads when emoji page opens", ReflectionHelpers.getField<EmojiCatalog?>(view, "emojiCatalog"))
        assertEquals(EmojiGroup.SMILEYS, view.emojiGroup)

        // Tap first emoji in Smileys grid.
        val grid = KeyboardLayouts.emojiGrid(low = false)
        val t = SystemClock.uptimeMillis()
        view.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, grid[0] + 60f, grid[1] + 50f, 0))
        view.onTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, grid[0] + 60f, grid[1] + 50f, 0))
        assertEquals("😀", out.toString())

        // Drag vertically to scroll without inserting another emoji.
        view.onTouchEvent(MotionEvent.obtain(t + 100, t + 100, MotionEvent.ACTION_DOWN, grid[0] + 60f, grid[1] + 300f, 0))
        view.onTouchEvent(MotionEvent.obtain(t + 100, t + 120, MotionEvent.ACTION_MOVE, grid[0] + 60f, grid[1] + 150f, 0))
        view.onTouchEvent(MotionEvent.obtain(t + 100, t + 140, MotionEvent.ACTION_UP, grid[0] + 60f, grid[1] + 150f, 0))
        assertEquals("scroll must not insert", "😀", out.toString())
        assertTrue(ReflectionHelpers.getField<Float>(view, "emojiScroll") > 0f)

        // Hold first People emoji (👋*) and slide to pick a skin tone.
        view.showEmojiGroup(EmojiGroup.PEOPLE)
        holdNow = null
        view.onTouchEvent(MotionEvent.obtain(t + 200, t + 200, MotionEvent.ACTION_DOWN, grid[0] + 60f, grid[1] + 50f, 0))
        assertNotNull("skin-tone hold scheduled", holdNow)
        holdNow!!.invoke()
        val p = touches.pressed.single()
        val secondX = KeyTouches.alternatesLeft(p.key) + 1.5f * KeyTouches.ALTERNATE_WIDTH
        view.onTouchEvent(MotionEvent.obtain(t + 200, t + 550, MotionEvent.ACTION_MOVE, secondX, grid[1] + 50f, 0))
        view.onTouchEvent(MotionEvent.obtain(t + 200, t + 580, MotionEvent.ACTION_UP, secondX, grid[1] + 50f, 0))
        assertEquals("😀👋🏻", out.toString())

        // Reopening emoji page lands on Recents with last used first.
        typist.show(TypePage.LETTERS)
        typist.show(TypePage.EMOJI)
        assertEquals(EmojiGroup.RECENTS, view.emojiGroup)
        assertEquals(listOf("👋🏻", "😀"), EmojiRecents(app).list())
    }
}
