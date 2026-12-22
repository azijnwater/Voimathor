package fi.voima.thor.panel.root

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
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
import fi.voima.thor.replay.capture.AndroidAudioPlatform
import fi.voima.thor.replay.capture.AudioFeed
import fi.voima.thor.replay.capture.CHANNELS
import fi.voima.thor.replay.capture.CodecEncoder
import fi.voima.thor.replay.capture.PcmSource
import fi.voima.thor.replay.capture.SAMPLE_RATE
import fi.voima.thor.replay.capture.TICK_SAMPLES
import fi.voima.thor.replay.capture.TickPacer
import fi.voima.thor.replay.capture.sleepNanos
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
    private val phase = RecorderPhase()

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

    private val displayTokens = mutableListOf<IBinder>()
    private var videoThread: Thread? = null
    private var dualGlThread: Thread? = null
    private var audioFeedThread: Thread? = null
    private var audioOutThread: Thread? = null
    private var loopback: PcmSource? = null
    private var mic: PcmSource? = null
    private var audioFeed: AudioFeed? = null
    @Volatile private var activeInternalAudio: Boolean = false
    @Volatile private var activeMicAudio: Boolean = false

    /** True until the file is finished, so nothing opens it, starts over or ends this process too early. */
    val isRecording: Boolean get() = phase.busy

    fun getState(): ScreenRecordState {
        val active = phase.busy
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
            if (phase.busy) return false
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

                val session = checkNotNull(phase.begin()) { "already recording" }
                startedAtElapsedMs = SystemClock.elapsedRealtime()

                // Attach virtual display(s).
                if (targetMode == ScreenRecordState.RECORD_TARGET_BOTH) {
                    val startupLatch = CountDownLatch(1)
                    val startupError = AtomicReference<Throwable?>(null)
                    val startupOk = AtomicBoolean(false)
                    dualGlThread = Thread(
                        { runDualDisplayCompositor(session, inputSurface, width, height, normFps, startupLatch, startupOk, startupError) },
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
                videoThread = Thread({ drainVideoLoop(session, vCodec, outFile.parentFile ?: File("/sdcard")) }, "voima-rec-vid")
                    .apply { start() }

                // Start audio threads if active.
                if (expectAudio) {
                    val aCodec = audioCodec!!
                    val feed = AudioFeed(loopback, mic, CodecEncoder(aCodec), System::nanoTime, ::sleepNanos).also { audioFeed = it }
                    audioFeedThread = Thread({ feedAudio(session, feed) }, "voima-rec-aud-in").apply { start() }
                    audioOutThread = Thread({ drainAudioLoop(session, aCodec) }, "voima-rec-aud-out").apply { start() }
                }

                Log.i(TAG, "Manual recording started: target=$targetMode ${width}x${height}@${normFps}fps audio=$expectAudio")
                return true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start manual screen recording", t)
                stopLocked(REASON_START_ERROR)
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
        val wasRunning = phase.end()
        audioFeed?.stop()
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
        audioFeed = null
        joinQuietly(audioFeedThread, 500)
        audioFeedThread = null
        joinQuietly(audioOutThread, 500)
        audioOutThread = null

        // Release audio resources.
        closeAudioSources()
        runCatching { audioCodec?.stop() }
        runCatching { audioCodec?.release() }
        audioCodec = null

        // Release video codec & input surface.
        runCatching { videoCodec?.stop() }
        runCatching { videoCodec?.release() }
        videoCodec = null
        runCatching { videoInputSurface?.release() }
        videoInputSurface = null

        // Finalize muxer. A second stop finds none and leaves the finished file alone.
        var stopFailed = false
        val withoutPicture = synchronized(muxerLock) {
            val m = muxer
            val empty = !muxerGate.hasPicture && (m != null || reason == REASON_START_ERROR)
            if (muxerStarted) runCatching { m?.stop() }.onFailure {
                stopFailed = true
                Log.w(TAG, "The recording's file was not finished cleanly", it)
            }
            runCatching { m?.release() }
            muxer = null
            muxerGate.reset(expectAudio = false)
            empty
        }
        if (withoutPicture) {
            outputPath?.let { runCatching { File(it).delete() } }
            outputPath = null
        } else {
            lastStopReason = reasonAfterFinish(lastStopReason, stopFailed) { hasVideo(outputPath) }
        }
        phase.finished()
    }

    /** Terminates recording [session] once on a fatal runtime failure so state stops advancing. */
    private fun failActive(session: Int, reason: String) {
        if (phase.end(session)) {
            if (lastStopReason == null) lastStopReason = reason
            // The player's stop can get the lock first, and a new recording can start before this thread has it.
            Thread({ synchronized(lock) { if (phase.finishing(session)) stopLocked(reason) } }, "voima-rec-fail").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun drainVideoLoop(session: Int, codec: MediaCodec, storageDir: File) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val info = MediaCodec.BufferInfo()
        val statFs = runCatching { StatFs(storageDir.absolutePath) }.getOrNull()
        var lastStorageCheckMs = SystemClock.elapsedRealtime()

        while (phase.recording(session)) {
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
                        failActive(session, REASON_LOW_STORAGE)
                        break
                    }
                }
                val idx = codec.dequeueOutputBuffer(info, OUTPUT_WAIT_US)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    onTrackFormat(session, isVideo = true, codec.outputFormat)
                } else if (idx >= 0) {
                    try {
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isConfig && info.size > 0) {
                            val buf = codec.getOutputBuffer(idx)
                            if (buf != null) {
                                writeMuxerSample(session, isVideo = true, buf, info)
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(idx, false)
                    }
                }
            } catch (t: Throwable) {
                if (phase.recording(session)) {
                    Log.e(TAG, "Video encoder loop error", t)
                    failActive(session, REASON_ERROR)
                }
                break
            }
        }
    }

    private fun setupAudio(internalAudio: Boolean, micAudio: Boolean): Boolean {
        val platform = AndroidAudioPlatform(contextProvider())
        if (internalAudio) loopback = platform.openLoopback()
        if (micAudio) mic = platform.openMic()
        if (loopback == null && mic == null) return false
        return try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, TickPacer.MAX_TAKE * TICK_SAMPLES * 2)
                setInteger(MediaFormat.KEY_PRIORITY, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            audioCodec = codec
            activeInternalAudio = loopback != null
            activeMicAudio = mic != null
            true
        } catch (t: Throwable) {
            Log.w(TAG, "AAC encoder setup failed; continuing video-only", t)
            activeInternalAudio = false
            activeMicAudio = false
            closeAudioSources()
            false
        }
    }

    /** Loopback first, which unregisters its audio policy, then the microphone. */
    private fun closeAudioSources() {
        loopback?.close()
        loopback = null
        mic?.close()
        mic = null
    }

    /** Replay's feed: it wakes on a fixed schedule and catches up, so the sound stays with the picture. */
    private fun feedAudio(session: Int, feed: AudioFeed) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        feed.run()?.let { Log.w(TAG, "Audio feed loop error", it) }
        if (phase.recording(session)) onAudioUnavailable(session)
    }

    private fun drainAudioLoop(session: Int, codec: MediaCodec) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val info = MediaCodec.BufferInfo()
        while (phase.recording(session)) {
            try {
                val idx = codec.dequeueOutputBuffer(info, OUTPUT_WAIT_US)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    onTrackFormat(session, isVideo = false, codec.outputFormat)
                } else if (idx >= 0) {
                    try {
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isConfig && info.size > 0) {
                            val buf = codec.getOutputBuffer(idx)
                            if (buf != null) {
                                writeMuxerSample(session, isVideo = false, buf, info)
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(idx, false)
                    }
                }
            } catch (t: Throwable) {
                if (phase.recording(session)) {
                    Log.w(TAG, "Audio drain loop error", t)
                    onAudioUnavailable(session)
                }
                break
            }
        }
        if (phase.recording(session)) onAudioUnavailable(session)
    }

    private fun onAudioUnavailable(session: Int) {
        synchronized(muxerLock) {
            if (!phase.current(session)) return
            val m = muxer ?: return
            if (muxerGate.onAudioUnavailable()) {
                m.start()
            }
        }
    }

    private fun onTrackFormat(session: Int, isVideo: Boolean, format: MediaFormat) {
        synchronized(muxerLock) {
            if (!phase.current(session)) return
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

    private fun writeMuxerSample(session: Int, isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(muxerLock) {
            if (!phase.current(session)) return
            val m = muxer ?: return
            muxerGate.write(isVideo, info.presentationTimeUs) { track ->
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                m.writeSampleData(track, buffer, info)
            }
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
        session: Int,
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
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                "eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}"
            }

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

            while (phase.recording(session)) {
                val dirty = frameGate.awaitDirty(DUAL_IDLE_WAIT_MS)
                if (!phase.recording(session)) break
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
            if (phase.recording(session)) {
                Log.e(TAG, "Dual-display GL compositor error", t)
                failActive(session, REASON_ERROR)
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

    /** Whether Android can open the finished file and finds a video in it. */
    private fun hasVideo(path: String?): Boolean {
        if (path == null) return false
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(path)
            (0 until extractor.trackCount).any {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
        } finally {
            extractor.release()
        }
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
        const val REASON_UNFINISHED: String = "unfinished"

        /** The muxer also reports an error for a file that plays, such as one with a silent track, so the file decides. */
        internal fun reasonAfterFinish(reason: String?, stopFailed: Boolean, plays: () -> Boolean): String? {
            if (!stopFailed) return reason
            // Opening or releasing the extractor can also fail. The next recording must still be able to start.
            val playable = try { plays() } catch (_: Exception) { false }
            return if (playable) reason else REASON_UNFINISHED
        }
        private const val REASON_START_ERROR: String = "start_error"
        private const val DUAL_START_TIMEOUT_MS: Long = 3_000L
        private const val DUAL_IDLE_WAIT_MS: Long = 200L
        private const val OUTPUT_WAIT_US: Long = 200_000L
        private const val MIN_FREE_STORAGE_BYTES: Long = 100L * 1024L * 1024L
        private const val STORAGE_CHECK_INTERVAL_MS: Long = 5_000L

        private const val AUDIO_BIT_RATE = 128_000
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
 * Where a recording is. Between [end] and [finished] the threads and the encoder stop and the file gets its index: it
 * no longer records, but it is still [busy]. An automatic stop (low storage, an encoder error) does that on a thread
 * of its own.
 *
 * Every recording has a number. A thread that outlives its recording asks with its own number, so it can't take the
 * next recording for the one it belongs to.
 */
internal class RecorderPhase {
    private enum class Phase { IDLE, RECORDING, FINISHING }

    private class State(val phase: Phase, val session: Int)

    private val state = AtomicReference(State(Phase.IDLE, 0))

    val busy: Boolean get() = state.get().phase != Phase.IDLE

    fun recording(session: Int): Boolean = isIn(Phase.RECORDING, session)

    fun finishing(session: Int): Boolean = isIn(Phase.FINISHING, session)

    /** True until a newer recording begins. */
    fun current(session: Int): Boolean = state.get().session == session

    /** The new recording's number, or null while another one is busy. */
    fun begin(): Int? {
        val now = state.get()
        val next = State(Phase.RECORDING, now.session + 1)
        return next.session.takeIf { now.phase == Phase.IDLE && state.compareAndSet(now, next) }
    }

    /** Ends recording [session], by default the running one; true for the one caller that ended it. */
    fun end(session: Int = state.get().session): Boolean {
        val now = state.get()
        return now.phase == Phase.RECORDING && now.session == session &&
            state.compareAndSet(now, State(Phase.FINISHING, session))
    }

    fun finished() = state.set(State(Phase.IDLE, state.get().session))

    private fun isIn(phase: Phase, session: Int) = state.get().let { it.phase == phase && it.session == session }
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
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L

    /** True once a frame is in the file. */
    val hasPicture: Boolean get() = lastVideoPtsUs >= 0L

    fun reset(expectAudio: Boolean) {
        lastVideoPtsUs = -1L
        lastAudioPtsUs = -1L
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

    /** Hands [sink] the track for a sample that is newer than the last one written; a failed write doesn't count. */
    fun write(isVideo: Boolean, ptsUs: Long, sink: (track: Int) -> Unit) {
        val track = if (isVideo) videoTrackIndex else audioTrackIndex
        if (!started || track < 0 || ptsUs <= (if (isVideo) lastVideoPtsUs else lastAudioPtsUs)) return
        sink(track)
        if (isVideo) lastVideoPtsUs = ptsUs else lastAudioPtsUs = ptsUs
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
