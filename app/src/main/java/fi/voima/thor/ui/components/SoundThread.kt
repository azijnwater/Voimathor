package fi.voima.thor.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Where the app waits for Android's sound service, which can take seconds to come back after a crash. Its thread ends when there is nothing to do. */
internal object SoundThread {
    private val worker = ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, LinkedBlockingQueue()) { r -> Thread(r, "voima-sounds").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }

    /** One at a time, in order. The app works the same without its sounds. */
    fun run(task: () -> Unit) = worker.execute { runCatching(task).onFailure { Log.w("SoundThread", "a sound does not play", it) } }
}

/** Short sounds, ready to play. A new one replaces the last, so they never play over each other. Asking for one never waits, and one that would come too late isn't heard. */
internal class ShortSounds(context: Context, attributes: AudioAttributes, files: List<Int>) {
    private val ctx = context.applicationContext
    private val waiting = AtomicInteger()

    // Both only used on the sound thread.
    private var pool: SoundPool? = null
    private var loaded = emptyMap<Int, Int>()
    private var early: Wanted? = null

    /** Asked for before Android had it ready, as setup's very first sound is. */
    private class Wanted(val sound: Int, val level: Float, val asked: Long)

    init {
        SoundThread.run {
            val made = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(attributes).build()
            pool = made
            made.setOnLoadCompleteListener { _, sound, _ -> SoundThread.run { ready(sound) } }
            loaded = files.associateWith { made.load(ctx, it, 1) }
        }
    }

    fun play(file: Int, level: Float) {
        if (waiting.incrementAndGet() > WAITING_MOST) {
            waiting.decrementAndGet()
            return
        }
        val asked = SystemClock.uptimeMillis()
        SoundThread.run {
            try {
                loaded[file]?.let { start(Wanted(it, level, asked)) }
            } finally {
                waiting.decrementAndGet()
            }
        }
    }

    private fun start(wanted: Wanted) {
        val from = pool ?: return
        fun late() = SystemClock.uptimeMillis() - wanted.asked > LATE_MS
        if (late()) return
        val stream = from.play(wanted.sound, wanted.level, wanted.level, 1, 0, 1f)
        // No stream: it isn't loaded yet.
        if (stream == 0) early = wanted
        // The call itself can be what waited.
        else if (late()) from.stop(stream)
    }

    private fun ready(sound: Int) {
        val wanted = early?.takeIf { it.sound == sound } ?: return
        early = null
        start(wanted)
    }

    fun release() = SoundThread.run {
        pool?.release()
        pool = null
    }

    private companion object {
        const val LATE_MS = 400L
        /** Presses while Android's sound service is busy. */
        const val WAITING_MOST = 3
    }
}
