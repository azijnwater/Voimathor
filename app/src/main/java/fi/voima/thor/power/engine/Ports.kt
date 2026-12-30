package fi.voima.thor.power.engine

import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.core.helper.LedgerCodec
import fi.voima.thor.core.helper.StepOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The root helper as the engine uses it. Calls block; make them from the power loop only. */
interface PowerPort {
    fun start()

    /** Lets go of the helper, which hands power back with its ledger copy. What that put back; null when none ran. */
    fun stop(): HandBackState?

    /** The screen went on or off. */
    fun screen(on: Boolean)

    /** [onStatus] gets every status change, on any thread. */
    fun watch(onStatus: (HelperStatus) -> Unit)

    fun apply(steps: List<Step>): Result<List<StepOutcome>>
    fun read(paths: List<String>): Result<List<String>>
    fun shell(command: String): Result<String?>
    fun fan(duty: Int?): Result<Unit>
    fun ledger(state: HandBackState): Result<Unit>
}

class HelperPort(
    private val client: HelperClient,
    private val scope: CoroutineScope,
    private val fastRead: ((List<String>) -> List<String>?)? = null,
) : PowerPort {
    override fun start() = client.start(HelperOwner.POWER)
    override fun stop(): HandBackState? = client.stop(HelperOwner.POWER).mapCatching(LedgerCodec::parse).getOrNull()
    override fun screen(on: Boolean) = client.screen(on)
    override fun watch(onStatus: (HelperStatus) -> Unit) {
        scope.launch { client.status(HelperOwner.POWER).collect { onStatus(it) } }
    }
    override fun apply(steps: List<Step>) = client.apply(steps)
    override fun read(paths: List<String>): Result<List<String>> {
        fastRead?.invoke(paths)?.let { return Result.success(it) }
        return client.read(paths)
    }
    override fun shell(command: String) = client.shell(command)
    override fun fan(duty: Int?) = client.fan(duty)
    override fun ledger(state: HandBackState) = client.ledger(state)
}

/** The power loop: runs every task on one thread, in order. */
interface PowerLoop {
    fun post(task: () -> Unit) = schedule(0, task)

    /** Returns a cancel function. */
    fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
}

class ExecutorLoop : PowerLoop {
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "power-loop").apply { isDaemon = true } }

    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val f = executor.schedule({ runCatching(task) }, delayMs, TimeUnit.MILLISECONDS)
        return { f.cancel(false) }
    }
}

/** One read of what the fan needs. Temperatures in °C; thermal status as `PowerManager.THERMAL_STATUS_*`. */
data class Readings(
    val cpuC: Int? = null,
    val gpuC: Int? = null,
    val thermalStatus: Int = 0,
    val batteryC: Double? = null,
    val skinC: Double? = null,
    /** Battery draw in watts; null while charging or unknown. */
    val drawW: Double? = null,
    val gpuBusy: Int? = null,
    /** Busiest online CPU core %, or null when not sampled. */
    val busiestCore: Int? = null,
    /** An external display is connected. */
    val docked: Boolean = false,
    /** On a charger, whether or not it fills the battery. */
    val plugged: Boolean = false,
    /** The battery's own sensor. [batteryC] comes from Android, which can lag while the Thor sleeps. */
    val batteryZoneC: Double? = null,
    /**
     * All the Thor draws, in watts: from the battery when unplugged, from USB on direct power. Null in every other case. A
     * weak charger, for one, leaves [drawW] with only the battery's part.
     */
    val wholeDrawW: Double? = null,
    /** On a charger too weak for the load: [drawW] is what the battery gives, and the charger's part is missing. */
    val drawIsPart: Boolean = false,
) {
    val hotterC: Int? get() = when {
        cpuC != null && gpuC != null -> maxOf(cpuC, gpuC)
        else -> cpuC ?: gpuC
    }
}

fun interface Sensors {
    fun read(): Readings

    /**
     * Thermal-only read for screen-off safety checks: temperatures, thermal status, and charger state.
     * Skips CPU usage, GPU load, fan duty, battery current, and USB input reads, and must not
     * overwrite the screen-on sample cache.
     */
    fun readThermal(): Readings = read()
}

interface WakeLock {
    fun acquire(timeoutMs: Long)
    fun release()

    object None : WakeLock {
        override fun acquire(timeoutMs: Long) = Unit
        override fun release() = Unit
    }
}

/** Wakes the Thor for the next check of the fan while the screen is off. */
interface CheckAlarm {
    fun set(delayMs: Long)
    fun cancel()

    object None : CheckAlarm {
        override fun set(delayMs: Long) = Unit
        override fun cancel() = Unit
    }
}

/** The Thor's tables, read once per helper connection. */
data class Tables(val policies: List<CpuPolicy>, val gpu: GpuTable?, val possible: List<Int>) {
    companion object {
        fun read(fs: SysFs) = Tables(ThorLayout.policies(fs), ThorLayout.gpu(fs), ThorLayout.possible(fs))
    }
}
