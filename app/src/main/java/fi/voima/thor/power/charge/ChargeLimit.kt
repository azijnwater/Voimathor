package fi.voima.thor.power.charge

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import android.provider.Settings
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.sleep.VoimaSleep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The charge limit: Off, or the battery level where the Thor switches to Direct Power Supply. */
enum class ChargeCap(val percent: Int?) {
    OFF(null), P70(70), P80(80), P85(85), P90(90);

    val label: String get() = percent?.let { "$it%" } ?: str(R.string.off)

    companion object {
        /** Charging resumes this many points below the limit. */
        const val RESUME_BELOW = 5
        fun of(percent: Int?): ChargeCap = entries.firstOrNull { it.percent == percent } ?: OFF
    }
}

/** What the limiter remembers: [engaged] means it turned Direct Power Supply on and owes the release. */
data class LimitState(val engaged: Boolean = false, val armed: Boolean = true)

data class BatteryNow(val plugged: Boolean, val level: Int, val directPower: Boolean)

enum class LimitAction { NONE, ENGAGE, RELEASE }

/**
 * The limit as a pure step. Direct Power Supply goes on when a plugged-in battery reaches the limit, and off again
 * 5 points below it, on unplug, or when the limit is turned off. The limiter only releases what it engaged; when
 * something else turns it off meanwhile (the panel tile, Sleep's lid charging) it does not take it back until the
 * level falls below the resume point or the charger is unplugged.
 */
object LimitRule {
    fun step(limit: Int?, s: LimitState, b: BatteryNow): Pair<LimitState, LimitAction> {
        val release = if (s.engaged && b.directPower) LimitAction.RELEASE else LimitAction.NONE
        if (limit == null || !b.plugged) return LimitState() to release
        return when {
            b.level <= limit - ChargeCap.RESUME_BELOW -> LimitState() to release
            s.armed && b.level >= limit && !b.directPower -> LimitState(engaged = true, armed = false) to LimitAction.ENGAGE
            else -> s to LimitAction.NONE
        }
    }

    /** The limit went up to [limit]: below it the battery charges on at once, as if the old limit had never been there. */
    fun raised(limit: Int, s: LimitState, b: BatteryNow): Pair<LimitState, LimitAction> =
        step(limit.takeIf { b.level >= it }, s, b)
}

/**
 * Runs [LimitRule] on battery broadcasts while a limit is set; with the limit off it holds no receiver and does
 * nothing. Writes go through the panel's controls, so the Direct Power Supply tile follows. The limit replaces
 * the Thor's own 80% charge limit: setting one turns that off.
 */
class ChargeLimiter internal constructor(
    private val app: Context,
    private val enqueueWrite: (() -> Unit) -> Unit = { PanelRuntime.get(app).prefs.writeAsync(it) },
    private val writeSeparation: (Boolean) -> Unit = { PanelRuntime.get(app).controls.setChargingSeparation(it) },
    private val showCap: (Int?) -> Unit = { PanelRuntime.get(app).controls.showChargeCap(it) },
    private val clearVendor80: () -> Unit = {
        val controls = PanelRuntime.get(app).controls
        if (controls.state.value.chargeLimit80) PanelRuntime.get(app).prefs.writeAsync { controls.setChargeLimit80(false) }
    },
    private val readDirectPower: () -> Boolean = {
        runCatching { Settings.System.getInt(app.contentResolver, KEY_SEPARATION, 0) == 1 }.getOrDefault(false)
    },
    private val isSeparationOn: () -> Boolean = {
        readDirectPower() || runCatching { PanelRuntime.get(app).controls.state.value.chargingSeparation }.getOrDefault(false)
    },
    private val readBatterySticky: () -> Intent? = {
        app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    },
    /** Whether the closed lid holds Direct Power Supply off now, so its opening turns it back on. */
    private val lidHoldsOff: () -> Boolean = { VoimaSleep.holdsDirectPowerOff(app) },
    /** False on a Thor Lite whose firmware doesn't show the charging switch: no limit is set or followed then. */
    val supported: Boolean = VendorFirmware.of(app).hasChargingSwitch(),
) {
    private val prefs: SharedPreferences = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val _cap = MutableStateFlow(ChargeCap.of(prefs.getInt(KEY_CAP, 0).takeIf { it > 0 }))
    val cap: StateFlow<ChargeCap> = _cap.asStateFlow()

    /** The limit the panel tile turns back on. */
    val lastCap: ChargeCap get() = ChargeCap.of(prefs.getInt(KEY_LAST, 80)).takeIf { it != ChargeCap.OFF } ?: ChargeCap.P80

    @Volatile private var state = LimitState(prefs.getBoolean(KEY_ENGAGED, false), prefs.getBoolean(KEY_ARMED, true))
    private var registered = false
    /**
     * The closed lid will turn back on what the limit turned on, and the limit has to turn it off then. Stored, because
     * the Thor can turn off or restart before the lid opens. It goes once the lid gave it back and it is off.
     */
    @Volatile private var pendingReleaseAfterLid = prefs.getBoolean(KEY_RELEASE_AFTER_LID, false)
    /**
     * The lid already held it off when the limit turned it on, so what the lid gives back is the player's. Taken as so
     * after a restart, until a reading finds that the lid holds nothing.
     */
    private var lidHeldFirst = state.engaged
    private val writeGen = java.util.concurrent.atomic.AtomicLong(0L)
    private val runtime get() = PanelRuntime.get(app)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onBattery(intent)
    }

    @Synchronized fun start() {
        if (!supported) return
        showOnTile()
        // The process ended after the lid gave it back. With a limit on, the battery reading in follow() sees to it.
        if (_cap.value == ChargeCap.OFF && pendingReleaseAfterLid && !lidHoldsOff()) releaseAfterLid()
        follow()
    }

    @Synchronized fun setCap(next: ChargeCap) {
        val before = _cap.value
        if (next == before || !supported) return
        _cap.value = next
        // What the limit turned on comes back with the lid, also when the limit is gone by then. Once it is back and
        // still on, its release failed or is on its way.
        if (next == ChargeCap.OFF) {
            pendingReleaseAfterLid =
                if (lidHoldsOff()) pendingReleaseAfterLid || state.engaged else pendingReleaseAfterLid && readDirectPower()
        }
        prefs.edit().putInt(KEY_CAP, next.percent ?: 0).apply { if (next != ChargeCap.OFF) putInt(KEY_LAST, next.percent!!) }
            .putBoolean(KEY_RELEASE_AFTER_LID, pendingReleaseAfterLid).apply()
        if (next != ChargeCap.OFF) clearVendor80()
        showOnTile()
        follow(raised = before.percent != null && next.percent != null && next.percent > before.percent)
        // No battery reading tries it again with the limit off.
        if (next == ChargeCap.OFF && pendingReleaseAfterLid && !lidHoldsOff()) releaseAfterLid()
    }

    /**
     * The player pressed the Direct Power Supply tile: once the lid has given it back, what it is now is theirs and no
     * later start may turn it off. Runs on the writer, so it takes no lock, as in [releaseAfterLid].
     */
    fun onSetByHand() {
        if (!pendingReleaseAfterLid || lidHoldsOff()) return
        pendingReleaseAfterLid = false
        prefs.edit().remove(KEY_RELEASE_AFTER_LID).apply()
    }

    /** The panel tile's tap: any limit on (this one or the Thor's own 80%) goes off, else the last limit comes back. */
    fun toggleFromTile() {
        val controls = runtime.controls
        if (_cap.value != ChargeCap.OFF || controls.state.value.chargeLimit80) {
            setCap(ChargeCap.OFF)
            if (controls.state.value.chargeLimit80) runtime.prefs.writeAsync { controls.setChargeLimit80(false) }
        } else {
            setCap(lastCap)
        }
    }

    /**
     * Releases any Direct Power Supply override owned by the charge limiter and waits for the
     * restoration write (including the saved charging power limit) to finish before panel prefs
     * are wiped during app reset.
     */
    @Synchronized fun releaseForReset() {
        val wasCap = _cap.value
        val wasEngaged = state.engaged || pendingReleaseAfterLid
        // Sleep is reset after this and gives back what the lid still holds.
        pendingReleaseAfterLid = wasEngaged && lidHoldsOff()
        writeGen.incrementAndGet()
        _cap.value = ChargeCap.OFF
        if (registered) {
            registered = false
            runCatching { app.unregisterReceiver(receiver) }
        }
        state = LimitState()
        prefs.edit().clear().commit()
        if (wasCap != ChargeCap.OFF || wasEngaged) {
            showOnTile()
        }
        if (wasEngaged) {
            val controls = runtime.controls
            val done = java.util.concurrent.CountDownLatch(1)
            runtime.prefs.writeAsync {
                try {
                    controls.setChargingSeparation(false)
                } finally {
                    done.countDown()
                }
            }
            runCatching { done.await(3, java.util.concurrent.TimeUnit.SECONDS) }
        }
    }

    /**
     * Called by Sleep's LidGuard after it restores Direct Power Supply so ChargeLimiter can release
     * it if the charger was unplugged or the cap dropped while the lid held Direct Power off.
     */
    @Synchronized fun onLidSeparationRestored() {
        if (pendingReleaseAfterLid && !state.engaged) {
            releaseAfterLid()
            return
        }
        if (_cap.value != ChargeCap.OFF) {
            readBatterySticky()?.let { onBattery(it) }
        }
    }

    /**
     * The note stays until the setting reads off, so a failed write or a process that ends first is made up for, and
     * while the lid still holds it: a give-back that failed is tried again later. Takes no lock in the write, because
     * [releaseForReset] waits for the writer.
     */
    private fun releaseAfterLid() = enqueueWrite {
        writeSeparation(false)
        if (!readDirectPower() && !lidHoldsOff()) {
            pendingReleaseAfterLid = false
            prefs.edit().remove(KEY_RELEASE_AFTER_LID).apply()
        }
    }

    private fun showOnTile() = showCap(_cap.value.percent)

    private fun follow(raised: Boolean = false) {
        val want = _cap.value != ChargeCap.OFF
        if (want && !registered) {
            registered = true
            (app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: readBatterySticky())?.let { onBattery(it) }
        } else if (want && registered) {
            readBatterySticky()?.let { onBattery(it, raised) }
        } else if (!want) {
            if (registered) {
                registered = false
                runCatching { app.unregisterReceiver(receiver) }
            }
            // One last step with the limit off releases what was engaged, serialized behind any queued engage.
            if (state.engaged) {
                state = LimitState()
                prefs.edit().putBoolean(KEY_ENGAGED, false).putBoolean(KEY_ARMED, true).apply()
                enqueueWrite {
                    if (isSeparationOn()) {
                        writeSeparation(false)
                    }
                }
            }
        }
    }

    @Synchronized internal fun onBattery(intent: Intent, raised: Boolean = false) {
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        if (level < 0) return
        val now = BatteryNow(
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            level = level * 100 / scale,
            directPower = readDirectPower(),
        )
        val wasEngaged = state.engaged
        val limit = _cap.value.percent
        val (next, action) = if (raised && limit != null) LimitRule.raised(limit, state, now) else LimitRule.step(limit, state, now)
        val noted = pendingReleaseAfterLid
        if (lidHeldFirst) lidHeldFirst = lidHoldsOff()
        // The lid turns it back on when it opens, and the limiter no longer owns it then. Off for any other reason,
        // the player turned it off, and what they turn on later is theirs. Still on, the lid is about to turn it off:
        // it stores what it gives back before it writes.
        val givesUp = wasEngaged && !next.engaged && (!now.directPower || !lidHeldFirst)
        val lidOwes = (noted || givesUp) && lidHoldsOff()
        // The lid gave it back, and nothing has turned it off since.
        val releaseNow = noted && !lidOwes && !wasEngaged && !next.engaged
        val note = lidOwes || releaseNow
        if (next != state || note != noted) {
            state = next
            pendingReleaseAfterLid = note
            // In one edit: a process that ends here leaves either the limit or the note as the owner of the release.
            prefs.edit().putBoolean(KEY_ENGAGED, next.engaged).putBoolean(KEY_ARMED, next.armed)
                .putBoolean(KEY_RELEASE_AFTER_LID, note).apply()
        }
        if (releaseNow) releaseAfterLid()
        when (action) {
            LimitAction.ENGAGE -> {
                lidHeldFirst = !noted && lidHoldsOff()
                val gen = writeGen.incrementAndGet()
                enqueueWrite {
                    if (writeGen.get() == gen && state.engaged && _cap.value != ChargeCap.OFF) {
                        writeSeparation(true)
                    }
                }
            }
            LimitAction.RELEASE -> {
                val gen = writeGen.incrementAndGet()
                enqueueWrite {
                    // A reset can advance the generation after the limiter has already given up ownership.
                    if (writeGen.get() == gen || !state.engaged) {
                        writeSeparation(false)
                    }
                }
            }
            LimitAction.NONE -> Unit
        }
    }

    companion object {
        const val FILE = "voima_charge"
        private const val KEY_CAP = "cap"
        private const val KEY_LAST = "last"
        private const val KEY_ENGAGED = "engaged"
        private const val KEY_ARMED = "armed"
        internal const val KEY_RELEASE_AFTER_LID = "release_after_lid"
        private const val KEY_SEPARATION = "is_charging_separation"

        @Volatile private var instance: ChargeLimiter? = null
        @Volatile private var instanceApp: Context? = null

        fun get(context: Context): ChargeLimiter {
            val app = context.applicationContext
            instance?.takeIf { instanceApp === app }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { instanceApp === app } ?: ChargeLimiter(app).also {
                    instance = it
                    instanceApp = app
                }
            }
        }
    }
}
