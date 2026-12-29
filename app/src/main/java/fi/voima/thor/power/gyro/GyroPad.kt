package fi.voima.thor.power.gyro

import android.os.ParcelFileDescriptor
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream

/** The gamepad of AYN's mapping service, opened for reading and writing, with the range of an axis. */
interface PadNode : AutoCloseable {
    val input: InputStream
    val output: OutputStream
    fun range(axis: Int): IntRange?
}

/**
 * Adds the gyroscope to the right stick of the Thor's own gamepad, in the root helper, while a game that wants it is in front. The gamepad is not taken
 * over: it is read along and written to, so when this stops or its process dies, the controls are as they always were.
 *
 * With [hold] the gyroscope counts only while that button is down. For L2/R2 both the digital key and the analog trigger
 * axis (`ABS_BRAKE` / `ABS_GAS`) are watched, so all of AYN's trigger modes work. When AYN's mapping service recreates
 * the gamepad (for example on a per-game button layout switch), the reader thread reattaches automatically.
 */
class GyroPad(
    private val devices: () -> String,
    private val reopenDelayMs: Long = REOPEN_DELAY_MS,
    private val open: (node: String) -> PadNode,
) {
    private var active = false
    private var generation = 0
    private var node: PadNode? = null
    private var x: AxisMixer? = null
    private var y: AxisMixer? = null
    private var hold: Int? = null
    private var keyHeld = false
    private var axisHeld = false
    private var triggerAxis: Int? = null
    private var triggerOn = 0
    private var triggerOff = 0

    private val held: Boolean get() = keyHeld || axisHeld

    val running: Boolean @Synchronized get() = node != null

    /** False when there is no gamepad to add it to. */
    @Synchronized fun start(hold: Int?): Boolean {
        this.hold = hold
        keyHeld = false
        axisHeld = false
        val existing = node
        if (existing != null) {
            configureTrigger(existing)
            return true
        }
        val pad = attach() ?: return false
        active = true
        val gen = ++generation
        Thread({ readLoop(pad, gen) }, "helper-gyro").apply { isDaemon = true; start() }
        return true
    }

    /** Lets go of the stick: it is where the thumb holds it. */
    @Synchronized fun stop() {
        active = false
        generation++
        val pad = node ?: return
        move(Deflection.NONE)
        clearPad(pad)
    }

    /** False while the gamepad is gone (e.g. being recreated by AYN's service on a layout switch). */
    @Synchronized fun turn(to: Deflection): Boolean {
        if (node == null) return false
        move(if (hold == null || held) to else Deflection.NONE)
        return node != null
    }

    private fun attach(): PadNode? {
        val path = InputDeviceList.ownPad(devices()) ?: return null
        val pad = runCatching { open(path) }.getOrNull() ?: return null
        val across = pad.range(AXIS_X)
        val down = pad.range(AXIS_Y)
        if (across == null || down == null || across.isEmpty() || down.isEmpty()) {
            runCatching { pad.close() }
            return null
        }
        node = pad
        x = AxisMixer(across.first, across.last) { put(pad, AXIS_X, it) }
        y = AxisMixer(down.first, down.last) { put(pad, AXIS_Y, it) }
        configureTrigger(pad)
        return pad
    }

    private fun configureTrigger(pad: PadNode) {
        val axis = when (hold) {
            BTN_TL2 -> ABS_BRAKE
            BTN_TR2 -> ABS_GAS
            else -> null
        }
        val range = axis?.let { pad.range(it) }?.takeIf { !it.isEmpty() }
        if (axis != null && range != null) {
            val span = range.last - range.first
            triggerAxis = axis
            triggerOn = range.first + (span * 20 / 100).coerceAtLeast(1)
            triggerOff = range.first + (span * 10 / 100)
        } else {
            triggerAxis = null
            triggerOn = 0
            triggerOff = 0
        }
    }

    private fun move(to: Deflection) {
        x?.add(to.x)
        y?.add(to.y)
    }

    private fun put(pad: PadNode, axis: Int, value: Int) {
        val bytes = InputRecord(InputRecord.EV_ABS, axis, value).bytes() + InputRecord(InputRecord.EV_SYN, 0, 0).bytes()
        runCatching { pad.output.write(bytes) }.onFailure { gone(pad) }
    }

    private fun readLoop(initial: PadNode, gen: Int) {
        var current: PadNode? = initial
        while (true) {
            val pad = current
            if (pad != null) {
                runCatching { InputRecord.readAll(BufferedInputStream(pad.input, InputRecord.SIZE * 64)) { take(pad, it) } }
                synchronized(this) { gone(pad) }
            }
            if (reopenDelayMs > 0) {
                try {
                    Thread.sleep(reopenDelayMs)
                } catch (_: InterruptedException) {
                    return
                }
            }
            current = synchronized(this) {
                if (!active || generation != gen) return
                node ?: attach()
            }
        }
    }

    @Synchronized private fun take(pad: PadNode, r: InputRecord) {
        if (node !== pad) return
        when {
            r.type == InputRecord.EV_ABS && r.code == AXIS_X -> x?.read(r.value)
            r.type == InputRecord.EV_ABS && r.code == AXIS_Y -> y?.read(r.value)
            r.type == InputRecord.EV_ABS && triggerAxis != null && r.code == triggerAxis -> {
                val wasHeld = held
                if (!axisHeld && r.value >= triggerOn) {
                    axisHeld = true
                } else if (axisHeld && r.value <= triggerOff) {
                    axisHeld = false
                }
                if (wasHeld && !held) move(Deflection.NONE)
            }
            r.isKey && r.code == hold && r.value != 2 -> {
                val wasHeld = held
                keyHeld = r.held
                if (wasHeld && !held) move(Deflection.NONE)
            }
        }
    }

    private fun gone(pad: PadNode) {
        if (node !== pad) return
        clearPad(pad)
    }

    private fun clearPad(pad: PadNode) {
        node = null
        x = null
        y = null
        keyHeld = false
        axisHeld = false
        triggerAxis = null
        triggerOn = 0
        triggerOff = 0
        runCatching { pad.close() }
    }

    companion object {
        /** ABS_Z and ABS_RZ. The triggers of this gamepad are ABS_GAS and ABS_BRAKE, and it has no ABS_RX (firmware 492). */
        const val AXIS_X = 2
        const val AXIS_Y = 5
        const val ABS_GAS = 9
        const val ABS_BRAKE = 10
        const val BTN_TL2 = 312
        const val BTN_TR2 = 313
        private const val REOPEN_DELAY_MS = 150L

        /** For the helper. The range comes from the native library, which it has loaded for its buttons. */
        fun openNode(path: String): PadNode = object : PadNode {
            override val input = FileInputStream(path)
            override val output = java.io.FileOutputStream(path)
            override fun range(axis: Int): IntRange? {
                val packed = ParcelFileDescriptor.dup(input.fd).use { AxisRange.of(it.fd, axis) }
                return ((packed shr 32).toInt()..packed.toInt()).takeIf { it.first < it.last }
            }
            override fun close() {
                output.close()
                input.close()
            }
        }
    }
}

/** An axis' least value in the high half and its most in the low one; both 0 when it has none. */
object AxisRange {
    external fun of(fd: Int, axis: Int): Long
}
