package fi.voima.thor.power.engine

import fi.voima.thor.core.helper.StepOutcome
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.Caps
import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.FrameCap
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.store.Ledger
import fi.voima.thor.power.store.PowerStore

/**
 * The store's ledger, saved before each change and copied to the helper whenever what a hand-back may put back
 * changes. While the screen is off that leaves out the fan, since any `fan_mode` write turns it on.
 */
internal class LedgerBook(private val store: PowerStore, private val port: PowerPort, private val screenOn: () -> Boolean) {
    val value: Ledger get() = store.ledger

    /** What a hand-back run now puts back. */
    fun handBackState(): HandBackState = store.ledger.handBackState().copy(gpuLeft = gpuLeft).let {
        val guard = guardedMode
        when {
            screenOn() -> it
            // AYN's own mode then cools it, should the app go away while it is hot.
            guard != null -> it.copy(fanDriven = true, fanBefore = it.fanBefore ?: guard.takeIf { m -> m != FanPlans.VENDOR_OFF })
            else -> it.withoutFan()
        }
    }

    /** Another app holds the GPU levels. Not stored: a new process looks again before it writes. */
    private var gpuLeft = false

    /** [tell] is false once the helper has handed back: a ledger sent then would make it do so again. */
    fun leaveGpu(left: Boolean, tell: Boolean = true) {
        if (gpuLeft == left) return
        gpuLeft = left
        if (tell) push()
    }

    /** AYN's `fan_mode` while a guard runs the fan with the screen off, else null. */
    private var guardedMode: Int? = null

    fun guarded(vendorMode: Int?) {
        if (guardedMode == vendorMode) return
        guardedMode = vendorMode
        push()
    }

    fun edit(transform: (Ledger) -> Ledger) {
        val before = handBackState()
        store.editLedger(transform)
        val after = handBackState()
        if (after != before) port.ledger(after)
    }

    fun push() = port.ledger(handBackState())
}

/**
 * Problems by source; the text shown is the first one set. A problem may carry a [detail] for diagnostics (what was
 * asked and read back), which [changed] gets alongside the text.
 */
internal class Problems(private val changed: (text: String?, detail: String?) -> Unit) {
    private val bySource = linkedMapOf<String, Pair<String, String?>>()

    fun set(source: String, text: String?, detail: String? = null) {
        val before = first()
        if (text == null) bySource.remove(source) else bySource[source] = text to detail
        val after = first()
        if (after != before) changed(after?.first, after?.second)
    }

    fun current(): String? = first()?.first

    private fun first() = bySource.values.firstOrNull()
}

/**
 * Brings CPU, GPU, cores and frame caps to what is desired, sending only what differs from what it last applied. A value
 * that doesn't read back is tried once more on the next tick, then reported; a reported value is tried again after
 * [RETRY_MS], and clears as soon as the file reads it. Read-backs that fail within [PERF_SETTLE_MS] of power changing
 * AYN's performance mode don't count, since the vendor daemon reacts to that change for a few seconds.
 *
 * A CPU cap that went through but reads back lower than asked is held: the kernel keeps the cluster's effective max
 * under it (the mid cluster's boost step reads 2707 MHz, heat clamps go lower), which still honours the cap, so it
 * counts as applied and isn't written again until the file reads something else.
 */
internal class Reconciler(
    private val port: PowerPort,
    private val ledger: LedgerBook,
    private val problems: Problems,
    /** AYN's raw `performance_mode`, read through the ContentResolver; null when unknown. */
    private val vendorPerfMode: () -> Int? = { null },
    private val now: () -> Long = { 0L },
) {
    private sealed interface Key {
        data class Gov(val policy: Int) : Key
        data class Cap(val policy: Int) : Key
        data object Gpu : Key

        /** The GPU's slowest level, where a mode holds the clock up. */
        data object GpuHeld : Key
    }

    private var stock = false
    private val applied = mutableMapOf<Key, String>()
    private var offline = emptySet<Int>()
    private val attempted = mutableMapOf<Key, String>()
    private val failures = mutableMapOf<Key, Int>()
    private val gaveUp = mutableMapOf<Key, String>()
    private val gaveUpAt = mutableMapOf<Key, Long>()

    /** Caps applied while the kernel holds the file lower: what the file read then. */
    private val held = mutableMapOf<Key, String>()

    /** The last failed read-back per key: what the file read, and for a cap the cluster's min after it. */
    private val readBack = mutableMapOf<Key, String>()
    private var settleUntil: Long? = null
    private val frames = mutableMapOf<String, Int>()

    /** Refused tries per package at this fps. Android refuses the cap for apps that don't call themselves a game. */
    private val framesRefused = mutableMapOf<String, Pair<Int, Int>>()

    /** Packages whose frame-cap clear failed on this connection: they stay in the ledger for the next hand-back. */
    private val clearFailed = mutableSetOf<String>()

    /** Nothing is known to be applied (a new helper connection, or after a hand-back). */
    fun forget() {
        stock = false
        applied.clear()
        offline = emptySet()
        held.clear()
        attempted.clear()
        failures.clear()
        clearGaveUp()
        settleUntil = null
        frames.clear()
        framesRefused.clear()
        clearFailed.clear()
        problems.set(SOURCE, null)
    }

    private fun clearGaveUp() {
        gaveUp.clear()
        gaveUpAt.clear()
        readBack.clear()
    }

    fun sync(want: Desired, tables: Tables, fromTick: Boolean) {
        when (val t = want.tuning) {
            Tuning.Stock -> if (!stock) stockTuning(tables)
            is Tuning.Tuned -> tune(t, tables, fromTick)
        }
        syncFrames(want.frameCaps)
    }

    /**
     * Re-reads the caps and governors power wrote, and each capped cluster's min; a value the vendor daemon changed, or
     * a min it raised off the bottom, is written again on the next sync. Also re-reads the values it gave up on: one
     * the file now holds counts as applied, and its problem clears.
     */
    fun verify(tables: Tables) {
        if (stock || (applied.isEmpty() && gaveUp.isEmpty())) return
        val checked = applied.keys.filterNot { tables.offline(it) }
        val healing = gaveUp.keys.filterNot { tables.offline(it) }
        val keys = checked + healing
        if (keys.isEmpty()) return
        val minKeys = checked.filterIsInstance<Key.Cap>().map { it to policyOf(it, tables)!! }
        val values = port.read(keys.map { path(it, tables) } + minKeys.map { "${it.second.dir}/scaling_min_freq" }).getOrNull() ?: return
        checked.forEachIndexed { i, k -> values.getOrNull(i)?.let { if (applied[k] != it && held[k] != it) unapply(k) } }
        minKeys.forEachIndexed { i, (k, policy) ->
            val min = values.getOrNull(keys.size + i)?.trim()?.toIntOrNull() ?: return@forEachIndexed
            if (min > policy.bottom) unapply(k)
        }
        var healed = false
        healing.forEachIndexed { i, k ->
            val v = gaveUp.getValue(k)
            if (values.getOrNull(checked.size + i) != v) return@forEachIndexed
            applied[k] = v
            forgetFailure(k)
            healed = true
        }
        if (healed) report(tables)
    }

    /** Whether the next [sync] writes the GPU levels. */
    fun gpuDue(want: Desired): Boolean = when (val t = want.tuning) {
        Tuning.Stock -> !stock
        is Tuning.Tuned -> t.gpuLevel != null && (applied[Key.Gpu] != t.gpuLevel.toString() || applied[Key.GpuHeld] != t.gpuHeldAt?.toString())
    }

    /** Another app took the GPU or gave it back: what power wrote there no longer counts. Pass [Tables] without a GPU meanwhile. */
    fun forgetGpu(tables: Tables) {
        for (k in listOf(Key.Gpu, Key.GpuHeld)) {
            unapply(k)
            attempted.remove(k)
            forgetFailure(k)
        }
        stock = false
        report(tables)
    }

    private fun unapply(k: Key) {
        applied.remove(k)
        held.remove(k)
    }

    private fun Tables.offline(k: Key) = policyOf(k, this)?.allOffline() == true

    private fun forgetFailure(k: Key) {
        failures.remove(k)
        gaveUp.remove(k)
        gaveUpAt.remove(k)
        readBack.remove(k)
    }

    private fun stockTuning(tables: Tables) {
        val state = HandBackState(governors = ledger.value.governors, perfModeBefore = ledger.value.perfModeBefore)
        val plan = PowerPlans.handBack(tables.policies, tables.gpu, tables.possible, state)
        val outcomes = port.apply(plan).getOrNull() ?: return
        ledger.edit { it.handedBack(PowerPlans.restored(state, tables.policies, plan, outcomes.map { o -> o.ok })) }
        stock = true
        applied.clear()
        held.clear()
        offline = emptySet()
        failures.clear()
        clearGaveUp()
        problems.set(SOURCE, null)
    }

    private fun CpuPolicy.allOffline() = cpus.all { it in offline }

    /**
     * Holds AYN's performance mode at Standard, so the vendor doesn't pin the mins. The mode found when power first
     * tunes, Standard included, is the one hand-back puts back: a mode the vendor sets later, while power holds
     * Standard, was never the owner's own and must not be restored when Manage power goes off.
     */
    private fun holdStandardPerfMode() {
        val mode = vendorPerfMode() ?: return
        ledger.edit { it.perfMode(mode) }
        if (mode == PowerPlans.PERF_STANDARD) return
        port.apply(listOf(PowerPlans.perfMode(PowerPlans.PERF_STANDARD)))
        settleUntil = now() + PERF_SETTLE_MS
    }

    /**
     * The first connection after power was gone (the app was disabled or killed, and the helper handed back by itself):
     * a mode other than the Standard power holds was picked since, so it replaces the recorded one. Standard may still
     * be power's own, so then the record stays.
     */
    fun adoptPickedPerfMode() {
        if (ledger.value.perfModeBefore == null) return
        val mode = vendorPerfMode()?.takeIf { it != PowerPlans.PERF_STANDARD } ?: return
        ledger.edit { it.copy(perfModeBefore = mode) }
    }

    private fun settling(): Boolean = settleUntil?.let { now() < it } == true

    private fun tune(want: Tuning.Tuned, tables: Tables, fromTick: Boolean) {
        stock = false
        holdStandardPerfMode()
        val bringOnline = offline - want.offline
        val takeOffline = want.offline - offline
        for (p in tables.policies) {
            if (p.cpus.any { it in bringOnline }) {
                unapply(Key.Gov(p.id))
                unapply(Key.Cap(p.id))
            }
        }
        val writable = tables.policies.filterNot { p -> p.cpus.all { it in want.offline } }
        fun wanted(k: Key, value: String?): Boolean {
            if (value == null || applied[k] == value) return false
            if (attempted[k] != value) failures.remove(k)
            if (gaveUp[k] == value) return fromTick && now() - (gaveUpAt[k] ?: 0L) >= RETRY_MS
            return fromTick || (failures[k] ?: 0) == 0
        }
        val governors = writable.mapNotNull { p -> want.governors[p.id]?.takeIf { wanted(Key.Gov(p.id), it) }?.let { p.id to it } }.toMap()
        val caps = writable.mapNotNull { p -> want.cpuKhz[p.id]?.takeIf { wanted(Key.Cap(p.id), it.toString()) }?.let { p.id to it } }.toMap()
        if (want.gpuHeldAt == null && attempted.remove(Key.GpuHeld) != null) {
            // Held up until now: the levels are written again, with the usual slowest one.
            unapply(Key.GpuHeld)
            forgetFailure(Key.GpuHeld)
            unapply(Key.Gpu)
        }
        val gpu = tables.gpu?.takeIf { wanted(Key.Gpu, want.gpuLevel?.toString()) || wanted(Key.GpuHeld, want.gpuHeldAt?.toString()) }
        if (governors.isEmpty() && caps.isEmpty() && gpu == null && bringOnline.isEmpty() && takeOffline.isEmpty()) return

        val byId = tables.policies.associateBy { it.id }
        val readPaths = governors.keys.map { "${byId.getValue(it).dir}/scaling_governor" } + caps.keys.map { "${byId.getValue(it).dir}/scaling_min_freq" }
        val read = if (readPaths.isEmpty()) emptyList() else port.read(readPaths).getOrNull() ?: return
        val before = governors.keys.zip(read.take(governors.size)).toMap()
        val mins = caps.keys.zip(read.drop(governors.size)).mapNotNull { (id, v) -> v.toIntOrNull()?.let { id to it } }.toMap()

        ledger.edit { l ->
            val withGov = before.entries.fold(l) { acc, (id, v) -> if (v.isEmpty()) acc else acc.governor(id, v) }
            takeOffline.fold(withGov) { acc, cpu -> acc.offline(cpu) }
        }
        val capsToWrite = Caps(caps, gpu?.let { want.gpuLevel }, gpu?.let { want.gpuHeldAt })
        val steps = bringOnline.sorted().map { PowerPlans.coreOnline(it, true) } +
            PowerPlans.apply(tables.policies, gpu, capsToWrite, governors, mins, takeOffline)
        val checks = PowerPlans.readBack(tables.policies, gpu, capsToWrite, governors)
        caps.forEach { (id, v) -> attempted[Key.Cap(id)] = v.toString() }
        governors.forEach { (id, v) -> attempted[Key.Gov(id)] = v }
        if (gpu != null) {
            attempted[Key.Gpu] = want.gpuLevel.toString()
            want.gpuHeldAt?.let { attempted[Key.GpuHeld] = it.toString() }
        }

        val outcomes = port.apply(steps + checks).getOrNull() ?: return
        val coreOutcomes = outcomes.take(bringOnline.size) + outcomes.subList(steps.size - takeOffline.size, steps.size)
        val cores = bringOnline.sorted() + takeOffline.sorted()
        cores.zip(coreOutcomes).forEach { (cpu, o) ->
            if (!o.ok) return@forEach
            offline = if (cpu in takeOffline) offline + cpu else offline - cpu
        }
        if (bringOnline.any { it !in offline }) ledger.edit { l -> bringOnline.filter { it !in offline }.fold(l) { acc, cpu -> acc.online(cpu) } }

        val settling = settling()
        val failed = mutableListOf<Pair<Key, StepOutcome>>()
        checks.zip(outcomes.takeLast(checks.size)).forEach { (check, o) ->
            val k = keyOf(check.path, tables) ?: return@forEach
            val heldAt = o.actual?.trim()?.takeIf { !o.ok && k is Key.Cap && wrote(check.path, steps, outcomes) && below(it, check.value) }
            if (o.ok || heldAt != null) {
                applied[k] = check.value
                if (heldAt != null) held[k] = heldAt else held.remove(k)
                forgetFailure(k)
            } else if (!settling) {
                val n = (failures[k] ?: 0) + 1
                failures[k] = n
                if (n >= 2) {
                    gaveUp[k] = check.value
                    gaveUpAt[k] = now()
                    failed += k to o
                }
            }
        }
        recordReadBack(failed, tables)
        report(tables)
    }

    /** Whether every write to [path] in this batch went through. */
    private fun wrote(path: String, steps: List<Step>, outcomes: List<StepOutcome>): Boolean {
        val writes = steps.indices.filter { (steps[it] as? Step.Write)?.path == path }
        return writes.isNotEmpty() && writes.all { outcomes[it].ok }
    }

    private fun below(read: String, asked: String): Boolean {
        val r = read.toIntOrNull() ?: return false
        val a = asked.toIntOrNull() ?: return false
        return r in 1 until a
    }

    /** Keeps what each given-up check read, and for a cap the cluster's min, for the problem's detail. */
    private fun recordReadBack(failed: List<Pair<Key, StepOutcome>>, tables: Tables) {
        if (failed.isEmpty()) return
        val caps = failed.map { it.first }.filterIsInstance<Key.Cap>()
        val mins = port.read(caps.map { "${policyOf(it, tables)!!.dir}/scaling_min_freq" }).getOrNull()?.let { caps.zip(it).toMap() }.orEmpty()
        failed.forEach { (k, o) ->
            val read = o.actual?.trim()?.ifEmpty { null } ?: "unreadable"
            readBack[k] = mins[k]?.trim()?.ifEmpty { null }?.let { "$read, min $it" } ?: read
        }
    }

    private fun report(tables: Tables) {
        val names = gaveUp.keys.mapNotNull { k ->
            when (k) {
                Key.Gpu, Key.GpuHeld -> "GPU"
                is Key.Gov -> tables.policies.firstOrNull { it.id == k.policy }?.let(::clusterName)
                is Key.Cap -> tables.policies.firstOrNull { it.id == k.policy }?.let(::clusterName)
            }
        }.distinct()
        if (names.isEmpty()) return problems.set(SOURCE, null)
        val detail = gaveUp.entries.joinToString("\n") { (k, asked) ->
            val what = when (k) {
                Key.Gpu -> "GPU max_pwrlevel"
                Key.GpuHeld -> "GPU min_pwrlevel"
                is Key.Gov -> "policy${k.policy} governor"
                is Key.Cap -> "policy${k.policy} max"
            }
            "$what: asked $asked, read ${readBack[k] ?: "unknown"}"
        }
        problems.set(SOURCE, "Could not set the limits: " + names.joinToString(", "), detail)
    }

    private fun syncFrames(want: Map<String, Int>) {
        for (pkg in (frames.keys + ledger.value.framePackages).filter { it !in want && it !in clearFailed }) {
            val outcomes = port.apply(FrameCap.clear(pkg)).getOrNull() ?: continue
            frames.remove(pkg)
            if (outcomes.all { it.ok }) ledger.edit { it.frameCapCleared(pkg) } else clearFailed += pkg
        }
        framesRefused.keys.retainAll(want.keys)
        for ((pkg, fps) in want) {
            if (frames[pkg] == fps) continue
            val refused = framesRefused[pkg]?.takeIf { it.first == fps }?.second ?: 0
            if (refused >= MAX_FRAME_TRIES) continue
            clearFailed -= pkg
            ledger.edit { it.frameCap(pkg) }
            val outcomes = port.apply(FrameCap.set(pkg, fps)).getOrNull() ?: continue
            if (outcomes.all { it.ok }) {
                frames[pkg] = fps
                framesRefused -= pkg
            } else {
                framesRefused[pkg] = fps to refused + 1
            }
        }
    }

    private fun policyOf(k: Key, tables: Tables): CpuPolicy? = when (k) {
        is Key.Gov -> tables.policies.firstOrNull { it.id == k.policy }
        is Key.Cap -> tables.policies.firstOrNull { it.id == k.policy }
        Key.Gpu, Key.GpuHeld -> null
    }

    private fun path(k: Key, tables: Tables): String = when (k) {
        is Key.Gov -> "${policyOf(k, tables)!!.dir}/scaling_governor"
        is Key.Cap -> "${policyOf(k, tables)!!.dir}/scaling_max_freq"
        Key.Gpu -> "${tables.gpu!!.dir}/max_pwrlevel"
        Key.GpuHeld -> "${tables.gpu!!.dir}/min_pwrlevel"
    }

    private fun keyOf(path: String, tables: Tables): Key? {
        tables.gpu?.let {
            if (path == "${it.dir}/max_pwrlevel") return Key.Gpu
            if (path == "${it.dir}/min_pwrlevel") return Key.GpuHeld
        }
        val p = tables.policies.firstOrNull { path.startsWith(it.dir + "/") } ?: return null
        return when (path.substringAfterLast('/')) {
            "scaling_governor" -> Key.Gov(p.id)
            "scaling_max_freq" -> Key.Cap(p.id)
            else -> null
        }
    }

    companion object {
        const val SOURCE = "limits"

        /** How long after a given-up value power tries it again. */
        const val RETRY_MS = 30_000L

        /** How long after power changes AYN's performance mode a failed read-back doesn't count. */
        const val PERF_SETTLE_MS = 5_000L

        /** A refused frame cap costs three processes a try, so it isn't asked for on every tick. */
        const val MAX_FRAME_TRIES = 3

        fun clusterName(p: CpuPolicy): String = when {
            ThorLayout.BIG_CPU in p.cpus -> "big cores"
            0 in p.cpus -> "small cores"
            else -> "middle cores"
        }
    }
}

