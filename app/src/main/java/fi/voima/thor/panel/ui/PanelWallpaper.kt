package fi.voima.thor.panel.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.AtomicFile
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import fi.voima.thor.R
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.ui.setup.SetupScene
import fi.voima.thor.ui.setup.drawStill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import kotlin.math.ceil

/** Voimathor's own wallpapers. They are drawn when needed, so no file is kept. [id] is what the settings store. */
internal enum class WallpaperPreset(val id: Int, val scene: SetupScene, @StringRes val label: Int) {
    COAST(1, SetupScene.COAST, R.string.wallpaper_coast),
    PEAKS(2, SetupScene.PEAKS, R.string.wallpaper_mountains),
    UNDERWATER(3, SetupScene.UNDERWATER, R.string.wallpaper_under_water),
    SUNSET(4, SetupScene.SUNSET, R.string.wallpaper_sunset),
    LIGHTS(5, SetupScene.GLOW, R.string.wallpaper_northern_lights),
    NIGHT(6, SetupScene.NIGHT, R.string.wallpaper_night);

    fun DrawScope.draw() { drawStill(scene) }

    companion object {
        fun of(version: Long) = entries.firstOrNull { -it.id.toLong() == version }
    }
}

internal object PanelWallpaper {
    /** 0 without a wallpaper, above 0 the count of photos so far, under 0 the [WallpaperPreset] with that id. */
    const val VERSION = "wallpaper_version"
    const val SOFTEN = "wallpaper_soften"
    private const val WIDTH = 1240
    private const val HEIGHT = 1080

    private fun file(context: Context) = File(context.noBackupFilesDir, "panel-wallpaper.jpg")
    private fun keptFile(context: Context) = File(context.noBackupFilesDir, "panel-wallpaper-before.jpg")

    /**
     * The last photo shown, for a panel that is opened again soon. Weak: a closed panel must not hold on to 5 MB, and until
     * the next garbage collection the bitmap is there anyway.
     */
    @Volatile private var recent: Pair<Long, WeakReference<Bitmap>>? = null

    private fun recent(version: Long): Bitmap? = recent?.takeIf { it.first == version }?.second?.get()

    internal fun load(context: Context, version: Long): Bitmap? = recent(version)
        ?: (WallpaperPreset.of(version)?.let(::render) ?: runCatching { BitmapFactory.decodeFile(file(context).path) }.getOrNull())
            ?.also { recent = version to WeakReference(it) }

    private fun render(preset: WallpaperPreset): Bitmap {
        val image = ImageBitmap(WIDTH, HEIGHT)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(WIDTH.toFloat(), HEIGHT.toFloat())) {
            with(preset) { draw() }
        }
        return image.asAndroidBitmap()
    }

    /** A drawing is shown sharp, a photo softened, until the player says otherwise. */
    fun pick(context: Context, prefs: PanelPrefs, preset: WallpaperPreset) {
        if (prefs.getLong(VERSION, 0) >= 0) prefs.putBoolean(SOFTEN, false)
        prefs.putLong(VERSION, -preset.id.toLong())
        AtomicFile(file(context)).delete()
    }

    fun remove(context: Context, prefs: PanelPrefs) {
        // A removed photo gives its version to the next one.
        recent = null
        AtomicFile(file(context)).delete()
        prefs.putLong(VERSION, 0)
    }

    /** Tells the photo from any other, null without one. [VERSION] can't: it starts again after [remove] and [pick]. */
    @WorkerThread
    fun photoId(context: Context, prefs: PanelPrefs): Long? =
        file(context).takeIf { prefs.getLong(VERSION, 0) > 0 && it.exists() }?.let { CRC32().apply { update(it.readBytes()) }.value }

    /** Keeps a copy of the photo for [bringBackPhoto], as [pick] and [remove] delete it. */
    fun keepPhoto(context: Context) {
        val photo = file(context)
        if (photo.exists()) photo.copyTo(keptFile(context), overwrite = true)
    }

    /** Shows the kept photo again, under a new version so that no picture held in memory passes for it. */
    fun bringBackPhoto(context: Context, prefs: PanelPrefs) {
        val kept = keptFile(context)
        if (!kept.exists()) return
        Files.move(kept.toPath(), file(context).toPath(), StandardCopyOption.REPLACE_EXISTING)
        recent = null
        prefs.putLong(VERSION, prefs.getLong(VERSION, 0).coerceAtLeast(0) + 1)
    }

    suspend fun replace(context: Context, prefs: PanelPrefs, uri: Uri?) = withContext(prefs.writeDispatcher) {
        if (uri == null) {
            remove(context, prefs)
            return@withContext
        }
        recent = null
        val target = AtomicFile(file(context))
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
        val before = prefs.getLong(VERSION, 0)
        if (before < 0) prefs.putBoolean(SOFTEN, true)
        prefs.putLong(VERSION, before.coerceAtLeast(0) + 1)
    }

    @Composable
    fun Background(version: Long, soften: Boolean, surface: Color, opacity: Float, blurPercent: Int) {
        val context = LocalContext.current
        val image by produceState(remember { recent(version) }, version) {
            value = recent(version) ?: withContext(Dispatchers.IO) { load(context, version) }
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
