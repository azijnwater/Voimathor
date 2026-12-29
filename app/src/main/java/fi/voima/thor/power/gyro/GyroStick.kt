package fi.voima.thor.power.gyro

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** How far the right stick goes, -1 to 1. To the right and down are positive, as on the gamepad. */
data class Deflection(val x: Float, val y: Float) {
    companion object {
        val NONE = Deflection(0f, 0f)
    }
}

/** Angular rates in degrees per second, in player space: positive [right] turns right, positive [down] pitches down. */
data class GyroRates(val right: Float, val down: Float) {
    companion object {
        val ZERO = GyroRates(0f, 0f)
    }
}

/**
 * Tracks and removes the gyroscope's steady zero-rate bias (the Thor's sh5001 sits around 0.02-0.03 rad/s at rest)
 * whenever the handheld is held still, without chasing intentional slow aiming.
 */
class GyroBiasTracker {
    private var bx = 0f
    private var by = 0f
    private var bz = 0f
    private var stillSamples = 0
    private var calibrated = false

    fun reset() {
        bx = 0f
        by = 0f
        bz = 0f
        stillSamples = 0
        calibrated = false
    }

    /** Updates bias if still and returns bias-corrected `(x, y, z)` in rad/s. */
    fun correct(x: Float, y: Float, z: Float): FloatArray {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return floatArrayOf(0f, 0f, 0f)
        val dx = x - bx
        val dy = y - by
        val dz = z - bz
        val mag = sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
        val threshold = if (calibrated) STILL_RAD_S else INIT_STILL_RAD_S
        if (mag < threshold) {
            stillSamples++
            if (stillSamples >= STILL_MIN_SAMPLES) {
                val alpha = if (!calibrated && stillSamples < FAST_SETTLE_SAMPLES) 0.15f else 0.02f
                bx += alpha * (x - bx)
                by += alpha * (y - by)
                bz += alpha * (z - bz)
                if (stillSamples >= FAST_SETTLE_SAMPLES) calibrated = true
            }
        } else {
            stillSamples = 0
        }
        return floatArrayOf(x - bx, y - by, z - bz)
    }

    companion object {
        /** ~4.5 deg/s: wide enough to absorb initial factory bias (~1.7 deg/s) while settling at rest. */
        private const val INIT_STILL_RAD_S = 0.08f
        /** ~2.5 deg/s: once calibrated, only track bias when genuinely held still. */
        private const val STILL_RAD_S = 0.045f
        private const val STILL_MIN_SAMPLES = 15
        private const val FAST_SETTLE_SAMPLES = 35
    }
}

/**
 * From turning the Thor to moving the right stick. A stick sets how fast the view turns, and so does the gyroscope, so the turning speed
 * becomes the deflection. [speed] is 1 to 10. [flip] swaps up and down.
 */
class GyroStick(speed: Int, private val flip: Boolean = false) {
    /** Turning at this many degrees a second is a full stick: 360 at speed 1, 60 at speed 10. */
    private val full = 360f / (1f + (speed.coerceIn(1, 10) - 1) * 5f / 9f)

    /** [x], [y] and [z] in rad/s as Android's gyroscope gives them, for the Thor's own upright; [rotation] is `Display.getRotation()`. */
    fun of(x: Float, y: Float, z: Float, rotation: Int): Deflection =
        ofRates(rates(x, y, z, gravX = null, gravY = null, gravZ = null, rotation = rotation, flip = flip))

    /**
     * Player-space mapping using the device's gravity vector ([gravX], [gravY], [gravZ] from `TYPE_GRAVITY` or
     * low-pass `TYPE_ACCELEROMETER`). Horizontal yaw is projected onto world-up (`-omega · gHat`), so turning the
     * clamshell Thor left/right works identically whether its base is held flat, tilted 30°, or upright 90°.
     */
    fun of(
        x: Float,
        y: Float,
        z: Float,
        gravX: Float,
        gravY: Float,
        gravZ: Float,
        rotation: Int,
    ): Deflection = ofRates(rates(x, y, z, gravX, gravY, gravZ, rotation, flip))

    private fun ofRates(r: GyroRates): Deflection {
        val rate = hypot(r.right, r.down)
        if (!rate.isFinite() || rate < STILL) return Deflection.NONE
        // Games ignore the first part of a stick's way. Without the jump over it, slow aiming would do nothing.
        val far = (DEAD + (1 - DEAD) * (rate - STILL) / (full - STILL)).coerceAtMost(1f)
        return Deflection(r.right / rate * far, r.down / rate * far)
    }

    companion object {
        private const val DEGREES = (180 / PI).toFloat()

        /** A Thor held still in two hands moves less than this, in degrees a second. */
        const val STILL = 2f
        const val DEAD = 0.12f

        /**
         * Converts raw gyroscope `(x, y, z)` in rad/s into player-space `(right, down)` angular velocity in deg/s.
         * When a gravity vector is provided, horizontal yaw is projected onto world up so holding the Thor's base
         * flat or tilted still turns left/right accurately and ignores wrist roll.
         */
        fun rates(
            x: Float,
            y: Float,
            z: Float,
            gravX: Float?,
            gravY: Float?,
            gravZ: Float?,
            rotation: Int,
            flip: Boolean = false,
        ): GyroRates {
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return GyroRates.ZERO
            // Screen-space axes: right (left->right), up (bottom->top), out (out of the screen/base toward player).
            val (omegaRight, omegaUp) = rotate2d(x, y, rotation)
            val omegaOut = z
            val turn = if (gravX != null && gravY != null && gravZ != null &&
                gravX.isFinite() && gravY.isFinite() && gravZ.isFinite()
            ) {
                val (gRight, gUp) = rotate2d(gravX, gravY, rotation)
                val gOut = gravZ
                val gLen = sqrt((gRight * gRight + gUp * gUp + gOut * gOut).toDouble()).toFloat()
                if (gLen > 1f) {
                    (omegaRight * gRight + omegaUp * gUp + omegaOut * gOut) / gLen
                } else {
                    omegaUp
                }
            } else {
                omegaUp
            }
            val right = -turn * DEGREES
            val down = -omegaRight * DEGREES * if (flip) -1f else 1f
            return GyroRates(right, down)
        }

        /**
         * Natural 1:1 sensitivity multiplier for the 3D gyro preview (real-world degrees turned -> camera degrees):
         * 0.5x at speed 1, ~1.2x at speed 5, 2.5x at speed 10.
         */
        fun previewScale(speed: Int): Float {
            val s = speed.coerceIn(1, 10)
            return 0.5f + (s - 1) * (2.0f / 9f)
        }

        private fun rotate2d(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation and 3) {
            1 -> -y to x
            2 -> -x to -y
            3 -> y to -x
            else -> x to y
        }
    }
}

/**
 * One axis of the right stick, with the gyroscope added. AYN's mapping service goes on writing the stick to its gamepad as always, so nothing
 * of the player's own controls waits for this. What this writes goes to the same gamepad, and comes back to whoever reads it: [echoes]
 * tells those from the service's.
 */
class AxisMixer(private val min: Int, private val max: Int, private val write: (Int) -> Unit) {
    private val centre = (min + max + 1) / 2

    /** Where the player's thumb holds the stick. */
    private var thumb = centre
    private var added = 0
    private var shown = centre
    private val echoes = ArrayDeque<Int>()

    /** A value read from the gamepad. */
    fun read(value: Int) {
        val i = echoes.indexOf(value)
        if (i >= 0) {
            // What was written before it was dropped by the kernel, or overtaken.
            repeat(i + 1) { echoes.removeFirst() }
            return
        }
        thumb = value
        shown = value
        put()
    }

    /** [part] of the axis' way, -1 to 1. */
    fun add(part: Float) {
        added = (part * (max - centre)).toInt()
        put()
    }

    private fun put() {
        val want = (thumb + added).coerceIn(min, max)
        // Closer than this no game sees it, and each write wakes everything that reads the gamepad.
        if (want == shown || added != 0 && abs(want - shown) < (max - min) / 512) return
        shown = want
        echoes.addLast(want)
        while (echoes.size > MOST_ECHOES) echoes.removeFirst()
        write(want)
    }

    private companion object {
        /** 5 s of them. One forgotten too soon would be taken for the thumb, and the stick would stay there. */
        const val MOST_ECHOES = 512
    }
}
