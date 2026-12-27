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
}

/**
 * Game sound, and the microphone with [withMic], as raw 16-bit PCM. It becomes AAC only when a clip is saved. Audio is
 * optional: a false [start] or an error while running leaves the video untouched.
 */
class AudioCapture(
    private val platform: AudioPlatform,
    private val withMic: Boolean,
    private val sink: CaptureSink,
    private val nowNs: () -> Long = System::nanoTime,
    private val sleepNs: (Long) -> Unit = ::sleepNanos,
) {
    private var loopback: PcmSource? = null
    private var mic: PcmSource? = null
    private var feed: RawAudioFeed? = null
    private var thread: Thread? = null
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
        // It filled while the microphone opened, and the microphone's pace never catches up.
        if (voice != null) game?.dropBuffered()
        val f = RawAudioFeed(game, voice, sink, nowNs, sleepNs).also { feed = it }
        thread = captureThread("replay-audio") { f.run()?.let(::failed) }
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
        joinOther(thread, 400)
        // Loopback first, which unregisters the policy after its record.
        runCatching { loopback?.close() }
        loopback = null
        runCatching { mic?.close() }
        mic = null
    }
}
