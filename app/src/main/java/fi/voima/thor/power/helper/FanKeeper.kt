package fi.voima.thor.power.helper

import fi.voima.thor.core.helper.DeviceIo
import fi.voima.thor.power.device.FanNodes

/** The fan's duty node. */
interface DutyNode {
    fun read(): Int?
    fun write(duty: Int): Boolean
}

class SysDutyNode(private val io: DeviceIo) : DutyNode {
    override fun read(): Int? = io.read(FanNodes.DUTY)?.toIntOrNull()
    override fun write(duty: Int): Boolean = io.write(FanNodes.DUTY, duty.toString())
}

/**
 * Keeps the fan at a duty while Custom is on (section 8). It ramps from where the duty is toward the target at
 * 10 % of the period per second, a step at most every 300 ms, and on every [tick] (every 120 ms in the helper)
 * writes its last value back when the vendor has changed the node.
 */
class FanKeeper(private val node: DutyNode, private val period: Int, private val now: () -> Long) {
    private var target: Int? = null
    private var last: Int? = null
    private var lastStepAt = 0L

    /** Times the keeper wrote its value back after something else changed the node. */
    @get:Synchronized var rewrites = 0
        private set

    @get:Synchronized val driving: Boolean get() = target != null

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
            val room = (period.toLong() * RATE_PERCENT_PER_S * elapsed / (100 * 1000)).toInt().coerceAtLeast(1)
            val next = if (want > from) minOf(want, from + room) else maxOf(want, from - room)
            lastStepAt = t
            last = next
            node.write(next)
            return
        }
        if (last == null) last = from
        val held = last!!
        if (node.read() != held) {
            node.write(held)
            rewrites++
        }
    }

    companion object {
        const val TICK_MS = 120L
        const val STEP_MS = 300L
        const val RATE_PERCENT_PER_S = 10
    }
}
