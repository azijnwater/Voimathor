package fi.voima.thor.core

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TextFilesTest {
    /** Opens its file as Android's document providers do: shortened first only when the mode asks for it. */
    class Documents : ContentProvider() {
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val flags = ParcelFileDescriptor.parseMode(mode)
            if (flags and ParcelFileDescriptor.MODE_TRUNCATE != 0) RandomAccessFile(file, "rw").use { it.setLength(0) }
            return ParcelFileDescriptor.open(file, flags and ParcelFileDescriptor.MODE_TRUNCATE.inv())
        }
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
        override fun getType(uri: Uri) = null
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    @Test fun savingOverALongerFileLeavesNothingOfIt() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Robolectric.setupContentProvider(Documents::class.java, "documents")
        file.writeText("""{"old":"a much longer backup"}""")
        ctx.contentResolver.replaceText(Uri.parse("content://documents/1"), """{"new":1}""")
        assertEquals("""{"new":1}""", file.readText())
    }

    @Test fun aPickedFileIsReadWholeUnlessItIsTooLargeToBeOurs() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Robolectric.setupContentProvider(Documents::class.java, "documents")
        val uri = Uri.parse("content://documents/1")
        val largest = "é" + "x".repeat((1 shl 20) - 2)
        file.writeText(largest)
        assertEquals(largest, ctx.contentResolver.readPickedText(uri))
        file.writeText(largest + "x")
        assertNull(ctx.contentResolver.readPickedText(uri))
    }

    private companion object {
        val file: File = File.createTempFile("voima", ".json").apply { deleteOnExit() }
    }
}
