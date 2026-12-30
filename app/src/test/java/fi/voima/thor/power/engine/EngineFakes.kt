package fi.voima.thor.power.engine

import fi.voima.thor.power.device.FakeFs
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.Step
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.core.helper.StepOutcome
import java.io.IOException
import java.util.PriorityQueue

/**
 * A helper over a fake Thor: file writes land in [fs] (except [stuck] paths, which keep their value), and
 * `settings` commands work on [settings]. A write to a [failing] path or a [failing] command reports failure and
 * changes nothing. Records every batch, fan target and ledger push. [stop] hands back with the last ledger push, as
 * the real helper does when power lets go, and like it changes nothing when only reads and commands came before.
 */
class FakePort(val fs: FakeFs = FakeThor.fs()) : PowerPort {
    val settings = mutableMapOf<String, String>()
    val stuck = mutableSetOf<String>()
    val failing = mutableSetOf<String>()
    /** Files the kernel keeps at or below a value, like a cluster's effective max under a QoS or heat limit. */
    val ceiling = mutableMapOf<String, Int>()
    val batches = mutableListOf<List<Step>>()
    val shells = mutableListOf<String>()
    /** What a shell command prints, for commands the fake Thor doesn't know. */
    val answers = mutableMapOf<String, String?>()
    val fans = mutableListOf<Int?>()
    val pushes = mutableListOf<HandBackState>()
    var onApply: (List<Step>) -> Unit = {}
    var connected = false
    private var held = false
    var started = false
    var startCount = 0
    private var listener: (HelperStatus) -> Unit = {}

    fun status(s: HelperStatus) {
        connected = s is HelperStatus.Up
        held = false
        listener(s)
    }

    fun up(n: Int) = status(HelperStatus.Up(n))

    fun steps() = batches.flatten()
    fun writes(path: String) = steps().filterIsInstance<Step.Write>().filter { it.path == path }.map { it.value }
    fun commands() = steps().filterIsInstance<Step.Shell>().map { it.command }

    override fun start() {
        started = true
        startCount++
    }

    override fun stop(): HandBackState? {
        started = false
        if (!connected) return null
        if (!held) return HandBackState().also { connected = false }
        val t = Tables.read(fs)
        val state = pushes.lastOrNull() ?: HandBackState()
        val plan = PowerPlans.handBack(t.policies, t.gpu, t.possible, state)
        val outcomes = apply(plan).getOrThrow()
        connected = false
        return PowerPlans.restored(state, t.policies, plan, outcomes.map { it.ok })
    }

    override fun screen(on: Boolean) = Unit

    override fun watch(onStatus: (HelperStatus) -> Unit) {
        listener = onStatus
    }

    override fun apply(steps: List<Step>): Result<List<StepOutcome>> = guard {
        held = true
        onApply(steps)
        batches += steps
        steps.map { step ->
            when (step) {
                is Step.Write -> {
                    if (step.path !in stuck && step.path !in failing) {
                        val cap = ceiling[step.path]
                        val v = step.value.toIntOrNull()
                        fs.files[step.path] = if (cap != null && v != null && v > cap) cap.toString() else step.value
                    }
                    StepOutcome(step.path !in failing)
                }
                is Step.Shell -> StepOutcome(step.command !in failing && step.command.split("; ").map { run(it) }.all { it.first })
                is Step.ExpectFile -> fs.read(step.path).let { StepOutcome(it == step.value, it) }
                is Step.ExpectOutput -> run(step.command).second.let { StepOutcome(it == step.value, it) }
            }
        }
    }

    override fun read(paths: List<String>) = guard { paths.map { fs.read(it).orEmpty() } }

    override fun shell(command: String) = guard {
        shells += command
        if (command in failing) null else answers[command] ?: run(command).second
    }

    override fun fan(duty: Int?) = guard {
        held = true
        fans += duty
    }

    override fun ledger(state: HandBackState) = guard {
        held = true
        pushes += state
    }

    private fun <T> guard(block: () -> T): Result<T> =
        if (connected) Result.success(block()) else Result.failure(IOException("not connected"))

    private fun run(command: String): Pair<Boolean, String?> {
        val w = command.trim().split(Regex("\\s+"), limit = 5)
        fun unquote(v: String) = v.removeSurrounding("'")
        return when {
            command.startsWith("settings put system ") -> { settings[w[3]] = unquote(w[4]); true to null }
            command.startsWith("settings get system ") -> true to settings[w[3]]
            command.startsWith("settings delete system ") -> { settings.remove(w[3]); true to null }
            command.startsWith("echo ") -> {
                val path = command.substringAfter("> ").trim()
                if (path !in stuck) fs.files[path] = command.removePrefix("echo ").substringBefore(" >")
                true to null
            }
            else -> true to null
        }
    }
}

/** The power loop on virtual time. */
class FakeLoop : PowerLoop {
    var now = 0L
    private var seq = 0L
    private class Task(val at: Long, val seq: Long, val run: () -> Unit)
    private val tasks = PriorityQueue<Task>(compareBy<Task>({ it.at }, { it.seq }))

    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val t = Task(now + delayMs, seq++, task)
        tasks += t
        return { tasks.remove(t) }
    }

    fun runReady() = advance(0)

    /** Everything planned is gone, as with the process. */
    fun clear() = tasks.clear()

    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val t = tasks.peek() ?: break
            if (t.at > end) break
            tasks.poll()
            now = t.at
            t.run()
        }
        now = end
    }
}

class FakeWakeLock : WakeLock {
    var held = false
    var acquired = 0
    override fun acquire(timeoutMs: Long) {
        held = true
        acquired++
    }
    override fun release() {
        held = false
    }
}
