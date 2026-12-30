package fi.voima.thor.ui.setup

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.ui.components.StuckSoundPool
import fi.voima.thor.ui.components.settleSounds
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioManager
import org.robolectric.util.ReflectionHelpers

private class FakeLoop(val recording: Recording) : LoopPlayer {
    @Volatile var isPlaying = false
    @Volatile var level = 0f
    @Volatile var released = false
    override fun volume(level: Float) { this.level = level }
    override fun start() { check(!released); isPlaying = true }
    override fun pause() { check(!released); isPlaying = false }
    override fun release() { released = true; isPlaying = false }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SetupSoundTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val audio = shadowOf(ctx.getSystemService(AudioManager::class.java))
    private val players = CopyOnWriteArrayList<FakeLoop>()
    private var readyAfter = 0L
    private val player get() = players.first()
    private lateinit var sound: SetupSound

    @Before fun setUp() {
        players.clear()
        SetupSound.players = { _, recording, _, ready ->
            Handler(Looper.getMainLooper()).postDelayed(ready, readyAfter)
            FakeLoop(recording).also { players += it }
        }
        sound = SetupSound.take(ctx)
        pass(100)
    }

    @After fun tearDown() {
        StuckSoundPool.comeBack()
        StuckAudio.comeBack()
        sound.close()
        pass(5000)
        SetupSound.players = ::GaplessLoop
    }

    /** In small steps, so the sound thread keeps up with the main one. */
    private fun pass(millis: Long) {
        settle()
        repeat((millis / 50).toInt()) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            settle()
        }
    }

    /** Twice, as an answer from the sound thread can ask it for more. */
    private fun settle() = repeat(2) {
        settleSounds()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun focus(change: Int) {
        ReflectionHelpers.callInstanceMethod<AudioManager.OnAudioFocusChangeListener>(
            audio.lastAudioFocusRequest.audioFocusRequest, "getOnAudioFocusChangeListener",
        ).onAudioFocusChange(change)
        pass(600)
    }

    @Test fun playsOnlyWhileSetupIsOnScreen() {
        assertFalse(player.isPlaying)
        sound.show(); pass(100)
        assertTrue(player.isPlaying)
        sound.hide(); pass(600)
        assertFalse(player.isPlaying)
        sound.show(); pass(100)
        assertTrue(player.isPlaying)
    }

    @Test fun theButtonTurnsItOffAndItStaysOff() {
        sound.show(); pass(100)
        sound.toggle(); pass(600)
        assertFalse(player.isPlaying)
        sound.hide(); sound.show(); pass(600)
        assertFalse(player.isPlaying)
        sound.toggle(); pass(100)
        assertTrue(player.isPlaying)
    }

    @Test fun leavesThePlayersOwnMusicAlone() {
        audio.setIsMusicActive(true)
        sound.show(); pass(2000)
        assertFalse(player.isPlaying)
        assertFalse(sound.on)
    }

    @Test fun theClickThatOpenedSetupIsNotThePlayersMusic() {
        audio.setIsMusicActive(true)
        sound.show(); pass(300)
        audio.setIsMusicActive(false)
        pass(1000)
        assertTrue(sound.on)
        assertTrue(player.isPlaying)
    }

    @Test fun waitsForAnInterruptionAndGivesWayToOtherMusic() {
        sound.show(); pass(100)
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(player.isPlaying)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(player.isPlaying)
        focus(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(player.isPlaying)
        assertFalse(sound.on)
    }

    @Test fun closingFadesOutAndThenReleasesThePlayer() {
        sound.show(); pass(2000)
        val full = player.level
        sound.close(); pass(1000)
        assertTrue(player.isPlaying)
        assertTrue(player.level in 0.01f..full * 0.9f)
        pass(2500)
        assertTrue(player.released)
    }

    @Test fun setupOpenedAgainDuringTheFadeHasMusic() {
        sound.show(); pass(2000)
        sound.close(); pass(500)
        audio.setIsMusicActive(true)
        players.clear()
        sound = SetupSound.take(ctx)
        sound.show(); pass(100)
        assertTrue(sound.on)
        assertTrue(player.isPlaying)
    }

    @Test fun setupHiddenBeforeItsMusicIsReadyHasMusicLater() {
        sound.close(); pass(5000)
        readyAfter = 200
        players.clear()
        sound = SetupSound.take(ctx)
        sound.show(); pass(50); sound.hide(); pass(1000)
        assertFalse(player.isPlaying)
        sound.show(); pass(100)
        assertTrue(player.isPlaying)
    }

    @Config(shadows = [StuckSoundPool::class])
    @Test fun setupGoesOnWhileTheSoundServiceIsAway() {
        StuckSoundPool.reset()
        sound.show(); sound.enter(SetupScene.COAST); pass(2000)
        StuckSoundPool.goAway()
        sound.play(SetupSound.Effect.SELECT)
        assertTrue(StuckSoundPool.reached.await(5, TimeUnit.SECONDS))
        sound.play(SetupSound.Effect.BACK)
        sound.enter(SetupScene.NIGHT)
        sound.toggle(); sound.toggle()
        sound.hide(); sound.show(); sound.hide()
        shadowOf(Looper.getMainLooper()).idleFor(9000, TimeUnit.MILLISECONDS)
        assertTrue("setup waited for the sound service", StuckSoundPool.played.isEmpty())

        StuckSoundPool.comeBack(); pass(100)
        assertEquals(listOf(R.raw.setup_select), StuckSoundPool.played)
        assertEquals(1, StuckSoundPool.stopped.size)
        assertFalse(players.any { it.isPlaying })
        sound.show(); pass(100)
        assertTrue(player.isPlaying)
    }

    @Config(shadows = [StuckSoundPool::class])
    @Test fun theFirstSoundComesRightAfterSetupOpens() {
        StuckSoundPool.reset()
        sound.show(); sound.play(SetupSound.Effect.ROLL); pass(100)
        assertEquals(listOf(R.raw.setup_roll), StuckSoundPool.played)
    }

    @Config(shadows = [StuckAudio::class])
    @Test fun setupOpensWhileTheSoundServiceIsAway() {
        StuckAudio.goAway()
        sound.show()
        assertTrue("nobody asked for other music", StuckAudio.asked.await(5, TimeUnit.SECONDS))
        assertFalse("setup waited for the sound service", StuckAudio.askedByMain)
        // Hidden before the answer, which then no longer counts.
        sound.hide()
        StuckAudio.comeBack(); pass(2000)
        assertFalse(player.isPlaying)

        StuckAudio.playing = true
        sound.show(); pass(300)
        StuckAudio.playing = false
        pass(1000)
        assertFalse("setup asked itself the second time", StuckAudio.askedByMain)
        assertTrue(player.isPlaying)
    }

    @Test fun homeAndStraightBackHasMusic() {
        sound.show(); pass(2000)
        val old = player
        sound.hide(); pass(100)
        sound.close(); pass(100)
        audio.setIsMusicActive(true)
        players.clear()
        sound = SetupSound.take(ctx)
        sound.show(); pass(100)
        assertTrue(sound.on)
        assertTrue(player.isPlaying)
        pass(500)
        assertTrue(old.released)
    }

    @Test fun afterTheFadeOtherMusicIsThePlayersAgain() {
        sound.show(); pass(2000)
        sound.hide(); pass(100)
        sound.close(); pass(700)
        audio.setIsMusicActive(true)
        players.clear()
        sound = SetupSound.take(ctx)
        sound.show(); pass(2000)
        assertFalse(sound.on)
        assertFalse(player.isPlaying)
    }

    @Test fun aRebuiltWindowGoesOnWithTheSameMusic() {
        sound.show(); pass(100)
        SetupSound.leave(sound, rebuilding = true)
        assertSame(sound, SetupSound.take(ctx))
        pass(5000)
        assertTrue(player.isPlaying)
    }

    @Test fun aWindowThatNeverComesBackEndsTheMusic() {
        sound.show(); pass(100)
        SetupSound.leave(sound, rebuilding = true)
        pass(8000)
        assertTrue(player.released)
    }

    @Test fun eachPlaceBringsItsOwnSoundsAndTheLastOnesEnd() {
        sound.show(); sound.enter(SetupScene.COAST); pass(100)
        val sea = players.last()
        assertTrue(sea.isPlaying)
        sound.enter(SetupScene.FLOES); pass(100)
        assertSame(sea, players.last())
        sound.enter(SetupScene.NIGHT); pass(2000)
        assertTrue(sea.released)
        assertTrue(players.last().isPlaying)
        sound.hide(); pass(600)
        assertFalse(players.any { it !== sea && it.isPlaying })
    }

    @Test fun aRoundRunsOnIntoTheNextWithoutAStep() {
        // Each round of the file is a little different, as after an encoder.
        val intro = 2_000
        val length = 9_600
        fun wave(i: Int, off: Int) = (8_000 * sin(2 * PI * i / 480) + off).toInt().toShort()
        val file = ShortArray((intro + length) * 2) { wave(it / 2 - intro, if (it / 2 < intro) 0 else 900) }
        val before = file.copyOf()
        GaplessLoop.joinEnds(file, intro, length)
        val last = file[(intro + length - 1) * 2]
        assertEquals("the end is what comes before the next round", before[(intro - 1) * 2], last)
        val steps = (intro + 1 until intro + length).maxOf { abs(file[it * 2] - file[it * 2 - 2]) }
        assertTrue("$steps", steps < 120)
        assertEquals(before[(intro + 100) * 2], file[(intro + 100) * 2])
    }
}

/** Android's sound service, asked whether something plays: while it is away, the answer waits. */
@Implements(AudioManager::class)
class StuckAudio : ShadowAudioManager() {
    @Implementation override fun isMusicActive(): Boolean {
        val main = Looper.getMainLooper().isCurrentThread
        if (main) askedByMain = true
        asked.countDown()
        if (!main) away?.await(10, TimeUnit.SECONDS)
        return playing
    }

    companion object {
        @Volatile private var away: CountDownLatch? = null
        @Volatile var asked = CountDownLatch(1)
        @Volatile var askedByMain = false
        @Volatile var playing = false

        fun goAway() {
            asked = CountDownLatch(1)
            askedByMain = false
            playing = false
            away = CountDownLatch(1)
        }

        fun comeBack() {
            away?.countDown()
            away = null
        }
    }
}
