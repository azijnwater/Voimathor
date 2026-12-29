package fi.voima.thor.ui.screens

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import fi.voima.thor.sound.SpeakersState
import fi.voima.thor.sound.VoimaSpeakers
import fi.voima.thor.ui.components.settleSounds
import fi.voima.thor.ui.setup.GaplessLoop
import fi.voima.thor.ui.setup.Heard
import fi.voima.thor.ui.setup.LoopPlayer
import fi.voima.thor.ui.setup.Recording
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.waitUntil
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers

/** The song under Better speakers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SpeakerSongTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class FakePlayer(val recording: Recording) : LoopPlayer {
        @Volatile var isPlaying = false
        @Volatile var released = false
        @Volatile var from = -1f
        @Volatile var hears: Heard? = null
        override fun volume(level: Float) = Unit
        override fun start() { check(!released); isPlaying = true }
        override fun pause() { isPlaying = false }
        override fun release() { released = true }
        override fun seek(part: Float) { from = part }
        override fun heard() = hears
    }

    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val audio = shadowOf(ctx.getSystemService(AudioManager::class.java))
    private val players = CopyOnWriteArrayList<FakePlayer>()
    private var ready = {}
    private var readyAtOnce = true
    private var shown by mutableStateOf(true)
    private var switched = 0

    @Before fun setUp() {
        SpeakerSong.players = { _, recording, _, ready -> FakePlayer(recording).also { players += it; this.ready = ready; if (readyAtOnce) ready() } }
        plays(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }

    @After fun tearDown() { SpeakerSong.players = ::GaplessLoop }

    private fun plays(output: Int) = audio.setAudioDevicesForAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(),
        ImmutableList.of(AudioDeviceInfoBuilder.newBuilder().setType(output).build()),
    )

    private fun show() {
        rule.setContent { VoimaTheme { if (shown) BetterSpeakers(false, SpeakersState.OFF) { switched++ } } }
        rule.waitForIdle()
    }

    private fun button(name: String) = rule.onNodeWithContentDescription(name)

    private fun press(name: String) {
        button(name).performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    /** Twice, as a player that is ready asks the sound thread for more. */
    private fun settle() = repeat(2) {
        settleSounds()
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun assertSilent() {
        settle()
        assertFalse(players.last().isPlaying)
        assertEquals("other music may go on", audio.lastAudioFocusRequest.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
    }

    private fun assertGone() {
        assertSilent()
        assertTrue(players.last().released)
    }

    @Test fun playsAndPausesInOnePlace() {
        show()
        press("Play")
        assertEquals(Recording.SPEAKER_SONG, players.single().recording)
        assertTrue(players.single().isPlaying)
        assertEquals("other music waits", AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, audio.lastAudioFocusRequest.audioFocusRequest.focusGain)
        press("Pause")
        assertSilent()
        assertFalse("still in memory", players.single().released)
        press("Play")
        assertTrue("goes on with the same one", players.single().isPlaying)
        assertEquals("the switch is left alone", 0, switched)
    }

    @Test fun aFingerOnTheLineMovesTheSongAndDoesNotPlayIt() {
        show()
        button("Play").performTouchInput { down(Offset(width * 0.3f, height * 0.7f)); moveTo(Offset(width * 0.5f, height * 0.7f)); up() }
        settle()
        assertTrue("paused stays paused", players.isEmpty())
        press("Play")
        val half = players.single().from
        assertTrue("$half", half in 0.35f..0.65f)
        button("Pause").performTouchInput { down(Offset(width * 0.5f, height * 0.7f)); moveTo(Offset(width * 0.3f, height * 0.7f)); up() }
        settle()
        assertTrue("plays on from there", players.single().isPlaying && players.single().from < half)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun leftAndRightGoFourBeats() {
        show()
        press("Play")
        button("Pause").requestFocus()
        button("Pause").performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionRight) }
        assertEquals(8 / 56f, players.single().from, 0.001f)
        button("Pause").performKeyInput { repeat(3) { pressKey(Key.DirectionLeft) } }
        assertEquals("not past the start", 0f, players.single().from, 0f)
        assertTrue(players.single().isPlaying)
    }

    /** The player says only ten times a second where it is. */
    @Test fun thePlaceFollowsTheSound() {
        val song = SpeakerSong(ctx)
        rule.runOnUiThread { song.toggle() }
        settle()
        val whole = SpeakerSong.SECONDS
        song.follow(5 * second, 0.02f)
        assertEquals("nothing is heard yet", 0f, song.at, 0f)
        players.single().hears = Heard(10 / whole, 5 * second)
        song.follow(6 * second, 0.02f)
        assertEquals("a jump goes there at once", 11 / whole, song.at, 0.0001f)
        song.follow(6 * second + second / 50, 0.02f)
        assertEquals("then it goes along with the time", 11.02f / whole, song.at, 0.0001f)
        players.single().hears = Heard((whole - 0.01f) / whole, 7 * second)
        song.follow(7 * second + second / 50, 0.02f)
        assertEquals("over the end", 0.01f / whole, song.at, 0.0001f)
        rule.runOnUiThread { song.close() }
    }

    private val second = 1_000_000_000L

    /** What the player says comes late, from before the drag, and sometimes in the wrong order. */
    @Test fun aDragFollowsTheFingerWhateverThePlayerSays() {
        val song = SpeakerSong(ctx)
        val dance = SongDance()
        rule.runOnUiThread { song.toggle() }
        settle()
        val player = players.single()
        var now = 5 * second
        val old = listOf(0.10f, 0.13f, 0.11f, 0.52f, 0.09f)
        fun frame(n: Int) {
            now += second / 60
            player.hears = Heard(old[n % old.size], now - (n % 3) * second / 10)
            song.follow(now, 1 / 60f)
            dance.step(1 / 60f, song.playing, boosted = true, held = song.held, at = song.at)
        }
        repeat(30) { frame(0) }
        for (n in 0..60) {
            val finger = 0.2f + n * 0.01f
            song.hold(finger)
            frame(n)
            assertEquals("frame $n", finger, song.at, 0f)
        }
        assertEquals("no seek on the way", -1f, player.from.takeIf { it > 0f } ?: -1f, 0f)
        assertEquals("carried, not dancing", 1f, dance.carried, 0f)
        song.letGo()
        assertEquals(0.8f, player.from, 0.0001f)
        repeat(20) { n -> frame(n); assertEquals("the jump isn't heard yet", 0.8f, song.at, 0.00001f) }
        // Then it is, a little later than asked.
        var last = song.at
        repeat(120) { n ->
            now += second / 60
            player.hears = Heard(0.8f + n / 60f / SpeakerSong.SECONDS, now)
            song.follow(now, 1 / 60f)
            assertTrue("never back: $last to ${song.at}", song.at in last..last + 0.004f)
            last = song.at
        }
        assertEquals("and with the sound again", 0.8f + 119 / 60f / SpeakerSong.SECONDS, song.at, 0.002f)
        rule.runOnUiThread { song.close() }
    }

    @Test fun aSkipGlidesAndHoldingItGoesOnInOneGlide() {
        val song = SpeakerSong(ctx)
        var last = 0f
        var fastest = 0f
        fun frames(n: Int) = repeat(n) {
            song.follow(0, 1 / 60f)
            assertTrue("$last to ${song.at}", song.at >= last)
            fastest = maxOf(fastest, song.at - last)
            last = song.at
        }
        song.skip(4)
        assertEquals("nothing jumps", 0f, song.at, 0f)
        frames(40)
        assertEquals(4 / 56f, song.at, 0.0001f)
        assertFalse("and it rests", song.gliding)
        // Android repeats a held key every 50 ms.
        repeat(8) { song.skip(4); frames(3) }
        frames(40)
        assertEquals(36 / 56f, song.at, 0.0001f)
        assertTrue("$fastest", fastest < 0.05f)
    }

    /** A finger is never quite level, and the page would scroll with it. */
    @Test fun aDragThatAlsoGoesUpStaysOnTheBars() {
        show()
        press("Play")
        button("Pause").performTouchInput {
            down(Offset(width * 0.3f, height * 0.7f))
            repeat(10) { moveBy(Offset(0f, -8f)) }
            moveTo(Offset(width * 0.5f, height * 0.7f))
            assertEquals("still held", 0f, players.single().from.coerceAtLeast(0f), 0f)
            up()
        }
        settle()
        assertTrue("${players.single().from}", players.single().from in 0.35f..0.65f)
    }

    @Test fun goesWithThePage() {
        show()
        press("Play")
        shown = false
        rule.waitForIdle()
        assertGone()
    }

    @Test fun goesWithTheApp() {
        show()
        press("Play")
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertGone()
    }

    @Test fun givesWayToAnotherApp() {
        show()
        press("Play")
        val heard = ReflectionHelpers.callInstanceMethod<AudioManager.OnAudioFocusChangeListener>(
            audio.lastAudioFocusRequest.audioFocusRequest, "getOnAudioFocusChangeListener",
        )
        rule.runOnUiThread { heard.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) }
        assertSilent()
        button("Play").assertExists()
    }

    @Test fun staysSilentWhenAnotherAppKeepsTheSound() {
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        show()
        press("Play")
        assertTrue(players.isEmpty())
        button("Play").assertExists()
    }

    /** Decoding takes a moment, and a Pause can come before that. */
    @Test fun aPauseBeforeTheSoundIsReadyWins() {
        readyAtOnce = false
        show()
        press("Play")
        press("Pause")
        ready()
        assertSilent()
    }

    @Test fun headphonesPauseItAndTheSwitchSaysWhy() {
        show()
        press("Play")
        plays(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        VoimaSpeakers.outputPicked()
        waitUntil("the line", between = { settle() }) { runCatching { rule.onNodeWithText("Only for the Thor's speakers").assertExists() }.isSuccess }
        assertSilent()
        button("Play").assertDoesNotExist()
        plays(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        VoimaSpeakers.outputPicked()
        waitUntil("the button", between = { settle() }) { runCatching { button("Play").assertExists() }.isSuccess }
    }

    /** Nothing may draw while the song is paused. */
    @Test fun restsWhilePaused() {
        val dance = SongDance()
        dance.begin()
        repeat(60) { dance.step(0.02f, playing = true, boosted = true) }
        assertTrue(dance.moves(playing = true, held = false, boosted = true))
        dance.begin()
        repeat(60) { dance.step(0.02f, playing = false, boosted = true) }
        assertFalse(dance.moves(playing = false, held = false, boosted = true))
        assertTrue("the switch still shows", dance.moves(playing = false, held = false, boosted = false))
    }

    @Test fun theFramesOfTheLoopAreCountedOnThroughEveryRound() {
        assertEquals(0f, GaplessLoop.partAt(50, 100, 1000), 0f)
        assertEquals(0.5f, GaplessLoop.partAt(600, 100, 1000), 0f)
        assertEquals(0.5f, GaplessLoop.partAt(2600, 100, 1000), 0f)
    }
}
