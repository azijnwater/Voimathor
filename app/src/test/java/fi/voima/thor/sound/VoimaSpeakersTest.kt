package fi.voima.thor.sound

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.joinThreads
import fi.voima.thor.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private var nextDeviceId = 1

    private fun output(type: Int, address: String = ""): AudioDeviceInfo {
        val info = AudioDeviceInfoBuilder.newBuilder().setType(type).build()
        val port = AudioDeviceInfo::class.java.getDeclaredField("mPort").apply { isAccessible = true }.get(info)
        val handle = generateSequence<Class<*>>(port.javaClass) { it.superclass }
            .firstNotNullOf { runCatching { it.getDeclaredField("mHandle") }.getOrNull() }
            .apply { isAccessible = true }
            .get(port)
        handle.javaClass.getDeclaredField("mId").apply { isAccessible = true }.setInt(handle, nextDeviceId++)
        if (address.isNotEmpty()) {
            port.javaClass.getDeclaredField("mAddress").apply { isAccessible = true }.set(port, address)
        }
        return info
    }

    private fun recordingConfig(
        source: Int,
        devicePortId: Int = 0,
        silenced: Boolean = false,
    ): AudioRecordingConfiguration {
        val ctor = AudioRecordingConfiguration::class.java.declaredConstructors
            .firstOrNull { it.parameterCount == 12 }
            ?: AudioRecordingConfiguration::class.java.declaredConstructors.maxBy { it.parameterCount }
        ctor.isAccessible = true
        val args = ctor.parameterTypes.mapIndexed { index, type ->
            when {
                index == 2 && type == Int::class.javaPrimitiveType -> source
                type == Boolean::class.javaPrimitiveType -> silenced
                type == Int::class.javaPrimitiveType -> if (index == 6) devicePortId else 0
                type == String::class.java -> ""
                type.isArray -> java.lang.reflect.Array.newInstance(type.componentType!!, 0)
                else -> null
            }
        }.toTypedArray()
        return ctor.newInstance(*args) as AudioRecordingConfiguration
    }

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
        OwnAudioCaptures.clear()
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

    @Test fun pausesDuringExternalRemoteSubmixAndResumesWhenStopped() {
        turnOnWithSpeakers()

        // scrcpy / dualcpy direct REMOTE_SUBMIX (address "0") pauses Better speakers even while speakers remain the media output.
        val scrcpyOut = output(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, address = "0")
        audio.addOutputDevice(scrcpyOut, true)
        waitFor(SpeakersState.OTHER_OUTPUT)

        // Stopping the stream resumes Better speakers cleanly.
        audio.removeOutputDevice(scrcpyOut, true)
        waitFor(SpeakersState.OTHER_APP)
    }

    @Test fun pausesDuringExternalRecordingCallbackAndResumesWhenStopped() {
        turnOnWithSpeakers()

        val submixRec = recordingConfig(MediaRecorder.AudioSource.REMOTE_SUBMIX)
        audio.setActiveRecordingConfigurations(listOf(submixRec), true)
        waitFor(SpeakersState.OTHER_OUTPUT)

        audio.setActiveRecordingConfigurations(emptyList(), true)
        waitFor(SpeakersState.OTHER_APP)
    }

    @Test fun staysActiveDuringVoimathorOwnInstantReplayLoopback() {
        turnOnWithSpeakers()

        // Instant Replay uses a dynamic AudioPolicy (non-"0" address).
        VoimaSpeakers.setOwnAudioCapture(OwnAudioCapture.REPLAY, true)
        val ownReplayOut = output(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, address = "android.media.audiopolicy.AudioPolicy:0")
        val ownReplayRec = recordingConfig(MediaRecorder.AudioSource.REMOTE_SUBMIX)
        audio.addOutputDevice(ownReplayOut, true)
        audio.setActiveRecordingConfigurations(listOf(ownReplayRec), true)
        speakersIdle()
        assertEquals(SpeakersState.OTHER_APP, VoimaSpeakers.state.value)

        // Adding an external scrcpy stream on top of Instant Replay still pauses Better speakers.
        val scrcpyOut = output(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, address = "0")
        audio.addOutputDevice(scrcpyOut, true)
        waitFor(SpeakersState.OTHER_OUTPUT)

        // Stopping scrcpy resumes Better speakers while Instant Replay keeps running.
        audio.removeOutputDevice(scrcpyOut, true)
        waitFor(SpeakersState.OTHER_APP)

        // External AudioPlaybackCapture / --audio-dup (a second dynamic AudioPolicy) also pauses Better speakers.
        val scrcpyDupOut = output(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, address = "android.media.audiopolicy.AudioPolicy:1")
        audio.addOutputDevice(scrcpyDupOut, true)
        waitFor(SpeakersState.OTHER_OUTPUT)

        // Stopping the external playback capture resumes Better speakers.
        audio.removeOutputDevice(scrcpyDupOut, true)
        waitFor(SpeakersState.OTHER_APP)

        // Stopping Instant Replay leaves Better speakers active.
        audio.removeOutputDevice(ownReplayOut, true)
        audio.setActiveRecordingConfigurations(emptyList(), true)
        VoimaSpeakers.setOwnAudioCapture(OwnAudioCapture.REPLAY, false)
        speakersIdle()
        assertEquals(SpeakersState.OTHER_APP, VoimaSpeakers.state.value)
    }

    @Test fun ignoresRegularMicrophoneAndSilencedSubmixCaptures() {
        val mic = recordingConfig(MediaRecorder.AudioSource.MIC)
        val silencedSubmix = recordingConfig(MediaRecorder.AudioSource.REMOTE_SUBMIX, silenced = true)
        assertFalse(hasExternalRemoteSubmix(listOf(mic), arrayOf(speaker), ownLoopbackCount = 0))
        assertFalse(hasExternalRemoteSubmix(listOf(silencedSubmix), arrayOf(speaker), ownLoopbackCount = 0))
        assertTrue(
            hasExternalRemoteSubmix(
                listOf(recordingConfig(MediaRecorder.AudioSource.REMOTE_SUBMIX)),
                arrayOf(speaker),
                ownLoopbackCount = 0,
            ),
        )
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

    /** Picked by ear on a Thor. Another value is another sound, and needs listening to again. */
    @Test fun theTuningIsTheOneThatWasPicked() {
        val config = speakerConfig()
        val curve = listOf(-29f, -4f, -6f, -10f, -13f, -16f, -17f, -18f, -20f, -20f, -21f, -17f, -12f, -9f, -6f, -3f, 0f, -3f)
        val upTo = listOf(70, 160, 350, 450, 540, 640, 820, 1_100, 2_400, 3_500, 4_100, 4_700, 5_500, 6_500, 7_500, 8_500, 13_000, 24_000)
        for (channel in 0..1) {
            val eq = config.getPreEqByChannelIndex(channel)
            val bands = (0 until eq.bandCount).map { eq.getBand(it) }
            assertEquals(curve, bands.map { it.gain })
            assertEquals(upTo, bands.map { it.cutoffFrequency.toInt() })
            val limiter = config.getLimiterByChannelIndex(channel)
            assertEquals(16f, config.getInputGainByChannelIndex(channel), 0f)
            assertEquals(-14.5f, limiter.threshold, 0f)
            assertEquals(5f, limiter.postGain, 0f)
            assertEquals(10f, limiter.ratio, 0f)
            assertEquals(60f, limiter.releaseTime, 0f)
            // What spares the speakers: 8 dB below stock under some 100 Hz, with all gain counted.
            assertEquals(-8f, bands.first().gain + config.getInputGainByChannelIndex(channel) + limiter.postGain, 0f)
        }
    }
}
