package fi.voima.thor.panel.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.controls.PanelPrefs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelWallpaperTest {
    @Test fun importKeepsLastGoodCopyUntilRemoved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PanelPrefs(context)
        val photo = File(context.cacheDir, "photo.png")
        val copy = File(context.noBackupFilesDir, "panel-wallpaper.jpg")
        val bitmap = Bitmap.createBitmap(2600, 2160, Bitmap.Config.ARGB_8888)
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        PanelWallpaper.replace(context, prefs, Uri.fromFile(photo))
        photo.delete()
        val version = prefs.getLong(PanelWallpaper.VERSION, 0)
        assertTrue(version > 0)
        assertTrue(runCatching { PanelWallpaper.replace(context, prefs, Uri.fromFile(photo)) }.isFailure)
        assertEquals(version, prefs.getLong(PanelWallpaper.VERSION, 0))
        val saved = BitmapFactory.decodeFile(copy.path)
        assertEquals(1240, saved.width)
        assertEquals(1080, saved.height)
        PanelWallpaper.replace(context, prefs, null)
        assertFalse(copy.exists())
        assertEquals(0L, prefs.getLong(PanelWallpaper.VERSION, -1))
    }

    /** One of Voimathor's own is drawn from its name alone, and a photo after it starts softened again. */
    @Test fun aPresetNeedsNoFile() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PanelPrefs(context)
        val photo = File(context.cacheDir, "photo.png")
        Bitmap.createBitmap(1240, 1080, Bitmap.Config.ARGB_8888).also { b -> photo.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        PanelWallpaper.replace(context, prefs, Uri.fromFile(photo))
        WallpaperPreset.entries.forEach { preset ->
            PanelWallpaper.pick(context, prefs, preset)
            val version = prefs.getLong(PanelWallpaper.VERSION, 0)
            assertEquals(preset, WallpaperPreset.of(version))
            val drawn = PanelWallpaper.load(context, version)!!
            assertEquals(1240 to 1080, drawn.width to drawn.height)
            assertEquals("no hole in ${preset.name}", 255, Color.alpha(drawn.getPixel(620, 1070)))
        }
        assertFalse(File(context.noBackupFilesDir, "panel-wallpaper.jpg").exists())
        assertFalse(prefs.getBoolean(PanelWallpaper.SOFTEN, true))
        PanelWallpaper.replace(context, prefs, Uri.fromFile(photo))
        assertEquals(null, WallpaperPreset.of(prefs.getLong(PanelWallpaper.VERSION, 0)))
        assertTrue(prefs.getLong(PanelWallpaper.VERSION, 0) > 0)
        assertTrue(prefs.getBoolean(PanelWallpaper.SOFTEN, false))
        PanelWallpaper.replace(context, prefs, null)
    }

    /** Opening the panel again soon shows the photo at once, and a new photo is never mistaken for a removed one. */
    @Test fun aPhotoIsDecodedOnceWhileItIsInMemory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PanelPrefs(context)
        suspend fun choose(color: Int): Long {
            val photo = File(context.cacheDir, "photo-$color.png")
            val bitmap = Bitmap.createBitmap(1240, 1080, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            PanelWallpaper.replace(context, prefs, Uri.fromFile(photo))
            return prefs.getLong(PanelWallpaper.VERSION, 0)
        }
        PanelWallpaper.replace(context, prefs, null)
        val version = choose(Color.RED)
        val first = PanelWallpaper.load(context, version)!!
        assertSame(first, PanelWallpaper.load(context, version))

        PanelWallpaper.replace(context, prefs, null)
        assertEquals("the number is used again", version, choose(Color.BLUE))
        val second = PanelWallpaper.load(context, version)!!
        assertNotSame(first, second)
        assertTrue(Color.blue(second.getPixel(600, 500)) > 200)
    }
}
