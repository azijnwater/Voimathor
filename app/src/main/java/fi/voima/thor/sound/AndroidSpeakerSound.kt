package fi.voima.thor.sound

import android.content.BroadcastReceiver
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.os.Handler
import android.os.IBinder
import fi.voima.thor.core.Conflict
import fi.voima.thor.service.StandaloneWatch
import java.util.UUID

/**
 * How the speakers are tuned: a first guess, to be set by ear on a Thor. Each band runs from the one before it up to its
 * frequency in Hz, with its gain in dB. The lowest is cut: small speakers can't play it, it only makes them move further.
 */
internal val SPEAKER_BANDS = listOf(
    150f to -9f,
    300f to -1f,
    600f to 2f,
    1_200f to 1f,
    5_000f to 0f,
    10_000f to 2f,
    24_000f to 1f,
)

/** On top of every band, in dB. */
internal const val SPEAKER_GAIN = 3f

/** Where the limiter starts, in dB against full level. */
internal const val SPEAKER_LIMIT = -3f

internal fun speakerConfig(): DynamicsProcessing.Config {
    val eq = DynamicsProcessing.Eq(true, true, SPEAKER_BANDS.size)
    SPEAKER_BANDS.forEachIndexed { i, (hz, db) -> eq.setBand(i, DynamicsProcessing.EqBand(true, hz, db)) }
    // Both channels in link group 0, so a loud sound on one side doesn't shift the middle. 1 ms attack, 60 ms release, 10:1.
    val limiter = DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, SPEAKER_LIMIT, 0f)
    return DynamicsProcessing.Config.Builder(
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, SPEAKER_BANDS.size, false, 0, false, 0, true,
    )
        .setInputGainAllChannelsTo(SPEAKER_GAIN)
        .setPreEqAllChannelsTo(eq)
        .setLimiterAllChannelsTo(limiter)
        .build()
}

/** [SpeakerSound] on Android. Used only on [handler]'s thread, as any call here can wait for the sound service. */
internal class AndroidSpeakerSound(private val context: Context, private val handler: Handler) : SpeakerSound {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var apps: BroadcastReceiver? = null
    private var devices: AudioDeviceCallback? = null
    private var service: IBinder? = null
    private var onDied: () -> Unit = {}
    private var onBack: () -> Unit = {}
    private val back = Runnable {
        followService()
        onBack()
    }
    private val died = Runnable {
        service = null
        // First, as onDied can end the watching, and that takes it off again.
        handler.postDelayed(back, RESTART_MS)
        onDied()
    }
    private val death = IBinder.DeathRecipient { handler.post(died) }

    override fun otherAppInstalled() = Conflict.SOUND.installed(context)

    override fun onSpeakers(): Boolean {
        val outputs = runCatching { audio.getAudioDevicesForAttributes(MEDIA) }.getOrDefault(emptyList())
        return outputs.isNotEmpty() && outputs.all { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    override fun watch(changed: () -> Unit, died: () -> Unit, back: () -> Unit) {
        onDied = died
        onBack = back
        devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = changed()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = changed()
        }.also { audio.registerAudioDeviceCallback(it, handler) }
        apps = StandaloneWatch.register(context, Conflict.SOUND.pkgs) { handler.post(changed) }
        followService()
    }

    override fun unwatch() {
        devices?.let(audio::unregisterAudioDeviceCallback)
        devices = null
        apps?.let(context::unregisterReceiver)
        apps = null
        service?.unlinkToDeath(death, 0)
        service = null
        handler.removeCallbacks(died)
        handler.removeCallbacks(back)
    }

    /** Android tells only system apps that the sound service crashed, but any app can follow its binder. */
    private fun followService() {
        service = runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "media.audio_flinger") as IBinder?
            binder?.apply { linkToDeath(death, 0) }
        }.getOrNull()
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
        val MEDIA: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()

        /** AudioEffect.EFFECT_TYPE_NULL, which is hidden. */
        val ANY_MAKER: UUID = UUID.fromString("ec7178ec-e5e1-4432-a3f4-4657e6795210")

        /** The session of what Android mixes for all apps. */
        const val OUTPUT_MIX = 0

        /** Below the normal 0, so any other app that wants the effect gets it. */
        const val PRIORITY = -1

        /** Time for the sound service to start again and find its outputs. */
        const val RESTART_MS = 3_000L
    }
}
