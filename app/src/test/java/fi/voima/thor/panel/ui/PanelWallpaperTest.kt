package fi.voima.thor.panel.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.controls.PanelPrefs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
