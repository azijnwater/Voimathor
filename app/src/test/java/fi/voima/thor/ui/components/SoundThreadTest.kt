package fi.voima.thor.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** Waits until the sound thread has done everything it was asked. */
internal fun settleSounds() {
    val done = CountDownLatch(1)
    SoundThread.run { done.countDown() }
    assertTrue("the sound thread is stuck", done.await(10, TimeUnit.SECONDS))
}

/** Android's sound service: while [away], every sound waits for it. */
@Implements(SoundPool::class)
class StuckSoundPool {
    @Implementation(methodName = "native_setup")
    fun setUp(maxStreams: Int, attributes: Any?, tag: String?): Int { streams = maxStreams; return 0 }

    @Implementation fun load(context: Context, resId: Int, priority: Int): Int = resId

    @Implementation fun play(soundID: Int, leftVolume: Float, rightVolume: Float, priority: Int, loop: Int, rate: Float): Int {
        if (soundID in loading) return 0
        reached.countDown()
        away?.await(3, TimeUnit.SECONDS)
        played += soundID
        heard += played.size
        return played.size
    }

    @Implementation fun stop(streamID: Int) { stopped += streamID; heard -= streamID }

    @Implementation fun setVolume(streamID: Int, leftVolume: Float, rightVolume: Float) { if (leftVolume == 0f) heard -= streamID }

    @Implementation fun setPriority(streamID: Int, priority: Int) = Unit

    @Implementation fun setOnLoadCompleteListener(l: SoundPool.OnLoadCompleteListener?) { listener = l }

    @Implementation fun release() { released++ }

    companion object {
        @Volatile var away: CountDownLatch? = null
        @Volatile var reached = CountDownLatch(1)
        @Volatile var released = 0
        @Volatile var streams = 0
        @Volatile private var listener: SoundPool.OnLoadCompleteListener? = null
        val loading: MutableSet<Int> = ConcurrentHashMap.newKeySet()
        val played = CopyOnWriteArrayList<Int>()
        val stopped = CopyOnWriteArrayList<Int>()
        /** The streams that play and are not silent. */
        val heard = CopyOnWriteArrayList<Int>()

        fun goAway() {
            reached = CountDownLatch(1)
            away = CountDownLatch(1)
        }

        fun comeBack() {
            away?.countDown()
            away = null
        }

        fun loaded(sound: Int) {
            loading -= sound
            listener!!.onLoadComplete(null, sound, 0)
        }

        fun reset() {
            loading.clear()
            comeBack()
            released = 0
            played.clear()
            stopped.clear()
            heard.clear()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [StuckSoundPool::class])
class SoundThreadTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() = StuckSoundPool.reset()

    @After fun tearDown() {
        StuckSoundPool.comeBack()
        settleSounds()
    }

    private fun pass(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)

    @Test fun aPressDoesNotWaitAndItsLateSoundIsDropped() {
        val sounds = ControlSounds(ctx)
        settleSounds()
        StuckSoundPool.goAway()
        sounds.play(ControlSounds.Effect.SELECT)
        assertTrue(StuckSoundPool.reached.await(5, TimeUnit.SECONDS))
        sounds.play(ControlSounds.Effect.BACK)
        assertTrue("a press waited for the sound service", StuckSoundPool.played.isEmpty())

        pass(9000)
        StuckSoundPool.comeBack()
        settleSounds()
        // The one the service was busy with is cut off, and the one behind it never starts.
        assertEquals(listOf(R.raw.setup_select), StuckSoundPool.played)
        assertEquals(listOf(1), StuckSoundPool.stopped)

        sounds.play(ControlSounds.Effect.BACK)
        settleSounds()
        assertEquals(listOf(R.raw.setup_select, R.raw.setup_back), StuckSoundPool.played)
        assertEquals(listOf(1), StuckSoundPool.stopped)
        sounds.release()
    }

    @Test fun aSoundAskedForWhileItLoadsPlaysOnceItIsThereUnlessThatIsTooLate() {
        StuckSoundPool.loading += listOf(R.raw.setup_roll, R.raw.setup_light)
        val sounds = ShortSounds(ctx, AudioAttributes.Builder().build(), files = listOf(R.raw.setup_roll, R.raw.setup_light))
        sounds.play(R.raw.setup_roll, 0.3f)
        settleSounds()
        assertTrue(StuckSoundPool.played.isEmpty())
        pass(200)
        StuckSoundPool.loaded(R.raw.setup_roll)
        settleSounds()
        assertEquals(listOf(R.raw.setup_roll), StuckSoundPool.played)

        sounds.play(R.raw.setup_light, 0.3f)
        settleSounds()
        pass(1000)
        StuckSoundPool.loaded(R.raw.setup_light)
        settleSounds()
        assertEquals(listOf(R.raw.setup_roll), StuckSoundPool.played)
        sounds.release()
    }

    private fun heardAfter(vararg effects: Int): List<Int> {
        StuckSoundPool.reset()
        val sounds = ShortSounds(ctx, AudioAttributes.Builder().build(), listOf(R.raw.setup_select, R.raw.setup_back, R.raw.setup_move), quiet = setOf(R.raw.setup_move))
        effects.forEach { sounds.play(it, 0.3f); settleSounds() }
        assertTrue("no room for a sound that fades", StuckSoundPool.streams > StuckSoundPool.heard.size)
        return StuckSoundPool.heard.map { StuckSoundPool.played[it - 1] }.also { sounds.release(); settleSounds() }
    }

    @Test fun aMoveLetsASelectFinishAndAnyOtherSoundReplacesTheLast() {
        val (select, back, move) = listOf(R.raw.setup_select, R.raw.setup_back, R.raw.setup_move)
        assertEquals(listOf(select, move), heardAfter(select, move))
        assertEquals("moves don't pile up", listOf(select, move), heardAfter(select, move, move, move))
        assertEquals(listOf(back), heardAfter(select, back))
        assertEquals(listOf(select), heardAfter(move, select))
        assertEquals(listOf(back), heardAfter(select, move, back))
    }

    @Test fun pressesDoNotPileUp() {
        val sounds = ShortSounds(ctx, AudioAttributes.Builder().build(), files = listOf(R.raw.setup_move))
        settleSounds()
        StuckSoundPool.goAway()
        repeat(50) { sounds.play(R.raw.setup_move, 0.2f) }
        StuckSoundPool.comeBack()
        settleSounds()
        assertEquals(3, StuckSoundPool.played.size)
        sounds.release()
    }

    @Test fun nothingStaysBehindWhenTheSoundsAreOff() {
        val sounds = ControlSounds(ctx)
        sounds.play(ControlSounds.Effect.SELECT)
        sounds.release()
        sounds.play(ControlSounds.Effect.BACK)
        settleSounds()
        assertEquals(1, StuckSoundPool.released)
        assertEquals(listOf(R.raw.setup_select), StuckSoundPool.played)

        fun running() = Thread.getAllStackTraces().keys.any { it.name == "voima-sounds" }
        var tries = 0
        while (running() && tries++ < 100) Thread.sleep(100)
        assertFalse("the sound thread is still there", running())
    }
}
