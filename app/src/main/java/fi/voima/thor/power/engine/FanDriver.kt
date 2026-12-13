package fi.voima.thor.power.engine

import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.FanPlans

/** Section 8: sets vendor modes, drives Custom through the helper, and hands the fan to the vendor at screen off. */
internal class FanDriver(
    private val port: PowerPort,
    private val ledger: LedgerBook,
    private val problems: Problems,
    private val loop: PowerLoop,
    private val wakeLock: WakeLock,
    private val screenOn: () -> Boolean,
) {
    private sealed interface Applied {
        data object None : Applied
        data class Vendor(val mode: FanMode) : Applied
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
    private val hold = FanHold()

    fun forget() {
        applied = Applied.None
        failures = 0
        gaveUpOn = null
        period = null
        duty = null
        speed = null
        problems.set(SOURCE, null)
    }

    /** Changes are held while the screen is off: any `fan_mode` write turns the fan on. */
    fun sync(want: FanWant, readings: Readings, fromTick: Boolean) {
        if (!screenOn()) return
        when (want) {
            FanWant.Unmanaged -> if (ledger.value.fanDriven) giveBack(fromTick)
            is FanWant.Vendor -> if (applied != Applied.Vendor(want.mode)) vendor(want, fromTick)
            is FanWant.Custom -> {
                if (applied != Applied.Custom && !enterCustom(want, fromTick)) return
                if (fromTick) drive(want, readings)
            }
        }
    }

    fun screenOff() {
        if (applied != Applied.Custom) return
        port.fan(null)
        duty = null
        port.apply(FanPlans.vendorMode(FanMode.SMART))
        applied = Applied.ScreenOff
        wakeLock.acquire(WAKE_LOCK_MS)
        loop.schedule(SWITCH_OFF_DELAY_MS) {
            try {
                if (!screenOn() && port.read(listOf(FanNodes.STATE)).getOrNull()?.firstOrNull() == "1") port.apply(FanPlans.switchOff())
            } finally {
                wakeLock.release()
            }
        }
    }

    private fun record() {
        if (ledger.value.fanDriven) return
        val before = port.shell("settings get system ${FanPlans.KEY_MODE}").getOrNull()?.trim()?.toIntOrNull()
        ledger.edit { it.fan(before) }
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

    private fun vendor(want: FanWant.Vendor, fromTick: Boolean) {
        if (!allowed(want, fromTick)) return
        record()
        stopDriving()
        val result = port.apply(FanPlans.vendorMode(want.mode)).getOrNull() ?: return
        if (outcome(want, result.lastOrNull()?.ok == true)) applied = Applied.Vendor(want.mode)
    }

    private fun enterCustom(want: FanWant.Custom, fromTick: Boolean): Boolean {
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
        hold.reset()
        return true
    }

    /** Without a temperature the speed stays where it was, and Android's thermal status still sets the floors. */
    private fun drive(want: FanWant.Custom, r: Readings) {
        val temp = r.hotterC
        val base = when {
            temp == null -> speed ?: FanSpeed.MIN
            want.holdC != null -> hold.step(temp, want.holdC)
            else -> FanSpeed.curve(want.curve, temp.toDouble(), want.shift)
        }
        speed = base
        val next = FanNodes.duty(FanSpeed.floors(base, temp, r.thermalStatus), period ?: FanNodes.PERIOD_DEFAULT)
        if (next != duty && port.fan(next).isSuccess) duty = next
    }

    private fun giveBack(fromTick: Boolean) {
        if (!allowed(FanWant.Unmanaged, fromTick)) return
        stopDriving()
        val before = ledger.value.fanBefore?.let { FanMode.of(it) }?.takeIf { it != FanMode.CUSTOM } ?: FanMode.SMART
        val result = port.apply(FanPlans.vendorMode(before)).getOrNull() ?: return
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
        const val SWITCH_OFF_DELAY_MS = 1_500L
        const val WAKE_LOCK_MS = 4_000L
    }
}
