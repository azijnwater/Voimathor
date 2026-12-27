package fi.voima.thor.replay

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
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
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Hardware-accelerated video stitcher used only when a [ClipPlan] spans multiple video formats
 * (e.g. 720p60 segments followed by 1080p60 segments after a live setting change).
 *
 * Each run of pieces with the same format is decoded to an OES [SurfaceTexture] and rendered via OpenGL ES 2.0 into a single
 * target-resolution H.264 encoder, producing one consistent video track with valid SPS/PPS and
 * strictly monotonic timestamps.
 */
internal object VideoStitcher {
    private const val EGL_RECORDABLE_ANDROID = 0x3142
    private const val TIMEOUT_US = 10_000L
    private const val FRAME_WAIT_MS = 2_000L

    private const val VERTEX_SHADER = """
        attribute vec4 aPosition;
        attribute vec4 aTexCoord;
        uniform mat4 uTexMatrix;
        varying vec2 vTexCoord;
        void main() {
            gl_Position = aPosition;
            vTexCoord = (uTexMatrix * aTexCoord).xy;
        }
    """

    private const val FRAGMENT_SHADER = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying vec2 vTexCoord;
        uniform samplerExternalOES sTexture;
        void main() {
            gl_FragColor = texture2D(sTexture, vTexCoord);
        }
    """

    private val QUAD_COORDS = floatArrayOf(
        -1f, -1f, 0f, 0f,
        1f, -1f, 1f, 0f,
        -1f, 1f, 0f, 1f,
        1f, 1f, 1f, 1f,
    )

    fun transcodeVideo(
        plan: ClipPlan,
        targetVideo: TrackFormat,
        onOutputFormat: (MediaFormat) -> Unit,
        onEncodedSample: (ByteBuffer, MediaCodec.BufferInfo) -> Unit,
    ) {
        val targetW = targetVideo.width
        val targetH = targetVideo.height
        val bitRate = if (targetW >= 1920 || targetH >= 1080) {
            ReplayQuality.P1080_60.bitRate
        } else {
            ReplayQuality.P720_60.bitRate
        }

        val encoderFormat = MediaFormat.createVideoFormat(targetVideo.mime, targetW, targetH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val encoder = MediaCodec.createEncoderByType(targetVideo.mime)
        var encoderSurface: Surface? = null
        var egl: EglPipeline? = null
        val encInfo = MediaCodec.BufferInfo()
        var formatDelivered = false
        var lastRenderedPtsUs = -1L

        val deadline = NoProgressDeadline()

        fun drainEncoder(endOfStream: Boolean) {
            if (endOfStream) {
                encoder.signalEndOfInputStream()
                deadline.noteProgress()
            }
            while (true) {
                val outIdx = encoder.dequeueOutputBuffer(encInfo, if (endOfStream) TIMEOUT_US else 0L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) break
                        deadline.check("video-encoder-eos")
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        deadline.noteProgress()
                        if (!formatDelivered) {
                            formatDelivered = true
                            onOutputFormat(encoder.outputFormat)
                        }
                    }
                    outIdx >= 0 -> {
                        deadline.noteProgress()
                        val isConfig = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val outBuf = encoder.getOutputBuffer(outIdx)
                        if (!isConfig && encInfo.size > 0 && outBuf != null) {
                            outBuf.position(encInfo.offset)
                            outBuf.limit(encInfo.offset + encInfo.size)
                            onEncodedSample(outBuf, encInfo)
                        }
                        val eos = (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        encoder.releaseOutputBuffer(outIdx, false)
                        if (eos) break
                    }
                }
            }
        }

        try {
            encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderSurface = encoder.createInputSurface()
            encoder.start()

            val pipeline = EglPipeline(encoderSurface, targetW, targetH).also { egl = it }

            for (run in plan.videoRuns) {
                decodeRun(
                    run = run,
                    startUs = plan.startUs,
                    endUs = plan.endUs,
                    pipeline = pipeline,
                    onFrameRendered = { rawRelPtsUs ->
                        val ptsUs = maxOf(rawRelPtsUs.coerceAtLeast(0L), lastRenderedPtsUs + 1L)
                        lastRenderedPtsUs = ptsUs
                        pipeline.drawAndSwap(ptsUs * 1_000L)
                        drainEncoder(endOfStream = false)
                    },
                    onPollEncoder = { drainEncoder(endOfStream = false) },
                )
            }

            drainEncoder(endOfStream = true)
        } finally {
            runCatching { egl?.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { encoderSurface?.release() }
        }
    }

    private fun decodeRun(
        run: List<ClipPlan.Piece>,
        startUs: Long,
        endUs: Long,
        pipeline: EglPipeline,
        onFrameRendered: (relPtsUs: Long) -> Unit,
        onPollEncoder: () -> Unit,
    ) {
        val videoFormat = run.first().videoFormat
        val decoder = MediaCodec.createDecoderByType(videoFormat.mime)
        val decInfo = MediaCodec.BufferInfo()
        val deadline = NoProgressDeadline()

        fun drainDecoderUntil(waitForEos: Boolean): Boolean {
            while (true) {
                val outIdx = decoder.dequeueOutputBuffer(decInfo, if (waitForEos) TIMEOUT_US else 0L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!waitForEos) return false
                        onPollEncoder()
                        deadline.check("video-decoder-eos")
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> deadline.noteProgress()
                    outIdx >= 0 -> {
                        deadline.noteProgress()
                        val eos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val render = decInfo.size > 0 && decInfo.presentationTimeUs >= startUs
                        if (render) {
                            pipeline.armFrameWait()
                            decoder.releaseOutputBuffer(outIdx, true)
                            if (pipeline.awaitFrame()) {
                                onFrameRendered(decInfo.presentationTimeUs - startUs)
                            }
                        } else {
                            decoder.releaseOutputBuffer(outIdx, false)
                        }
                        if (eos) return true
                    }
                }
            }
        }

        try {
            val decFmt = MediaFormat.createVideoFormat(videoFormat.mime, videoFormat.width, videoFormat.height)
            videoFormat.csd.forEachIndexed { i, bytes ->
                decFmt.setByteBuffer("csd-$i", ByteBuffer.wrap(bytes))
            }
            decoder.configure(decFmt, pipeline.decoderSurface, null, 0)
            decoder.start()

            val scratch = RecordCodec.SampleScratch()
            fun decode(track: Track, ptsUs: Long, key: Boolean, data: ByteArray, size: Int) {
                if (track != Track.VIDEO) return
                var queued = false
                deadline.noteProgress()
                while (!queued) {
                    var inIdx = decoder.dequeueInputBuffer(0L)
                    if (inIdx < 0) {
                        drainDecoderUntil(waitForEos = false)
                        inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    }
                    if (inIdx >= 0) {
                        deadline.noteProgress()
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        inBuf.put(data, 0, size)
                        val flags = if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        decoder.queueInputBuffer(inIdx, 0, size, ptsUs, flags)
                        queued = true
                    } else {
                        deadline.check("video-decoder-in")
                    }
                    drainDecoderUntil(waitForEos = false)
                }
            }

            for (piece in run) piece.forEachSampleRaw(startUs, endUs, scratch, trackFilter = Track.VIDEO, block = ::decode)

            // Signal EOS to decoder and flush remaining frames for this run.
            deadline.noteProgress()
            while (true) {
                val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    deadline.noteProgress()
                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                deadline.check("video-decoder-eos-in")
                drainDecoderUntil(waitForEos = false)
            }
            drainDecoderUntil(waitForEos = true)
        } finally {
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
        }
    }

    /** Self-contained EGL 1.4 + GLES 2.0 OES quad renderer feeding the encoder's input surface. */
    private class EglPipeline(
        encoderSurface: Surface,
        private val targetWidth: Int,
        private val targetHeight: Int,
    ) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program: Int = 0
        private var textureId: Int = 0
        private var aPosition: Int = -1
        private var aTexCoord: Int = -1
        private var uTexMatrix: Int = -1
        private val vertexBuf: FloatBuffer
        private val texMatrix = FloatArray(16)

        private var callbackThread: HandlerThread? = null
        private val frameLock = Object()
        private var frameAvailable = false

        private var _surfaceTexture: SurfaceTexture? = null
        private var _decoderSurface: Surface? = null
        val surfaceTexture: SurfaceTexture get() = _surfaceTexture!!
        val decoderSurface: Surface get() = _decoderSurface!!

        init {
            vertexBuf = ByteBuffer.allocateDirect(QUAD_COORDS.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply { put(QUAD_COORDS); position(0) }

            try {
                eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
                val version = IntArray(2)
                check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

                val attribList = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL_RECORDABLE_ANDROID, 1,
                    EGL14.EGL_NONE,
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val numConfigs = IntArray(1)
                check(EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
                    "eglChooseConfig failed"
                }
                val config = configs[0]!!
                eglContext = EGL14.eglCreateContext(
                    eglDisplay,
                    config,
                    EGL14.EGL_NO_CONTEXT,
                    intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                    0,
                )
                check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

                eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
                check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
                check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }

                val textures = IntArray(1)
                GLES20.glGenTextures(1, textures, 0)
                textureId = textures[0]
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

                program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
                aPosition = GLES20.glGetAttribLocation(program, "aPosition")
                aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
                uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")

                val thread = HandlerThread("replay-stitch-gl").apply { start() }.also { callbackThread = it }
                val st = SurfaceTexture(textureId).apply {
                    setOnFrameAvailableListener({
                        synchronized(frameLock) {
                            frameAvailable = true
                            frameLock.notifyAll()
                        }
                    }, Handler(thread.looper))
                }.also { _surfaceTexture = it }
                _decoderSurface = Surface(st)
            } catch (t: Throwable) {
                release()
                throw t
            }
        }

        fun armFrameWait() {
            synchronized(frameLock) { frameAvailable = false }
        }

        fun awaitFrame(): Boolean {
            synchronized(frameLock) {
                val deadlineNs = System.nanoTime() + FRAME_WAIT_MS * 1_000_000L
                while (!frameAvailable) {
                    val remainingMs = (deadlineNs - System.nanoTime() + 999_999L) / 1_000_000L
                    if (remainingMs <= 0L) return false
                    frameLock.wait(remainingMs)
                }
                frameAvailable = false
                return true
            }
        }

        fun drawAndSwap(ptsNs: Long) {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(texMatrix)

            GLES20.glViewport(0, 0, targetWidth, targetHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)

            vertexBuf.position(0)
            GLES20.glEnableVertexAttribArray(aPosition)
            GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, vertexBuf)

            vertexBuf.position(2)
            GLES20.glEnableVertexAttribArray(aTexCoord)
            GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, vertexBuf)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glDisableVertexAttribArray(aPosition)
            GLES20.glDisableVertexAttribArray(aTexCoord)

            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        fun release() {
            runCatching { _decoderSurface?.release() }
            _decoderSurface = null
            runCatching { _surfaceTexture?.release() }
            _surfaceTexture = null
            runCatching { callbackThread?.quitSafely() }
            callbackThread = null
            if (program != 0) {
                runCatching { GLES20.glDeleteProgram(program) }
                program = 0
            }
            if (textureId != 0) {
                runCatching { GLES20.glDeleteTextures(1, intArrayOf(textureId), 0) }
                textureId = 0
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                    eglSurface = EGL14.EGL_NO_SURFACE
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                runCatching { EGL14.eglTerminate(eglDisplay) }
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
        }

        private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            val status = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
            check(status[0] == GLES20.GL_TRUE) { "GLES link failed: ${GLES20.glGetProgramInfoLog(prog)}" }
            return prog
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] == GLES20.GL_TRUE) { "GLES shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}" }
            return shader
        }
    }
}
