package fi.voima.thor.panel.keyboard

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.net.Uri
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ClipboardPasteTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun sensitiveClip(text: String): ClipData {
        val clip = ClipData.newPlainText("pw", text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        return clip
    }

    @Test fun readsPlainTextAndMasksSensitiveClips() {
        val plain = ClipboardClip.from(ClipData.newPlainText("code", "  482\n910  "))
        assertNotNull(plain)
        assertEquals("  482\n910  ", plain!!.text)
        assertFalse(plain.sensitive)
        assertEquals("482 910", plain.preview())
        assertFalse("toString never leaks text", "482" in plain.toString())

        val secret = ClipboardClip.from(sensitiveClip("hunter2"))
        assertNotNull(secret)
        assertTrue(secret!!.sensitive)
        assertEquals(ClipboardClip.HIDDEN, secret.preview())
        assertFalse("preview never leaks secret", "hunter2" in secret.preview())
        assertFalse("toString never leaks secret", "hunter2" in secret.toString())
    }

    @Test fun ignoresBlankImagesAndHugeClips() {
        assertNull(ClipboardClip.from(null))
        assertNull(ClipboardClip.from(ClipData.newPlainText("empty", "   \n\t ")))
        assertNull(ClipboardClip.from(ClipData.newRawUri("img", Uri.parse("content://media/1"))))
        assertNull(ClipboardClip.from(ClipData.newPlainText("big", "a".repeat(20_000))))
    }

    @Test fun oneTapPastesAndDisappearsAndTypingDismissesIt() {
        val out = StringBuilder()
        val typist = Typist(object : TypingSink {
            override fun commit(text: String) { out.append(text) }
            override fun deleteBefore(count: Int) { out.setLength(out.length - count) }
            override fun backspace(count: Int) { if (out.isNotEmpty()) out.setLength(out.length - 1) }
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        })
        val touches = KeyTouches(typist, object : KeyActions {
            override fun mode(mode: KeyboardMode) = Unit
            override fun close() = Unit
            override fun key(scan: Int, down: Boolean) = Unit
            override fun button(button: Int, down: Boolean) = Unit
            override fun cursor(step: Int) = Unit
        }, object : KeyTimer {
            override fun after(ms: Long, block: () -> Unit) = KeyTimer.Cancel { }
        })

        typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true), "")
        typist.offerPaste(ClipboardClip("https://example.org", sensitive = false))
        val layout = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true, paste = true)
        val pasteKey = layout.keys.first { it.act == KeyAct.Paste }
        touches.down(0, pasteKey, pasteKey.centerX, 0)
        touches.up(0, 50)
        assertEquals("https://example.org", out.toString())
        assertNull("gone after pick", typist.paste)
        // Re-offering non-fresh clip doesn't resurrect it in the same field.
        typist.offerPaste(ClipboardClip("https://example.org", sensitive = false), fresh = false)
        assertNull(typist.paste)

        // Fresh copy re-offers, and starting to type clears it.
        typist.offerPaste(ClipboardClip("new-code", sensitive = false), fresh = true)
        assertNotNull(typist.paste)
        typist.type("a")
        assertNull("gone once typing starts", typist.paste)

        // Dismiss button clears it too.
        typist.offerPaste(ClipboardClip("another", sensitive = false), fresh = true)
        val dismissKey = layout.keys.first { it.act == KeyAct.DismissPaste }
        touches.down(0, dismissKey, dismissKey.centerX, 100)
        touches.up(0, 140)
        assertNull(typist.paste)
    }

    @Test fun sensitivePasteLeavesNoTraceInTypist() {
        val out = StringBuilder()
        val typist = Typist(object : TypingSink {
            override fun commit(text: String) { out.append(text) }
            override fun deleteBefore(count: Int) = Unit
            override fun backspace(count: Int) = Unit
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        })
        typist.start(TextFieldInfo(FieldKind.TEXT), "")
        typist.offerPaste(ClipboardClip("top-secret-pw", sensitive = true))
        typist.paste()
        assertEquals("top-secret-pw", out.toString())
        assertNull(typist.paste)
        val held = Typist::class.java.declaredFields.map { it.isAccessible = true; it.get(typist)?.toString().orEmpty() }
        assertFalse(held.any { "top-secret-pw" in it })
    }

    @Test fun notOfferedWithoutATextFieldAndReadsSystemClipboard() {
        val typist = Typist(object : TypingSink {
            override fun commit(text: String) = Unit
            override fun deleteBefore(count: Int) = Unit
            override fun backspace(count: Int) = Unit
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        })
        typist.start(TextFieldInfo(FieldKind.NONE), "")
        typist.offerPaste(ClipboardClip("abc", sensitive = false), fresh = true)
        assertNull(typist.paste)

        val cm = app.getSystemService(ClipboardManager::class.java)!!
        cm.setPrimaryClip(sensitiveClip("my-secret"))
        val read = ClipboardClip.read(app)
        assertNotNull(read)
        assertTrue(read!!.sensitive)
        assertEquals(ClipboardClip.HIDDEN, read.preview())
    }

    @Test fun pasteStripFitsLowAndFullLayouts() {
        for (page in listOf(TypePage.LETTERS, TypePage.NUMBERS)) {
            val full = KeyboardLayouts.type(page, FieldKind.PASSWORD, suggest = false, paste = true)
            val low = KeyboardLayouts.low(page, FieldKind.PASSWORD, suggest = false, paste = true)
            for (layout in listOf(full, low)) {
                val p = layout.keys.first { it.act == KeyAct.Paste }
                val d = layout.keys.first { it.act == KeyAct.DismissPaste }
                assertTrue(p.right < d.x)
                assertEquals(p, layout.keyAt(p.centerX, p.y + p.h / 2))
                assertEquals(d, layout.keyAt(d.centerX, d.y + d.h / 2))
            }
        }
    }
}
