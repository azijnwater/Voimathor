package fi.voima.thor.sound

import android.content.BroadcastReceiver
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.os.Handler
import fi.voima.thor.core.Conflict
import fi.voima.thor.service.StandaloneWatch
import java.util.Collections
import java.util.EnumSet
import java.util.UUID

/**
 * How the Thor's speakers are tuned, picked by ear on a Thor. Shaped after the equalizer curve many Thor players share, in bands of
 * our own: the middle, which these speakers play far too loud, comes down. Each band runs from the one before it up to its frequency
 * in Hz, with its gain in dB. The lowest is cut most: small speakers can't play it, it only makes them move further.
 */
internal val SPEAKER_BANDS = listOf(
    70f to -29f,
    160f to -4f,
    350f to -6f,
    450f to -10f,
    540f to -13f,
    640f to -16f,
    820f to -17f,
    1_100f to -18f,
    2_400f to -20f,
    3_500f to -20f,
    4_100f to -21f,
    4_700f to -17f,
    5_500f to -12f,
    6_500f to -9f,
    7_500f to -6f,
    8_500f to -3f,
    13_000f to 0f,
    24_000f to -3f,
)

/** On top of every band, in dB, before the limiter. */
internal const val SPEAKER_GAIN = 16f

/** Where the limiter starts, in dB against full level. It follows the average of a block and not its peaks, so those need room above it. */
internal const val SPEAKER_LIMIT = -14.5f

/** After the limiter, in dB. Soft sound, such as most games', gets it in full. */
internal const val SPEAKER_GAIN_AFTER = 5f

internal fun speakerConfig(): DynamicsProcessing.Config {
    val eq = DynamicsProcessing.Eq(true, true, SPEAKER_BANDS.size)
    SPEAKER_BANDS.forEachIndexed { i, (hz, db) -> eq.setBand(i, DynamicsProcessing.EqBand(true, hz, db)) }
    // Both channels in link group 0, so a loud sound on one side doesn't shift the middle. 1 ms attack, 60 ms release, 10:1.
    val limiter = DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, SPEAKER_LIMIT, SPEAKER_GAIN_AFTER)
    return DynamicsProcessing.Config.Builder(
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, SPEAKER_BANDS.size, false, 0, false, 0, true,
    )
        .setInputGainAllChannelsTo(SPEAKER_GAIN)
        .setPreEqAllChannelsTo(eq)
        .setLimiterAllChannelsTo(limiter)
        .build()
}

private val MEDIA: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()

/** Default REMOTE_SUBMIX address used by direct submix captures such as scrcpy/dualcpy; AudioPolicy uses a dynamic one. */
private const val DEFAULT_REMOTE_SUBMIX_ADDRESS = "0"

/** Sources inside Voimathor that open a loopback REMOTE_SUBMIX AudioPolicy while speakers keep playing. */
internal enum class OwnAudioCapture { REPLAY, SCREEN_RECORD }

internal object OwnAudioCaptures {
    private val active = Collections.synchronizedSet(EnumSet.noneOf(OwnAudioCapture::class.java))

    fun set(source: OwnAudioCapture, capturing: Boolean): Boolean =
        if (capturing) active.add(source) else active.remove(source)

    fun count(): Int = active.size

    fun clear() = active.clear()
}

internal fun hasExternalRemoteSubmix(
    recordings: List<AudioRecordingConfiguration>,
    outputDevices: Array<AudioDeviceInfo>,
    ownLoopbackCount: Int,
): Boolean {
    val own = ownLoopbackCount.coerceAtLeast(0)
    var nonZeroRecorders = 0
    for (config in recordings) {
        if (config.isClientSilenced) continue
        val device = config.audioDevice
        val isSubmix = config.clientAudioSource == MediaRecorder.AudioSource.REMOTE_SUBMIX ||
            config.audioSource == MediaRecorder.AudioSource.REMOTE_SUBMIX ||
            device?.type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX
        if (!isSubmix) continue
        if (device?.address == DEFAULT_REMOTE_SUBMIX_ADDRESS) return true
        nonZeroRecorders++
    }
    if (nonZeroRecorders > own) return true

    var nonZeroOutputs = 0
    for (device in outputDevices) {
        if (device.type != AudioDeviceInfo.TYPE_REMOTE_SUBMIX) continue
        if (device.address == DEFAULT_REMOTE_SUBMIX_ADDRESS) return true
        nonZeroOutputs++
    }
    return nonZeroOutputs > own
}

internal fun externalAudioCaptureActive(
    audio: AudioManager,
    ownLoopbackCount: Int = OwnAudioCaptures.count(),
): Boolean {
    val recordings = runCatching { audio.activeRecordingConfigurations }.getOrDefault(emptyList())
    val outputDevices = runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
    return hasExternalRemoteSubmix(recordings, outputDevices, ownLoopbackCount)
}

/** See [SpeakerSound.onSpeakers]. Can wait for the sound service. */
internal fun mediaOnSpeakers(
    audio: AudioManager,
    ownLoopbackCount: Int = OwnAudioCaptures.count(),
): Boolean {
    val outputs = runCatching { audio.getAudioDevicesForAttributes(MEDIA) }.getOrDefault(emptyList())
    if (outputs.isEmpty() || !outputs.all { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }) return false
    return !externalAudioCaptureActive(audio, ownLoopbackCount)
}

/** [SpeakerSound] on Android. Used only on [handler]'s thread, as any call here can wait for the sound service. */
internal class AndroidSpeakerSound(private val context: Context, private val handler: Handler) : SpeakerSound {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var apps: BroadcastReceiver? = null
    private var devices: AudioDeviceCallback? = null
    private var recordings: AudioManager.AudioRecordingCallback? = null
    private val service = SoundServiceWatch(handler)

    override fun otherAppInstalled() = Conflict.SOUND.installed(context)

    override fun onSpeakers() = mediaOnSpeakers(audio)

    override fun watch(changed: () -> Unit, died: () -> Unit, back: () -> Unit) {
        devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = changed()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = changed()
        }.also { audio.registerAudioDeviceCallback(it, handler) }
        recordings = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) = changed()
        }.also { audio.registerAudioRecordingCallback(it, handler) }
        apps = StandaloneWatch.register(context, Conflict.SOUND.pkgs) { handler.post(changed) }
        service.start(died, back)
    }

    override fun unwatch() {
        devices?.let(audio::unregisterAudioDeviceCallback)
        devices = null
        recordings?.let(audio::unregisterAudioRecordingCallback)
        recordings = null
        apps?.let(context::unregisterReceiver)
        apps = null
        service.stop()
    }

    override fun open(control: (Boolean) -> Unit): SpeakerEffect {
        // DynamicsProcessing can't be made while another app has it. A plain handle can, and hears when it is free.
        val plain = runCatching {
            val int = Int::class.javaPrimitiveType
            AudioEffect::class.java.getConstructor(UUID::class.java, UUID::class.java, int, int)
                .newInstance(AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING, ANY_MAKER, PRIORITY, OUTPUT_MIX)
        }.getOrNull()?.let { Held(it, control) }
        if (plain != null) {
            if (!plain.ours) return plain
            plain.close()
        }
        val effect = DynamicsProcessing(PRIORITY, OUTPUT_MIX, speakerConfig())
        val on = effect.setEnabled(true)
        return Held(effect, control).also {
            if (it.ours && on != AudioEffect.SUCCESS) {
                it.close()
                error("turning it on returned $on")
            }
        }
    }

    private class Held(private val effect: AudioEffect, control: (Boolean) -> Unit) : SpeakerEffect {
        init {
            effect.setControlStatusListener { _, granted -> control(granted) }
        }

        // After the listener, so a change in between isn't lost.
        override val ours = effect.hasControl()

        override fun close() {
            effect.setControlStatusListener(null)
            effect.release()
        }
    }

    private companion object {
        /** AudioEffect.EFFECT_TYPE_NULL, which is hidden. */
        val ANY_MAKER: UUID = UUID.fromString("ec7178ec-e5e1-4432-a3f4-4657e6795210")

        /** The session of what Android mixes for all apps. */
        const val OUTPUT_MIX = 0

        /** Below the normal 0, so any other app that wants the effect gets it. */
        const val PRIORITY = -1
    }
}
