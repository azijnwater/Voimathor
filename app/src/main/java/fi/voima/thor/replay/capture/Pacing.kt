package fi.voima.thor.replay.capture

/**
 * Count frames to space audio chunks evenly. A full buffer can have older sound waiting behind it, so a late
 * read alone doesn't move the count forward. A drained source or a gap with no samples lets the next timestamp
 * catch up if the count falls more than [maxDriftUs] behind. Moving it back would reuse times already sent.
 */
class AudioClock(private val sampleRate: Int, private val maxDriftUs: Long = 80_000) {
    private var anchorUs = 0L
    private var frames = 0L
    private var anchored = false
    private var idle = false

    /** Notes that the source returned no samples (an idle/silence gap), so the next non-empty burst re-anchors forward. */
    fun noteIdle() {
        if (anchored) idle = true
    }

    /** The time of the first sample of a [chunkFrames]-frame chunk read at [nowUs]. */
    fun stamp(chunkFrames: Int, nowUs: Long, drained: Boolean): Long {
        val clockUs = nowUs - durationUs(chunkFrames.toLong())
        val afterIdle = idle
        idle = false
        if (!anchored || (drained || afterIdle) && clockUs - (anchorUs + durationUs(frames)) > maxDriftUs) {
            anchorUs = clockUs
            frames = 0
            anchored = true
        }
        val ptsUs = anchorUs + durationUs(frames)
        frames += chunkFrames
        return ptsUs
    }

    private fun durationUs(frames: Long) = frames * 1_000_000 / sampleRate
}

/**
 * When the game-only audio loop wakes. A late wake moves the schedule on by [MAX_TAKE] ticks, as the feed reads up to
 * that much each wake; a loop more than [maxLagTicks] behind starts the schedule again from now.
 */
class TickPacer(private val tickNs: Long, private val maxLagTicks: Int = 4) {
    private var nextNs: Long? = null

    fun delayNs(nowNs: Long): Long {
        val next = nextNs ?: (nowNs + tickNs).also { nextNs = it }
        return maxOf(0, next - nowNs)
    }

    fun wake(nowNs: Long) {
        val next = nextNs ?: nowNs
        val lateTicks = (nowNs - next) / tickNs
        nextNs = when {
            lateTicks > maxLagTicks -> nowNs + tickNs
            lateTicks >= 1 -> next + MAX_TAKE * tickNs
            else -> next + tickNs
        }
    }

    companion object {
        const val MAX_TAKE = 2
    }
}

/** Reports a stall when nothing has come out of an encoder for [limitNs]. */
class StallWatch(private val limitNs: Long) {
    private var lastNs: Long? = null

    fun output(nowNs: Long) {
        lastNs = nowNs
    }

    /** The first call starts the watch. */
    fun stalled(nowNs: Long): Boolean {
        val last = lastNs ?: run { lastNs = nowNs; return false }
        return nowNs - last > limitNs
    }
}

/**
 * Asks for a keyframe when at least one non-keyframe has been produced since the last keyframe and [intervalNs] has
 * elapsed (e.g. a 30 fps game on a 60 fps preset). On a static screen with no new frames, stays silent so the
 * hardware encoder is never woken up by periodic sync-frame IPCs.
 */
class KeyframePacer(private val intervalNs: Long = 2_000_000_000) {
    private var lastNs: Long? = null
    private var pendingNonKeyFrames = false

    fun keyframeOut(nowNs: Long) {
        lastNs = nowNs
        pendingNonKeyFrames = false
    }

    fun nonKeyframeOut(nowNs: Long) {
        if (lastNs == null) lastNs = nowNs
        pendingNonKeyFrames = true
    }

    /** Whether to ask now. An ask restarts the interval, so a slow answer isn't asked for again at once. */
    fun shouldRequest(nowNs: Long): Boolean {
        if (!pendingNonKeyFrames) return false
        val last = lastNs ?: run { lastNs = nowNs; return false }
        if (nowNs - last < intervalNs) return false
        lastNs = nowNs
        pendingNonKeyFrames = false
        return true
    }
}

/** Which encoder output one track sends: formats, and real samples each later than the last. */
class OutputFilter {
    private var lastPtsUs = Long.MIN_VALUE

    fun admit(out: EncoderOutput): Boolean = when (out) {
        EncoderOutput.None -> false
        is EncoderOutput.Format -> true
        is EncoderOutput.Buffer -> {
            val send = !out.config && out.size > 0 && out.ptsUs > lastPtsUs
            if (send) lastPtsUs = out.ptsUs
            send
        }
    }
}

/** 16-bit interleaved PCM arithmetic for the audio feed. */
object Pcm {
    /**
     * Adds `src[0 until srcLen]` into `dst[0 until dstLen]` sample by sample, clamped to 16 bits. Where only one has
     * samples, that one is kept. Returns the longer length.
     */
    fun mixInto(dst: ShortArray, dstLen: Int, src: ShortArray, srcLen: Int): Int {
        for (i in 0 until minOf(dstLen, srcLen)) {
            dst[i] = (dst[i] + src[i]).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        if (srcLen > dstLen) src.copyInto(dst, dstLen, dstLen, srcLen)
        return maxOf(dstLen, srcLen)
    }

    /** Copies [frames] mono samples into [stereo] as left and right. */
    fun widen(mono: ShortArray, frames: Int, stereo: ShortArray) {
        for (i in 0 until frames) {
            stereo[2 * i] = mono[i]
            stereo[2 * i + 1] = mono[i]
        }
    }

    /** Returns true when every sample in `src[0 until samples]` is zero (digital silence). */
    fun isAllZero(src: ShortArray, samples: Int): Boolean {
        for (i in 0 until samples) {
            if (src[i] != 0.toShort()) return false
        }
        return true
    }

    /** Packs [samples] signed 16-bit PCM values into [dst] in little-endian byte order. Returns bytes written. */
    fun packLittleEndian(src: ShortArray, samples: Int, dst: ByteArray): Int {
        var bi = 0
        for (i in 0 until samples) {
            val s = src[i].toInt()
            dst[bi++] = s.toByte()
            dst[bi++] = (s ushr 8).toByte()
        }
        return bi
    }
}
