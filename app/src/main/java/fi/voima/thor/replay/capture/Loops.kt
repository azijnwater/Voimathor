package fi.voima.thor.replay.capture

import android.os.Process
import android.util.Log
import fi.voima.thor.replay.Track
import fi.voima.thor.replay.TrackFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val SAMPLE_RATE = 48_000
internal const val CHANNELS = 2
internal const val TICK_FRAMES = SAMPLE_RATE / 10
internal const val TICK_SAMPLES = TICK_FRAMES * CHANNELS
internal const val TICK_NS = 100_000_000L

/** More than any buffer here holds. */
private const val MAX_DROPPED_TICKS = 10
private const val OUTPUT_WAIT_US = 200_000L
private const val INPUT_WAIT_US = 50_000L

/** A blocking read that returns sooner was served from sound already buffered. */
private const val WAITED_NS = 1_000_000L

/**
 * Moves one encoder's output to the sink until [stop]: formats as they change, samples through an [OutputFilter],
 * and every buffer index back to the encoder. With [keyframes], it asks for a keyframe when none came for a while.
 */
class DrainLoop(
    private val track: Track,
    private val encoder: Encoder,
    private val sink: CaptureSink,
    private val nowNs: () -> Long,
    private val keyframes: KeyframePacer? = null,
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
        when (out) {
            EncoderOutput.None -> Unit
            is EncoderOutput.Format -> sink.format(track, out.format)
            is EncoderOutput.Buffer -> {
                var primary: Throwable? = null
                try {
                    if (filter.admit(out)) sink.sample(track, out.key, out.ptsUs, out.bytes, out.size)
                } catch (t: Throwable) {
                    primary = t
                    throw t
                } finally {
                    if (primary != null) {
                        runCatching { encoder.release(out.index) }.onFailure { primary.addSuppressed(it) }
                    } else {
                        encoder.release(out.index)
                    }
                }
            }
        }
        if (keyframes == null) return
        val now = nowNs()
        if (out is EncoderOutput.Buffer && !out.config && out.size > 0) {
            if (out.key) keyframes.keyframeOut(now) else keyframes.nonKeyframeOut(now)
        }
        if (keyframes.shouldRequest(now)) encoder.requestKeyframe()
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
 * Throws away what is buffered. Bounded, since a source that is never empty must not hold the start up. A source that
 * breaks here breaks again in the feed, which then goes on without sound.
 */
internal fun PcmSource.dropBuffered() {
    val scratch = ShortArray(TICK_SAMPLES)
    runCatching { repeat(MAX_DROPPED_TICKS) { if (readNow(scratch, scratch.size) < scratch.size) return } }
}

/** Shared PCM reader/mixer/clock used by both [AudioFeed] (screen recording) and [RawAudioFeed] (replay). */
private class PcmChunkReader(
    private val loopback: PcmSource?,
    private val mic: PcmSource?,
    private val nowNs: () -> Long,
    private val sleepNs: (Long) -> Unit,
) {
    private val pacer = TickPacer(TICK_NS)
    private val clock = AudioClock(SAMPLE_RATE)
    val chunk = ShortArray(TickPacer.MAX_TAKE * TICK_SAMPLES)
    private val game = ShortArray(TICK_SAMPLES)
    private val mono = ShortArray(TICK_FRAMES)
    private var readDrained = false
    var lastPtsUs: Long = 0L
        private set

    fun readNext(emitSilence: Boolean = true): Int {
        val readSamples = if (mic != null) readWithMic(mic) else readGame()
        if (readSamples <= 0 && !emitSilence) {
            clock.noteIdle()
            return 0
        }
        val samples = if (readSamples > 0) readSamples else TICK_SAMPLES.also { chunk.fill(0, 0, it) }
        // Stamped before any encoder/sink handoff, so a dropped chunk still moves the count on.
        lastPtsUs = clock.stamp(samples / CHANNELS, nowNs() / 1_000, readDrained)
        return samples
    }

    /** Up to [TickPacer.MAX_TAKE] ticks each wake, so sound left over from a stall drains. */
    private fun readGame(): Int {
        sleepNs(pacer.delayNs(nowNs()))
        pacer.wake(nowNs())
        val n = loopback?.readNow(chunk, chunk.size) ?: 0
        readDrained = n < chunk.size
        return n
    }

    private fun readWithMic(mic: PcmSource): Int {
        val startNs = nowNs()
        val micSamples = if (mic.channels == CHANNELS) {
            mic.readBlocking(chunk, TICK_SAMPLES)
        } else {
            val frames = mic.readBlocking(mono, TICK_FRAMES)
            Pcm.widen(mono, frames, chunk)
            frames * CHANNELS
        }
        readDrained = nowNs() - startNs >= WAITED_NS
        val gameSamples = loopback?.readNow(game, TICK_SAMPLES) ?: 0
        return Pcm.mixInto(chunk, micSamples, game, gameSamples)
    }
}

/**
 * Feeds the AAC encoder one chunk per tick. Without a microphone, the tick schedule paces it and it takes what the
 * loopback has buffered. With one, the microphone's blocking read paces it and the loopback is mixed in. A tick with
 * no sound at all sends silence, so the track has no holes.
 */
class AudioFeed(
    loopback: PcmSource?,
    mic: PcmSource?,
    private val encoder: Encoder,
    nowNs: () -> Long,
    sleepNs: (Long) -> Unit,
) {
    @Volatile private var running = true
    private val reader = PcmChunkReader(loopback, mic, nowNs, sleepNs)

    fun stop() {
        running = false
    }

    fun run(): Throwable? = runUntilStopped({ running }, ::step)

    fun step() {
        val samples = reader.readNext()
        val index = encoder.dequeueInput(INPUT_WAIT_US)
        if (index >= 0) encoder.queueInput(index, reader.chunk, samples, reader.lastPtsUs)
    }
}

/**
 * Streams raw 16-bit little-endian stereo 48 kHz PCM straight into [sink] on a single thread without running a live
 * software AAC encoder. AAC encoding is deferred to clip save time, eliminating continuous `media.swcodec` CPU load.
 */
class RawAudioFeed(
    loopback: PcmSource?,
    mic: PcmSource?,
    private val sink: CaptureSink,
    nowNs: () -> Long,
    sleepNs: (Long) -> Unit,
) {
    @Volatile private var running = true
    private val reader = PcmChunkReader(loopback, mic, nowNs, sleepNs)
    private val pcmBytes = ByteArray(TickPacer.MAX_TAKE * TICK_SAMPLES * 2)
    private val pcmShorts = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    private var formatSent = false

    fun stop() {
        running = false
    }

    fun run(): Throwable? = runUntilStopped({ running }, ::step)

    fun step() {
        // Skip silent ticks when nothing is playing (either 0 samples or all-zero digital silence from REMOTE_SUBMIX);
        // PcmGapFiller synthesizes exact silence across gaps >100 ms on clip save.
        val samples = reader.readNext(emitSilence = false)
        if (samples <= 0) return
        if (Pcm.isAllZero(reader.chunk, samples)) return
        pcmShorts.clear()
        pcmShorts.put(reader.chunk, 0, samples)
        val byteLen = samples * 2
        if (!formatSent) {
            sink.format(Track.AUDIO, RAW_PCM_FORMAT)
            formatSent = true
        }
        sink.sample(Track.AUDIO, key = true, reader.lastPtsUs, pcmBytes, byteLen)
    }

    companion object {
        val RAW_PCM_FORMAT = TrackFormat(
            mime = TrackFormat.MIME_AUDIO_RAW,
            sampleRate = SAMPLE_RATE,
            channels = CHANNELS,
        )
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

/** A capture thread at background priority on the small cores, so the game comes first. */
internal fun captureThread(name: String, body: () -> Unit): Thread = Thread({
    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
    runCatching { File("/dev/cpuset/background/tasks").writeText("${Process.myTid()}") }
        .onFailure { captureLog("$name is not on the small cores", it) }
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
