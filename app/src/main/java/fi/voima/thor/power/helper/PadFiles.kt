package fi.voima.thor.power.helper

import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Opens event nodes for [ButtonWatcher] with a mask that lets only keys and the d-pad's two axes through. A stick in use sends up to 1000
 * packets a second, and without the mask each one wakes the reader. The mask belongs to the open file, so the game and
 * everything else that reads the gamepad still get all of it.
 *
 * When [load] or [mask] fails, the reader gets every event and skips what isn't a key. [mask] returns 0 or an errno.
 */
class PadFiles(
    private val load: () -> Unit,
    private val mask: (FileInputStream) -> Int,
    private val warn: (String) -> Unit,
    private val openFile: (String) -> FileInputStream = { FileInputStream(it) },
) {
    private val loaded by lazy { runCatching(load).onFailure { warnOnce("$it") }.isSuccess }
    private var warned = false

    @Synchronized fun open(node: String): InputStream {
        val file = openFile(node)
        if (loaded) {
            runCatching { mask(file) }
                .onSuccess { if (it != 0) warnOnce("$node, errno $it") }
                .onFailure { warnOnce("$node, $it") }
        }
        return file
    }

    private fun warnOnce(why: String) {
        if (warned) return
        warned = true
        warn("reading every gamepad event, not just the buttons: $why")
    }
}

/** The ioctl behind [PadFiles], in `voima_input.cpp`. */
object KeyMask {
    /** By its full path: a process started with `app_process` doesn't search the app's library folder. */
    fun load(libraryDir: String) = System.load(File(libraryDir, "libvoima_input.so").path)

    /** The copy shares the open file, and the mask with it. A [FileInputStream] doesn't give its number. */
    fun set(file: FileInputStream): Int = ParcelFileDescriptor.dup(file.fd).use { set(it.fd) }

    private external fun set(fd: Int): Int
}
