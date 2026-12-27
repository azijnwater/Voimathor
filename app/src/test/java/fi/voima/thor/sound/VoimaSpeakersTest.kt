package fi.voima.thor.sound

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.joinThreads
import fi.voima.thor.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The switch, its thread and Android's side together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VoimaSpeakersTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val settings = VoimaSettings.get(ctx)
    private val audio = shadowOf(ctx.getSystemService(AudioManager::class.java))
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val speaker = output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)

    private fun output(type: Int) = AudioDeviceInfoBuilder.newBuilder().setType(type).build()

    private fun waitFor(state: SpeakersState) = waitUntil("$state") { VoimaSpeakers.state.value == state }

    private fun threads() = Thread.getAllStackTraces().keys.count { it.name == "voima-speakers" }

    /** Waits until the thread has done all it was given so far, without what is due later. */
    private fun speakersIdle() {
        val thread = Thread.getAllStackTraces().keys.single { it.name == "voima-speakers" } as HandlerThread
        val done = CountDownLatch(1)
        Handler(thread.looper).post { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    private fun turnOnWithSpeakers() {
        audio.setAudioDevicesForAttributes(media, ImmutableList.of(speaker))
        settings.update { it.copy(onboardingDone = true, betterSpeakers = true) }
        VoimaSpeakers.start(ctx)
        waitFor(SpeakersState.OTHER_APP)
    }

    @After fun off() {
        settings.update { it.copy(betterSpeakers = false) }
        waitFor(SpeakersState.OFF)
        joinThreads("voima-speakers")
    }

    /** The simulated Android never gives control of an effect, as on a Thor where another app has it. */
    @Test fun runsOnlyWhileTheSwitchIsOnAndTheSpeakersPlay() {
        audio.setAudioDevicesForAttributes(media, ImmutableList.of(speaker))
        settings.update { it.copy(onboardingDone = true) }
        VoimaSpeakers.start(ctx)
        assertEquals(0, threads())

        settings.update { it.copy(betterSpeakers = true) }
        waitFor(SpeakersState.OTHER_APP)
        assertEquals(1, threads())

        audio.setAudioDevicesForAttributes(media, ImmutableList.of(output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)))
        VoimaSpeakers.outputPicked()
        waitFor(SpeakersState.OTHER_OUTPUT)

        audio.setAudioDevicesForAttributes(media, ImmutableList.of(speaker))
        VoimaSpeakers.outputPicked()
        waitFor(SpeakersState.OTHER_APP)

        // A reset clears the setting, and the effect goes with it.
        settings.reset()
        waitFor(SpeakersState.OFF)
        joinThreads("voima-speakers")
    }

    /** After a tap on Automatic, Android moves the sound a moment later and doesn't say so. */
    @Test fun followsAnOutputThatMovesAfterThePick() {
        turnOnWithSpeakers()
        VoimaSpeakers.outputPicked()
        speakersIdle()

        audio.setAudioDevicesForAttributes(media, ImmutableList.of(output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)))
        speakersIdle()
        assertEquals(SpeakersState.OTHER_APP, VoimaSpeakers.state.value)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        waitFor(SpeakersState.OTHER_OUTPUT)
    }

    /** The simulated clock stands still, so a second look that stayed would keep the thread. */
    @Test fun theSecondLookEndsWithTheSwitch() {
        turnOnWithSpeakers()
        VoimaSpeakers.outputPicked()
        speakersIdle()

        settings.update { it.copy(betterSpeakers = false) }
        waitFor(SpeakersState.OFF)
        joinThreads("voima-speakers")
        assertEquals(0, threads())
    }

    @Test fun bandsRiseAndTheLowestIsNeverLouder() {
        val config = speakerConfig()
        val eq = config.getPreEqByChannelIndex(0)
        val bands = (0 until eq.bandCount).map { eq.getBand(it) }
        assertEquals(bands.map { it.cutoffFrequency }.sorted(), bands.map { it.cutoffFrequency })
        assertTrue(bands.first().gain + config.getInputGainByChannelIndex(0) <= 0f)
        val limiter = config.getLimiterByChannelIndex(1)
        assertTrue(limiter.isInUse && limiter.isEnabled)
        assertTrue(limiter.threshold + limiter.postGain < 0f)
    }
}
