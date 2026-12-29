package fi.voima.thor.panel.root

import android.os.ParcelFileDescriptor
import android.util.Log
import fi.voima.thor.power.helper.KeyMask
import java.io.File

/** Whether a finger is on the top screen, and where in the touchscreen's own measures. */
internal sealed interface Finger {
    data class Down(val x: Int, val y: Int) : Finger
    data object Up : Finger
    /** This process can't read it. */
    data object Unknown : Finger
}

/** Reads the kernel's state of the top touchscreen, in the root helper only. Nothing stays open and no touch is taken. */
internal object TopFinger {
    private const val TAG = "VoimaTopFinger"
    private const val NO_FINGER = -1L
    private const val NOT_THE_TOP_SCREEN = -2L

    /** Where the app's libraries are; null in the worker, which doesn't load them. */
    @Volatile var libraries: String? = null
    private val loaded by lazy {
        val dir = libraries ?: return@lazy false
        runCatching { KeyMask.load(dir) }.onFailure { Log.w(TAG, "no library", it) }.isSuccess
    }
    /** Found once: the touchscreen is part of the Thor. */
    @Volatile private var node: File? = null

    fun now(): Finger {
        if (libraries == null || !loaded) return Finger.Unknown
        node?.let { return read(it) ?: Finger.Unknown }
        return File("/dev/input").listFiles().orEmpty().filter { it.name.startsWith("event") }
            .firstNotNullOfOrNull { file -> read(file)?.also { node = file } } ?: Finger.Unknown
    }

    /** The top touchscreen's own file, for following a swipe. */
    fun device(): File? = node ?: run { now(); node }

    /** Null for anything but the top touchscreen. */
    private fun read(file: File): Finger? = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { of(it.fd) }
    }.getOrDefault(NOT_THE_TOP_SCREEN).let(::finger)

    fun finger(state: Long): Finger? = when (state) {
        NO_FINGER -> Finger.Up
        NOT_THE_TOP_SCREEN -> null
        else -> Finger.Down((state shr 32).toInt(), state.toInt())
    }

    private external fun of(fd: Int): Long
}
