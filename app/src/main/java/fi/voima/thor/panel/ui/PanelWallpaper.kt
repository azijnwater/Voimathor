package fi.voima.thor.panel.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.controls.PanelPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil

internal object PanelWallpaper {
    const val VERSION = "wallpaper_version"
    const val SOFTEN = "wallpaper_soften"
    private const val WIDTH = 1240
    private const val HEIGHT = 1080

    private fun file(context: Context) = File(context.noBackupFilesDir, "panel-wallpaper.jpg")

    suspend fun replace(context: Context, prefs: PanelPrefs, uri: Uri?) = withContext(prefs.writeDispatcher) {
        val target = AtomicFile(file(context))
        if (uri == null) {
            target.delete()
            prefs.putLong(VERSION, 0)
            return@withContext
        }
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val scale = maxOf(WIDTH.toDouble() / w, HEIGHT.toDouble() / h).coerceAtMost(1.0)
            val width = ceil(w * scale).toInt()
            val height = ceil(h * scale).toInt()
            val x = (width - WIDTH).coerceAtLeast(0) / 2
            val y = (height - HEIGHT).coerceAtLeast(0) / 2
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(width, height)
            decoder.crop = Rect(x, y, x + minOf(WIDTH, width), y + minOf(HEIGHT, height))
        }
        val stream = target.startWrite()
        try {
            check(image.compress(Bitmap.CompressFormat.JPEG, 92, stream))
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        } finally {
            image.recycle()
        }
        prefs.putLong(VERSION, prefs.getLong(VERSION, 0) + 1)
    }

    /**
     * Records the wallpaper as it is now, photo included, and returns what puts it back. Setup's Skip uses it, so a
     * photo picked on a skipped step leaves the one before in place.
     */
    fun snapshot(context: Context, prefs: PanelPrefs): () -> Unit {
        val photo = runCatching { file(context).takeIf { it.exists() }?.readBytes() }.getOrNull()
        val version = prefs.getLong(VERSION, 0)
        val soften = prefs.getBoolean(SOFTEN, true)
        return {
            prefs.writeAsync {
                val target = AtomicFile(file(context))
                if (photo == null || version == 0L) {
                    target.delete()
                    prefs.putLong(VERSION, 0)
                } else {
                    val stream = target.startWrite()
                    runCatching { stream.write(photo); target.finishWrite(stream) }.onFailure { target.failWrite(stream) }
                    // A new version makes the panel load the photo again.
                    prefs.putLong(VERSION, prefs.getLong(VERSION, 0) + 1)
                }
                prefs.putBoolean(SOFTEN, soften)
            }
        }
    }

    @Composable
    fun Background(version: Long, soften: Boolean, surface: Color, opacity: Float, blurPercent: Int) {
        val context = LocalContext.current
        val image by produceState<Bitmap?>(null, version) {
            value = withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(file(context).path) }.getOrNull()
            }
        }
        val bitmap = image ?: return
        val full = Modifier.fillMaxSize()
        val radius = if (soften) (blurPercent * 0.15f).dp else 0.dp
        Image(bitmap.asImageBitmap(), null, full.blur(radius), contentScale = ContentScale.Crop)
        val tint = opacity * if (soften) 0.24f else 0.10f
        val statusHeight = with(LocalDensity.current) { 50.tdp.toPx() }
        Box(full.background(Brush.verticalGradient(
            0.64f to surface.copy(alpha = 0.76f),
            1f to surface.copy(alpha = tint),
            endY = statusHeight,
        )))
    }
}
