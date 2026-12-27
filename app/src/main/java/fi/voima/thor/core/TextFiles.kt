package fi.voima.thor.core

import android.content.ContentResolver
import android.net.Uri
import java.io.InputStream

/**
 * Makes [text] all that the picked file holds. The mode is named because the default one keeps what a longer file had
 * after it, so a backup saved over an older one was no longer valid JSON. Throws when it can't be written.
 */
fun ContentResolver.replaceText(uri: Uri, text: String) {
    val out = openOutputStream(uri, "wt") ?: error("Could not open file for writing.")
    out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
}

/** Far above any settings file, far below what a wrongly picked video would take in memory. */
private const val MAX_PICKED_BYTES = 1 shl 20

/** What the picked file holds, or null when it is too large to be one of ours. Throws when it can't be read. */
fun ContentResolver.readPickedText(uri: Uri): String? {
    val input = openInputStream(uri) ?: error("Could not open file for reading.")
    return input.readText(MAX_PICKED_BYTES)
}

/** All of the stream as text, or null when it is over [maxBytes]; no more than that is ever read. Closes it. */
internal fun InputStream.readText(maxBytes: Int): String? {
    val bytes = use { it.readNBytes(maxBytes + 1) }
    return if (bytes.size > maxBytes) null else bytes.toString(Charsets.UTF_8)
}
