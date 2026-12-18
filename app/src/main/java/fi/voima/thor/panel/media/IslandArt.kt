package fi.voima.thor.panel.media

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadata
import android.net.Uri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class IslandArt<T : Any>(
    private val resolver: ContentResolver,
    private val edge: Int,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val publish: (Bitmap?) -> Unit,
) {
    var key: T? = null
        private set
    private var loaded = false
    private var job: Job? = null
    private var source: List<Uri>? = null
    private var shown: Bitmap? = null

    fun clear() {
        job?.cancel()
        job = null
        source = null
        shown = null
        key = null
        loaded = false
    }

    fun update(track: T, metadata: MediaMetadata, metadataChanged: Boolean = false) {
        if (key != track) {
            clear()
            key = track
        }
        if (loaded && !metadataChanged) return
        val bitmap = sequenceOf(
            MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON,
        ).mapNotNull(metadata::getBitmap).firstOrNull { !it.isRecycled }
            ?: metadata.description.iconBitmap?.takeUnless { it.isRecycled }
        val uris = listOfNotNull(
            metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)?.let(Uri::parse),
            metadata.getString(MediaMetadata.METADATA_KEY_ART_URI)?.let(Uri::parse),
            metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)?.let(Uri::parse),
            metadata.description.iconUri,
        ).distinct()
        if (bitmap == null) {
            if (uris.isEmpty() && job != null) return
            if (uris == source && (loaded || !metadataChanged || job?.isActive == true)) return
        } else if (job?.isActive == true && source == null && !metadataChanged) return
        job?.cancel()
        source = uris.takeIf { bitmap == null }
        job = scope.launch {
            val art = if (bitmap == null && uris.isEmpty()) null else withContext(io) {
                bitmap?.let {
                    val size = maxOf(it.width, it.height)
                    if (size <= edge) it else Bitmap.createScaledBitmap(
                        it, (it.width * edge / size).coerceAtLeast(1), (it.height * edge / size).coerceAtLeast(1), true,
                    )
                } ?: uris.firstNotNullOfOrNull { decode(it) }
            }
            // Players often send the title first and a separate metadata update with the cover.
            if (art == null && loaded) return@launch
            if (art == null) delay(2_000)
            loaded = art != null
            // Players resend the same cover with every metadata update; republishing it replays the crossfade.
            val last = shown
            if (art != null && last != null && !last.isRecycled && art.sameAs(last)) return@launch
            shown = art
            publish(art)
        }
    }

    private fun decode(uri: Uri): Bitmap? {
        when (uri.scheme) {
            ContentResolver.SCHEME_CONTENT, ContentResolver.SCHEME_ANDROID_RESOURCE, ContentResolver.SCHEME_FILE -> Unit
            else -> return null
        }
        return runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val size = maxOf(info.size.width, info.size.height)
                if (size > edge) decoder.setTargetSize(
                    (info.size.width * edge / size).coerceAtLeast(1), (info.size.height * edge / size).coerceAtLeast(1),
                )
            }
        }.getOrNull()
    }
}
