package fi.voima.thor.ui.power

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import fi.voima.thor.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The bow of the [GyroRange] as the player sees it, who is a penguin: a flipper around the grip, a flipper that pulls the string,
 * and the end of a beak.
 *
 * The parts are pictures rendered from one model. The flippers and the beak are moved and scaled. The limb and
 * the arrow are unrolled pictures that are laid along their place in space, so the limb really bends and the arrow really comes
 * back. The string is drawn. The numbers here are those of the model: metres from the eye, with x to the right, y up and z ahead,
 * and screens of [TALL] pixels high. Every path and array is kept, so a frame allocates nothing.
 */
internal class GyroBow(resources: Resources, w: Float, h: Float) {
    private val cx = w / 2f
    private val cy = h / 2f
    private val unit = h / TALL
    private val focal = h * 0.88f

    private val options = BitmapFactory.Options().apply { inScaled = false }
    private val hold = BitmapFactory.decodeResource(resources, R.drawable.gyro_bow_hold, options)
    private val pull = BitmapFactory.decodeResource(resources, R.drawable.gyro_bow_pull, options)
    private val beak = BitmapFactory.decodeResource(resources, R.drawable.gyro_bow_beak, options)
    private val limb = BitmapFactory.decodeResource(resources, R.drawable.gyro_bow_limb, options)
    private val arrow = BitmapFactory.decodeResource(resources, R.drawable.gyro_bow_arrow, options)

    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val box = RectF()
    private val mesh = FloatArray((ROWS + 1) * (COLUMNS + 1) * 2)

    /** The middle of the upper limb from the grip to its end: up along the bow, and ahead. */
    private val up = FloatArray(STEPS + 1)
    private val ahead = FloatArray(STEPS + 1)

    // How far the bow lags behind the camera, so it has some weight. The sight and the view don't wait for it.
    private var lagX = 0f
    private var lagY = 0f
    private var lastYaw = 0f
    private var lastPitch = 0f
    private var lastSeconds = 0f
    /** How far the last arrow was drawn. */
    private var drawnTo = 0f

    // The last point asked for on the screen.
    private var px = 0f
    private var py = 0f

    fun draw(canvas: Canvas, game: GyroArchery, yaw: Float, pitch: Float, seconds: Float) {
        val dt = (seconds - lastSeconds).coerceIn(0f, 0.05f)
        lastSeconds = seconds
        var turned = yaw - lastYaw
        if (turned > PI) turned -= TURN else if (turned < -PI) turned += TURN
        lagX = ((lagX - turned * 55f) * exp(-9f * dt)).coerceIn(-26f, 26f)
        lagY = ((lagY + (pitch - lastPitch) * 55f) * exp(-9f * dt)).coerceIn(-26f, 26f)
        lastYaw = yaw
        lastPitch = pitch
        // It goes down out of view when the round is over.
        val down = if (game.over) (game.sinceOver / 0.45f).coerceAtMost(1f).let { it * it } else 0f
        if (down >= 1f) return

        val drawn = game.draw
        val since = game.sinceShot
        if (drawn > 0f) drawnTo = drawn
        // After a shot the limbs and the string swing to and fro, and the bow jumps forward in the flipper.
        val ring = if (since < 0.6f) drawnTo * exp(-9f * since) * cos(since * 70f) else 0f
        val kick = if (since < 0.5f) drawnTo * exp(-11f * since) else 0f
        // A happy flap for a bullseye. The next pull ends it at once.
        val happy = game.sinceBullseye / FLAP_S
        val flap = if (happy < 1f) sin(happy * PI.toFloat()) * (1f - 4f * drawn).coerceAtLeast(0f) else 0f
        // The flipper lets go downwards, and comes back up with the next arrow.
        val gone = since < GONE_S
        val away = if (gone) (since / GONE_S).let { it * it } else (1f - (since - GONE_S) / (GyroArchery.RELOAD_S - GONE_S)).coerceAtLeast(0f).let { it * it }
        val grip = ease(GyroArchery.RELOAD_S - 0.04f, GyroArchery.RELOAD_S + 0.08f, since) * (1f - flap)

        val bowZ = mix(NEAR, FAR, maxOf(drawn, kick))
        val nock = mix(mix(SLACK, SET, grip), FULL, drawn) + 0.05f * ring
        bend(drawn - 0.16f * ring)
        // Fully drawn, both flippers tremble a hair.
        val strain = ((drawn - 0.9f) * 10f).coerceIn(0f, 1f)

        canvas.save()
        canvas.translate(
            unit * (lagX + 1.6f * sin(seconds * 1.1f) + 1.0f * strain * sin(seconds * 47f) - 4f * kick),
            unit * (lagY + 3f * sin(seconds * 1.7f) + 0.8f * strain * sin(seconds * 41f) - 12f * kick - 10f * flap * sin(happy * 9f).let { it * it } + 480f * down),
        )
        place(GRIP_X, GRIP_Y, bowZ)
        canvas.rotate(-2.6f * kick, px, py)
        put(canvas, hold, HOLD_X, HOLD_Y, HOLD_Z / bowZ)
        limb(canvas, bowZ)
        string(canvas, bowZ, nock)
        if (!gone) {
            canvas.save()
            canvas.translate(ASIDE * away * unit, BELOW * away * unit)
            arrow(canvas, bowZ + nock)
            canvas.restore()
        }
        val hand = bowZ + mix(SET, FULL, if (gone) drawnTo else drawn)
        canvas.save()
        canvas.translate((ASIDE * away + 40f * flap + 1.2f * strain * sin(seconds * 53f)) * unit, (BELOW * away - 70f * flap) * unit)
        canvas.rotate(flap * (22f + 17f * sin(happy * FLAPS * TURN)), cx + 400f * unit, cy + 420f * unit)
        put(canvas, pull, PULL_X, PULL_Y, (NEAR + SET) / hand * (1f - 0.32f * flap))
        canvas.restore()
        canvas.restore()

        // The beak is the player's own, so it stays where it is and only lifts as they strain and cheer.
        canvas.save()
        canvas.translate(0f, unit * (7f - 9f * drawn - 9f * flap + 120f * down))
        put(canvas, beak, BEAK_X, BEAK_Y, 1f)
        canvas.restore()
    }

    /** A picture whose top left corner is at [x] and [y] on the model's screen, [scale] times as large around the middle of it. */
    private fun put(canvas: Canvas, bitmap: Bitmap, x: Float, y: Float, scale: Float) {
        val left = cx + (x - WIDE / 2f) * scale * unit
        val top = cy + (y - TALL / 2f) * scale * unit
        box.set(left, top, left + bitmap.width / DETAIL * scale * unit, top + bitmap.height / DETAIL * scale * unit)
        canvas.drawBitmap(bitmap, null, box, picture)
    }

    private fun place(x: Float, y: Float, z: Float) {
        px = cx + x / z * focal
        py = cy - y / z * focal
    }

    /** A point of the bow, [along] it from the grip. */
    private fun onBow(along: Float, z: Float) = place(GRIP_X + along * LEAN_X, GRIP_Y + along * LEAN_Y, z)

    /** Bends the limbs: 0 at rest, 1 fully drawn, and less than 0 as they swing past. */
    private fun bend(drawn: Float) {
        val turn = mix(0.98f, 1.45f, drawn)
        val curl = mix(1.05f, 0.75f, drawn)
        up[0] = 0.105f
        ahead[0] = 0f
        for (i in 0 until STEPS) {
            val angle = -0.10f + (turn + 0.10f) * TURNS[i] - curl * CURLS[i]
            up[i + 1] = up[i] + cos(angle) * LIMB / STEPS
            ahead[i + 1] = ahead[i] - sin(angle) * LIMB / STEPS
        }
    }

    /** The value at [share] of the limb, in a straight line past both ends. */
    private fun at(of: FloatArray, share: Float): Float {
        val x = share * STEPS
        val i = x.toInt().coerceIn(0, STEPS - 1)
        return of[i] + (of[i + 1] - of[i]) * (x - i)
    }

    private fun limb(canvas: Canvas, bowZ: Float) {
        for (row in 0..ROWS) {
            val share = -0.05f + 1.10f * row / ROWS
            onBow(at(up, share - 0.01f), bowZ + at(ahead, share - 0.01f))
            val fromX = px
            val fromY = py
            onBow(at(up, share + 0.01f), bowZ + at(ahead, share + 0.01f))
            val long = hypot(px - fromX, py - fromY)
            val acrossX = -(py - fromY) / long
            val acrossY = (px - fromX) / long
            val z = bowZ + at(ahead, share)
            onBow(at(up, share), z)
            edges(row, acrossX, acrossY, 0.028f / z * focal)
        }
        canvas.drawBitmapMesh(limb, COLUMNS, ROWS, mesh, 0, null, 0, picture)
    }

    /** The arrow on the string with its end at [z]. It lies along z, so it points at the sight. */
    private fun arrow(canvas: Canvas, z: Float) = arrow(canvas, ARROW_X, ARROW_Y, z, ARROW_X, ARROW_Y, z + ARROW_LONG)

    /** An arrow anywhere before the camera, from its end to its tip. */
    fun arrow(canvas: Canvas, endX: Float, endY: Float, endZ: Float, tipX: Float, tipY: Float, tipZ: Float) {
        place(endX, endY, endZ)
        val fromX = px
        val fromY = py
        place(tipX, tipY, tipZ)
        val long = hypot(px - fromX, py - fromY).coerceAtLeast(0.01f)
        val acrossX = (py - fromY) / long
        val acrossY = -(px - fromX) / long
        // The rows of the picture are even on the screen when the arrow is fully drawn.
        val near = 1f / (FAR + FULL - 0.012f)
        val far = 1f / (FAR + FULL + 1.22f)
        for (row in 0..ROWS) {
            val along = (1f / (near + (far - near) * row / ROWS) - (FAR + FULL)) / ARROW_LONG
            val z = mix(endZ, tipZ, along)
            place(mix(endX, tipX, along), mix(endY, tipY, along), z)
            edges(row, acrossX, acrossY, 0.032f / z * focal)
        }
        canvas.drawBitmapMesh(arrow, COLUMNS, ROWS, mesh, 0, null, 0, picture)
    }

    /** One row of the mesh: [half] to both sides of the last point. */
    private fun edges(row: Int, acrossX: Float, acrossY: Float, half: Float) {
        var i = row * (COLUMNS + 1) * 2
        for (column in 0..COLUMNS) {
            val out = half * (2f * column / COLUMNS - 1f)
            mesh[i++] = px + acrossX * out
            mesh[i++] = py + acrossY * out
        }
    }

    /** From end to end by way of the arrow, with thread wound around it there. */
    private fun string(canvas: Canvas, bowZ: Float, nock: Float) {
        val dUp = up[KNOT + 1] - up[KNOT]
        val dAhead = ahead[KNOT + 1] - ahead[KNOT]
        val long = hypot(dUp, dAhead)
        val endUp = up[KNOT] + dAhead / long * 0.007f
        val endZ = ahead[KNOT] - dUp / long * 0.007f
        for (pass in 0..3) for (side in -1..1 step 2) {
            val wound = pass >= 2
            // Near the arrow only, for the thread.
            val part = if (wound) 0.040f / hypot(endUp * side - NOCK_UP, endZ - nock) else 1f
            val toUp = mix(NOCK_UP, endUp * side, part)
            val toZ = bowZ + mix(nock, endZ, part)
            val aside = 1f - part
            val thick = if (wound) 0.0027f else 0.0016f
            val rim = (if (pass % 2 == 0) 0.9f else -0.35f) * unit
            fill.color = STRING[pass]
            place(GRIP_X + NOCK_ASIDE * LEAN_Y + NOCK_UP * LEAN_X, GRIP_Y - NOCK_ASIDE * LEAN_X + NOCK_UP * LEAN_Y, bowZ + nock)
            val fromX = px
            val fromY = py
            val from = thick / (bowZ + nock) * focal + rim
            place(GRIP_X + aside * NOCK_ASIDE * LEAN_Y + toUp * LEAN_X, GRIP_Y - aside * NOCK_ASIDE * LEAN_X + toUp * LEAN_Y, toZ)
            val to = thick / toZ * focal + rim
            val far = hypot(px - fromX, py - fromY).coerceAtLeast(0.01f)
            val x = -(py - fromY) / far
            val y = (px - fromX) / far
            path.rewind()
            path.moveTo(fromX + x * from, fromY + y * from)
            path.lineTo(px + x * to, py + y * to)
            path.lineTo(px - x * to, py - y * to)
            path.lineTo(fromX - x * from, fromY - y * from)
            path.close()
            canvas.drawPath(path, fill)
        }
    }

    companion object {
        /** Where the arrow lies, from the eye. It leaves the bow from here. */
        const val ARROW_X = 0.1084f
        const val ARROW_Y = -0.1328f
        private const val ARROW_LONG = 1.2f

        private const val TURN = (2 * PI).toFloat()
        private const val WIDE = 1260f
        private const val TALL = 708f
        /** Pixels of a picture in one of the model's screen. */
        private const val DETAIL = 1.25f

        // The grip, how far away it is at rest and fully drawn, and the way the bow leans to the right.
        private const val GRIP_X = 0.075f
        private const val GRIP_Y = -0.205f
        private const val NEAR = 0.55f
        private const val FAR = 0.63f
        private const val LEAN_X = 0.66913f
        private const val LEAN_Y = 0.74314f

        // The string ahead of the grip: with no arrow on it, with one held ready, and fully drawn.
        private const val SLACK = -0.146f
        private const val SET = -0.210f
        private const val FULL = -0.372f
        private const val NOCK_UP = 0.076f
        private const val NOCK_ASIDE = -0.013f
        private val STRING = intArrayOf(0xFF7086AE.toInt(), 0xFFF9FBFE.toInt(), 0xFF452619.toInt(), 0xFF7A4A33.toInt())

        // Where the pictures were cut from the model's screen, and how far away the grip was then.
        private const val HOLD_X = 100f
        private const val HOLD_Y = 440f
        private const val HOLD_Z = 0.59f
        private const val PULL_X = 770f
        private const val PULL_Y = 500f
        private const val BEAK_X = 545f
        private const val BEAK_Y = 640f

        private const val GONE_S = 0.07f
        private const val ASIDE = 50f
        private const val BELOW = 300f
        private const val FLAP_S = 0.62f
        private const val FLAPS = 2.5f

        private const val LIMB = 0.42f
        private const val STEPS = 40
        /** Of a mesh. With fewer, straight edges ripple where the picture gets narrower. */
        private const val ROWS = 40
        private const val COLUMNS = 4
        /** The step where the string is tied. */
        private const val KNOT = 37
        private val TURNS = FloatArray(STEPS) { ease(0f, 0.85f, (it + 0.5f) / STEPS) }
        private val CURLS = FloatArray(STEPS) { ease(0.70f, 1f, (it + 0.5f) / STEPS) }

        private fun mix(a: Float, b: Float, share: Float) = a + (b - a) * share
        private fun ease(from: Float, to: Float, x: Float) = ((x - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    }
}
