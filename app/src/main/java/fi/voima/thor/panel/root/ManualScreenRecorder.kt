package fi.voima.thor.panel.root

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import fi.voima.thor.core.Thor
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Clean-room Android 13 manual screen recorder running inside the UID 0 [PanelWorkerMain] process.
 *
 * Supports Top (Display 0), Bottom (Display 4), and Both (stacked via EGL/GLES20 external textures),
 * 30 or 60 FPS H.264 hardware encoding, optional internal loopback audio (`AudioPolicy` +
 * `REMOTE_SUBMIX` + `fixedVolume`) and optional microphone audio (stereo with mono fallback)
 * mixed into AAC-LC, muxed to MP4 via [MediaMuxer].
 */
internal class ManualScreenRecorder(
    private val contextProvider: () -> Context?,
) {
    private val lock = Any()
    private val running = AtomicBoolean(false)

    @Volatile private var targetMode: Int = ScreenRecordState.RECORD_TARGET_TOP
    @Volatile private var startedAtElapsedMs: Long = 0L
    @Volatile private var outputPath: String? = null
    @Volatile private var lastStopReason: String? = null

    private var videoCodec: MediaCodec? = null
    private var videoInputSurface: Surface? = null
    private var audioCodec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private val muxerLock = Any()
    private val muxerGate = MuxerStartGate()
    private val muxerStarted: Boolean get() = muxerGate.started
    private val videoTrackIndex: Int get() = muxerGate.videoTrackIndex
    private val audioTrackIndex: Int get() = muxerGate.audioTrackIndex
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L

    private val displayTokens = mutableListOf<IBinder>()
    private var videoThread: Thread? = null
    private var dualGlThread: Thread? = null
    private var audioFeedThread: Thread? = null
    private var audioOutThread: Thread? = null
    private var loopbackRecord: AudioRecord? = null
    private var micRecord: AudioRecord? = null
    @Volatile private var activeInternalAudio: Boolean = false
    @Volatile private var activeMicAudio: Boolean = false
    private var micChannels: Int = 2
    private var unregisterPolicy: (() -> Unit)? = null

    val isRecording: Boolean get() = running.get()

    fun getState(): ScreenRecordState {
        val active = running.get()
        val elapsed = if (active && startedAtElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - startedAtElapsedMs).coerceAtLeast(0L)
        } else {
            0L
        }
        return ScreenRecordState(
            recording = active,
            targetMode = targetMode,
            elapsedMs = elapsed,
            outputPath = outputPath,
            lastStopReason = lastStopReason,
            internalAudioActive = active && activeInternalAudio,
            micAudioActive = active && activeMicAudio,
        )
    }

    fun start(
        targetMode: Int,
        internalAudio: Boolean,
        micAudio: Boolean,
        fps: Int,
        outputPath: String,
    ): Boolean {
        synchronized(lock) {
            if (running.get()) return false
            val normFps = if (fps >= 45) 60 else 30
            val outFile = File(outputPath)
            outFile.parentFile?.mkdirs()

            if (!hasSufficientStorage(outFile.parentFile ?: File("/sdcard"))) {
                lastStopReason = REASON_LOW_STORAGE
                return false
            }

            val (width, height, bitRate) = when (targetMode) {
                ScreenRecordState.RECORD_TARGET_BOTTOM -> Triple(1240, 1080, if (normFps == 60) 10_000_000 else 6_000_000)
                ScreenRecordState.RECORD_TARGET_BOTH -> Triple(1280, 1440, if (normFps == 60) 14_000_000 else 9_000_000)
                else -> Triple(1920, 1080, if (normFps == 60) 12_000_000 else 7_000_000)
            }

            this.targetMode = targetMode
            this.outputPath = outputPath
            this.lastStopReason = null
            synchronized(muxerLock) { muxerGate.reset(expectAudio = false) }
            this.lastVideoPtsUs = -1L
            this.lastAudioPtsUs = -1L

            try {
                muxer = MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                // Configure H.264 encoder (true VFR + VBR; no synthetic repeat frames on static screens).
                val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    setInteger(MediaFormat.KEY_FRAME_RATE, normFps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                    setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, normFps.toFloat())
                    setInteger(MediaFormat.KEY_PRIORITY, 1)
                }
                val vCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                videoCodec = vCodec
                vCodec.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val inputSurface = vCodec.createInputSurface()
                videoInputSurface = inputSurface
                vCodec.start()

                // Configure audio if requested (non-fatal if audio fails to open).
                activeInternalAudio = false
                activeMicAudio = false
                val expectAudio = if (internalAudio || micAudio) setupAudio(internalAudio, micAudio) else false
                synchronized(muxerLock) { muxerGate.reset(expectAudio = expectAudio) }

                running.set(true)
                startedAtElapsedMs = SystemClock.elapsedRealtime()

                // Attach virtual display(s).
                if (targetMode == ScreenRecordState.RECORD_TARGET_BOTH) {
                    val startupLatch = CountDownLatch(1)
                    val startupError = AtomicReference<Throwable?>(null)
                    val startupOk = AtomicBoolean(false)
                    dualGlThread = Thread(
                        { runDualDisplayCompositor(inputSurface, width, height, normFps, startupLatch, startupOk, startupError) },
                        "voima-rec-gl",
                    ).apply { start() }
                    val finished = startupLatch.await(DUAL_START_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    if (!finished || !startupOk.get()) {
                        throw IllegalStateException(
                            "Dual-display compositor failed to start",
                            startupError.get(),
                        )
                    }
                } else {
                    val displayId = if (targetMode == ScreenRecordState.RECORD_TARGET_BOTTOM) {
                        Thor.BOTTOM_DISPLAY
                    } else {
                        Thor.TOP_DISPLAY
                    }
                    val token = attachSingleMirror(displayId, inputSurface, width, height)
                        ?: throw IllegalStateException("Failed to create virtual display for $displayId")
                    displayTokens += token
                }

                // Start video drain thread.
                videoThread = Thread({ drainVideoLoop(vCodec, outFile.parentFile ?: File("/sdcard")) }, "voima-rec-vid")
                    .apply { start() }

                // Start audio threads if active.
                if (expectAudio) {
                    val aCodec = audioCodec!!
                    audioFeedThread = Thread({ feedAudioLoop(aCodec) }, "voima-rec-aud-in").apply { start() }
                    audioOutThread = Thread({ drainAudioLoop(aCodec) }, "voima-rec-aud-out").apply { start() }
                }

                Log.i(TAG, "Manual recording started: target=$targetMode ${width}x${height}@${normFps}fps audio=$expectAudio")
                return true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start manual screen recording", t)
                stopLocked("start_error")
                return false
            }
        }
    }

    fun stop(reason: String = "user"): ScreenRecordState {
        synchronized(lock) {
            stopLocked(reason)
            return getState()
        }
    }

    private fun stopLocked(reason: String) {
        val wasRunning = running.getAndSet(false)
        if (wasRunning && lastStopReason == null) {
            lastStopReason = reason
        }
        activeInternalAudio = false
        activeMicAudio = false

        // Stop virtual displays first so SurfaceFlinger stops drawing into codec surface.
        for (token in displayTokens) {
            destroyDisplayToken(token)
        }
        displayTokens.clear()

        // Join worker threads cleanly.
        joinQuietly(dualGlThread, 800)
        dualGlThread = null
        joinQuietly(videoThread, 800)
        videoThread = null
        joinQuietly(audioFeedThread, 500)
        audioFeedThread = null
        joinQuietly(audioOutThread, 500)
        audioOutThread = null

        // Release audio resources.
        runCatching { loopbackRecord?.stop() }
        runCatching { loopbackRecord?.release() }
        loopbackRecord = null
        runCatching { unregisterPolicy?.invoke() }
        unregisterPolicy = null
        runCatching { micRecord?.stop() }
        runCatching { micRecord?.release() }
        micRecord = null
        runCatching { audioCodec?.stop() }
        runCatching { audioCodec?.release() }
        audioCodec = null

        // Release video codec & input surface.
        runCatching { videoCodec?.stop() }
        runCatching { videoCodec?.release() }
        videoCodec = null
        runCatching { videoInputSurface?.release() }
        videoInputSurface = null

        // Finalize muxer.
        val hadMuxerStarted = synchronized(muxerLock) {
            val started = muxerStarted
            if (started) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            muxer = null
            muxerGate.reset(expectAudio = false)
            started
        }
        if (!hadMuxerStarted && reason == "start_error") {
            outputPath?.let { runCatching { File(it).delete() } }
            outputPath = null
        }
    }

    /** Terminates an active recording once on a fatal runtime failure so state stops advancing. */
    private fun failActive(reason: String) {
        if (running.compareAndSet(true, false)) {
            if (lastStopReason == null) lastStopReason = reason
            Thread({ stop(reason) }, "voima-rec-fail").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun drainVideoLoop(codec: MediaCodec, storageDir: File) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val info = MediaCodec.BufferInfo()
        val statFs = runCatching { StatFs(storageDir.absolutePath) }.getOrNull()
        var lastStorageCheckMs = SystemClock.elapsedRealtime()

        while (running.get()) {
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastStorageCheckMs >= STORAGE_CHECK_INTERVAL_MS) {
                    lastStorageCheckMs = now
                    val ok = if (statFs != null) {
                        runCatching {
                            statFs.restat(storageDir.absolutePath)
                            statFs.availableBytes >= MIN_FREE_STORAGE_BYTES
                        }.getOrDefault(true)
                    } else {
                        hasSufficientStorage(storageDir)
                    }
                    if (!ok) {
                        Log.w(TAG, "Stopping recording due to low storage")
                        failActive(REASON_LOW_STORAGE)
                        break
                    }
                }
                val idx = codec.dequeueOutputBuffer(info, OUTPUT_WAIT_US)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    onTrackFormat(isVideo = true, codec.outputFormat)
                } else if (idx >= 0) {
                    try {
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isConfig && info.size > 0) {
                            val buf = codec.getOutputBuffer(idx)
                            if (buf != null) {
                                writeMuxerSample(isVideo = true, buf, info)
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(idx, false)
                    }
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    Log.e(TAG, "Video encoder loop error", t)
                    failActive(REASON_ERROR)
                }
                break
            }
        }
    }

    private fun setupAudio(internalAudio: Boolean, micAudio: Boolean): Boolean {
        if (internalAudio) {
            val ctx = contextProvider()
            if (ctx != null) {
                runCatching { openLoopback(ctx) }.onFailure { Log.w(TAG, "Loopback audio unavailable", it) }
            }
        }
        if (micAudio) {
            openMic()
        }
        if (loopbackRecord == null && micRecord == null) {
            return false
        }
        return try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_TICK_BYTES * 2)
                setInteger(MediaFormat.KEY_PRIORITY, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            audioCodec = codec
            activeInternalAudio = loopbackRecord != null
            activeMicAudio = micRecord != null
            true
        } catch (t: Throwable) {
            Log.w(TAG, "AAC encoder setup failed; continuing video-only", t)
            activeInternalAudio = false
            activeMicAudio = false
            runCatching { loopbackRecord?.stop(); loopbackRecord?.release() }
            loopbackRecord = null
            runCatching { unregisterPolicy?.invoke() }
            unregisterPolicy = null
            runCatching { micRecord?.stop(); micRecord?.release() }
            micRecord = null
            false
        }
    }

    private fun openLoopback(context: Context) {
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
        val outFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        mixBuilder.javaClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, outFormat)
        mixBuilder.javaClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, loopBackRender)
        val mix = mixBuilder.javaClass.getMethod("build").invoke(mixBuilder)

        val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        val policyBuilder = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            .getConstructor(Context::class.java).newInstance(context)
        policyBuilder.javaClass.getMethod("setLooper", android.os.Looper::class.java).invoke(policyBuilder, context.mainLooper)
        policyBuilder.javaClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
        val policy = policyBuilder.javaClass.getMethod("build").invoke(policyBuilder)

        val audio = context.getSystemService(AudioManager::class.java)
        val result = AudioManager::class.java.getMethod("registerAudioPolicy", policyClass).invoke(audio, policy) as Int
        check(result == 0) { "registerAudioPolicy returned $result" }

        val unreg = {
            for (name in listOf("unregisterAudioPolicyAsync", "unregisterAudioPolicy")) {
                val m = runCatching { AudioManager::class.java.getMethod(name, policyClass) }.getOrNull() ?: continue
                runCatching { m.invoke(audio, policy) }
                break
            }
        }
        try {
            val reg = mixClass.getMethod("getRegistration").invoke(mix) as String
            val attrBuilder = AudioAttributes.Builder()
            val bClass = attrBuilder.javaClass
            bClass.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType)
                .invoke(attrBuilder, MediaRecorder.AudioSource.REMOTE_SUBMIX)
            val addTag = bClass.getMethod("addTag", String::class.java)
            addTag.invoke(attrBuilder, "addr=$reg")
            addTag.invoke(attrBuilder, "fixedVolume")
            val inFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val record = AudioRecord::class.java.getConstructor(
                AudioAttributes::class.java,
                AudioFormat::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).newInstance(attrBuilder.build(), inFormat, LOOPBACK_BUFFER_BYTES, AudioManager.AUDIO_SESSION_ID_GENERATE)
            if (startOrReleaseRecord(record)) {
                loopbackRecord = record
                unregisterPolicy = unreg
            } else {
                unreg()
            }
        } catch (t: Throwable) {
            unreg()
            throw t
        }
    }

    @SuppressLint("MissingPermission")
    private fun openMic() {
        for ((mask, ch) in listOf(AudioFormat.CHANNEL_IN_STEREO to 2, AudioFormat.CHANNEL_IN_MONO to 1)) {
            val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
            val bytes = maxOf(4 * min, SAMPLE_RATE * ch * 2 * 400 / 1000)
            val rec = runCatching {
                AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT, bytes)
            }.getOrNull() ?: continue
            if (startOrReleaseRecord(rec)) {
                micRecord = rec
                micChannels = ch
                return
            }
        }
    }

    private fun startOrReleaseRecord(record: AudioRecord): Boolean {
        val ok = record.state == AudioRecord.STATE_INITIALIZED &&
            runCatching { record.startRecording() }.isSuccess &&
            record.recordingState == AudioRecord.RECORDSTATE_RECORDING
        if (!ok) runCatching { record.release() }
        return ok
    }

    private fun feedAudioLoop(codec: MediaCodec) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val loopBuf = ShortArray(AUDIO_TICK_SAMPLES)
        val micBuf = ShortArray(AUDIO_TICK_SAMPLES)
        val mixBuf = ShortArray(AUDIO_TICK_SAMPLES)
        var framesSent = 0L
        val anchorUs = System.nanoTime() / 1_000L

        while (running.get()) {
            try {
                val mic = micRecord
                val loop = loopbackRecord
                var sampleCount: Int

                if (mic != null) {
                    val req = if (micChannels == 1) AUDIO_TICK_FRAMES else AUDIO_TICK_SAMPLES
                    val got = mic.read(micBuf, 0, req, AudioRecord.READ_BLOCKING)
                    if (got <= 0) {
                        mixBuf.fill(0)
                        sampleCount = AUDIO_TICK_SAMPLES
                    } else if (micChannels == 1) {
                        for (i in 0 until got) {
                            val s = micBuf[i]
                            mixBuf[i * 2] = s
                            mixBuf[i * 2 + 1] = s
                        }
                        sampleCount = got * 2
                    } else {
                        val even = got and -2
                        micBuf.copyInto(mixBuf, 0, 0, even)
                        sampleCount = even
                    }

                    if (loop != null) {
                        val lGot = loop.read(loopBuf, 0, AUDIO_TICK_SAMPLES, AudioRecord.READ_NON_BLOCKING)
                        if (lGot > 0) {
                            val lEven = lGot and -2
                            val maxLen = maxOf(sampleCount, lEven)
                            for (i in 0 until maxLen) {
                                val a = if (i < sampleCount) mixBuf[i].toInt() else 0
                                val b = if (i < lEven) loopBuf[i].toInt() else 0
                                mixBuf[i] = (a + b).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                            }
                            sampleCount = maxLen
                        }
                    }
                } else if (loop != null) {
                    SystemClock.sleep(AUDIO_TICK_MS)
                    val lGot = loop.read(loopBuf, 0, AUDIO_TICK_SAMPLES, AudioRecord.READ_NON_BLOCKING)
                    if (lGot > 0) {
                        val even = lGot and -2
                        loopBuf.copyInto(mixBuf, 0, 0, even)
                        sampleCount = even
                    } else {
                        mixBuf.fill(0)
                        sampleCount = AUDIO_TICK_SAMPLES
                    }
                } else {
                    break
                }

                if (sampleCount <= 0) continue
                val inIdx = codec.dequeueInputBuffer(50_000L)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx) ?: continue
                    buf.clear()
                    buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(mixBuf, 0, sampleCount)
                    val ptsUs = anchorUs + (framesSent * 1_000_000L) / SAMPLE_RATE
                    codec.queueInputBuffer(inIdx, 0, sampleCount * 2, ptsUs, 0)
                    framesSent += sampleCount / CHANNELS
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    Log.w(TAG, "Audio feed loop error", t)
                    onAudioUnavailable()
                }
                break
            }
        }
        if (running.get()) onAudioUnavailable()
    }

    private fun drainAudioLoop(codec: MediaCodec) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            try {
                val idx = codec.dequeueOutputBuffer(info, OUTPUT_WAIT_US)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    onTrackFormat(isVideo = false, codec.outputFormat)
                } else if (idx >= 0) {
                    try {
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isConfig && info.size > 0) {
                            val buf = codec.getOutputBuffer(idx)
                            if (buf != null) {
                                writeMuxerSample(isVideo = false, buf, info)
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(idx, false)
                    }
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    Log.w(TAG, "Audio drain loop error", t)
                    onAudioUnavailable()
                }
                break
            }
        }
        if (running.get()) onAudioUnavailable()
    }

    private fun onAudioUnavailable() {
        synchronized(muxerLock) {
            val m = muxer ?: return
            if (muxerGate.onAudioUnavailable()) {
                m.start()
            }
        }
    }

    private fun onTrackFormat(isVideo: Boolean, format: MediaFormat) {
        synchronized(muxerLock) {
            val m = muxer ?: return
            if (muxerGate.started) return
            val shouldStart = if (isVideo) {
                muxerGate.onVideoFormat { m.addTrack(format) }
            } else {
                muxerGate.onAudioFormat { m.addTrack(format) }
            }
            if (shouldStart) {
                m.start()
            }
        }
    }

    private fun writeMuxerSample(isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(muxerLock) {
            val m = muxer ?: return
            if (!muxerStarted) return
            val trackIdx = if (isVideo) videoTrackIndex else audioTrackIndex
            if (trackIdx < 0) return

            val lastPts = if (isVideo) lastVideoPtsUs else lastAudioPtsUs
            if (info.presentationTimeUs <= lastPts) return
            if (isVideo) lastVideoPtsUs = info.presentationTimeUs else lastAudioPtsUs = info.presentationTimeUs

            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            m.writeSampleData(trackIdx, buffer, info)
        }
    }

    private data class DisplayInfoLite(val layerStack: Int, val width: Int, val height: Int)

    private fun queryDisplayInfo(displayId: Int): DisplayInfoLite = runCatching {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "display") as IBinder
        val dm = Class.forName("android.hardware.display.IDisplayManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val info = Class.forName("android.hardware.display.IDisplayManager")
            .getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(dm, displayId)!!
        val c = info.javaClass
        DisplayInfoLite(
            layerStack = c.getField("layerStack").getInt(info),
            width = c.getField("logicalWidth").getInt(info),
            height = c.getField("logicalHeight").getInt(info),
        )
    }.getOrElse {
        if (displayId == Thor.BOTTOM_DISPLAY) DisplayInfoLite(4, 1240, 1080) else DisplayInfoLite(0, 1920, 1080)
    }

    private fun attachSingleMirror(displayId: Int, surface: Surface, outWidth: Int, outHeight: Int): IBinder? {
        val info = queryDisplayInfo(displayId)
        val sc = SurfaceControl::class.java
        val token = runCatching {
            sc.getMethod("createDisplay", String::class.java, Boolean::class.javaPrimitiveType)
                .invoke(null, "voima-rec-$displayId", false) as IBinder
        }.getOrNull() ?: return null
        try {
            val tx = SurfaceControl.Transaction()
            try {
                val t = tx.javaClass
                t.getMethod("setDisplaySurface", IBinder::class.java, Surface::class.java).invoke(tx, token, surface)
                t.getMethod(
                    "setDisplayProjection",
                    IBinder::class.java,
                    Int::class.javaPrimitiveType,
                    Rect::class.java,
                    Rect::class.java,
                ).invoke(tx, token, 0, Rect(0, 0, info.width, info.height), Rect(0, 0, outWidth, outHeight))
                t.getMethod("setDisplayLayerStack", IBinder::class.java, Int::class.javaPrimitiveType)
                    .invoke(tx, token, info.layerStack)
                tx.apply()
            } finally {
                tx.close()
            }
            return token
        } catch (t: Throwable) {
            destroyDisplayToken(token)
            return null
        }
    }

    private fun destroyDisplayToken(token: IBinder) {
        runCatching {
            SurfaceControl::class.java.getMethod("destroyDisplay", IBinder::class.java).invoke(null, token)
        }
    }

    /**
     * Composites Display 0 (top half: 1280×720) and Display 4 (bottom half: centered 826×720)
     * into the encoder's input [Surface] using EGL14 + GLES20 external OES textures.
     */
    private fun runDualDisplayCompositor(
        targetSurface: Surface,
        outW: Int,
        outH: Int,
        fps: Int,
        startupLatch: CountDownLatch,
        startupOk: AtomicBoolean,
        startupError: AtomicReference<Throwable?>,
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        var topSt: SurfaceTexture? = null
        var botSt: SurfaceTexture? = null
        var topSurf: Surface? = null
        var botSurf: Surface? = null
        var topToken: IBinder? = null
        var botToken: IBinder? = null
        var cbThread: HandlerThread? = null
        val frameGate = DualFrameGate()

        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(eglDisplay, version, 0, version, 1)
            val cfgAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, cfgAttribs, 0, configs, 0, 1, numConfigs, 0)
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], targetSurface, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

            val textures = IntArray(2)
            GLES20.glGenTextures(2, textures, 0)
            for (tex in textures) {
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            }

            val topW = outW
            val topH = outH / 2
            val botH = outH / 2
            val botW = (1240 * botH / 1080) and -2
            val botX = (outW - botW) / 2

            cbThread = HandlerThread("voima-rec-gl-cb").apply { start() }
            val cbHandler = Handler(cbThread.looper)
            topSt = SurfaceTexture(textures[0]).apply {
                setDefaultBufferSize(topW, topH)
                setOnFrameAvailableListener({ frameGate.markTopDirty() }, cbHandler)
            }
            botSt = SurfaceTexture(textures[1]).apply {
                setDefaultBufferSize(botW, botH)
                setOnFrameAvailableListener({ frameGate.markBottomDirty() }, cbHandler)
            }
            topSurf = Surface(topSt)
            botSurf = Surface(botSt)
            topToken = attachSingleMirror(Thor.TOP_DISPLAY, topSurf, topW, topH)
                ?: throw IllegalStateException("Failed to create virtual display for ${Thor.TOP_DISPLAY}")
            botToken = attachSingleMirror(Thor.BOTTOM_DISPLAY, botSurf, botW, botH)
                ?: throw IllegalStateException("Failed to create virtual display for ${Thor.BOTTOM_DISPLAY}")

            val program = buildOesProgram()
            startupOk.set(true)
            startupLatch.countDown()
            val posLoc = GLES20.glGetAttribLocation(program, "aPos")
            val texLoc = GLES20.glGetAttribLocation(program, "aTex")
            val matLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")

            val quad: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(
                    floatArrayOf(
                        -1f, -1f, 0f, 0f,
                        1f, -1f, 1f, 0f,
                        -1f, 1f, 0f, 1f,
                        1f, 1f, 1f, 1f,
                    ),
                ).apply { position(0) }

            val texMatTop = FloatArray(16)
            val texMatBot = FloatArray(16)
            val frameIntervalMs = (1000L / fps).coerceAtLeast(16L)

            while (running.get()) {
                val dirty = frameGate.awaitDirty(DUAL_IDLE_WAIT_MS)
                if (!running.get()) break
                if (dirty == 0) continue

                val frameStart = SystemClock.elapsedRealtime()
                if ((dirty and DualFrameGate.TOP) != 0) {
                    runCatching { topSt.updateTexImage(); topSt.getTransformMatrix(texMatTop) }
                }
                if ((dirty and DualFrameGate.BOTTOM) != 0) {
                    runCatching { botSt.updateTexImage(); botSt.getTransformMatrix(texMatBot) }
                }

                GLES20.glViewport(0, 0, outW, outH)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glUseProgram(program)

                quad.position(0)
                GLES20.glEnableVertexAttribArray(posLoc)
                GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, quad)
                quad.position(2)
                GLES20.glEnableVertexAttribArray(texLoc)
                GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, quad)

                // Top screen occupies upper half of output (GL y = topH..outH).
                GLES20.glViewport(0, botH, topW, topH)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0])
                GLES20.glUniformMatrix4fv(matLoc, 1, false, texMatTop, 0)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                // Bottom screen centered in lower half (GL y = 0..botH).
                GLES20.glViewport(botX, 0, botW, botH)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[1])
                GLES20.glUniformMatrix4fv(matLoc, 1, false, texMatBot, 0)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, System.nanoTime())
                EGL14.eglSwapBuffers(eglDisplay, eglSurface)
                val sleep = frameIntervalMs - (SystemClock.elapsedRealtime() - frameStart)
                if (sleep > 1) SystemClock.sleep(sleep)
            }
        } catch (t: Throwable) {
            if (!startupOk.get()) {
                startupError.set(t)
                startupLatch.countDown()
            }
            if (running.get()) {
                Log.e(TAG, "Dual-display GL compositor error", t)
                failActive(REASON_ERROR)
            }
        } finally {
            startupLatch.countDown()
            topToken?.let(::destroyDisplayToken)
            botToken?.let(::destroyDisplayToken)
            runCatching { topSurf?.release() }
            runCatching { botSurf?.release() }
            runCatching { topSt?.release() }
            runCatching { botSt?.release() }
            runCatching { cbThread?.quitSafely() }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
        }
    }

    private fun buildOesProgram(): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }

    private fun hasSufficientStorage(dir: File): Boolean = runCatching {
        val stats = StatFs(dir.absolutePath)
        stats.availableBytes >= MIN_FREE_STORAGE_BYTES
    }.getOrDefault(true)

    private fun joinQuietly(t: Thread?, ms: Long) {
        if (t == null || t === Thread.currentThread()) return
        runCatching { t.join(ms) }
    }

    companion object {
        private const val TAG = "ManualScreenRecorder"
        const val REASON_LOW_STORAGE: String = "low_storage"
        const val REASON_ERROR: String = "error"
        private const val DUAL_START_TIMEOUT_MS: Long = 3_000L
        private const val DUAL_IDLE_WAIT_MS: Long = 200L
        private const val OUTPUT_WAIT_US: Long = 200_000L
        private const val MIN_FREE_STORAGE_BYTES: Long = 100L * 1024L * 1024L
        private const val STORAGE_CHECK_INTERVAL_MS: Long = 5_000L

        private const val SAMPLE_RATE = 48_000
        private const val CHANNELS = 2
        private const val AUDIO_BIT_RATE = 128_000
        private const val AUDIO_TICK_MS = 100L
        private const val AUDIO_TICK_FRAMES = SAMPLE_RATE / 10 // 4800
        private const val AUDIO_TICK_SAMPLES = AUDIO_TICK_FRAMES * CHANNELS // 9600
        private const val AUDIO_TICK_BYTES = AUDIO_TICK_SAMPLES * 2 // 19200
        private const val LOOPBACK_BUFFER_BYTES = 96_000
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val VERTEX_SHADER = """
            attribute vec4 aPos;
            attribute vec2 aTex;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vTex);
            }
        """
    }
}

/**
 * Coordinates track registration before calling `MediaMuxer.start()`.
 *
 * When audio fails before delivering its output format, [onAudioUnavailable] drops the audio
 * requirement so video frames are not discarded forever waiting for an audio track that will
 * never arrive.
 */
internal class MuxerStartGate {
    var started: Boolean = false
        private set
    var videoTrackIndex: Int = -1
        private set
    var audioTrackIndex: Int = -1
        private set
    private var expectAudio: Boolean = false

    fun reset(expectAudio: Boolean) {
        started = false
        videoTrackIndex = -1
        audioTrackIndex = -1
        this.expectAudio = expectAudio
    }

    fun onVideoFormat(addTrack: () -> Int): Boolean {
        if (started) return false
        if (videoTrackIndex < 0) videoTrackIndex = addTrack()
        return checkReady()
    }

    fun onAudioFormat(addTrack: () -> Int): Boolean {
        if (started) return false
        if (audioTrackIndex < 0) audioTrackIndex = addTrack()
        return checkReady()
    }

    fun onAudioUnavailable(): Boolean {
        if (started || audioTrackIndex >= 0 || !expectAudio) return false
        expectAudio = false
        return checkReady()
    }

    private fun checkReady(): Boolean {
        if (started) return false
        if (videoTrackIndex >= 0 && (!expectAudio || audioTrackIndex >= 0)) {
            started = true
            return true
        }
        return false
    }
}

/**
 * Tracks whether Display 0 (top) or Display 4 (bottom) delivered a new frame so the dual-screen GL compositor
 * renders on demand instead of spinning at 60 fps on static screens.
 */
internal class DualFrameGate {
    private val lock = Object()
    private var dirtyMask = 0

    fun markTopDirty() = mark(TOP)

    fun markBottomDirty() = mark(BOTTOM)

    private fun mark(bit: Int) {
        synchronized(lock) {
            dirtyMask = dirtyMask or bit
            lock.notifyAll()
        }
    }

    /** Returns a non-zero bitmask of dirty displays, or 0 if [timeoutMs] elapsed with no new frames. */
    fun awaitDirty(timeoutMs: Long): Int {
        synchronized(lock) {
            if (dirtyMask == 0 && timeoutMs > 0L) {
                runCatching { lock.wait(timeoutMs) }
            }
            val mask = dirtyMask
            dirtyMask = 0
            return mask
        }
    }

    companion object {
        const val TOP = 1
        const val BOTTOM = 2
    }
}
