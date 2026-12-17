package fi.voima.thor.power.helper

import fi.voima.thor.core.helper.DeviceIo
import fi.voima.thor.power.device.FanNodes

/** The fan's duty and power-state nodes. */
interface DutyNode {
    fun read(): Int?
    fun write(duty: Int): Boolean
    fun readState(): String? = "1"
    fun writeState(state: String): Boolean = true
}

class SysDutyNode(private val io: DeviceIo) : DutyNode {
    override fun read(): Int? = io.read(FanNodes.DUTY)?.toIntOrNull()
    override fun write(duty: Int): Boolean = io.write(FanNodes.DUTY, duty.toString())
    override fun readState(): String? = io.read(FanNodes.STATE)
    override fun writeState(state: String): Boolean = io.write(FanNodes.STATE, state)
}

/**
 * Keeps the fan at a duty while Voima drives it (section 8). It ramps from where the duty is toward the target with
 * asymmetric rates — faster ramp-up ([RAMP_UP_PERCENT_PER_S] %/s) to catch heat surges, gentler ramp-down
 * ([RAMP_DOWN_PERCENT_PER_S] %/s) so spin-down never sounds nervous — stepping at most every 300 ms, and on every
 * [tick] (every 40 ms in the helper) restores `state = 1` and its last duty when the vendor has overwritten either node.
 *
 * Zero-RPM: a target of 0 drops straight to `duty = 0, state = 0` once the ramp falls under the
 * [SPIN_PERCENT] stall floor, and the guard then holds `state = 0` instead of forcing `state = 1`. Spinning up from 0
 * writes `state = 1` and starts at the stall floor so the fan never sits stalled at a tiny duty.
 */
class FanKeeper(private val node: DutyNode, private val period: Int, private val now: () -> Long) {
    private var target: Int? = null
    private var last: Int? = null
    private var lastStepAt = 0L
    private var lastRewriteAt = Long.MIN_VALUE
    private val spinFloor = period * SPIN_PERCENT / 100

    /** Times the keeper wrote its value back after something else changed the node. */
    @get:Synchronized var rewrites = 0
        private set

    @get:Synchronized val driving: Boolean get() = target != null

    /**
     * True when holding target duty steadily with no recent vendor overwrites, so the helper can poll at a relaxed
     * cadence instead of 10 Hz.
     */
    @get:Synchronized val steady: Boolean
        get() {
            val want = target ?: return false
            if (last != want) return false
            return lastRewriteAt == Long.MIN_VALUE || now() - lastRewriteAt >= REWRITE_COOLDOWN_MS
        }

    /** A duty to hold, or null to stop driving and leave the node to the vendor. */
    @Synchronized fun target(duty: Int?) {
        if (duty == null) {
            target = null
            last = null
            return
        }
        if (target == null) {
            last = null
            lastStepAt = now() - STEP_MS
        }
        target = duty.coerceIn(0, period)
        tick()
    }

    @Synchronized fun tick() {
        val want = target ?: return
        val t = now()
        val from = last ?: node.read() ?: want
        if (from != want && t - lastStepAt >= STEP_MS) {
            val elapsed = minOf(t - lastStepAt, STEP_MS)
            val rate = if (want > from) RAMP_UP_PERCENT_PER_S else RAMP_DOWN_PERCENT_PER_S
            val room = (period.toLong() * rate * elapsed / (100 * 1000)).toInt().coerceAtLeast(1)
            var next = if (want > from) minOf(want, from + room) else maxOf(want, from - room)
            if (want == 0 && next < spinFloor) next = 0
            if (from == 0 && want > 0) next = maxOf(next, minOf(want, spinFloor))
            lastStepAt = t
            last = next
            write(next)
            return
        }
        if (last == null) last = from
        val held = last!!
        val state = node.readState()
        if (held == 0) {
            if (node.read() != 0) {
                node.write(0)
                rewrites++
                lastRewriteAt = t
            }
            if (state == "1") {
                node.writeState("0")
                rewrites++
                lastRewriteAt = t
            }
        } else if (state != null && state != "1") {
            node.writeState("1")
            node.write(held)
            rewrites++
            lastRewriteAt = t
        } else if (node.read() != held) {
            node.write(held)
            rewrites++
            lastRewriteAt = t
        }
    }

    /** One ramp step: duty 0 then state 0 when stopping, state 1 before the duty when it is off and must spin. */
    private fun write(duty: Int) {
        val state = node.readState()
        if (duty == 0) {
            node.write(0)
            if (state == "1") node.writeState("0")
            return
        }
        if (state != null && state != "1") {
            node.writeState("1")
            rewrites++
            lastRewriteAt = now()
        }
        node.write(duty)
    }

    companion object {
        const val TICK_MS = 40L
        const val STEP_MS = 300L
        const val REWRITE_COOLDOWN_MS = 5_000L
        const val RAMP_UP_PERCENT_PER_S = 15
        const val RAMP_DOWN_PERCENT_PER_S = 5

        /** The Thor fan stalls under 20 % duty. */
        const val SPIN_PERCENT = 20
    }
}
