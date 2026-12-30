package fi.voima.thor.power.auto

/**
 * A few seconds at a faster GPU level, for a game under its target whose GPU isn't busy. A game that waits for the screen
 * drops from 60 to 30 fps when a frame takes a little longer than one refresh, and its GPU then rests half of the time. The
 * load looks the same when the processor or the game itself sets the rate, so only trying tells them apart.
 */
internal class SpeedTry(
    val from: Int,
    val to: Int,
    /** The rate at [from], and the rate that ends the try as a success. */
    private val before: Double,
    val goal: Double,
    /** True while [from] is measured again, to see that the better rate at [to] wasn't chance. */
    var checkingBack: Boolean = false,
) {
    enum class Result { RUNNING, REACHED, BETTER, NO_GAIN }

    val level: Int get() = if (checkingBack) from else to
    private var better = before
    private val rates = mutableListOf<Double>()

    fun tick(fps: Double): Result {
        rates += fps
        if (rates.size < TICKS) return Result.RUNNING
        // The first second still holds frames from the other level.
        val rate = rates.drop(1).average()
        rates.clear()
        return when {
            checkingBack -> if (rate * GAIN_BACK <= better) Result.BETTER else Result.NO_GAIN
            rate >= goal - AutoController.MISS_FPS -> Result.REACHED
            rate >= before * GAIN -> {
                better = rate
                checkingBack = true
                Result.RUNNING
            }
            else -> Result.NO_GAIN
        }
    }

    companion object {
        const val TICKS = 4
        const val GAIN = 1.15
        const val GAIN_BACK = 1.1

        /** Levels to go up when the GPU would be [load] % busy at the full target: enough to fit, at most 4. */
        fun steps(load: Double, halved: Boolean): Int = when {
            load <= 104 -> 1
            load <= 135 -> 2
            load <= 171 -> 3
            else -> 4
        }.coerceAtLeast(if (halved) 2 else 1)

        /** 2, 4, 8, then 16 minutes, in ticks, for the [times]th time in a row. */
        fun pause(times: Int, most: Int = 16): Long = (2 shl (times - 1).coerceIn(0, 3)).coerceAtMost(most) * 60L
    }
}
