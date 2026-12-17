package fi.voima.thor.replay.capture

import fi.voima.thor.replay.CaptureFailure
import fi.voima.thor.replay.Track
import fi.voima.thor.replay.TrackFormat
import java.util.ArrayDeque

class FakeClock(@Volatile var ns: Long = 1_000_000_000L) {
    val now: () -> Long = { ns }
    val sleep: (Long) -> Unit = { ns += it }
}

class SinkSample(val track: Track, val key: Boolean, val ptsUs: Long, val bytes: List<Byte>)

class RecordingSink : CaptureSink {
    val formats = mutableListOf<Pair<Track, TrackFormat>>()
    val samples = mutableListOf<SinkSample>()
    val failures = mutableListOf<CaptureFailure>()

    @Synchronized override fun format(track: Track, format: TrackFormat) { formats += track to format }

    @Synchronized override fun sample(track: Track, key: Boolean, ptsUs: Long, bytes: ByteArray, length: Int) {
        samples += SinkSample(track, key, ptsUs, bytes.take(length))
    }

    @Synchronized override fun fail(reason: CaptureFailure) { failures += reason }
}

/** An encoder that hands back scripted output; each empty wait moves the fake clock on by the timeout. */
open class FakeEncoder(private val clock: FakeClock? = null, private val events: MutableList<String>? = null) : Encoder {
    val outputs = ArrayDeque<EncoderOutput>()
    val released = mutableListOf<Int>()
    @Volatile var keyframeRequests = 0
    var inputAvailable = true
    val queued = mutableListOf<Pair<Long, ShortArray>>()
    var closed = 0
    @Volatile var throwOnDequeue: Throwable? = null
    @Volatile var throwOnKeyframe: Throwable? = null

    override fun dequeueOutput(timeoutUs: Long): EncoderOutput {
        throwOnDequeue?.let { throw it }
        val out = synchronized(outputs) { outputs.poll() }
        if (out == null) {
            clock?.let { it.ns += timeoutUs * 1_000 }
            if (clock == null) Thread.sleep(timeoutUs / 1_000)
            return EncoderOutput.None
        }
        return out
    }

    override fun release(index: Int) { released += index }

    override fun requestKeyframe() {
        throwOnKeyframe?.let { throw it }
        keyframeRequests++
    }

    override fun dequeueInput(timeoutUs: Long): Int {
        if (!inputAvailable) clock?.let { it.ns += timeoutUs * 1_000 }
        return if (inputAvailable) queued.size else -1
    }

    override fun queueInput(index: Int, pcm: ShortArray, samples: Int, ptsUs: Long) {
        queued += ptsUs to pcm.copyOf(samples)
    }

    override fun close() {
        closed++
        events?.add("encoder closed")
    }
}

fun buffer(index: Int, ptsUs: Long, size: Int = 4, key: Boolean = false, config: Boolean = false) =
    EncoderOutput.Buffer(index, ptsUs, key, config, ByteArray(size) { index.toByte() }, size)

/** A PCM source reading from a script of chunks; an empty script reads nothing. */
class FakeSource(
    override val channels: Int = 2,
    private val clock: FakeClock? = null,
    private val events: MutableList<String>? = null,
    private val name: String = "source",
) : PcmSource {
    val chunks = ArrayDeque<ShortArray>()
    var fill: Short? = null
    var error: Throwable? = null
    var closed = 0

    override fun readNow(dst: ShortArray, max: Int): Int = read(dst, max)

    override fun readBlocking(dst: ShortArray, count: Int): Int {
        clock?.let { it.ns += count.toLong() / channels * 1_000_000_000 / SAMPLE_RATE }
        return read(dst, count)
    }

    private fun read(dst: ShortArray, max: Int): Int {
        error?.let { throw it }
        fill?.let { v -> dst.fill(v, 0, max); return max }
        val chunk = chunks.poll() ?: return 0
        val n = minOf(max, chunk.size)
        chunk.copyInto(dst, 0, 0, n)
        return n
    }

    override fun close() {
        closed++
        events?.add("$name closed")
    }
}

/**
 * A source recording without pause on the fake clock from its creation, holding up to [capacityFrames]; older sound
 * is overwritten, as an overrun AudioRecord does. A blocking read moves the clock on until enough has arrived.
 */
class LiveSource(
    private val clock: FakeClock,
    override val channels: Int = 2,
    private val capacityFrames: Long = SAMPLE_RATE / 2L,
) : PcmSource {
    val startUs = clock.ns / 1_000
    /** When the first frame of each read was recorded. */
    val readStartsUs = mutableListOf<Long>()
    private var readFrames = 0L

    private fun available(): Long {
        val recorded = (clock.ns / 1_000 - startUs) * SAMPLE_RATE / 1_000_000
        readFrames = maxOf(readFrames, recorded - capacityFrames)
        return recorded - readFrames
    }

    override fun readNow(dst: ShortArray, max: Int): Int {
        val frames = minOf(available(), max.toLong() / channels).toInt()
        if (frames > 0) readStartsUs += startUs + readFrames * 1_000_000 / SAMPLE_RATE
        readFrames += frames
        dst.fill(1, 0, frames * channels)
        return frames * channels
    }

    override fun readBlocking(dst: ShortArray, count: Int): Int {
        val missing = count / channels - available()
        if (missing > 0) clock.ns += missing * 1_000_000_000 / SAMPLE_RATE
        return readNow(dst, count)
    }

    override fun close() = Unit
}
