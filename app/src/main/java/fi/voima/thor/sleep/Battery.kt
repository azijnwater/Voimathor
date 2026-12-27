package fi.voima.thor.sleep

import fi.voima.thor.R
import fi.voima.thor.core.str

/** One reading of the battery. Each value is null when it can't be read; charge and capacities are in µAh. */
data class BatteryNow(
    val percent: Int?,
    val charging: Boolean,
    val chargeUah: Long? = null,
    val fullUah: Long? = null,
    val designRawUah: Long? = null,
) {
    /** Which capacity the stats divide by, and whether the design value was taken as 10 times what was read. */
    val capacity: Capacity
        get() {
            val full = fullUah?.takeIf { it > 0 }
            val raw = designRawUah?.takeIf { it > 0 }
            val scaled = raw != null && full != null && raw < 1_000_000 && raw * 10.0 in full * 0.7..full * 1.3
            val design = raw?.let { if (scaled) it * 10 else it }
            val charge = chargeUah?.takeIf { it > 0 }
            return when {
                full != null && (design == null || full <= design * 1.25) -> Capacity(design, scaled, full, CapacitySource.LEARNED_FULL)
                design != null -> Capacity(design, scaled, design, CapacitySource.DESIGN)
                charge != null && percent != null && percent > 0 ->
                    Capacity(null, false, charge * 100 / percent, CapacitySource.CHARGE_PER_PERCENT)
                else -> Capacity(design, scaled, null, CapacitySource.UNKNOWN)
            }
        }

    /** Learned full as a share of design, shown only between 50 and 125 %. */
    val healthPercent: Double?
        get() {
            val full = fullUah?.takeIf { it > 0 } ?: return null
            val design = capacity.designUah ?: return null
            return (full * 100.0 / design).takeIf { it in 50.0..125.0 }
        }

    /** Charge over capacity, shown when it lands in 0 to 105 %, capped at 100. */
    val precisePercent: Double?
        get() {
            val charge = chargeUah?.takeIf { it > 0 } ?: return null
            val cap = capacity.capacityUah ?: return null
            return (charge * 100.0 / cap).takeIf { it in 0.0..105.0 }?.coerceAtMost(100.0)
        }
}

enum class CapacitySource(val text: String) {
    LEARNED_FULL("learned full"),
    DESIGN("design"),
    CHARGE_PER_PERCENT("charge / percent"),
    UNKNOWN("unknown"),
}

data class Capacity(val designUah: Long?, val designScaled: Boolean, val capacityUah: Long?, val source: CapacitySource)

/** The battery and the clocks a session needs. */
interface BatterySource {
    fun read(): BatteryNow
    fun wall(): Long
    /** `SystemClock.elapsedRealtime()`, which keeps counting in deep sleep. */
    fun elapsed(): Long
    /** `SystemClock.uptimeMillis()`, which stops in deep sleep. */
    fun uptime(): Long
}

/** A sleep in progress, stored when it starts so a restart in the middle keeps it. */
data class OpenSession(
    val startedAt: Long,
    val startPercent: Int,
    val startChargeUah: Long?,
    val capacityUah: Long?,
    val startElapsed: Long,
    val startUptime: Long,
    val charged: Boolean,
    val falseWakes: Int = 0,
)

/** A finished sleep. Optional values are null when they weren't measured or don't apply. */
data class SleepSession(
    val startedAt: Long,
    val endedAt: Long,
    val startPercent: Int,
    val endPercent: Int,
    val durationMs: Long,
    val charged: Boolean,
    val falseWakes: Int,
    val deepSleepMs: Long? = null,
    val drainMah: Double? = null,
    val preciseDrainPercent: Double? = null,
    val startChargeUah: Long? = null,
    val endChargeUah: Long? = null,
    val wokenBy: WokenBy? = null,
) {
    /** Didn't charge and lasted at least 3 hours. */
    val counts: Boolean get() = !charged && durationMs >= MIN_COUNTED_MS

    /** Why it doesn't count towards the averages, or null when it does. */
    val notCountedReason: String?
        get() = when {
            charged -> str(R.string.it_charged_during_this_sleep_so_it_does_not)
            durationMs < MIN_COUNTED_MS -> str(R.string.shorter_than_3_hours_so_it_does_not_count)
            else -> null
        }

    /** The precise drain when measured, else the whole-percent drop. */
    val drainPercent: Double get() = (preciseDrainPercent ?: (startPercent - endPercent).toDouble()).coerceAtLeast(0.0)

    val hours: Double get() = durationMs / HOUR_MS.toDouble()

    val drainPerHour: Double? get() = if (charged || durationMs <= 0) null else drainPercent / hours

    val deepSleepPercent: Double? get() = deepSleepMs?.takeIf { durationMs > 0 }?.let { it * 100.0 / durationMs }

    companion object {
        const val HOUR_MS = 3_600_000L
        const val MIN_COUNTED_MS = 3 * HOUR_MS
    }
}

/** "While asleep, last 7 days", from the sessions that count. */
data class SleepAverages(
    val sessions: Int,
    val drainPerHour: Double,
    val mahPerHour: Double?,
    val deepSleepPercent: Double?,
    val bestPerHour: Double,
    val worstPerHour: Double,
    val measuredMs: Long,
    val hoursFromNow: Double?,
    val hoursFromFull: Double?,
)

/** Everything the Battery sub-page shows. [averages] is null until a session counts. */
data class BatteryView(
    val percent: Int?,
    val precisePercent: Double?,
    val chargeMah: Long?,
    val capacityMah: Long?,
    /** At most 100. The diagnostics have [BatteryNow.healthPercent] as read. */
    val healthPercent: Double?,
    val averages: SleepAverages?,
    val last: SleepSession?,
)

object BatteryMath {
    const val KEEP_MS = 7 * 24 * SleepSession.HOUR_MS
    const val KEEP_COUNT = 100

    /** Ends [open] with the reading at the wake. Null when the end percent can't be read. */
    fun finish(open: OpenSession, end: BatteryNow, wall: Long, elapsed: Long, uptime: Long): SleepSession? {
        val endPercent = end.percent ?: return null
        // elapsedRealtime going backwards means the Thor rebooted in between: only wall time is left.
        val rebooted = elapsed < open.startElapsed
        val duration = (if (rebooted) wall - open.startedAt else elapsed - open.startElapsed).coerceAtLeast(0)
        val deepSleep = if (rebooted) null else ((elapsed - open.startElapsed) - (uptime - open.startUptime)).coerceIn(0, duration)
        val charged = open.charged || end.charging
        val endCharge = end.chargeUah?.takeIf { it > 0 }
        val drop = if (charged) null else open.startChargeUah?.let { s -> endCharge?.let { s - it } }
        return SleepSession(
            startedAt = open.startedAt,
            endedAt = wall,
            startPercent = open.startPercent,
            endPercent = endPercent,
            durationMs = duration,
            charged = charged,
            falseWakes = open.falseWakes,
            deepSleepMs = deepSleep,
            drainMah = drop?.takeIf { it > 0 }?.let { it / 1000.0 },
            preciseDrainPercent = drop?.let { d -> open.capacityUah?.takeIf { it > 0 }?.let { d * 100.0 / it } }
                ?.takeIf { it in 0.0..100.0 },
            startChargeUah = open.startChargeUah,
            endChargeUah = endCharge,
        )
    }

    /** The last 7 days, newest first, at most 100. */
    fun keep(sessions: List<SleepSession>, now: Long): List<SleepSession> =
        sessions.filter { it.endedAt >= now - KEEP_MS }.sortedByDescending { it.endedAt }.take(KEEP_COUNT)

    fun averages(sessions: List<SleepSession>, now: BatteryNow): SleepAverages? {
        val counted = sessions.filter { it.counts }
        if (counted.isEmpty()) return null
        val hours = counted.sumOf { it.hours }
        val perHour = counted.sumOf { it.drainPercent } / hours
        val withMah = counted.filter { it.drainMah != null }
        val withDeep = counted.filter { it.deepSleepMs != null }
        val rates = counted.mapNotNull { it.drainPerHour }
        val current = now.precisePercent ?: now.percent?.toDouble()
        return SleepAverages(
            sessions = counted.size,
            drainPerHour = perHour,
            mahPerHour = withMah.takeIf { it.isNotEmpty() }?.let { l -> l.sumOf { it.drainMah!! } / l.sumOf { it.hours } },
            deepSleepPercent = withDeep.takeIf { it.isNotEmpty() }
                ?.let { l -> l.sumOf { it.deepSleepMs!! } * 100.0 / l.sumOf { it.durationMs } },
            bestPerHour = rates.min(),
            worstPerHour = rates.max(),
            measuredMs = counted.sumOf { it.durationMs },
            hoursFromNow = if (perHour > 0) current?.let { it / perHour } else null,
            hoursFromFull = if (perHour > 0) 100 / perHour else null,
        )
    }

    fun view(sessions: List<SleepSession>, now: BatteryNow): BatteryView {
        val cap = now.capacity
        val charge = now.chargeUah?.takeIf { it > 0 }
        return BatteryView(
            percent = now.percent,
            precisePercent = now.precisePercent,
            chargeMah = charge?.let { it / 1000 },
            capacityMah = cap.capacityUah?.let { it / 1000 },
            healthPercent = now.healthPercent?.coerceAtMost(100.0),
            averages = averages(sessions, now),
            last = sessions.maxByOrNull { it.endedAt },
        )
    }
}

/** Where sessions live between process starts. Both writes must be durable when they return. */
interface SessionStore {
    fun loadOpen(): OpenSession?
    fun saveOpen(session: OpenSession?)
    fun loadHistory(): List<SleepSession>
    fun saveHistory(sessions: List<SleepSession>)
}

/**
 * Battery sessions: one from each real screen-off to the next real wake, split where the charger goes in or out. Called from the lid thread and the
 * facade, so every entry point is synchronized.
 */
class BatterySessions(private val store: SessionStore, private val source: BatterySource) {
    private var falseWakeThisScreenOn = false
    private var openLoaded = false
    private var cachedOpen: OpenSession? = null
    private var historyLoaded = false
    private var cachedHistory: List<SleepSession> = emptyList()

    private companion object {
        const val SPLIT_MS = 10_000L
    }

    private fun readOpen(): OpenSession? {
        if (!openLoaded) {
            cachedOpen = store.loadOpen()
            openLoaded = true
        }
        return cachedOpen
    }

    private fun writeOpen(session: OpenSession?) {
        store.saveOpen(session)
        cachedOpen = session
        openLoaded = true
    }

    private fun readHistory(): List<SleepSession> {
        if (!historyLoaded) {
            cachedHistory = store.loadHistory()
            historyLoaded = true
        }
        return cachedHistory
    }

    private fun writeHistory(sessions: List<SleepSession>) {
        store.saveHistory(sessions)
        cachedHistory = sessions
        historyLoaded = true
    }

    /** A real screen-off. Starts a session unless one is open (a false wake doesn't end it). */
    @Synchronized fun screenOff() {
        falseWakeThisScreenOn = false
        if (readOpen() != null) return
        val now = source.read()
        begin(now)
    }

    private fun begin(now: BatteryNow) {
        val percent = now.percent ?: return
        writeOpen(
            OpenSession(
                startedAt = source.wall(),
                startPercent = percent,
                startChargeUah = now.chargeUah?.takeIf { it > 0 },
                capacityUah = now.capacity.capacityUah,
                startElapsed = source.elapsed(),
                startUptime = source.uptime(),
                charged = now.charging,
            ),
        )
    }

    /**
     * A false wake, from whichever thread sees it first. Returns true only the first time per screen-on, so the
     * caller sends the Thor back to sleep once and the session counts it once.
     */
    @Synchronized fun falseWake(): Boolean {
        if (falseWakeThisScreenOn) return false
        falseWakeThisScreenOn = true
        readOpen()?.let { writeOpen(it.copy(falseWakes = it.falseWakes + 1)) }
        return true
    }

    /** Charger in: a part that already counts is saved as a sleep of its own, so the charging doesn't throw it away. */
    @Synchronized fun powerConnected() {
        val open = readOpen()?.takeIf { !it.charged } ?: return
        val now = source.read()
        val done = BatteryMath.finish(open, now.copy(charging = false), source.wall(), source.elapsed(), source.uptime())
        if (done?.counts == true) {
            save(done)
            begin(now.copy(charging = true))
        } else {
            writeOpen(open.copy(charged = true))
        }
    }

    /** Charger out: the sleep on battery is measured from here. */
    @Synchronized fun powerDisconnected() {
        if (readOpen()?.charged == true) begin(source.read().copy(charging = false))
    }

    /** A real wake: finish and save the open session. Returns when the sleep it ended was over, for [wokenBy]. */
    @Synchronized fun realWake(): Long? {
        falseWakeThisScreenOn = false
        val open = readOpen() ?: return null
        val done = BatteryMath.finish(open, source.read(), source.wall(), source.elapsed(), source.uptime())
        writeOpen(null)
        // The charger that woke the Thor split the session a moment before: what it ended is the part before it.
        val split = readHistory().maxByOrNull { it.endedAt }?.takeIf { open.startedAt - it.endedAt in 0..SPLIT_MS }
        if (split != null && (done == null || done.durationMs < SPLIT_MS)) return split.endedAt
        if (done != null) save(done)
        return done?.endedAt
    }

    /** Adds what ended the sleep that was over at [endedAt]. */
    @Synchronized fun wokenBy(endedAt: Long, by: WokenBy) =
        writeHistory(readHistory().map { if (it.endedAt == endedAt) it.copy(wokenBy = by) else it })

    private fun save(done: SleepSession) =
        writeHistory(BatteryMath.keep(listOf(done) + readHistory(), source.wall()))

    /** Manage sleep stopped: a session it can't finish is dropped rather than closed days later. */
    @Synchronized fun abandon() {
        falseWakeThisScreenOn = false
        writeOpen(null)
    }

    @Synchronized fun history(): List<SleepSession> = BatteryMath.keep(readHistory(), source.wall())

    @Synchronized fun open(): OpenSession? = readOpen()

    fun view(): BatteryView = BatteryMath.view(history(), source.read())

    /** "Clear battery history": the finished sessions only. */
    @Synchronized fun clear() = writeHistory(emptyList())

    /** Full reset: drops both any open session and finished history. */
    @Synchronized fun reset() {
        falseWakeThisScreenOn = false
        writeOpen(null)
        writeHistory(emptyList())
    }
}
