package fi.voima.thor.panel.keyboard

import kotlin.math.hypot

/** Where the one finger that may be swiping has been, in keyboard units. Made once and written over by the next finger. */
class SwipePath {
    val x = FloatArray(MOST)
    val y = FloatArray(MOST)
    var size = 0
        private set
    var length = 0f
        private set

    fun start(px: Float, py: Float) {
        x[0] = px
        y[0] = py
        size = 1
        length = 0f
    }

    /** A finger that only trembles gets no farther. */
    fun add(px: Float, py: Float) {
        val step = hypot(px - x[size - 1], py - y[size - 1])
        if (step < STEP) return
        length += step
        // So long a path is no word any more; its end still follows the finger.
        if (size == MOST) size--
        x[size] = px
        y[size] = py
        size++
    }

    fun forget() {
        x.fill(0f)
        y.fill(0f)
        start(0f, 0f)
    }

    private companion object {
        const val MOST = 1024
        const val STEP = 6f
    }
}
