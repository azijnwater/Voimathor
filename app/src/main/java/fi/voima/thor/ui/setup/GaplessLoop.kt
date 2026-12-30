package fi.voima.thor.ui.setup

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.annotation.RawRes
import fi.voima.thor.R
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * A recording that goes round. After a start of [intro] frames it repeats [length] frames, and the file goes on a little longer
 * with the next round. So what an encoder adds at either end is never heard.
 */
internal enum class Recording(@RawRes val file: Int, val intro: Int, val length: Int) {
    MUSIC(R.raw.setup_music, 281_760, 1_727_998),
    SEA(R.raw.setup_place_sea, 24_000, 1_152_000),
    WIND(R.raw.setup_place_wind, 24_000, 1_152_000),
    BIRDS(R.raw.setup_place_birds, 24_000, 1_152_000),
    UNDERWATER(R.raw.setup_place_underwater, 24_000, 1_152_000),
    NIGHT(R.raw.setup_place_night, 24_000, 1_152_000),
    /** 14 bars of "Do It" by underscores. */
    SPEAKER_SONG(R.raw.speaker_song, 2_400, 1_300_645),
}

/** Plays one [Recording]. Every call can wait for Android's sound service. */
internal interface LoopPlayer {
    fun volume(level: Float)
    fun start()
    fun pause()
    fun release()

    /** Goes on from [part] of a round, from 0 to 1. Never waits. */
    fun seek(part: Float) = Unit

    /** What is heard now, or null while that isn't known, as right after a start or a [seek]. Never waits. */
    fun heard(): Heard? = null
}

/** [part] of a round was heard at [nanos] on the clock of [System.nanoTime]. */
internal class Heard(val part: Float, val nanos: Long)

/** MediaPlayer stops for a moment every time it starts a file again. This one keeps the sound in memory and writes it on without a break. */
internal class GaplessLoop(context: Context, private val recording: Recording, attributes: AudioAttributes, private val ready: () -> Unit) : LoopPlayer {
    private val track = AudioTrack.Builder()
        .setAudioAttributes(attributes)
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build(),
        )
        .setBufferSizeInBytes(RATE / 2 * CHANNELS * Short.SIZE_BYTES)
        .build()

    private val lock = Object()
    private var playing = false
    @Volatile private var released = false

    // Both only used on the thread below.
    private val sound = ShortArray((recording.intro + recording.length) * CHANNELS)
    private var at = 0
    /** The frame of [sound] that the track counts from. */
    private var origin = 0

    private class Jump(val frame: Int)
    @Volatile private var asked: Jump? = null
    @Volatile private var jumped: Jump? = null
    @Volatile private var heard: Heard? = null

    init {
        thread(name = "voima-loop", isDaemon = true) {
            runCatching {
                // A tune takes a while to decode, so it starts as soon as there is a second of it.
                var began = false
                decode(context) { filled ->
                    if (!began && filled >= RATE * CHANNELS) { began = true; ready() }
                    write(minOf(filled, sound.size - JOIN * CHANNELS))
                }
                if (!released) joinEnds(sound, recording.intro, recording.length)
                while (!released) {
                    // Half a second is ready, so a late thread isn't heard.
                    val round = write(sound.size)
                    listen()
                    if (!round) synchronized(lock) { if (!released) lock.wait(if (playing) REFILL_MS else 0) }
                }
            }.onFailure { Log.w("GaplessLoop", "${recording.name} does not play", it) }
            track.release()
        }
    }

    override fun volume(level: Float) { track.setVolume(level) }

    override fun start() = synchronized(lock) {
        playing = true
        track.play()
        lock.notifyAll()
    }

    override fun pause() = synchronized(lock) {
        playing = false
        heard = null
        track.pause()
    }

    override fun release() = synchronized(lock) {
        released = true
        lock.notifyAll()
    }

    override fun seek(part: Float) {
        asked = Jump(recording.intro + (part.coerceIn(0f, 1f) * (recording.length - 1)).toInt())
    }

    override fun heard(): Heard? = heard.takeIf { asked === jumped }

    private fun jump() {
        val to = asked
        if (to === jumped) return
        synchronized(lock) {
            if (released) return
            // Only a track that doesn't play forgets what it still had to play.
            track.pause()
            track.flush()
            at = to!!.frame * CHANNELS
            origin = to.frame
            heard = null
            jumped = to
            if (playing) track.play()
        }
    }

    private fun listen() = synchronized(lock) {
        if (!playing || released) return
        val frame = origin + (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
        heard = Heard(partAt(frame, recording.intro, recording.length), System.nanoTime())
    }

    /** Hands over what fits of the sound up to [end]. True when it went all the way round and there may be room for more. */
    private fun write(end: Int): Boolean {
        jump()
        // A jump can be ahead of what is decoded.
        if (at >= end || synchronized(lock) { !playing || released }) return false
        val written = track.write(sound, at, end - at, AudioTrack.WRITE_NON_BLOCKING)
        if (written > 0) at += written
        if (at < sound.size) return false
        at = recording.intro * CHANNELS
        return true
    }

    private fun decode(context: Context, more: (filled: Int) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            context.resources.openRawResourceFd(recording.file).use { extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            val format = extractor.getTrackFormat(0)
            extractor.selectTrack(0)
            val made = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            made.configure(format, null, null, 0)
            made.start()
            val info = MediaCodec.BufferInfo()
            var filled = 0
            var fed = false
            while (filled < sound.size && !released) {
                while (!fed) {
                    val i = made.dequeueInputBuffer(0)
                    if (i < 0) break
                    val n = extractor.readSampleData(made.getInputBuffer(i)!!, 0)
                    fed = n < 0
                    made.queueInputBuffer(i, 0, maxOf(n, 0), extractor.sampleTime.coerceAtLeast(0), if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    extractor.advance()
                }
                val o = made.dequeueOutputBuffer(info, WAIT_US)
                if (o < 0) continue
                val part = made.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                part.position(info.offset).limit(info.offset + info.size)
                val n = minOf(info.size / Short.SIZE_BYTES, sound.size - filled)
                part.asShortBuffer().get(sound, filled, n)
                filled += n
                made.releaseOutputBuffer(o, false)
                check(filled == sound.size || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) { "only $filled of ${sound.size}" }
                more(filled)
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    companion object {
        const val RATE = 48_000
        const val CHANNELS = 2
        private const val REFILL_MS = 100L
        private const val WAIT_US = 5_000L
        private const val JOIN = RATE / 50

        /** Which part of a round [frame] is in, counted on from the start of the sound through every round. */
        fun partAt(frame: Long, intro: Int, length: Int): Float = if (frame < intro) 0f else ((frame - intro) % length).toFloat() / length

        /** The last 20 ms of a round turn into what comes before the next one, because an encoder never gives the same sound twice. */
        fun joinEnds(sound: ShortArray, intro: Int, length: Int) {
            val from = (intro + length - JOIN) * CHANNELS
            val into = (intro - JOIN) * CHANNELS
            for (i in 0 until JOIN * CHANNELS) {
                val part = (i / CHANNELS + 1f) / JOIN
                sound[from + i] = (sound[from + i] * (1 - part) + sound[into + i] * part).toInt().toShort()
            }
        }
    }
}
