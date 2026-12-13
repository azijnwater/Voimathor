package fi.voima.thor.replay.capture

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder

/**
 * Game sound through a loopback AudioPolicy (a copy, the speakers keep playing), the microphone, and the AAC encoder.
 * The policy classes are @SystemApi, reached by reflection; uid 0 holds MODIFY_AUDIO_ROUTING. Without a [context]
 * there is no loopback.
 */
class AndroidAudioPlatform internal constructor(
    private val context: Context?,
    private val micRecord: (channelMask: Int, bytes: Int) -> AudioRecord,
) : AudioPlatform {
    constructor(context: Context?) : this(context, ::newMicRecord)

    override fun openLoopback(): PcmSource? {
        val ctx = context ?: return null
        return runCatching { openLoopback(ctx) }.getOrElse { captureLog("loopback failed", it); null }
    }

    override fun openMic(): PcmSource? {
        for ((mask, channels) in listOf(AudioFormat.CHANNEL_IN_STEREO to 2, AudioFormat.CHANNEL_IN_MONO to 1)) {
            val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
            val bytes = maxOf(4 * min, SAMPLE_RATE * channels * 2 * 400 / 1000)
            val record = runCatching { micRecord(mask, bytes) }.getOrNull() ?: continue
            if (startOrRelease(record)) {
                captureLog("microphone open as ${if (channels == 2) "stereo" else "mono"}")
                return RecordSource(record, channels)
            }
        }
        return null
    }

    override fun openEncoder(): Encoder? = openAac()

    private fun openLoopback(context: Context): PcmSource {
        val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val usageRule = ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
        val ruleBuilder = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder").getConstructor().newInstance()
        val addRule = ruleBuilder.javaClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
        for (usage in intArrayOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)) {
            addRule.invoke(ruleBuilder, usageRule, AudioAttributes.Builder().setUsage(usage).build())
        }
        val rule = ruleBuilder.javaClass.getMethod("build").invoke(ruleBuilder)

        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val loopBackRender = runCatching { mixClass.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null) }.getOrDefault(3)
        val mixBuilder = Class.forName("android.media.audiopolicy.AudioMix\$Builder").getConstructor(ruleClass).newInstance(rule)
        mixBuilder.javaClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, pcm(AudioFormat.CHANNEL_OUT_STEREO))
        mixBuilder.javaClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, loopBackRender)
        val mix = mixBuilder.javaClass.getMethod("build").invoke(mixBuilder)

        val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        val policyBuilder = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder").getConstructor(Context::class.java).newInstance(context)
        policyBuilder.javaClass.getMethod("setLooper", android.os.Looper::class.java).invoke(policyBuilder, context.mainLooper)
        policyBuilder.javaClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
        val policy = policyBuilder.javaClass.getMethod("build").invoke(policyBuilder)

        val audio = context.getSystemService(AudioManager::class.java)
        val result = AudioManager::class.java.getMethod("registerAudioPolicy", policyClass).invoke(audio, policy) as Int
        check(result == 0) { "registerAudioPolicy returned $result" } // AudioManager.SUCCESS, hidden
        val unregister = { unregisterPolicy(audio, policyClass, policy) }
        try {
            // The registration address exists only once the policy is registered.
            val record = loopbackRecord(mixClass.getMethod("getRegistration").invoke(mix) as String)
            captureLog("loopback open, buffer ${record.bufferSizeInFrames} frames")
            return RecordSource(record, CHANNELS, onClose = unregister)
        } catch (t: Throwable) {
            unregister()
            throw t
        }
    }

    /** Like AudioPolicy.createAudioRecordSink, but with a 500 ms buffer instead of the minimum (about 20 ms). */
    private fun loopbackRecord(registration: String): AudioRecord {
        val builder = AudioAttributes.Builder()
        val b = builder.javaClass
        b.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(builder, MediaRecorder.AudioSource.REMOTE_SUBMIX)
        val addTag = b.getMethod("addTag", String::class.java)
        addTag.invoke(builder, "addr=$registration")
        addTag.invoke(builder, "fixedVolume")
        val attributes = builder.build()
        val record = AudioRecord::class.java
            .getConstructor(AudioAttributes::class.java, AudioFormat::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance(attributes, pcm(AudioFormat.CHANNEL_IN_STEREO), LOOPBACK_BUFFER_BYTES, AudioManager.AUDIO_SESSION_ID_GENERATE)
        check(startOrRelease(record)) { "loopback record did not start" }
        return record
    }

    private fun unregisterPolicy(audio: AudioManager, policyClass: Class<*>, policy: Any) {
        for (name in listOf("unregisterAudioPolicyAsync", "unregisterAudioPolicy")) {
            val method = runCatching { AudioManager::class.java.getMethod(name, policyClass) }.getOrNull() ?: continue
            runCatching { method.invoke(audio, policy) }.onFailure { captureLog("unregistering the audio policy failed", it) }
            return
        }
    }

    private fun pcm(channelMask: Int) = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(SAMPLE_RATE)
        .setChannelMask(channelMask)
        .build()

    private companion object {
        /** 500 ms of 48 kHz 16-bit stereo. */
        const val LOOPBACK_BUFFER_BYTES = 96_000
    }
}

@SuppressLint("MissingPermission") // uid 0 passes the record permission check.
private fun newMicRecord(channelMask: Int, bytes: Int) =
    AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, channelMask, AudioFormat.ENCODING_PCM_16BIT, bytes)

/**
 * Starts [record], or releases it and returns false. On Android 13 startRecording() can return normally when the
 * native start failed, leaving the record stopped, so only its recording state says it started.
 */
private fun startOrRelease(record: AudioRecord): Boolean {
    val started = record.state == AudioRecord.STATE_INITIALIZED &&
        runCatching { record.startRecording() }.isSuccess &&
        record.recordingState == AudioRecord.RECORDSTATE_RECORDING
    if (!started) runCatching { record.release() }
    return started
}

private class RecordSource(
    private val record: AudioRecord,
    override val channels: Int,
    private val onClose: () -> Unit = {},
) : PcmSource {
    override fun readNow(dst: ShortArray, max: Int) = checked(record.read(dst, 0, max, AudioRecord.READ_NON_BLOCKING))

    override fun readBlocking(dst: ShortArray, count: Int) = checked(record.read(dst, 0, count, AudioRecord.READ_BLOCKING))

    private fun checked(n: Int): Int {
        check(n >= 0) { "AudioRecord.read returned $n" }
        return n
    }

    override fun close() {
        runCatching { record.stop() }
        runCatching { record.release() }
        onClose()
    }
}
