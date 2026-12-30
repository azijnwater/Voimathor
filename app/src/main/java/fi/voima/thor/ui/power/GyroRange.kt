package fi.voima.thor.ui.power

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LightingColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import fi.voima.thor.ui.power.GyroArchery.ArrowState
import fi.voima.thor.ui.power.GyroArchery.TargetState
import fi.voima.thor.ui.power.GyroField.BALLOON
import fi.voima.thor.ui.power.GyroField.CHICK
import fi.voima.thor.ui.power.GyroField.FRIENDS
import fi.voima.thor.ui.power.GyroField.IGLOO
import fi.voima.thor.ui.power.GyroField.LAKE_X
import fi.voima.thor.ui.power.GyroField.LAKE_Z
import fi.voima.thor.ui.power.GyroField.PENGUIN
import fi.voima.thor.ui.power.GyroField.POLE
import fi.voima.thor.ui.power.GyroField.VOIMA
import fi.voima.thor.ui.power.GyroField.things
import fi.voima.thor.ui.setup.Friend
import fi.voima.thor.ui.setup.SceneryPart
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.drawSceneryPart
import fi.voima.thor.ui.setup.drawVoima
import fi.voima.thor.ui.setup.friend
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The aiming range around the player in Test gyro: a snowfield between the peaks, with targets from 6 to 30 metres away, and the
 * bow, arrows and cheers of a round of [GyroArchery]. Rows of poles, shadows, haze and a frozen lake show how far away each one is.
 *
 * Everything is measured in metres, with the player at the origin looking along z. The drawings are made into bitmaps once
 * and every path, paint and array is kept, so a frame allocates nothing.
 */
internal class GyroRange(private val w: Float, private val h: Float, private val density: Float, resources: Resources, typeface: Typeface? = null) {
    private val cx = w / 2f
    private val cy = h / 2f
    private val focal = h * 0.88f

    private var cosYaw = 1f
    private var sinYaw = 0f
    private var cosPitch = 1f
    private var sinPitch = 0f

    // Where the last point asked for is: seen from the camera, and on the screen.
    private var camX = 0f
    private var camY = 0f
    private var camZ = 0f
    private var px = 0f
    private var py = 0f

    private val box = RectF()
    private val path = Path()
    private val shade = Path()
    private val snow = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; strokeJoin = Paint.Join.ROUND; this.typeface = typeface }
    private val plain = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val hazy = Array(HAZES) { step ->
        val share = step / (HAZES - 1f) * 0.62f
        val keep = ((1f - share) * 255).roundToInt()
        fun add(shift: Int) = (((HAZE shr shift) and 0xFF) * share).roundToInt() shl shift
        Paint(plain).apply { colorFilter = LightingColorFilter(0xFF000000.toInt() or (keep shl 16) or (keep shl 8) or keep, add(16) or add(8) or add(0)) }
    }
    private val skyPaint = Paint().apply {
        shader = LinearGradient(0f, -1.15f * h, 0f, 0f, intArrayOf(0xFF3F8FE0.toInt(), 0xFF86C8F8.toInt(), 0xFFD3F0FF.toInt(), 0xFFFFF4DC.toInt()), floatArrayOf(0f, 0.48f, 0.82f, 1f), Shader.TileMode.CLAMP)
    }
    private val groundPaint = Paint().apply {
        shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(0xFFF4FAFF.toInt(), 0xFFE0F0FC.toInt(), 0xFFB9D9F3.toInt()), floatArrayOf(0f, 0.22f, 1f), Shader.TileMode.CLAMP)
    }
    private val sunGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, h * 0.30f, intArrayOf(0xCCFFF6C8.toInt(), 0x55FFE9A0, 0x00FFE9A0), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }
    private val sunDisc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, -h * 0.065f, 0f, h * 0.065f, 0xFFFFF29A.toInt(), 0xFFFFC964.toInt(), Shader.TileMode.CLAMP)
    }

    /** A drawing as a bitmap. Its foot stands [footX] of the way across and [footY] of the way down. */
    private class Sprite(val bitmap: Bitmap, val footX: Float, val footY: Float)

    /** [left], [top], [wide] and [tall] are the part of the drawing's own units that the bitmap shows, around its foot at 0, 0. */
    private fun sprite(left: Float, top: Float, wide: Float, tall: Float, pixels: Int, draw: DrawScope.(Float) -> Unit): Sprite {
        val unit = pixels / tall
        val bitmap = Bitmap.createBitmap((wide * unit).roundToInt(), pixels, Bitmap.Config.ARGB_8888)
        val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(bitmap.asImageBitmap()), size) {
            withTransform({ translate(-left * unit, -top * unit) }) { draw(unit) }
        }
        // Most of them stand far away, where a full-size bitmap would shimmer.
        bitmap.setHasMipMap(true)
        return Sprite(bitmap, -left / wide, -top / tall)
    }

    private fun friendSprite(who: Friend) = sprite(-30f, -52f, 60f, 58f, 288) { unit ->
        // A hop this high leaves its shadow out: the range draws one that stays on the snow.
        friend(who, Offset(0f, 52f * unit), 46f * unit, hop = 2f)
    }

    private val sprites = arrayOf(
        sprite(-24f, -60f, 48f, 64f, 320) { drawSceneryPart(SceneryPart.PINE, it) },
        sprite(-50f, -48f, 100f, 52f, 240) { drawSceneryPart(SceneryPart.IGLOO, it) },
        sprite(-48f, -116f, 96f, 134f, 320) { drawSceneryPart(SceneryPart.BALLOON, it) },
        sprite(-42f, -62f, 84f, 70f, 384) { unit -> drawVoima(SealMood.CHEERING, 0.1f, Offset(0f, -23f * unit), 60f * unit, shadow = false) },
        friendSprite(Friend.PENGUIN),
        friendSprite(Friend.CHICK),
        friendSprite(Friend.BUNNY),
        friendSprite(Friend.HAMSTER),
        sprite(0f, 0f, 356f, 114f, 150) { drawSceneryPart(SceneryPart.CLOUD, it) },
        sprite(-42f, -62f, 84f, 70f, 384) { unit -> drawVoima(SealMood.WAVING, 0.03f, Offset(0f, -23f * unit), 60f * unit, shadow = false) },
    )

    private val order = IntArray(GyroField.count + TARGETS + ARROWS) { it }
    private val depth = FloatArray(order.size)
    /** Seconds since each thing jumped out of the way of an arrow. */
    private val dodged = FloatArray(GyroField.count) { 10f }
    private val bow = GyroBow(resources, w, h)
    private var lastShot = 0
    private var lastSeconds = 0f

    private fun see(x: Float, y: Float, z: Float): Boolean {
        val up = y - EYE
        val ahead = x * sinYaw + z * cosYaw
        camX = x * cosYaw - z * sinYaw
        camY = up * cosPitch - ahead * sinPitch
        camZ = up * sinPitch + ahead * cosPitch
        if (camZ < NEAR) return false
        px = cx + camX / camZ * focal
        py = cy - camY / camZ * focal
        return true
    }

    /** A direction on the horizon ring, [rise] being the tangent of its height. */
    private fun look(angle: Float, rise: Float): Boolean = see(sin(angle) * RING, EYE + rise * RING, cos(angle) * RING) && camZ > RING * 0.10f

    fun draw(canvas: Canvas, yawDeg: Float, pitchDeg: Float, seconds: Float, game: GyroArchery, newBest: Boolean = false) {
        dodge(game, seconds)
        val yaw = yawDeg * RAD
        val pitch = pitchDeg * RAD
        cosYaw = cos(yaw); sinYaw = sin(yaw)
        cosPitch = cos(pitch); sinPitch = sin(pitch)
        val horizon = cy + tan(pitch) * focal

        canvas.save()
        canvas.translate(0f, horizon)
        if (horizon > 0f) canvas.drawRect(0f, -horizon, w, 1f, skyPaint)
        canvas.restore()
        if (look(-0.62f, 0.52f)) {
            canvas.save()
            canvas.translate(px, py)
            canvas.drawCircle(0f, 0f, h * 0.30f, sunGlow)
            canvas.drawCircle(0f, 0f, h * 0.065f, sunDisc)
            canvas.restore()
        }
        for (i in 0 until CLOUDS) {
            val angle = i * TURN / CLOUDS + 0.23f * (i % 3) + seconds * 0.0022f
            if (!look(angle, 0.40f + 0.17f * (i % 3))) continue
            val wide = h * (0.36f + 0.10f * (i * 5 % 4))
            box.set(px - wide / 2f, py - wide * 0.32f, px + wide / 2f, py)
            canvas.drawBitmap(sprites[CLOUD].bitmap, null, box, plain)
        }

        peaks(canvas, 13, 0.30f, 0.17f, 0.13f, 0.19f, 0xFFC3E4F8.toInt(), 0xFFB0D8F2.toInt(), 0xFFF6FCFF.toInt())
        peaks(canvas, 17, 0.00f, 0.09f, 0.10f, 0.15f, 0xFF93CDF1.toInt(), 0xFF76B7E6.toInt(), 0xFFFFFFFF.toInt())
        treeline(canvas)

        if (horizon < h) {
            canvas.save()
            canvas.translate(0f, horizon)
            canvas.drawRect(0f, 0f, w, h - horizon, groundPaint)
            canvas.restore()
        }
        ground(canvas)

        val thingCount = GyroField.count
        for (i in order.indices) depth[i] = when {
            // The ones in front come over to the board at the end.
            i < thingCount -> if (game.over && i < GATHERED) -1f else things[i * 4 + 1] * sinYaw + things[i * 4 + 2] * cosYaw
            i < thingCount + TARGETS -> game.targets[i - thingCount].let { if (it.state == TargetState.AWAY || game.over && !it.hangs) -1f else it.x * sinYaw + it.z * cosYaw }
            else -> game.arrows[i - thingCount - TARGETS].let {
                // One in a target is drawn with it.
                if (it.state == ArrowState.FLYING || it.state == ArrowState.IN_SNOW) it.x * sinYaw + it.z * cosYaw else -1f
            }
        }
        // Nearly in order already, because the camera turns only a little between frames.
        for (i in 1 until order.size) {
            val one = order[i]
            var j = i - 1
            while (j >= 0 && depth[order[j]] < depth[one]) { order[j + 1] = order[j]; j-- }
            order[j + 1] = one
        }
        var aimed = false
        for (one in order) {
            val target = one - thingCount
            val arrow = target - TARGETS
            // The arrow that just left the bow is nearer than anything else.
            if (depth[one] < if (arrow >= 0) 0.05f else 0.8f) continue
            when {
                arrow >= 0 -> loose(canvas, game.arrows[arrow])
                target >= 0 -> if (target(canvas, target, game)) aimed = true
                else -> thing(canvas, one, seconds, game)
            }
        }
        for (a in game.arrows) if (a.state == ArrowState.IN_TARGET && a.landed < POINTS_S) points(canvas, a)
        if (!game.over) sight(canvas, aimed, game.draw)
        bow.draw(canvas, game, yaw, pitch, seconds)
        if (game.over) party(canvas, game.sinceOver, newBest, seconds)
    }

    /** A ring of [count] peaks in the facets of the other scenes: rock, its shaded side and a jagged cap of snow. */
    private fun peaks(canvas: Canvas, count: Int, shift: Float, low: Float, more: Float, half: Float, rock: Int, dark: Int, cap: Int) {
        path.rewind(); shade.rewind(); snow.rewind()
        for (i in 0 until count) {
            val middle = shift + i * TURN / count + 0.09f * sin(i * 2.7f)
            if (cos(middle) * cosYaw + sin(middle) * sinYaw < 0.15f) continue
            val tall = low + more * (0.5f + 0.5f * sin(i * 4.1f + shift))
            val wide = half * (1.05f + 0.25f * sin(i * 1.9f))
            facet(path, middle, wide, tall, ROCK)
            facet(shade, middle, wide, tall, SHADE)
            facet(snow, middle, wide, tall, SNOW)
        }
        fill.color = rock; canvas.drawPath(path, fill)
        fill.color = dark; canvas.drawPath(shade, fill)
        fill.color = cap; canvas.drawPath(snow, fill)
    }

    private fun facet(into: Path, middle: Float, wide: Float, tall: Float, points: FloatArray) {
        for (i in points.indices step 2) if (!look(middle + points[i] * wide, points[i + 1] * tall)) return
        for (i in points.indices step 2) {
            look(middle + points[i] * wide, points[i + 1] * tall)
            if (i == 0) into.moveTo(px, py) else into.lineTo(px, py)
        }
        into.close()
    }

    /** The forest far away, and the soft edge of the snowfield in front of it. */
    private fun treeline(canvas: Canvas) {
        path.rewind()
        for (i in 0 until 150) {
            if (sin(i * 0.41f) + sin(i * 0.173f) < -0.35f) continue
            val angle = i * TURN / 150
            if (cos(angle) * cosYaw + sin(angle) * sinYaw < 0.3f) continue
            val tall = 0.034f + 0.022f * (i * 0.6180339f % 1f)
            facet(path, angle, 0.017f, tall, FIR)
        }
        fill.color = 0xFF7FC4C6.toInt()
        canvas.drawPath(path, fill)
        path.rewind()
        var begun = false
        for (i in 0..60) {
            val angle = (kotlin.math.atan2(sinYaw, cosYaw)) + (i / 60f - 0.5f) * 2.4f
            if (!look(angle, 0.010f + 0.007f * sin(angle * 5f) + 0.004f * sin(angle * 11f))) continue
            if (begun) path.lineTo(px, py) else path.moveTo(px, py)
            begun = true
        }
        if (!begun) return
        val horizon = cy + sinPitch / cosPitch * focal + 2f
        path.lineTo(w * 1.6f, horizon); path.lineTo(-w * 0.6f, horizon); path.close()
        fill.color = 0xFFF4FAFF.toInt()
        canvas.drawPath(path, fill)
    }

    private fun ground(canvas: Canvas) {
        lake(canvas, 1.08f, 0xFFFFFFFF.toInt())
        lake(canvas, 1f, 0xFF9FDFF3.toInt())
        lake(canvas, 0.72f, 0xFFB7EBF8.toInt())
        // Ridges the wind left in the snow. They grow flatter and closer together towards the horizon.
        fill.color = 0xFFC6E0F4.toInt()
        for (i in 0 until 110) {
            val angle = i * 2.3999632f
            val far = 2.6f + 25f * (i / 110f) * (i / 110f) + 3f * (i * 0.6180339f % 1f)
            val x = far * sin(angle)
            val z = far * cos(angle)
            if (hypot(x - LAKE_X, (z - LAKE_Z) * 1.4f) < LAKE_R * 1.2f) continue
            if (see(x, 0f, z)) flat(canvas, 0.35f + 0.5f * (i * 0.37f % 1f), 0.16f, fill)
        }
    }

    /** An ellipse that lies on the ground at the last point seen. */
    private fun flat(canvas: Canvas, half: Float, depthShare: Float, paint: Paint) {
        val rx = half / camZ * focal
        if (px + rx < 0f || px - rx > w || py < 0f || py - rx > h) return
        val ry = (rx * depthShare * (EYE / camZ + sinPitch.coerceAtLeast(-0.9f) * -0.6f).coerceIn(0.05f, 1f) * 3f).coerceAtMost(rx)
        box.set(px - rx, py - ry, px + rx, py + ry)
        canvas.drawOval(box, paint)
    }

    private fun lake(canvas: Canvas, scale: Float, color: Int) {
        path.rewind()
        for (i in 0 until 40) {
            val a = i * TURN / 40
            val r = LAKE_R * scale * (1f + 0.08f * sin(a * 3f) + 0.05f * sin(a * 5f + 1f))
            // The lake is far enough away to be either wholly before the camera or left out.
            if (!see(LAKE_X + r * cos(a), 0f, LAKE_Z + 0.72f * r * sin(a))) return
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        fill.color = color
        canvas.drawPath(path, fill)
    }

    private fun haze(x: Float, z: Float): Paint = hazy[((hypot(x, z) - 12f) / 28f * (HAZES - 1)).roundToInt().coerceIn(0, HAZES - 1)]

    /** Whoever an arrow is about to fly through jumps out of its way. */
    private fun dodge(game: GyroArchery, seconds: Float) {
        val dt = (seconds - lastSeconds).coerceIn(0f, 0.1f)
        lastSeconds = seconds
        for (i in dodged.indices) dodged[i] += dt
        if (game.shot == lastShot) return
        lastShot = game.shot
        if (game.shot == 0) return
        val a = game.last
        val ahead = hypot(a.vx, a.vz)
        for (i in dodged.indices) {
            if (things[i * 4].toInt() !in FRIENDS) continue
            val x = things[i * 4 + 1]
            val z = things[i * 4 + 2]
            val tall = things[i * 4 + 3]
            val along = (x * a.vx + z * a.vz) / ahead
            if (along < 0f || abs(x * a.vz - z * a.vx) / ahead > tall * 0.5f) continue
            val t = along / ahead
            if (EYE + a.vy * t - GyroArchery.GRAVITY * t * t / 2f in -0.4f..tall) dodged[i] = 0f
        }
    }

    /** How high a friend is off the snow, in metres: hopping for a bullseye, or over an arrow. */
    private fun hop(i: Int, tall: Float, game: GyroArchery): Float {
        val away = if (dodged[i] < DODGE_S) tall * 1.25f * sin(dodged[i] / DODGE_S * PI.toFloat()) else 0f
        val since = game.sinceBullseye - (i % 4) * 0.07f
        val joy = if (since in 0f..CHEER_S) tall * 0.42f * abs(sin(since * 8.5f)) * (1f - since / CHEER_S) else 0f
        return maxOf(away, joy)
    }

    private fun thing(canvas: Canvas, i: Int, seconds: Float, game: GyroArchery) {
        val at = i * 4
        val what = things[at].toInt()
        val x = things[at + 1]
        val z = things[at + 2]
        val tall = things[at + 3]
        if (!see(x, 0f, z)) return
        val metre = focal / camZ
        if (px < -tall * metre || px > w + tall * metre) return
        fill.color = SHADOW
        if (what >= POLE) {
            flat(canvas, 0.22f, 0.35f, fill)
            val wide = 0.075f * metre
            val high = tall * metre
            fill.color = if (what == POLE) 0xFFFF6F7D.toInt() else 0xFF4A8FF0.toInt()
            canvas.drawRoundRect(px - wide, py - high, px + wide, py, wide, wide, fill)
            fill.color = 0xFFFFFFFF.toInt()
            canvas.drawRect(px - wide, py - high * 0.72f, px + wide, py - high * 0.50f, fill)
            return
        }
        val friend = what in FRIENDS
        val up = if (friend) hop(i, tall, game) else 0f
        val sprite = sprites[if (what == VOIMA && game.sinceBullseye > CHEER_S && dodged[i] > DODGE_S) VOIMA_CALM else what]
        // They breathe a little, each in its own time, and stretch as they jump.
        val stretch = if (friend) 1f + 0.012f * sin(seconds * 2.4f + i) + 0.10f * up / tall else 1f
        val high = tall * metre / sprite.footY * stretch
        val wide = tall * metre / sprite.footY * sprite.bitmap.width / sprite.bitmap.height / stretch
        flat(canvas, wide / metre * 0.40f * (1f - 0.35f * (up / tall).coerceAtMost(1f)), 0.34f, fill)
        val foot = py - up * metre
        box.set(px - wide * sprite.footX, foot - high * sprite.footY, px + wide * (1f - sprite.footX), foot + high * (1f - sprite.footY))
        canvas.drawBitmap(sprite.bitmap, null, box, haze(x, z))
    }

    /** Draws a target with the arrow in it, and says whether the sight is on it. */
    private fun target(canvas: Canvas, i: Int, game: GyroArchery): Boolean {
        val t = game.targets[i]
        if (!see(t.x, 0f, t.z)) return false
        // How far it stands up: it comes out of the snow a little too far, and falls over backwards.
        val stands = if (t.hangs) 1f else when (t.state) {
            TargetState.RISING -> (t.since / GyroArchery.RISE_S).coerceAtMost(1f).let { 1f + 2.4f * (it - 1f) * (it - 1f) * (it - 1f) + 1.4f * (it - 1f) * (it - 1f) }
            TargetState.HIT -> ((t.since - 0.26f) / (GyroArchery.FALLEN_S - 0.30f)).coerceIn(0f, 1f).let { 1f - it * it }
            else -> 1f
        }.coerceAtLeast(0f)
        fill.color = SHADOW
        flat(canvas, t.r * if (t.hangs) (1.4f - t.y / 10f).coerceIn(0f, 0.9f) else 0.9f, 0.34f, fill)
        val footX = px
        val footY = py
        if (!t.hangs && t.state == TargetState.RISING) puff(canvas, (t.since / GyroArchery.RISE_S).coerceAtMost(1f))
        if (!see(t.x, t.y, t.z)) return false
        val metre = focal / camZ
        val r = t.r * metre
        if (px + r * 3f < 0f || px - r * 3f > w) return false
        val aimed = t.state == TargetState.UP && hypot(px - cx, py - cy) <= r
        val color = COLOURS[t.worth]
        // An arrow knocks it back.
        val hit = t.state == TargetState.HIT
        val knock = if (hit) exp(-4.5f * t.since) else 0f
        val topX = px
        val topY = py
        val midX = px + knock * r * (if (t.hangs) 0.34f else 0.16f) * sin(t.since * 21f)
        val midY = py

        canvas.save()
        if (stands != 1f) canvas.scale(1f, stands, footX, footY)
        line.color = 0xFFA97C5A.toInt()
        line.strokeWidth = (0.10f * metre).coerceAtLeast(1.5f)
        if (t.hangs) {
            val basket = topY - r - 0.35f * metre
            canvas.drawLine(midX - r * 0.5f, midY - r * 0.8f, topX - 0.2f * metre, basket, line)
            canvas.drawLine(midX + r * 0.5f, midY - r * 0.8f, topX + 0.2f * metre, basket, line)
            val sprite = sprites[BALLOON]
            val high = 3.0f * metre
            val wide = high * sprite.bitmap.width / sprite.bitmap.height
            box.set(topX - wide * sprite.footX, basket - high * sprite.footY - 0.2f * metre, topX + wide * (1f - sprite.footX), basket + high * (1f - sprite.footY) - 0.2f * metre)
            canvas.drawBitmap(sprite.bitmap, null, box, plain)
        } else {
            canvas.drawLine(midX, midY, footX - 0.62f * r, footY, line)
            canvas.drawLine(midX, midY, footX + 0.62f * r, footY, line)
            canvas.drawLine(midX - 0.42f * r, footY - (footY - midY) * 0.28f, midX + 0.42f * r, footY - (footY - midY) * 0.28f, line)
        }

        // The side of the disc, so it has weight.
        fill.color = 0xFF8A6B58.toInt()
        canvas.drawCircle(midX + r * 0.07f, midY + r * 0.05f, r * 1.02f, fill)
        for (ring in GyroArchery.RINGS.indices.reversed()) {
            fill.color = if (ring % 2 == 0) color else 0xFFFFFFFF.toInt()
            canvas.drawCircle(midX, midY, r * GyroArchery.RINGS[ring], fill)
        }
        if (hit && t.since < 0.16f) {
            fill.color = (((1f - t.since / 0.16f) * 170).toInt() shl 24) or 0xFFFFFF
            canvas.drawCircle(midX, midY, r, fill)
        }
        // It stands in it a little from above and to the right. Straight towards the player only its end would show.
        for (a in game.arrows) if (a.state == ArrowState.IN_TARGET && a.target == i) {
            val quiver = if (a.landed < 0.5f) 0.10f * exp(-9f * a.landed) * sin(a.landed * 70f) else 0f
            val tipX = midX + a.x * metre
            val tipY = midY - a.y * metre
            shaft(canvas, tipX, tipY, tipX + (0.30f + quiver) * metre, tipY - (0.34f + quiver) * metre, metre * 0.92f, metre * 1.12f, 0.12f)
        }
        canvas.restore()
        return aimed
    }

    /** The points an arrow earned, rising from where it stands, with a burst for a bullseye. */
    private fun points(canvas: Canvas, a: GyroArchery.Arrow) {
        if (!see(a.hitX, a.hitY, a.hitZ)) return
        val share = a.landed / POINTS_S
        val fade = ((1f - share) * 3f).coerceAtMost(1f)
        if (share < 0.45f) {
            val open = 1f - (1f - share / 0.45f).let { it * it }
            val rays = if (a.bullseye) 12 else 7
            val reach = (if (a.bullseye) 46f else 24f) * density
            line.color = (((1f - share / 0.45f) * 255).toInt() shl 24) or if (a.bullseye) 0xFFC53D else 0xFFFFFF
            line.strokeWidth = (if (a.bullseye) 3.4f else 2.4f) * density
            for (i in 0 until rays) {
                val angle = i * TURN / rays + 0.3f
                val from = reach * (0.25f + 0.55f * open)
                val to = reach * (0.40f + 0.60f * open)
                canvas.drawLine(px + cos(angle) * from, py + sin(angle) * from, px + cos(angle) * to, py + sin(angle) * to, line)
            }
        }
        // It jumps out past its own size and settles.
        val pop = (a.landed / 0.12f).coerceAtMost(1f).let { if (a.landed < 0.26f) it * (1f + 0.35f * sin((a.landed / 0.26f) * PI.toFloat())) else 1f }
        words.textSize = (if (a.bullseye) 30f else 22f) * density * pop
        val at = py - (26f + 26f * (1f - (1f - share) * (1f - share))) * density
        val text = LABELS[a.points]
        words.style = Paint.Style.STROKE
        words.strokeWidth = 5f * density
        words.color = ((fade * 255).toInt() shl 24) or 0xFFFFFF
        canvas.drawText(text, px, at, words)
        words.style = Paint.Style.FILL
        words.color = ((fade * 255).toInt() shl 24) or (if (a.bullseye) 0xD97706 else 0x102D54)
        canvas.drawText(text, px, at, words)
    }

    /** An arrow in the air or in the snow. */
    private fun loose(canvas: Canvas, a: GyroArchery.Arrow) {
        val speed = sqrt(a.vx * a.vx + a.vy * a.vy + a.vz * a.vz)
        var dx = a.vx / speed
        var dy = a.vy / speed
        var dz = a.vz / speed
        var x = a.x
        var y = a.y
        var z = a.z
        if (a.state == ArrowState.IN_SNOW) {
            // It stands in the snow with its tail up, still trembling at first.
            dx *= 0.55f; dz *= 0.55f
            dy = -0.8f + if (a.landed < 0.5f) 0.12f * exp(-8f * a.landed) * sin(a.landed * 60f) else 0f
            if (see(x, 0f, z)) {
                fill.color = SHADOW
                flat(canvas, 0.28f, 0.3f, fill)
                if (a.landed < 0.5f) puff(canvas, a.landed / 0.5f)
            }
        } else {
            // It leaves from the bow, right of and below the eye, and is on the line of sight after a few metres.
            val left = (1f - hypot(x, z) / 9f).coerceAtLeast(0f)
            val aside = GyroBow.ARROW_X * left * left
            val below = -GyroBow.ARROW_Y * left * left
            x += cos(a.yaw) * aside + sin(a.yaw) * sin(a.pitch) * below
            z += -sin(a.yaw) * aside + cos(a.yaw) * sin(a.pitch) * below
            y -= cos(a.pitch) * below
        }
        if (!see(x - dx * ARROW_LONG, y - dy * ARROW_LONG, z - dz * ARROW_LONG)) return
        val tailX = px
        val tailY = py
        val near = focal / camZ
        val endX = camX
        val endY = camY
        val endZ = camZ
        if (!see(x, y, z)) return
        if (px < -w || px > 2 * w || py < -h || py > 2 * h) return
        if (a.state == ArrowState.FLYING) {
            // Further on it is only a few pixels, so it leaves a short streak.
            line.color = 0x66FFFFFF
            line.strokeWidth = (0.05f * near).coerceIn(2f * density, 9f * density)
            canvas.drawLine(px, py, tailX + (tailX - px) * 1.4f, tailY + (tailY - py) * 1.4f, line)
        }
        // Up close it is the arrow that was on the bow. Further on that would be too thin to see.
        if (a.state == ArrowState.FLYING && endZ < 3f) return bow.arrow(canvas, endX, endY, endZ, camX, camY, camZ)
        shaft(canvas, px, py, tailX, tailY, focal / camZ, near, if (a.state == ArrowState.IN_SNOW) 0.1f else 0f)
    }

    /** Snow thrown up where an arrow lands, at the last point seen. */
    private fun puff(canvas: Canvas, share: Float) {
        val metre = focal / camZ
        fill.color = (((1f - share) * 230).toInt() shl 24) or 0xFFFFFF
        for (i in 0 until 7) {
            val angle = PI.toFloat() * (i + 0.5f) / 7f
            val far = metre * 0.55f * (1f - (1f - share) * (1f - share)) * (0.7f + 0.3f * (i % 3))
            canvas.drawCircle(px + cos(angle) * far, py - sin(angle) * far * 0.8f + metre * 0.3f * share * share, (0.09f * metre * (1f - 0.5f * share)).coerceAtLeast(1.5f * density), fill)
        }
    }

    /** An arrow from its tip to its tail. [atTip] and [atTail] are the pixels in a metre there; the first [buried] of it doesn't show. */
    private fun shaft(canvas: Canvas, tipX: Float, tipY: Float, tailX: Float, tailY: Float, atTip: Float, atTail: Float, buried: Float) {
        val long = hypot(tailX - tipX, tailY - tipY).coerceAtLeast(0.01f)
        val ux = (tailX - tipX) / long
        val uy = (tailY - tipY) / long
        // Never thinner than can be seen across the range.
        val thick = (0.012f * (atTip + atTail)).coerceAtLeast(2f * density) / 2f
        val tail = (0.022f * atTail).coerceAtLeast(2f * density) / 2f
        path.rewind()
        path.moveTo(tipX - uy * thick, tipY + ux * thick)
        path.lineTo(tailX - uy * tail, tailY + ux * tail)
        path.lineTo(tailX + uy * tail, tailY - ux * tail)
        path.lineTo(tipX + uy * thick, tipY - ux * thick)
        path.close()
        fill.color = 0xFF8B5E3C.toInt()
        canvas.drawPath(path, fill)
        if (buried == 0f) {
            val head = (0.055f * atTip).coerceAtLeast(3.2f * density)
            path.rewind()
            path.moveTo(tipX - ux * head * 1.6f, tipY - uy * head * 1.6f)
            path.lineTo(tipX - uy * head + ux * head * 0.6f, tipY + ux * head + uy * head * 0.6f)
            path.lineTo(tipX + uy * head + ux * head * 0.6f, tipY - ux * head + uy * head * 0.6f)
            path.close()
            fill.color = 0xFF5B6B86.toInt()
            canvas.drawPath(path, fill)
        }
        // Three feathers, of which two show, and the nock.
        val wide = (0.042f * atTail).coerceAtLeast(3.6f * density)
        val feather = (long * 0.34f).coerceAtMost(wide * 3.2f).coerceAtLeast(wide * 0.9f)
        for (side in -1..1 step 2) {
            path.rewind()
            path.moveTo(tailX - ux * feather, tailY - uy * feather)
            path.lineTo(tailX - ux * feather * 0.72f - uy * wide * side, tailY - uy * feather * 0.72f + ux * wide * side)
            path.lineTo(tailX + ux * feather * 0.10f - uy * wide * side, tailY + uy * feather * 0.10f + ux * wide * side)
            path.lineTo(tailX - ux * feather * 0.08f, tailY - uy * feather * 0.08f)
            path.close()
            fill.color = if (side < 0) 0xFFF0506E.toInt() else 0xFFD93B5B.toInt()
            canvas.drawPath(path, fill)
        }
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(tailX, tailY, tail * 1.25f, fill)
    }

    /** The end of a round: Voima, the penguins and the chick come over to the board, which the popup draws. */
    private fun party(canvas: Canvas, since: Float, newBest: Boolean, seconds: Float) {
        if (newBest) confetti(canvas, since)
        guest(canvas, if (newBest) VOIMA else VOIMA_CALM, -0.62f, 0.47f, -1f, 0, since, newBest, seconds)
        guest(canvas, PENGUIN, 0.59f, 0.36f, 1f, 1, since, newBest, seconds)
        guest(canvas, PENGUIN, 0.755f, 0.28f, 1f, 2, since, newBest, seconds)
        guest(canvas, CHICK, 0.42f, 0.20f, 1f, 3, since, newBest, seconds)
    }

    /** Hops in from its own side to [at] shares of the height from the middle. For a new best it goes on hopping. */
    private fun guest(canvas: Canvas, what: Int, at: Float, tall: Float, from: Float, nth: Int, since: Float, newBest: Boolean, seconds: Float) {
        val come = ((since - 0.07f * nth) / 0.6f).coerceIn(0f, 1f)
        if (come <= 0f) return
        val x = cx + (at + from * 0.75f * (1f - come) * (1f - come)) * h
        val foot = cy + (0.415f - 0.02f * (nth % 2)) * h
        val hop = when {
            come < 1f -> abs(sin(come * PI.toFloat() * 2f)) * 0.30f
            newBest -> abs(sin((since - 0.07f * nth) * 5.6f)) * 0.26f
            else -> 0f
        } * tall * h
        val stretch = 1f + 0.35f * hop / (tall * h) + 0.012f * sin(seconds * 2.4f + nth)
        val sprite = sprites[what]
        val high = tall * h / sprite.footY * stretch
        val wide = tall * h / sprite.footY * sprite.bitmap.width / sprite.bitmap.height / stretch
        fill.color = SHADOW
        val under = wide * 0.38f * (1f - 0.8f * hop / (tall * h))
        box.set(x - under, foot - under * 0.20f, x + under, foot + under * 0.20f)
        canvas.drawOval(box, fill)
        box.set(x - wide * sprite.footX, foot - hop - high * sprite.footY, x + wide * (1f - sprite.footX), foot - hop + high * (1f - sprite.footY))
        canvas.drawBitmap(sprite.bitmap, null, box, plain)
    }

    private fun confetti(canvas: Canvas, since: Float) {
        for (i in 0 until 54) {
            val t = since - 0.25f - 0.9f * (i * 0.37f % 1f)
            if (t < 0f) continue
            val speed = 0.24f + 0.16f * (i * 0.71f % 1f)
            // They keep falling, one shower after the other.
            val y = (t * speed) % 1.25f - 0.1f
            val x = (i * 0.6180339f % 1f) * w + 0.03f * h * sin(t * 2.6f + i)
            fill.color = CONFETTI[i % CONFETTI.size]
            canvas.save()
            canvas.translate(x, y * h)
            canvas.rotate(t * 190f + i * 40f)
            canvas.scale(1f, cos(t * 5f + i))
            canvas.drawRect(-0.012f * h, -0.007f * h, 0.012f * h, 0.007f * h, fill)
            canvas.restore()
        }
    }

    /** It closes in as the bow is drawn. */
    private fun sight(canvas: Canvas, aimed: Boolean, drawn: Float) {
        val gap = (9f - 4f * drawn) * density
        val end = gap + 9f * density
        for (pass in 0..1) {
            line.color = if (pass == 0) 0xF2FFFFFF.toInt() else if (aimed) 0xFF12804D.toInt() else 0xFF102D54.toInt()
            line.strokeWidth = (if (pass == 0) 5f else 2.4f) * density
            canvas.drawLine(cx - end, cy, cx - gap, cy, line)
            canvas.drawLine(cx + gap, cy, cx + end, cy, line)
            canvas.drawLine(cx, cy - end, cx, cy - gap, line)
            canvas.drawLine(cx, cy + gap, cx, cy + end, line)
            fill.color = line.color
            canvas.drawCircle(cx, cy, (if (pass == 0) 3.2f else 1.9f) * density, fill)
        }
    }

    private companion object {
        const val RAD = (PI / 180.0).toFloat()
        const val TURN = (2 * PI).toFloat()
        const val EYE = GyroArchery.EYE
        const val POINTS_S = 1.3f
        val LABELS = Array(51) { "+$it" }
        const val CHEER_S = 1.8f
        const val DODGE_S = 0.55f
        const val ARROW_LONG = 0.8f
        const val NEAR = 0.45f
        const val RING = 100f
        const val HAZES = 6
        const val HAZE = 0xD3ECFB
        const val SHADOW = 0x40336FA8
        const val CLOUDS = 9
        const val LAKE_R = 6f
        const val CLOUD = 8
        const val VOIMA_CALM = 9
        const val TARGETS = 7
        const val ARROWS = 16
        /** Voima, the penguins and the chick, the first four things. */
        const val GATHERED = 4

        // Half widths across and heights up. The foot goes below the horizon, where the snow covers it.
        val ROCK = floatArrayOf(-1f, -0.06f, -0.62f, 0.42f, -0.40f, 0.50f, 0f, 1f, 0.30f, 0.62f, 0.55f, 0.50f, 1f, -0.06f)
        val SHADE = floatArrayOf(0f, 1f, 0.30f, 0.62f, 0.55f, 0.50f, 1f, -0.06f, 0.20f, -0.06f, 0.08f, 0.45f)
        val SNOW = floatArrayOf(0f, 1f, 0.30f, 0.62f, 0.40f, 0.57f, 0.22f, 0.60f, 0.12f, 0.50f, 0.02f, 0.66f, -0.10f, 0.54f, -0.18f, 0.66f, -0.30f, 0.56f, -0.36f, 0.55f)
        val FIR = floatArrayOf(-1f, -0.1f, 0f, 1f, 1f, -0.1f)

        // By what a target is worth: 1, 2, 3, and 5 for the one under the balloon.
        val COLOURS = intArrayOf(0, 0xFF2F74D8.toInt(), 0xFF8B5CF6.toInt(), 0xFFF0506E.toInt(), 0, 0xFFF59A1B.toInt())
        val CONFETTI = intArrayOf(0xFFF0506E.toInt(), 0xFF2F74D8.toInt(), 0xFFFFC53D.toInt(), 0xFF8B5CF6.toInt(), 0xFF22B573.toInt())
    }
}
