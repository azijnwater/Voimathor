package fi.voima.thor.panel.keyboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context

/**
 * The text copied last, ready for one tap in the strip. Held only while offered, never saved or logged.
 * When [sensitive] is true, [preview] never reveals [text].
 */
data class ClipboardClip(
    val text: String,
    val sensitive: Boolean,
) {
    /** Single-line text for the strip, or bullets when Android marked the clip as sensitive. */
    fun preview(maxChars: Int = PREVIEW_LIMIT): String {
        if (sensitive) return HIDDEN
        val flat = buildString {
            var space = false
            for (c in text.trim()) {
                if (c.isWhitespace()) {
                    if (!space) append(' ')
                    space = true
                } else {
                    append(c)
                    space = false
                }
            }
        }
        return if (flat.length <= maxChars) flat else flat.take(maxChars - 1).trimEnd() + "…"
    }

    override fun toString(): String = "ClipboardClip(sensitive=$sensitive)"

    companion object {
        const val HIDDEN = "••••••"
        const val PREVIEW_LIMIT = 42
        private const val MAX_PASTE_CHARS = 10_000

        /** Reads [clip] if it holds plain text. Images, URIs, blank and overly large clips return null. */
        fun from(clip: ClipData?): ClipboardClip? {
            if (clip == null || clip.itemCount == 0) return null
            val text = clip.getItemAt(0)?.text?.toString() ?: return null
            if (text.isBlank() || text.length > MAX_PASTE_CHARS) return null
            val sensitive = clip.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
            return ClipboardClip(text, sensitive)
        }

        fun read(context: Context): ClipboardClip? = runCatching {
            from(context.getSystemService(ClipboardManager::class.java)?.primaryClip)
        }.getOrNull()
    }
}
