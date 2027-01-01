package fi.voima.thor.sleep

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure state machine for lid-closed protection ("Stay asleep with the lid closed") and
 * lid-closed charging ("Charge with the lid closed").
 *
 * Coordinates Direct Power Supply (`is_charging_separation`) with `ChargeLimiter`:
 * `Item.CHARGING_SEPARATION` is durably recorded in [record] *before* turning the switch off,
 * and [onSeparationRestored] is called *after* turning it back on and clearing the record.
 */
class LidGuard(
    private val settings: () -> SleepSettings,
    private val record: CycleRecord,
    private val separation: Switch,
    private val sleepKey: SleepKey,
    private val clock: Clock,
    private val log: SleepLog,
    private val onFalseWake: () -> Unit,
    private val onSeparationRestored: () -> Unit = {},
    private val onRealLidOpen: () -> Unit = {},
    /** The charge limit turned Direct Power Supply on: pausing it would charge the battery past the limit. */
    private val limitHoldsSeparation: () -> Boolean = { false },
    private val onUsedDocked: () -> Unit = {},
) {
    private val lock = Any()
    private var closed = false
    private var docked = false
    private var awake = true
    private var lastSleepKeyAtMs = Long.MIN_VALUE
    private var lastLidOpenAtMs = Long.MIN_VALUE

    val isClosed: Boolean get() = synchronized(lock) { closed }
    val isDocked: Boolean get() = synchronized(lock) { docked }

    fun recentlyOpenedLid(withinMs: Long = 5_000L): Boolean = synchronized(lock) {
        lastLidOpenAtMs != Long.MIN_VALUE && (clock.elapsedMs() - lastLidOpenAtMs) in 0..withinMs
    }

    fun start(closed: Boolean, docked: Boolean, awake: Boolean) = synchronized(lock) {
        this.closed = closed
        this.docked = docked
        this.awake = awake
        if (closed) {
            holdSeparationIfNeeded()
        } else {
            restoreSeparationIfHeld()
        }
    }

    fun lidChanged(closed: Boolean) = synchronized(lock) {
        if (this.closed == closed) return
        this.closed = closed
        if (closed) {
            log.add(LogKind.LID, "Lid closed")
            holdSeparationIfNeeded()
            if (awake && !docked && settings().enabled && settings().lidStayAsleep) {
                sendSleepKey(countFalseWake = false)
            }
        } else {
            lastLidOpenAtMs = clock.elapsedMs()
            log.add(LogKind.LID, "Lid opened")
            restoreSeparationIfHeld()
            if (awake) {
                onRealLidOpen()
            }
        }
    }

    fun dockChanged(docked: Boolean) = synchronized(lock) {
        if (this.docked == docked) return
        this.docked = docked
        if (!docked && closed && awake && settings().enabled && settings().lidStayAsleep) {
            // Do not fight a sleep key we just sent.
            if (lastSleepKeyAtMs == Long.MIN_VALUE || clock.elapsedMs() - lastSleepKeyAtMs > SLEEP_KEY_COOLDOWN_MS) {
                sendSleepKey(countFalseWake = false)
            }
        }
    }

    /**
     * Called when the screen turns on. Returns true if this was a false wake with the lid closed
     * (and a sleep key was sent to put the Thor back to sleep), false for a real wake.
     */
    fun onScreenOn(): Boolean = synchronized(lock) {
        awake = true
        if (closed && !docked && settings().enabled && settings().lidStayAsleep) {
            sendSleepKey(countFalseWake = true)
            return true
        }
        false
    }

    /** A sleep key isn't sent right after another, so the screen can still be on with the lid closed. */
    fun checkStillOn() = synchronized(lock) {
        if (!awake || !closed || !settings().enabled || !settings().lidStayAsleep) return
        // A dock's charger can wake the Thor before the TV is found, which looked like a wake to undo.
        if (docked) onUsedDocked() else sendSleepKey(countFalseWake = false)
    }

    fun onScreenOff() = synchronized(lock) {
        awake = false
    }

    fun onSettingsChanged() = synchronized(lock) {
        val s = settings()
        if (!s.enabled || !s.lidCharge || !closed) {
            restoreSeparationIfHeld()
        } else if (closed) {
            holdSeparationIfNeeded()
        }
    }

    fun restoreSeparationIfHeld(): Boolean = synchronized(lock) {
        if (Item.CHARGING_SEPARATION !in record.changes) {
            if (record.separationHeld) record.setSeparationHeld(false)
            return false
        }
        val ok = separation.set(true)
        if (ok) {
            record.remove(Item.CHARGING_SEPARATION)
            record.setSeparationHeld(false)
            log.add(LogKind.LID, "Direct Power Supply back on")
            onSeparationRestored()
        }
        ok
    }

    private fun holdSeparationIfNeeded() {
        val s = settings()
        if (!s.enabled || !s.lidCharge) return
        if (Item.CHARGING_SEPARATION in record.changes) return
        if (separation.read() != true || limitHoldsSeparation()) return
        // Commit durably BEFORE mutating so ChargeLimiter sees lidHoldsOff() == true during the write.
        if (!record.put(Item.CHARGING_SEPARATION, Change(Change.ON, Change.OFF))) return
        record.setSeparationHeld(true)
        val ok = separation.set(false)
        if (ok) {
            log.add(LogKind.LID, "Direct Power Supply paused for closed lid")
        } else {
            record.remove(Item.CHARGING_SEPARATION)
            record.setSeparationHeld(false)
        }
    }

    private fun sendSleepKey(countFalseWake: Boolean) {
        val now = clock.elapsedMs()
        if (lastSleepKeyAtMs != Long.MIN_VALUE && now - lastSleepKeyAtMs < SLEEP_KEY_COOLDOWN_MS) return
        lastSleepKeyAtMs = now
        val ok = sleepKey.press()
        if (ok) {
            val stamp = TIME_FMT.get()!!.format(Date(clock.wallMs()))
            log.add(LogKind.LID, "Sleep key at $stamp")
            if (countFalseWake) onFalseWake()
        } else {
            log.add(LogKind.LID, "Sleep key failed")
        }
    }

    companion object {
        private const val SLEEP_KEY_COOLDOWN_MS = 1_500L
        private val TIME_FMT = ThreadLocal.withInitial {
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        }
    }
}
