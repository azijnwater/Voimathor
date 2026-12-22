package fi.voima.thor.replay.capture

import fi.voima.thor.replay.CaptureArgs
import fi.voima.thor.replay.CaptureFailure
import fi.voima.thor.replay.Track

/** A started video encoder fed through an input surface of type [S]. */
interface VideoEncoder<S> : Encoder {
    val surface: S
}

/** A virtual display drawing the top screen into an encoder's surface. */
fun interface Mirror {
    /** Swallows its own errors. */
    fun destroy()
}

interface VideoPlatform<S> {
    /** A configured and started encoder, or null after releasing whatever it made. */
    fun openEncoder(width: Int, height: Int, fps: Int, bitRate: Int): VideoEncoder<S>?

    /** The top screen mirrored into [surface] at [width]×[height], or null after cleaning up. */
    fun mirror(surface: S, width: Int, height: Int): Mirror?
}

/**
 * The top screen as encoded video. An encoder error while running sends [CaptureFailure.ENCODER] and calls [onStop],
 * which stops the whole capture process; it must not block on this capture's own thread.
 *
 * A silent period with no output is not treated as an error: on a still screen or when the display is off,
 * SurfaceFlinger produces no new frames and Qualcomm's surface AVC encoder does not repeat frames indefinitely.
 * Genuine codec failures still surface as exceptions from dequeue, release, or keyframe requests.
 */
class VideoCapture<S>(
    private val platform: VideoPlatform<S>,
    private val args: CaptureArgs,
    private val sink: CaptureSink,
    private val onStop: () -> Unit,
    private val nowNs: () -> Long = System::nanoTime,
) {
    private var encoder: VideoEncoder<S>? = null
    private var mirror: Mirror? = null
    private var drain: DrainLoop? = null
    private var thread: Thread? = null
    private var stopped = false

    /** Null once frames can flow, or why not. */
    @Synchronized
    fun start(): CaptureFailure? {
        if (stopped) return CaptureFailure.ENCODER
        val enc = platform.openEncoder(args.width, args.height, args.fps, args.bitRate) ?: return CaptureFailure.ENCODER
        val m = platform.mirror(enc.surface, args.width, args.height) ?: run {
            enc.close()
            return CaptureFailure.MIRROR
        }
        encoder = enc
        mirror = m
        val loop = DrainLoop(Track.VIDEO, enc, sink, nowNs, KeyframePacer()).also { drain = it }
        thread = captureThread("replay-video") {
            loop.run()?.let { error ->
                captureLog("video encoder failed; stopping replay", error)
                sink.fail(CaptureFailure.ENCODER)
                onStop()
            }
        }
        return null
    }

    /** Thread, then display, then encoder: SurfaceFlinger stops drawing before the surface goes away. */
    @Synchronized
    fun stop() {
        if (stopped) return
        stopped = true
        drain?.stop()
        joinOther(thread, 500)
        runCatching { mirror?.destroy() }
        runCatching { encoder?.close() }
    }
}

interface AudioPlatform {
    /** The game-sound loopback, or null. Closing it also unregisters its audio policy. */
    fun openLoopback(): PcmSource?

    /** The microphone, stereo or else mono, or null. */
    fun openMic(): PcmSource?

    /** A started AAC encoder, or null. */
    fun openEncoder(): Encoder?
}

/**
 * Game sound, and the microphone with [withMic], either as live AAC ([rawPcm] = false) or as raw 16-bit PCM
 * ([rawPcm] = true, encoded to AAC only when saving a clip). Audio is optional: a false [start] or an error while
 * running leaves the video untouched.
 */
class AudioCapture(
    private val platform: AudioPlatform,
    private val withMic: Boolean,
    private val sink: CaptureSink,
    private val nowNs: () -> Long = System::nanoTime,
    private val sleepNs: (Long) -> Unit = ::sleepNanos,
    private val rawPcm: Boolean = false,
) {
    private var loopback: PcmSource? = null
    private var mic: PcmSource? = null
    private var encoder: Encoder? = null
    private var feed: AudioFeed? = null
    private var rawFeed: RawAudioFeed? = null
    private var drain: DrainLoop? = null
    private var feedThread: Thread? = null
    private var drainThread: Thread? = null
    private var stopped = false

    /** False means no audio this session. */
    @Synchronized
    fun start(): Boolean {
        if (stopped) return false
        val game = platform.openLoopback().also { loopback = it }
        if (game == null) captureLog("game audio loopback did not open")
        val voice = if (withMic) platform.openMic().also { mic = it } else null
        if (withMic && voice == null) captureLog("microphone did not open; recording game audio only")
        if (game == null && voice == null) return false
        if (rawPcm) {
            val f = RawAudioFeed(game, voice, sink, nowNs, sleepNs).also { rawFeed = it }
            feedThread = captureThread("replay-audio") { f.run()?.let(::failed) }
            return true
        }
        val enc = platform.openEncoder() ?: run {
            captureLog("AAC encoder did not start; recording video only")
            closeSources()
            return false
        }
        encoder = enc
        val f = AudioFeed(game, voice, enc, nowNs, sleepNs).also { feed = it }
        val d = DrainLoop(Track.AUDIO, enc, sink, nowNs).also { drain = it }
        feedThread = captureThread("replay-audio-in") { f.run()?.let(::failed) }
        drainThread = captureThread("replay-audio-out") { d.run()?.let(::failed) }
        return true
    }

    private fun failed(error: Throwable) {
        captureLog("audio failed; recording video only from now on", error)
        stop()
    }

    @Synchronized
    fun stop() {
        if (stopped) return
        stopped = true
        feed?.stop()
        rawFeed?.stop()
        drain?.stop()
        joinOther(feedThread, 400)
        joinOther(drainThread, 400)
        closeSources()
        runCatching { encoder?.close() }
        encoder = null
    }

    /** Loopback first, which unregisters the policy after its record, then the microphone. */
    private fun closeSources() {
        runCatching { loopback?.close() }
        loopback = null
        runCatching { mic?.close() }
        mic = null
    }
}
