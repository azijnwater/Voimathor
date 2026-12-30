package fi.voima.thor.ui.power

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * A round of archery on the [GyroRange]: as many points as fit in [ROUND_S] seconds, from the first arrow on. A target that is hit
 * falls and another rises somewhere else. This is only the rules and the flight of the arrows, in metres with the player at the
 * origin looking along z. [step] runs once a frame and allocates nothing.
 */
internal class GyroArchery(private val random: Random = Random.Default, private val onEvent: (Event) -> Unit = {}) {
    enum class Event { RELEASE, HIT, BULLSEYE, LAST_SECONDS, OVER }
    enum class ArrowState { NONE, FLYING, IN_TARGET, IN_SNOW }
    enum class TargetState { AWAY, RISING, UP, HIT }

    /** An arrow's tip and the way it points. In a target the place is relative to the middle of that target. */
    class Arrow {
        var state = ArrowState.NONE; internal set
        var x = 0f; internal set
        var y = 0f; internal set
        var z = 0f; internal set
        var vx = 0f; internal set
        var vy = 0f; internal set
        var vz = 0f; internal set
        /** Seconds since it left the bow, and since it landed. */
        var age = 0f; internal set
        var landed = 0f; internal set
        var target = -1; internal set
        var points = 0; internal set
        var bullseye = false; internal set
        /** Where it hit, for the points that rise from there after the target is gone. */
        var hitX = 0f; internal set
        var hitY = 0f; internal set
        var hitZ = 0f; internal set
        /** The camera when it was shot: the arrow is seen to leave the bow, which is beside the eye. */
        var yaw = 0f; internal set
        var pitch = 0f; internal set
    }

    /** [angle] is in degrees to the right. The one under the balloon sways around it. */
    class Target(val hangs: Boolean) {
        var state = TargetState.AWAY; internal set
        /** Seconds in this state. */
        var since = 0f; internal set
        var angle = 0f; internal set
        var far = 10f; internal set
        var x = 0f; internal set
        var y = 0f; internal set
        var z = 0f; internal set
        var r = 0.7f; internal set
        var worth = 0; internal set
        internal var stays = 0f

        /** Half its width, in degrees as the player sees it. */
        val half: Float get() = atan(r / far) / RAD
    }

    val arrows = Array(16) { Arrow() }
    val targets = Array(7) { Target(hangs = it == 0) }

    var score by mutableIntStateOf(0); private set
    /** Whole seconds left. */
    var clock by mutableIntStateOf(ROUND_S); private set
    /** The first arrow is shot. */
    var started by mutableStateOf(false); private set
    /** Time is up and the last arrow has landed. */
    var over by mutableStateOf(false); private set
    var sinceOver = 0f; private set

    var shot = 0; private set
    var last: Arrow = arrows[0]; private set
    /** How far the bow is drawn, 0 to 1. */
    var draw = 0f; private set
    var sinceShot = 10f; private set
    var sinceBullseye = 10f; private set
    /** The popup isn't in front: everything stands still. */
    var paused = false

    private var left = ROUND_S.toFloat()
    private var waits = false
    private var pulling = false
    private var pulled = 0f
    private var letGo = false
    private var settled = 0f

    init { restart() }

    /** The end of the round has been on screen long enough that a pull isn't meant for one more arrow. */
    val canRestart: Boolean get() = over && sinceOver > 0.8f

    private val ready: Boolean get() = left > 0f && sinceShot > RELOAD_S

    /** The trigger or finger goes down. */
    fun pull() { pulling = true; letGo = false; waits = false }

    /** It is let go, and the arrow flies if the bow was drawn far enough. */
    fun release() { if (pulling) letGo = true; pulling = false }

    /** Puts the arrow back, as when the popup loses the screen. */
    fun ease() { pulling = false; letGo = false }

    /** The clock waits for the next pull, so that trying another Sensitivity costs no time. */
    fun hold() { waits = true }

    fun restart() {
        for (a in arrows) a.state = ArrowState.NONE
        for (t in targets) t.state = TargetState.AWAY
        for (i in targets.indices) {
            val t = targets[i]
            t.worth = 0
            if (t.hangs) placeBalloon(t) else place(t, FIRST_WORTH[i], within = 40f)
            // Those that found no room come up as soon as there is some.
            if (t.state == TargetState.RISING) { t.state = TargetState.UP; t.since = 1f }
        }
        score = 0; shot = 0; clock = ROUND_S; left = ROUND_S.toFloat()
        started = false; over = false; settled = 0f; sinceOver = 0f
        sinceShot = 10f; sinceBullseye = 10f
        pulled = 0f; draw = 0f
        waits = false
        ease()
    }

    fun step(dt: Float, seconds: Float, yawDeg: Float, pitchDeg: Float) {
        if (paused) return
        sinceShot += dt
        sinceBullseye += dt
        for (t in targets) if (!over) move(t, dt, seconds)
        if (letGo) {
            letGo = false
            if (ready && pulled >= LEAST_PULL) shoot(yawDeg, pitchDeg)
        }
        pulled = if (pulling && ready) (pulled + dt / DRAW_S).coerceAtMost(1f) else (pulled - dt / EASE_S).coerceAtLeast(0f)
        draw = 1f - (1f - pulled) * (1f - pulled)

        var flying = false
        for (a in arrows) {
            if (a.state == ArrowState.NONE) continue
            a.age += dt
            if (a.state != ArrowState.FLYING) { a.landed += dt; continue }
            fly(a, dt)
            if (a.state == ArrowState.FLYING) flying = true
        }

        if (over) { sinceOver += dt; return }
        if (started && !waits && left > 0f) {
            left = (left - dt).coerceAtLeast(0f)
            val now = ceil(left).toInt()
            if (now != clock) {
                clock = now
                if (now in 1..LAST_S) onEvent(Event.LAST_SECONDS)
            }
        }
        // One that is still in the air when the time is up counts.
        if (left <= 0f && !flying) {
            settled += dt
            if (settled > 0.7f) { over = true; onEvent(Event.OVER) }
        }
    }

    private fun shoot(yawDeg: Float, pitchDeg: Float) {
        val a = arrows[shot % arrows.size]
        val speed = SPEED * (0.4f + 0.6f * draw)
        a.yaw = yawDeg * RAD
        a.pitch = pitchDeg * RAD
        a.x = 0f; a.y = EYE; a.z = 0f
        a.vx = sin(a.yaw) * cos(a.pitch) * speed
        a.vy = sin(a.pitch) * speed
        a.vz = cos(a.yaw) * cos(a.pitch) * speed
        a.age = 0f; a.landed = 0f; a.points = 0; a.target = -1; a.bullseye = false
        a.state = ArrowState.FLYING
        last = a
        shot++
        started = true
        sinceShot = 0f
        pulled = 0f; draw = 0f
        onEvent(Event.RELEASE)
    }

    private fun fly(a: Arrow, dt: Float) {
        val x = a.x; val y = a.y; val z = a.z
        a.x += a.vx * dt
        a.y += a.vy * dt - GRAVITY * dt * dt / 2f
        a.z += a.vz * dt
        a.vy -= GRAVITY * dt

        // The first target whose disc the arrow went through in this step. A disc faces the player.
        var first = 2f
        var on = -1
        var side = 0f
        var up = 0f
        for (i in targets.indices) {
            val t = targets[i]
            if (t.state != TargetState.UP) continue
            val far = hypot(t.x, t.z)
            val nx = t.x / far
            val nz = t.z / far
            val before = x * nx + z * nz - far
            val after = a.x * nx + a.z * nz - far
            if (before >= 0f || after < 0f) continue
            val part = before / (before - after)
            if (part >= first) continue
            val hx = x + (a.x - x) * part
            val hz = z + (a.z - z) * part
            val s = hx * nz - hz * nx
            val u = y + (a.y - y) * part - t.y
            if (hypot(s, u) > t.r * 1.03f) continue
            first = part; on = i; side = s; up = u
        }
        // Where it meets the snow, when that comes before the target.
        val snow = if (a.y < 0f) y / (y - a.y) else 2f
        if (on >= 0 && first <= snow) {
            val t = targets[on]
            val ring = ringPoints(hypot(side, up) / t.r)
            a.hitX = x + (a.x - x) * first
            a.hitY = y + (a.y - y) * first
            a.hitZ = z + (a.z - z) * first
            a.state = ArrowState.IN_TARGET
            a.target = on
            a.x = side; a.y = up; a.z = 0f
            a.points = ring * t.worth
            a.bullseye = ring == BULLSEYE
            score += a.points
            // From here on no arrow can hit it again.
            t.state = TargetState.HIT
            t.since = 0f
            if (a.bullseye) sinceBullseye = 0f
            onEvent(if (a.bullseye) Event.BULLSEYE else Event.HIT)
        } else if (snow <= 1f) {
            a.x = x + (a.x - x) * snow
            a.z = z + (a.z - z) * snow
            a.y = 0f
            a.state = ArrowState.IN_SNOW
        } else if (hypot(a.x, a.z) > FAR || a.age > 1.6f) {
            a.state = ArrowState.NONE
        }
    }

    private fun move(t: Target, dt: Float, seconds: Float) {
        t.since += dt
        when (t.state) {
            TargetState.UP -> Unit
            TargetState.RISING -> if (t.since >= if (t.hangs) COMES_S else RISE_S) { t.state = TargetState.UP; t.since = 0f }
            TargetState.HIT -> if (t.since >= if (t.hangs) LEAVES_S else FALLEN_S) {
                t.state = TargetState.AWAY
                t.since = 0f
                t.stays = (if (t.hangs) 2.5f else 0.35f) + 0.8f * random.nextFloat()
                val gone = targets.indexOf(t)
                for (a in arrows) if (a.state == ArrowState.IN_TARGET && a.target == gone) a.target = -1
            }
            TargetState.AWAY -> if (t.since >= t.stays) { if (t.hangs) placeBalloon(t) else place(t, 0, within = WIDEST) }
        }
        if (t.hangs && t.state != TargetState.AWAY) {
            val sway = 1.7f * sin(seconds * 0.95f)
            val away = when (t.state) {
                TargetState.RISING -> (1f - t.since / COMES_S).let { it * it }
                TargetState.HIT -> ((t.since - 0.35f) / (LEAVES_S - 0.35f)).coerceAtLeast(0f).let { it * it }
                else -> 0f
            }
            val angle = t.angle * RAD
            t.x = sin(angle) * t.far + cos(angle) * sway
            t.z = cos(angle) * t.far - sin(angle) * sway
            t.y = 4.2f + 0.4f * cos(seconds * 1.1f) + 11f * away
        }
    }

    /**
     * Puts [t] up at another distance and in another direction than before, clear of the other targets and of everything on the
     * range. Finds it no room, it stays away and asks again. [worth] is 0 for any but the last.
     */
    private fun place(t: Target, worth: Int, within: Float) {
        repeat(40) {
            val now = if (worth > 0) worth else (t.worth + random.nextInt(2)) % 3 + 1
            val far = when (now) { 1 -> 6.5f + 2.5f * random.nextFloat(); 2 -> 11.5f + 3.5f * random.nextFloat(); else -> 18f + 6f * random.nextFloat() }
            val r = when (now) { 1 -> 0.58f; 2 -> 0.74f; else -> 0.90f }
            val y = when (now) { 1 -> 1.55f; 2 -> 2.25f; else -> 2.5f }
            val angle = (random.nextFloat() * 2f - 1f) * within
            if (t.worth != 0 && abs(angle - t.angle) < ELSEWHERE) return@repeat
            val half = atan(r / far) / RAD
            if (targets.any { it !== t && !it.hangs && it.state != TargetState.AWAY && abs(it.angle - angle) < it.half + half + 1.5f }) return@repeat
            if (!GyroField.clear(angle, half, far, y - r)) return@repeat
            t.worth = now; t.angle = angle; t.far = far; t.r = r
            t.x = sin(angle * RAD) * far; t.y = y; t.z = cos(angle * RAD) * far
            t.state = TargetState.RISING
            t.since = 0f
            return
        }
    }

    private fun placeBalloon(t: Target) {
        val before = t.angle
        val known = t.worth != 0
        do t.angle = (random.nextFloat() * 2f - 1f) * 34f while (known && abs(t.angle - before) < ELSEWHERE)
        t.worth = 5
        t.far = 11f + 4f * random.nextFloat()
        t.r = 0.70f
        t.state = TargetState.RISING
        t.since = 0f
        move(t, 0f, 0f)
    }

    companion object {
        const val ROUND_S = 45
        /** The clock is heard and turns red. */
        const val LAST_S = 5
        const val BULLSEYE = 10
        const val EYE = 1.75f
        const val RELOAD_S = 0.20f
        const val RISE_S = 0.32f
        const val FALLEN_S = 0.62f
        private const val COMES_S = 1.1f
        private const val LEAVES_S = 1.3f
        private const val DRAW_S = 0.42f
        private const val EASE_S = 0.14f
        /** Of the way back. A shorter pull puts the arrow back, so a tap or a flick to look around shoots none. */
        private const val LEAST_PULL = 0.28f
        const val SPEED = 52f
        /** Less than the real thing, so that the sight is right up close and only the far targets ask for a little more height. */
        const val GRAVITY = 3.5f
        private const val FAR = 48f
        private const val WIDEST = 56f
        /** The least a target moves, in degrees. */
        const val ELSEWHERE = 16f
        const val RAD = (PI / 180.0).toFloat()
        private val FIRST_WORTH = intArrayOf(5, 2, 1, 3, 1, 2, 3)

        /** The edges of the rings from the middle out, as shares of the target. They are worth 10, 8, 6, 4 and 2 points. */
        val RINGS = floatArrayOf(0.20f, 0.38f, 0.58f, 0.79f, 1f)

        fun ringPoints(share: Float): Int {
            for (i in RINGS.indices) if (share <= RINGS[i]) return BULLSEYE - 2 * i
            return 2
        }
    }
}

/** What stands on the range apart from the targets. The game keeps those clear of it, and [GyroRange] draws it. */
internal object GyroField {
    const val PINE = 0
    const val IGLOO = 1
    const val BALLOON = 2
    const val VOIMA = 3
    const val PENGUIN = 4
    const val CHICK = 5
    const val BUNNY = 6
    const val HAMSTER = 7
    const val POLE = 20
    val FRIENDS = VOIMA..HAMSTER

    const val LAKE_X = 8.5f
    const val LAKE_Z = 17f

    /** x, z, height in metres after what it is; for a pole that says its colour as well. */
    val things: FloatArray
    val count: Int

    init {
        val all = ArrayList<Float>()
        fun put(what: Int, x: Float, z: Float, tall: Float) { all += what.toFloat(); all += x; all += z; all += tall }
        put(VOIMA, -5.9f, 7.2f, 1.9f)
        put(PENGUIN, 5.5f, 7.7f, 1.25f); put(PENGUIN, 6.6f, 8.4f, 1.05f); put(CHICK, 4.8f, 7.0f, 0.75f)
        put(IGLOO, -18f, 8.5f, 2.9f); put(IGLOO, 13f, -12f, 2.9f)
        put(BUNNY, -12.6f, 7.0f, 0.95f)
        put(HAMSTER, -7.2f, -7f, 0.95f); put(BUNNY, 6.2f, -7.5f, 0.95f); put(PENGUIN, -9.5f, -2.5f, 1.2f); put(CHICK, 10f, 3.2f, 0.8f)
        for (side in intArrayOf(-1, 1)) for (row in 0 until 6) {
            put(POLE + row % 2, side * 3.3f, 10.5f + row * 4.5f, 1.5f)
            put(POLE + row % 2, side * 3.3f, -10.5f - row * 4.5f, 1.5f)
        }
        // Two that frame the view, and a wood around the range.
        put(PINE, -9.6f, 11.5f, 5.4f); put(PINE, -12.4f, 13.5f, 6.4f)
        for (i in 0 until 64) {
            val angle = i * 2.3999632f
            val ahead = cos(angle) > 0.42f
            val far = (if (ahead) 27f else 15f) + (if (ahead) 14f else 25f) * (i * 0.6180339f % 1f)
            val x = far * sin(angle)
            val z = far * cos(angle)
            // The lane with the poles stays open.
            if (abs(x) >= 5.5f && hypot(x - LAKE_X, z - LAKE_Z) >= 9f) put(PINE, x, z, 4.2f + 2.4f * (i * 0.37f % 1f))
        }
        things = all.toFloatArray()
        count = things.size / 4
    }

    /** Whether a target there hides nobody, and nothing hides it. Angles in degrees; [low] is the height of its lower edge. */
    fun clear(angle: Float, half: Float, far: Float, low: Float): Boolean {
        for (i in 0 until count) {
            val what = things[i * 4].toInt()
            if (what >= POLE) continue
            val x = things[i * 4 + 1]
            val z = things[i * 4 + 2]
            val tall = things[i * 4 + 3]
            val there = hypot(x, z)
            val friend = what in FRIENDS
            if (!friend && there > far) continue
            val wide = tall * (if (friend) 0.62f else if (what == IGLOO) 1.0f else 0.40f)
            val at = (kotlin.math.atan2(x, z) / GyroArchery.RAD)
            if (abs(at - angle) > half + atan(wide / there) / GyroArchery.RAD + 0.8f) continue
            // Behind a friend it may stand, when it shows above their head.
            if (friend && far > there && (low - GyroArchery.EYE) / far > (tall - GyroArchery.EYE) / there + 0.015f) continue
            return false
        }
        return true
    }
}
