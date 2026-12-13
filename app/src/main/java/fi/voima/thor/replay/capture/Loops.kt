package fi.voima.thor.replay.capture

import android.os.Process
import android.util.Log
import fi.voima.thor.replay.Track

internal const val SAMPLE_RATE = 48_000
internal const val CHANNELS = 2
internal const val TICK_FRAMES = SAMPLE_RATE / 10
internal const val TICK_SAMPLES = TICK_FRAMES * CHANNELS
internal const val TICK_NS = 100_000_000L
private const val OUTPUT_WAIT_US = 100_000L
private const val INPUT_WAIT_US = 50_000L

/** A blocking read that returns sooner was served from sound already buffered. */
private const val WAITED_NS = 1_000_000L

/**
 * Moves one encoder's output to the sink until [stop]: formats as they change, samples through an [OutputFilter],
 * and every buffer index back to the encoder. With [keyframes], it asks for a keyframe when none came for a while.
 * With [stall], it fails when no sample has gone to the sink for that long, as a throwing encoder does.
 */
class DrainLoop(
    private val track: Track,
    private val encoder: Encoder,
    private val sink: CaptureSink,
    private val nowNs: () -> Long,
    private val keyframes: KeyframePacer? = null,
    private val stall: StallWatch? = null,
) {
    @Volatile private var running = true
    private val filter = OutputFilter()

    fun stop() {
        running = false
    }

    /** Runs until [stop]. Returns the error that ended it early, or null. */
    fun run(): Throwable? = runUntilStopped({ running }, ::step)

    fun step() {
        val out = encoder.dequeueOutput(OUTPUT_WAIT_US)
        var sent = false
        when (out) {
            EncoderOutput.None -> Unit
            is EncoderOutput.Format -> sink.format(track, out.format)
            is EncoderOutput.Buffer -> try {
                sent = filter.admit(out)
                if (sent) sink.sample(track, out.key, out.ptsUs, out.bytes, out.size)
            } finally {
                encoder.release(out.index)
            }
        }
        if (keyframes == null && stall == null) return
        val now = nowNs()
        if (sent) stall?.output(now)
        if (out is EncoderOutput.Buffer && out.key && !out.config) keyframes?.keyframeOut(now)
        check(stall?.stalled(now) != true) { "no $track output for a while" }
        if (keyframes?.shouldRequest(now) == true) encoder.requestKeyframe()
    }
}

/** Something that gives 16-bit PCM at 48 kHz. Reads return a sample count and throw when the source breaks. */
interface PcmSource {
    /** 1 or 2. */
    val channels: Int

    /** Whatever is buffered, up to [max] samples, without waiting. */
    fun readNow(dst: ShortArray, max: Int): Int

    /** Waits for [count] samples. */
    fun readBlocking(dst: ShortArray, count: Int): Int

    /** Stops and releases the source and anything it owns. Swallows its own errors. */
    fun close()
}

/**
 * Feeds the AAC encoder one chunk per tick. Without a microphone, the tick schedule paces it and it takes what the
 * loopback has buffered. With one, the microphone's blocking read paces it and the loopback is mixed in. A tick with
 * no sound at all sends silence, so the track has no holes.
 */
class AudioFeed(
    private val loopback: PcmSource?,
    private val mic: PcmSource?,
    private val encoder: Encoder,
    private val nowNs: () -> Long,
    private val sleepNs: (Long) -> Unit,
) {
    @Volatile private var running = true
    private val pacer = TickPacer(TICK_NS)
    private val clock = AudioClock(SAMPLE_RATE)
    private val chunk = ShortArray(TickPacer.MAX_TAKE * TICK_SAMPLES)
    private val game = ShortArray(TICK_SAMPLES)
    private val mono = ShortArray(TICK_FRAMES)

    fun stop() {
        running = false
    }

    fun run(): Throwable? = runUntilStopped({ running }, ::step)

    fun step() {
        val read = if (mic != null) readWithMic(mic) else readGame()
        val samples = if (read.samples > 0) read.samples else TICK_SAMPLES.also { chunk.fill(0, 0, it) }
        // Stamped before the wait for an input buffer, so a dropped chunk still moves the count on.
        val ptsUs = clock.stamp(samples / CHANNELS, nowNs() / 1_000, read.drained)
        val index = encoder.dequeueInput(INPUT_WAIT_US)
        if (index >= 0) encoder.queueInput(index, chunk, samples, ptsUs)
    }

    /** [drained]: nothing more was buffered behind these samples, so they ended now. */
    private class Read(val samples: Int, val drained: Boolean)

    /** Up to [TickPacer.MAX_TAKE] ticks each wake, so sound left over from a stall drains. */
    private fun readGame(): Read {
        sleepNs(pacer.delayNs(nowNs()))
        pacer.wake(nowNs())
        val n = loopback?.readNow(chunk, chunk.size) ?: 0
        return Read(n, drained = n < chunk.size)
    }

    private fun readWithMic(mic: PcmSource): Read {
        val startNs = nowNs()
        val micSamples = if (mic.channels == CHANNELS) {
            mic.readBlocking(chunk, TICK_SAMPLES)
        } else {
            val frames = mic.readBlocking(mono, TICK_FRAMES)
            Pcm.widen(mono, frames, chunk)
            frames * CHANNELS
        }
        val waited = nowNs() - startNs >= WAITED_NS
        val gameSamples = loopback?.readNow(game, TICK_SAMPLES) ?: 0
        return Read(Pcm.mixInto(chunk, micSamples, game, gameSamples), drained = waited)
    }
}

private inline fun runUntilStopped(running: () -> Boolean, step: () -> Unit): Throwable? {
    while (running()) {
        try {
            step()
        } catch (t: Throwable) {
            // A stop can make the codec throw on its way out; that is not a failure.
            return if (running()) t else null
        }
    }
    return null
}

/** A capture thread at background priority, so the game comes first. */
internal fun captureThread(name: String, body: () -> Unit): Thread = Thread({
    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
    body()
}, name).apply { start() }

/** Joins [thread] unless it is the caller, which happens when a capture stops itself after an error. */
internal fun joinOther(thread: Thread?, timeoutMs: Long) {
    if (thread != null && thread !== Thread.currentThread()) runCatching { thread.join(timeoutMs) }
}

internal fun captureLog(message: String, error: Throwable? = null) {
    runCatching { Log.w("VoimaReplayCapture", message, error) }
}

internal fun sleepNanos(ns: Long) {
    if (ns > 0) Thread.sleep(ns / 1_000_000, (ns % 1_000_000).toInt())
}
