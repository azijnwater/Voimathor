package fi.voima.thor.power.engine

import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.FanPlans

/**
 * Sets Thor stock, drives every Voima mode through the helper, and stops the fan at screen off, where [guard] then runs it
 * whenever the Thor gets hot.
 */
internal class FanDriver(
    private val port: PowerPort,
    private val ledger: LedgerBook,
    private val problems: Problems,
    private val loop: PowerLoop,
    private val wakeLock: WakeLock,
    private val screenOn: () -> Boolean,
    /** The raw vendor `fan_mode` from a ContentResolver read (no process, no helper call); null when unknown. */
    private val vendorFanMode: () -> Int? = { null },
    private val now: () -> Long = { 0L },
    private val log: (String) -> Unit = {},
) {
    private sealed interface Applied {
        data object None : Applied
        data object Stock : Applied
        data object Custom : Applied

        /** Custom was handed to the vendor because the screen went off. */
        data object ScreenOff : Applied
    }

    private var applied: Applied = Applied.None
    private var failures = 0
    private var gaveUpOn: FanWant? = null
    private var period: Int? = null
    private var duty: Int? = null

    /** The speed the curve or the hold last asked for, before the floors; it stands while no temperature reads. */
    private var speed: Int? = null
    private val filter = ThermalFilter()
    private val hold = FanHold()
    private val autoTier = AutoTierChoice()
    private val zeroRpm = ZeroRpmGate()
    private val guardHold = GuardHold()

    /** The tier Auto runs now; null while Auto isn't driving the fan. */
    val autoNow: AutoTier? get() = autoTier.current.takeIf { applied == Applied.Custom && lastWant is FanWant.Auto }
    private var lastWant: FanWant? = null
    private var cancelSpinDown: (() -> Unit)? = null
    private var spinDownWakeHeld = false
    private val screenOffGuard = ScreenOffGuard(now)
    /** A guard runs the fan with the screen off. */
    private var guarding = false

    /** When drive() last sent the duty; it resends every [REWRITE_MS] so a vendor write to the node can't stick. */
    private var dutySentAt: Long? = null
    private var vendorCheckedAt: Long? = null
    private val drift = DriftGuard()

    fun forget() {
        cancelScreenOffRamp()
        endGuard()
        applied = Applied.None
        failures = 0
        gaveUpOn = null
        period = null
        duty = null
        speed = null
        dutySentAt = null
        vendorCheckedAt = null
        resetControl()
        drift.reset()
        problems.set(SOURCE, null)
        problems.set(DRIFT_SOURCE, null)
    }

    private fun resetControl() {
        filter.reset()
        hold.reset()
        autoTier.reset()
        zeroRpm.reset()
        guardHold.reset()
    }

    /** Changes are held while the screen is off: any `fan_mode` write turns the fan on. */
    fun sync(want: FanWant, readings: Readings, fromTick: Boolean) {
        if (!screenOn()) return
        cancelScreenOffRamp()
        if (guarding) {
            endGuard()
            port.fan(null)
        }
        lastWant = want
        if (want !is FanWant.Auto) autoTier.reset()
        if (want !is FanWant.Driven && drift.reset()) problems.set(DRIFT_SOURCE, null)
        when (want) {
            FanWant.Unmanaged -> if (ledger.value.fanDriven) giveBack(fromTick)
            FanWant.Stock -> if (applied != Applied.Stock) stock(fromTick)
            is FanWant.Driven -> {
                if (applied != Applied.Custom && !enterCustom(want, fromTick)) return
                if (!fromTick) return
                if (due(vendorCheckedAt, VENDOR_CHECK_MS) || drift.retryDue(now())) checkVendor()
                drive(want, readings)
            }
        }
    }

    /** The screen went off: stops the fan, unless a guard needs it at [r]. True while one does. */
    fun screenOff(want: FanWant?, r: Readings): Boolean {
        screenOffGuard.begin(spinning = applied == Applied.Custom && (duty ?: 0) > 0)
        val percent = screenOffGuard.percent(want, r, justOff = true)
        if (percent > 0) return runGuard(percent, r).also { watchClosely(WATCH_LOOKS) }
        spinDown()
        return false
    }

    /**
     * A check while the screen is off. AYN's `fan_mode` stays as it is, because any write to it starts the fan. AYN runs its own
     * fan on the charger, and only then: a fan that turns without a reason is switched off otherwise. True while a guard runs it.
     */
    fun guard(want: FanWant?, r: Readings): Boolean {
        val percent = screenOffGuard.percent(want, r)
        if (percent > 0) return runGuard(percent, r)
        if (cancelSpinDown != null) {
            // The charger went in: AYN has just started its fan.
            if (aynRuns(r)) cancelScreenOffRamp()
            return false
        }
        val wasGuarding = guarding
        endGuard()
        if (wasGuarding) port.fan(null)
        if (!aynRuns(r) && port.read(listOf(FanNodes.STATE)).getOrNull()?.firstOrNull()?.trim() == "1") {
            applied = Applied.Custom
            spinDown()
        }
        return false
    }

    /** Whether [guard] would run the fan now. */
    fun needed(want: FanWant?, r: Readings): Boolean = screenOffGuard.percent(want, r) > 0

    private fun aynRuns(r: Readings) = r.plugged && vendorFanMode().let { it != null && it != FanPlans.VENDOR_CUSTOM }

    private fun runGuard(percent: Int, r: Readings): Boolean {
        val p = period ?: port.read(listOf(FanNodes.PERIOD)).getOrNull()?.firstOrNull()?.trim()?.toIntOrNull()?.takeIf { it > 0 }
            ?: FanNodes.PERIOD_DEFAULT
        period = p
        if (!guarding) {
            cancelScreenOffRamp()
            guarding = true
            // Taking over from AYN's own fan must not slow it down.
            aynDuty = if (aynRuns(r)) port.read(listOf(FanNodes.DUTY)).getOrNull()?.firstOrNull()?.trim()?.toIntOrNull() ?: 0 else 0
            ledger.guarded(vendorFanMode() ?: FanPlans.VENDOR_SMART)
            log("fan: on with the screen off, $percent % (battery ${r.batteryC}/${r.batteryZoneC}, board ${r.skinC}, chip ${r.hotterC}, plugged ${r.plugged})")
        }
        applied = Applied.ScreenOff
        val next = maxOf(FanNodes.duty(percent, p), if (aynRuns(r)) aynDuty else 0).coerceAtMost(p)
        duty = next
        port.fan(next).onFailure { log("fan: the guard could not set it: $it") }
        return true
    }

    private var aynDuty = 0
    private var cancelWatch: (() -> Unit)? = null

    /**
     * AYN switches the fan off about 0.6 s after the screen, and the helper looks at a steady fan only every 500 ms. Each time
     * it is told the speed it looks at once, so the fan is back before anyone hears it stop.
     */
    private fun watchClosely(looks: Int) {
        cancelWatch = loop.schedule(WATCH_MS) {
            cancelWatch = null
            val held = duty
            if (!guarding || held == null) return@schedule
            port.fan(held)
            if (looks > 1) watchClosely(looks - 1)
        }
    }

    private fun endGuard() {
        cancelWatch?.invoke()
        cancelWatch = null
        if (!guarding) return
        guarding = false
        aynDuty = 0
        ledger.guarded(null)
    }

    private fun spinDown() {
        if (applied != Applied.Custom) return
        cancelScreenOffRamp()
        val p = period ?: FanNodes.PERIOD_DEFAULT
        val currentDuty = (port.read(listOf(FanNodes.DUTY)).getOrNull()?.firstOrNull()?.trim()?.toIntOrNull()?.takeIf { it > 0 }
            ?: duty
            ?: FanNodes.duty(FanSpeed.MIN, p)).coerceIn(0, p)
        port.fan(null)
        duty = null
        applied = Applied.ScreenOff
        if (currentDuty == 0) {
            if (port.read(listOf(FanNodes.STATE)).getOrNull()?.firstOrNull() == "1") {
                port.apply(FanPlans.switchOff())
            }
            return
        }
        wakeLock.acquire(WAKE_LOCK_MS)
        spinDownWakeHeld = true
        if (port.apply(FanPlans.rampStep(currentDuty)).isFailure) {
            releaseSpinDownWakeLock()
            return
        }
        scheduleSpinDownStep(startDuty = currentDuty, stepIndex = 1)
    }

    private fun scheduleSpinDownStep(startDuty: Int, stepIndex: Int) {
        cancelSpinDown = loop.schedule(RAMP_STEP_MS) {
            cancelSpinDown = null
            if (screenOn() || applied != Applied.ScreenOff) {
                releaseSpinDownWakeLock()
                return@schedule
            }
            val nextDuty = (startDuty.toLong() * (RAMP_STEPS - stepIndex) / RAMP_STEPS).toInt()
            if (nextDuty > 0 && stepIndex < RAMP_STEPS) {
                if (port.apply(FanPlans.rampStep(nextDuty)).isFailure) {
                    releaseSpinDownWakeLock()
                    return@schedule
                }
                scheduleSpinDownStep(startDuty, stepIndex + 1)
            } else {
                try {
                    port.apply(FanPlans.switchOff())
                } finally {
                    releaseSpinDownWakeLock()
                }
            }
        }
    }

    internal fun cancelScreenOffRamp() {
        cancelSpinDown?.invoke()
        cancelSpinDown = null
        releaseSpinDownWakeLock()
    }

    private fun releaseSpinDownWakeLock() {
        if (spinDownWakeHeld) {
            spinDownWakeHeld = false
            wakeLock.release()
        }
    }

    private fun record() {
        if (ledger.value.fanDriven) return
        val before = vendorFanMode() ?: port.shell("settings get system ${FanPlans.KEY_MODE}").getOrNull()?.trim()?.toIntOrNull()
        ledger.edit { it.fan(before) }
    }

    /**
     * The first connection after power was gone: a mode other than the one power sets for [want] was picked since, or is
     * what the helper handed back, so it replaces the recorded one. Passthrough is always power's own. With the screen off
     * nobody picks a mode, and AYN sets Smart by itself when the charger goes in.
     */
    fun adoptPickedMode(want: FanWant?) {
        if (!ledger.value.fanDriven) return
        val mode = vendorFanMode()?.takeIf { it != FanPlans.VENDOR_CUSTOM } ?: return
        if (mode == FanPlans.VENDOR_SMART && (want == FanWant.Stock || !screenOn())) return
        ledger.edit { it.copy(fanBefore = mode) }
    }

    private fun allowed(want: FanWant, fromTick: Boolean): Boolean {
        if (gaveUpOn != null && gaveUpOn != want) {
            gaveUpOn = null
            failures = 0
            problems.set(SOURCE, null)
        }
        return gaveUpOn == null && (failures == 0 || fromTick)
    }

    private fun outcome(want: FanWant, ok: Boolean): Boolean {
        if (ok) {
            failures = 0
            problems.set(SOURCE, null)
        } else if (++failures >= 2) {
            gaveUpOn = want
            problems.set(SOURCE, PROBLEM)
        }
        return ok
    }

    private fun stock(fromTick: Boolean) {
        if (!allowed(FanWant.Stock, fromTick)) return
        record()
        stopDriving()
        val result = port.apply(FanPlans.vendorRaw(FanPlans.VENDOR_SMART)).getOrNull() ?: return
        if (outcome(FanWant.Stock, result.lastOrNull()?.ok == true)) applied = Applied.Stock
    }

    private fun enterCustom(want: FanWant.Driven, fromTick: Boolean): Boolean {
        if (!allowed(want, fromTick)) return false
        record()
        val p = period ?: port.read(listOf(FanNodes.PERIOD)).getOrNull()?.firstOrNull()?.toIntOrNull()?.takeIf { it > 0 }
            ?: FanNodes.PERIOD_DEFAULT
        period = p
        val current = port.read(listOf(FanNodes.DUTY)).getOrNull()?.firstOrNull()?.trim()?.toIntOrNull()
        val result = port.apply(FanPlans.enterCustom(FanPlans.entryDuty(current, p))).getOrNull() ?: return false
        if (!outcome(want, result.lastOrNull()?.ok == true)) return false
        applied = Applied.Custom
        duty = null
        speed = null
        vendorCheckedAt = now()
        resetControl()
        return true
    }

    /**
     * Called when the vendor `fan_mode` may have changed (its ContentObserver, and every [VENDOR_CHECK_MS] from the
     * tick as a fallback). While Voima drives the fan, anything but passthrough means something outside Voima (the
     * vendor's linked performance/fan quick settings, most likely) took the fan back: re-enter passthrough and resend
     * the duty, unless [DriftGuard] says to back off.
     */
    fun checkVendor() {
        if (applied != Applied.Custom || !screenOn()) return
        val want = lastWant as? FanWant.Driven ?: return
        val t = now()
        vendorCheckedAt = t
        val seen = vendorFanMode() ?: return
        if (seen == FanPlans.VENDOR_CUSTOM) {
            if (drift.held(t)) problems.set(DRIFT_SOURCE, null)
            return
        }
        when (val d = drift.drifted(t)) {
            DriftGuard.Verdict.Waiting -> return
            is DriftGuard.Verdict.BackOff -> {
                log("fan: fan_mode=$seen again (${d.retakes} retakes in ${DriftGuard.WINDOW_MS / 1000} s), backing off ${d.delayMs / 1000} s")
                problems.set(DRIFT_SOURCE, "$DRIFT_PROBLEM (fan_mode $seen)")
                return
            }
            DriftGuard.Verdict.Retake -> retake(want, seen, t)
        }
    }

    private fun retake(want: FanWant.Driven, seen: Int, t: Long) {
        log("fan: fan_mode drifted to $seen while driving ${if (want is FanWant.Auto) "Auto" else "a curve"}, retaking passthrough")
        val p = period ?: FanNodes.PERIOD_DEFAULT
        val entry = FanPlans.entryDuty(duty ?: port.read(listOf(FanNodes.DUTY)).getOrNull()?.firstOrNull()?.trim()?.toIntOrNull(), p)
        val ok = port.apply(FanPlans.enterCustom(entry)).getOrNull()?.lastOrNull()?.ok == true
        if (!ok) {
            log("fan: could not retake passthrough (fan_mode=${vendorFanMode()})")
            return
        }
        val held = duty
        if (held != null && port.fan(held).isSuccess) dutySentAt = t
        log("fan: passthrough retaken (fan_mode was $seen), duty ${held ?: entry}")
    }

    /**
     * Drives Voima fan profiles & Custom via multi-sensor fusion: asymmetric EMA + downward hysteresis on SoC, Auto's
     * tier pick, Zero-RPM hysteresis, then fused with Battery Guard, Skin Guard, and safety floors, held on by
     * [GuardHold] while a guard alone spins the fan.
     */
    private fun drive(want: FanWant.Driven, r: Readings) {
        val f = filter.update(r)
        val eff = f.effectiveSocC
        val socDuty = when {
            eff == null -> speed ?: FanSpeed.MIN
            want is FanWant.Custom && want.holdC != null -> hold.step(f.socEmaC ?: eff, want.holdC, speed)
            else -> {
                val (curve, shift) = when (want) {
                    is FanWant.Custom -> want.curve to want.shift
                    is FanWant.Auto ->
                        FanProfiles.curveFor(
                            autoTier.update(AutoSignals(want.gaming, r.drawW, r.gpuBusy, eff, r.docked, r.drawIsPart)),
                        ) to 0
                }
                zeroRpm.apply(curve, eff, FanSpeed.curve(curve, eff, shift))
            }
        }
        speed = socDuty
        fun fuse(socDuty: Int) = FanSpeed.fuse(
            socDuty = socDuty,
            batteryC = f.batteryEmaC,
            skinC = f.skinEmaC,
            rawSocC = r.hotterC,
            thermalStatus = r.thermalStatus,
            batteryGuard = want.batteryGuard,
            skinGuard = want.skinGuard,
        )
        val fused = fuse(socDuty)
        // Where a warmer chip can stop the curve's fan, what a guard started is held by the guards' readings alone.
        val stops = want is FanWant.Custom && want.holdC == null && FanSpeed.stopsWhileWarming(want.curve)
        val held = guardHold.apply(if (stops) fuse(0) else fused, want, r.hotterC, f.batteryEmaC, f.skinEmaC, r.thermalStatus)
        val percent = maxOf(fused.percent, held)
        val next = FanNodes.duty(percent, period ?: FanNodes.PERIOD_DEFAULT)
        val t = now()
        if ((next != duty || due(dutySentAt, REWRITE_MS)) && port.fan(next).isSuccess) {
            duty = next
            dutySentAt = t
        }
    }

    private fun due(since: Long?, everyMs: Long) = since == null || now() - since >= everyMs

    private fun giveBack(fromTick: Boolean) {
        if (!allowed(FanWant.Unmanaged, fromTick)) return
        stopDriving()
        val result = port.apply(FanPlans.handBack(ledger.value.handBackState().fanBefore)).getOrNull() ?: return
        if (!outcome(FanWant.Unmanaged, result.lastOrNull()?.ok == true)) return
        ledger.edit { it.fanRestored() }
        applied = Applied.None
    }

    private fun stopDriving() {
        if (applied == Applied.Custom) port.fan(null)
        duty = null
    }

    companion object {
        const val SOURCE = "fan"
        const val PROBLEM = "Could not set the fan mode"
        const val RAMP_STEP_MS = 50L
        const val RAMP_STEPS = 60
        const val RAMP_DURATION_MS = RAMP_STEP_MS * RAMP_STEPS
        const val WAKE_LOCK_MS = 5_000L

        /** [watchClosely] covers the first 2 s with the screen off. */
        const val WATCH_MS = 100L
        const val WATCH_LOOKS = 20

        const val DRIFT_SOURCE = "fan-drift"
        const val DRIFT_PROBLEM = "The Thor keeps taking the fan back"

        /** drive() resends an unchanged duty this often. */
        const val REWRITE_MS = 5_000L

        /** The tick's fallback read of `fan_mode`, in case the observer misses a change. */
        const val VENDOR_CHECK_MS = 5_000L
    }
}

/**
 * How often FanDriver takes the fan back from the vendor. A single takeover (a quick-settings tap) costs one retake. More
 * than [MAX_RETAKES] within [WINDOW_MS] means something keeps undoing passthrough (the vendor's fan service reapplies
 * every ~4 s, so a real fight trips this in ~12 s); then it waits [FIRST_BACKOFF_MS], doubling up to [MAX_BACKOFF_MS],
 * before the next retake. Passthrough holding for [STABLE_MS] after the last retake clears it all.
 */
internal class DriftGuard {
    sealed interface Verdict {
        data object Retake : Verdict
        data object Waiting : Verdict
        data class BackOff(val retakes: Int, val delayMs: Long) : Verdict
    }

    private val retakes = ArrayDeque<Long>()
    private var backoffMs = 0L
    private var retryAt = Long.MIN_VALUE

    /** True while backing off. */
    val backingOff: Boolean get() = backoffMs > 0

    fun retryDue(t: Long): Boolean = backingOff && t >= retryAt

    fun drifted(t: Long): Verdict {
        if (t < retryAt) return Verdict.Waiting
        while (retakes.isNotEmpty() && t - retakes.first() > WINDOW_MS) retakes.removeFirst()
        // A due retry (retryAt set and passed) always retakes once; otherwise too many recent retakes back off.
        if (retakes.size >= MAX_RETAKES && retryAt == Long.MIN_VALUE) {
            backoffMs = if (backoffMs == 0L) FIRST_BACKOFF_MS else minOf(backoffMs * 2, MAX_BACKOFF_MS)
            retryAt = t + backoffMs
            return Verdict.BackOff(retakes.size, backoffMs)
        }
        retryAt = Long.MIN_VALUE
        retakes.addLast(t)
        return Verdict.Retake
    }

    /** Passthrough reads back; true when it has held long enough to forgive earlier drift (and there was some). */
    fun held(t: Long): Boolean {
        val last = retakes.lastOrNull() ?: return false
        if (t - last < STABLE_MS) return false
        reset()
        return true
    }

    /** Forgets all drift; true when there was any. */
    fun reset(): Boolean {
        val had = retakes.isNotEmpty() || backoffMs > 0
        retakes.clear()
        backoffMs = 0L
        retryAt = Long.MIN_VALUE
        return had
    }

    companion object {
        const val MAX_RETAKES = 3
        const val WINDOW_MS = 60_000L
        const val FIRST_BACKOFF_MS = 10_000L
        const val MAX_BACKOFF_MS = 300_000L
        const val STABLE_MS = 120_000L
    }
}
