package fi.voima.thor.panel.media

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class IslandArtTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val empty = MediaMetadata.Builder().build()
    private val cover = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
    private val published = mutableListOf<Bitmap?>()

    @Test fun missingUpdatesKeepCoverUntilReplacementOrConfirmedAbsence() = runTest {
        val art = IslandArt<String>(context.contentResolver, 144, this, StandardTestDispatcher(testScheduler)) { published.add(it) }
        listOf(MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            .forEachIndexed { index, key ->
                art.update(key, empty)
                advanceTimeBy(1_500)
                assertEquals(index, published.size)
                art.update(key, MediaMetadata.Builder().putBitmap(key, cover).build())
                advanceUntilIdle()
                assertEquals(144, published.last()?.width)
                assertEquals(96, published.last()?.height)
                art.update(key, empty)
                advanceUntilIdle()
                assertEquals(index + 1, published.size)
            }
        art.update("spoken", empty)
        advanceUntilIdle()
        assertEquals(4, published.size)
        assertEquals(null, published.last())
    }

    @Test fun skipAndCloseCancelPendingResults() = runTest {
        val art = IslandArt<String>(context.contentResolver, 144, this, StandardTestDispatcher(testScheduler)) { published.add(it) }
        val next = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        art.update("a", empty)
        runCurrent()
        art.update("b", MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, next).build())
        advanceUntilIdle()
        art.update("c", empty)
        runCurrent()
        art.clear()
        advanceUntilIdle()
        assertSame(next, published.single())
    }

    @Test fun contentUrisAreDecodedAtCoverSize() = runTest {
        Robolectric.setupContentProvider(CoverProvider::class.java, "test.cover")
        val art = IslandArt<String>(context.contentResolver, 72, this, StandardTestDispatcher(testScheduler)) { published.add(it) }
        listOf(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_ART_URI,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI).forEach { key ->
            art.update(key, MediaMetadata.Builder().putString(key, "content://test.cover/image").build())
            advanceUntilIdle()
            assertEquals(72, published.last()?.width)
        }
        assertEquals(3, published.size)
    }

    @Test fun resentCoverForTheSameTrackIsNotPublishedAgain() = runTest {
        val art = IslandArt<String>(context.contentResolver, 144, this, StandardTestDispatcher(testScheduler)) { published.add(it) }
        repeat(3) {
            art.update("song", MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, cover).build(), metadataChanged = true)
            advanceUntilIdle()
        }
        assertEquals(1, published.size)
    }

    class CoverProvider : ContentProvider() {
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = File(requireNotNull(context).cacheDir, "cover.png")
            file.outputStream().use { out -> javaClass.getResourceAsStream("/island-cover.png")!!.use { it.copyTo(out) } }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri) = "image/png"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }
}
