package fi.voima.thor.power.charge

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.root.WatchdogPolicy
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.sleep.VoimaSleep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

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

/**
 * What the limiter remembers: [engaged] means it turned Direct Power Supply on and owes the release. Neither [engaged] nor
 * [armed]: the player turned their own off at the limit.
 */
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
 * Runs [LimitRule] on battery broadcasts while a limit is set. Writes go through the panel's controls, so the Direct
 * Power Supply tile follows.
 *
 * The Thor sleeps on the charger too, and charges on without a reading reaching anyone. So while the battery charges
 * towards the limit the processor stays awake, on the charger's power, until Direct Power Supply is on.
 *
 * Direct Power Supply that is on when the screen goes off, also the player's own, stops working: about 1 s later AYN's
 * settings app writes 1 to `/sys/class/qcom-battery/usb_charge_now` and the battery charges, while `is_charging_separation`
 * still reads 1 (measured on firmware 492). Off and on again after that stops it, see [holdWithTheScreenOff].
 *
 * The Thor's own 80% limit, the box in Quick Settings, is on exactly while this limit is 80%, and a change there counts here.
 */
class ChargeLimiter internal constructor(
    private val app: Context,
    private val enqueueWrite: (() -> Unit) -> Unit = { PanelRuntime.get(app).prefs.writeAsync(it) },
    private val writeSeparation: (Boolean) -> Unit = { PanelRuntime.get(app).controls.setChargingSeparation(it) },
    private val showCap: (Int?) -> Unit = { PanelRuntime.get(app).controls.showChargeCap(it) },
    private val readVendor80: () -> Boolean = {
        runCatching { Settings.System.getInt(app.contentResolver, KEY_VENDOR_80, 0) == 1 }.getOrDefault(false)
    },
    private val writeVendor80: (Boolean) -> Unit = {
        if (VendorFirmware.of(app).has(KEY_VENDOR_80)) PanelRuntime.get(app).controls.setChargeLimit80(it)
    },
    private val readDirectPower: () -> Boolean = {
        runCatching { Settings.System.getInt(app.contentResolver, KEY_SEPARATION, 0) == 1 }.getOrDefault(false) ||
            PanelRuntime.get(app).prefs.chargingSeparationInterrupted
    },
    private val isSeparationOn: () -> Boolean = {
        readDirectPower() || runCatching { PanelRuntime.get(app).controls.state.value.chargingSeparation }.getOrDefault(false)
    },
    private val readBatterySticky: () -> Intent? = {
        app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    },
    /** Whether the closed lid holds Direct Power Supply off now, so its opening turns it back on. */
    private val lidHoldsOff: () -> Boolean = { VoimaSleep.holdsDirectPowerOff(app) },
    private val screenOn: () -> Boolean = { app.getSystemService(PowerManager::class.java).isInteractive },
    /** Keeps the processor awake for this many ms from now on, instead of what was asked for before. */
    private val stayAwake: (Long) -> Unit = chargeWakeLock(app, "voimathor:charge-limit"),
    /** The same for a look at whether Direct Power Supply holds. Its own lock, so that neither cuts the other short. */
    private val stayAwakeToLook: (Long) -> Unit = chargeWakeLock(app, "voimathor:direct-power"),
    private val later: (Long, () -> Unit) -> Unit = Handler(Looper.getMainLooper()).let { main -> { ms, step -> main.postDelayed(step, ms) } },
    /** Whether the battery really charges. The Thor reports what flows into it in µA. */
    private val batteryCharges: () -> Boolean = {
        app.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) > CHARGING_UA
    },
    private val interrupted: () -> Boolean = { PanelRuntime.get(app).prefs.chargingSeparationInterrupted },
    private val interrupt: () -> Unit = { PanelRuntime.get(app).controls.interruptChargingSeparation() },
    private val resume: (Boolean) -> Unit = { PanelRuntime.get(app).controls.resumeChargingSeparation(it) },
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
    /** The charging power level that Direct Power Supply's 9 V replaced, or 0. */
    private val replacedPowerLevel: () -> Int = {
        PanelRuntime.get(app).prefs.run { if (chargingSeparation9vOverrideActive) savedChargingPowerLimit else 0 }
    },
    /** Leaves word for the panel's helper, which reads it once Voimathor is uninstalled. */
    private val tellHelper: (String, String) -> Boolean = { prop, value -> PanelRuntime.get(app).bridge.setSystemProperty(prop, value) },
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
    private var keepsAwake = false
    /** The limit is reached, but Direct Power Supply hasn't read on yet: the write is queued or failed. */
    @Volatile private var turningOn = false
    /** Off at the next reading, Direct Power Supply was lost: the process has just started, or turning it on failed. */
    @Volatile private var offMeansLost = true
    /** The last reading found Direct Power Supply on with the screen off. */
    @Volatile private var wasOnAsleep = false
    /** Direct Power Supply was on, with a charger in, when it was last looked at. */
    @Volatile private var wasOn = false
    /** The tile or the app's switch turned it off at the limit, which counts with the screen off too. */
    @Volatile private var offByHand = false
    /** The limit is writing it itself, so a change now isn't the player's. */
    @Volatile private var switching = false
    private var watching = false
    /** The last [holdWithTheScreenOff]. An older one ends at its next step. */
    @Volatile private var holdRun = 0
    private var holding = false
    private val vendor80Writes = AtomicInteger()
    /** Writes on their way that turn off what the limit turned on. */
    private val releases = AtomicInteger()
    /** The box went off without ending the limit, so it has to be ticked again. */
    private var boxLost = false
    /** The player ticked the box, so it stays after an uninstall. An older version didn't store who did: then a ticked one is theirs. */
    @Volatile private var boxTheirs = prefs.getBoolean(KEY_BOX_THEIRS, readVendor80())
    /** When Voimathor last switched Direct Power Supply or ticked the lost box again. */
    @Volatile private var switchedAtMs: Long? = null
    /**
     * The limit has let go of what it turned on, but it isn't off yet: turning it off failed or is on its way, or the closed
     * lid will turn it back on. Stored, because the Thor can turn off or restart before that. It goes once the setting is
     * off and the lid doesn't hold it, see [endNoteIfOff].
     */
    @Volatile private var pendingReleaseAfterLid = prefs.getBoolean(KEY_RELEASE_AFTER_LID, false)
    /**
     * The lid already held it off when the limit turned it on, so what the lid gives back is the player's. Taken as so
     * after a restart, until a reading finds that the lid holds nothing.
     */
    private var lidHeldFirst = state.engaged
    private val writeGen = java.util.concurrent.atomic.AtomicLong(0L)
    /** What the helper knows, by property. Nothing at a start: the last process may have left something. */
    private val told = ConcurrentHashMap<String, String>()
    private var toldAgainAtMs: Long? = null
    private val runtime get() = PanelRuntime.get(app)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onBattery(intent)
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) =
            holdWithTheScreenOff(pluggedIn = intent.action == Intent.ACTION_POWER_CONNECTED)
    }

    private val vendor80Observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = onVendor80Changed()
    }

    private val separationObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = onSeparationChanged()
    }

    /**
     * Direct Power Supply is on because of the limit. The closed lid leaves that on, also while the limit is still turning
     * it off: paused then, it would come back with the lid and be nobody's.
     */
    val holdsDirectPower: Boolean get() = state.engaged || releases.get() > 0

    @Synchronized fun start() {
        if (!supported) return
        if (!watching) {
            watching = true
            app.contentResolver.registerContentObserver(Settings.System.getUriFor(KEY_VENDOR_80), false, vendor80Observer)
            app.contentResolver.registerContentObserver(Settings.System.getUriFor(KEY_SEPARATION), false, separationObserver)
            // Android sends these for the whole Thor. The bottom screen going off alone sends none.
            app.registerReceiver(
                screenReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_POWER_CONNECTED)
                },
            )
        }
        if (_cap.value == ChargeCap.OFF && readVendor80()) setCap(ChargeCap.P80) else showInVendor80()
        showOnTile()
        follow()
        holdWithTheScreenOff()
    }

    @Synchronized fun setCap(next: ChargeCap) {
        val before = _cap.value
        if (next == before || !supported) return
        _cap.value = next
        // While a write is on its way the box still shows the choice before this one.
        if (next == ChargeCap.P80) boxTheirs = readVendor80() && (vendor80Writes.get() == 0 || boxTheirs)
        // What the limit turned on comes back with the lid, also when the limit is gone by then.
        if (next == ChargeCap.OFF) pendingReleaseAfterLid = owesRelease && (lidHoldsOff() || readDirectPower() || turningOn)
        // Whoever chooses a limit wants it to hold, so what was turned off by hand before no longer counts.
        if (next != ChargeCap.OFF && !readDirectPower() && !lidHoldsOff()) {
            wasOn = false
            offByHand = false
            if (!state.armed && !(state.engaged && turningOn)) remember(LimitState())
        }
        prefs.edit().putInt(KEY_CAP, next.percent ?: 0).apply { if (next != ChargeCap.OFF) putInt(KEY_LAST, next.percent!!) }
            .putBoolean(KEY_RELEASE_AFTER_LID, pendingReleaseAfterLid).apply()
        showInVendor80()
        showOnTile()
        follow(raised = before.percent != null && next.percent != null && next.percent > before.percent)
        // No battery reading tries it again with the limit off.
        if (next == ChargeCap.OFF) releaseIfOwed()
    }

    private fun showInVendor80() {
        boxLost = false
        vendor80Writes.incrementAndGet()
        prefs.edit().putBoolean(KEY_BOX_THEIRS, boxTheirs).apply()
        enqueueWrite {
            val on = _cap.value == ChargeCap.P80
            if (readVendor80() != on) writeVendor80(on)
            vendor80Writes.decrementAndGet()
            tellBox()
        }
    }

    /**
     * The box in Quick Settings changed. Only the player ends the limit there: with the screen off, or right after Direct
     * Power Supply was switched, it may have gone off by itself, so the battery stays protected and a later reading ticks
     * the box again.
     */
    @Synchronized internal fun onVendor80Changed() {
        if (vendor80Writes.get() > 0) return
        val on = readVendor80()
        boxLost = false
        when {
            on == (_cap.value == ChargeCap.P80) -> Unit
            on -> setCap(ChargeCap.P80)
            screenOn() && !justSwitched() -> setCap(ChargeCap.OFF)
            else -> boxLost = true
        }
    }

    private fun justSwitched(withinMs: Long = VENDOR_REACTION_MS) = switchedAtMs?.let { clockMs() - it < withinMs } == true

    /** Once per time it went off. If it goes off again right away, that doesn't end the limit either. */
    private fun tickLostBox() {
        if (!boxLost || !screenOn() || justSwitched()) return
        switchedAtMs = clockMs()
        showInVendor80()
    }

    private fun switchSeparation(on: Boolean) {
        switchedAtMs = clockMs()
        switching = true
        try {
            writeSeparation(on)
            wasOn = readDirectPower()
        } finally {
            switching = false
        }
        if (!on) endNoteIfOff()
        tellOwed()
    }

    /** The limit has to turn it off some day. Not while the lid holds off the player's own, which is theirs again then. */
    private val owesRelease: Boolean get() = pendingReleaseAfterLid || state.engaged && !(lidHeldFirst && lidHoldsOff())

    private fun endNoteIfOff() {
        if (!readDirectPower() && !lidHoldsOff()) endNote()
    }

    private fun endNote() {
        if (!pendingReleaseAfterLid) return
        pendingReleaseAfterLid = false
        prefs.edit().remove(KEY_RELEASE_AFTER_LID).apply()
    }

    /** What to give back after an uninstall. */
    private fun owed(): String = if (owesRelease) (replacedPowerLevel().takeIf { it in 1..99 } ?: 0).toString() else ""

    private fun tellOwed() = tell(WatchdogPolicy.CHARGE_LIMIT_PROP, owed())

    private fun boxOwed(): String = if (!boxTheirs && readVendor80()) "1" else ""

    private fun tellBox() = tell(WatchdogPolicy.CHARGE_BOX_PROP, boxOwed())

    /** What didn't get through would undo the player's own after an uninstall, so it is told again, also with the limit off. */
    private fun tellAgain() {
        if (owed() == told[WatchdogPolicy.CHARGE_LIMIT_PROP] && boxOwed() == told[WatchdogPolicy.CHARGE_BOX_PROP]) return
        toldAgainAtMs = clockMs()
        enqueueWrite {
            tellOwed()
            tellBox()
        }
    }

    /** Runs on the writer. */
    private fun tell(prop: String, value: String) {
        if (told[prop] != value && runCatching { tellHelper(prop, value) }.getOrDefault(false)) told[prop] = value
    }

    @Synchronized internal fun onSeparationChanged() {
        // Turned off in Quick Settings, so what is turned on later is the player's.
        if (!switching) {
            endNoteIfOff()
            tellAgain()
        }
        readBatterySticky()?.let(::batteryNow)?.let(::noticeTurnedOff)
    }

    /**
     * Direct Power Supply that went off with the screen on was turned off by the player, in the app, on a tile or in Quick
     * Settings. At the limit it stays off until the battery is lower, it is on again or another limit is chosen.
     */
    private fun noticeTurnedOff(now: BatteryNow) {
        // On again, also if the lid has paused it since: the limit has to count then.
        if (!state.engaged && !state.armed && (now.directPower || lidHoldsOff())) remember(LimitState())
        if (switching) return
        val turnedOff = !now.directPower && (offByHand || wasOn && screenOn())
        offByHand = false
        wasOn = now.directPower && now.plugged
        if (!turnedOff || lidHoldsOff()) return
        // Asleep again before the next reading, it would look as if it went off by itself.
        wasOnAsleep = false
        if (state.armed && now.atTheLimit()) remember(LimitState(armed = false))
    }

    private fun BatteryNow.atTheLimit() = plugged && _cap.value.percent.let { it != null && level >= it }

    private fun remember(next: LimitState) {
        state = next
        prefs.edit().putBoolean(KEY_ENGAGED, next.engaged).putBoolean(KEY_ARMED, next.armed).apply()
    }

    /**
     * The player pressed the Direct Power Supply tile or its switch in the app: once the lid has given it back, what it is
     * now is theirs and no later start may turn it off. Runs on the writer, so it takes no lock, as in [releaseAfterLid].
     */
    fun onSetByHand() {
        // Asleep again before the next reading, it would look as if it went off by itself.
        wasOnAsleep = false
        // The level now, because by the next reading it may have reached a limit it was below.
        offByHand = !readDirectPower() && readBatterySticky()?.let(::batteryNow)?.atTheLimit() == true
        if (!lidHoldsOff()) endNote()
        tellOwed()
        tellBox()
    }

    /** The panel tile's tap: the limit goes off, or the last one comes back. */
    fun toggleFromTile() = setCap(if (_cap.value != ChargeCap.OFF) ChargeCap.OFF else lastCap)

    /**
     * Releases any Direct Power Supply override owned by the charge limiter and waits for the
     * restoration write (including the saved charging power limit) to finish before panel prefs
     * are wiped during app reset.
     */
    @Synchronized fun releaseForReset() {
        val wasCap = _cap.value
        val wasEngaged = state.engaged || pendingReleaseAfterLid
        // Sleep is reset after this and gives back what the lid still holds. Kept below as well, for a write that fails.
        pendingReleaseAfterLid = owesRelease
        writeGen.incrementAndGet()
        _cap.value = ChargeCap.OFF
        if (registered) {
            registered = false
            runCatching { app.unregisterReceiver(receiver) }
        }
        state = LimitState()
        followAwake(false)
        prefs.edit().clear().apply { if (pendingReleaseAfterLid) putBoolean(KEY_RELEASE_AFTER_LID, true) }.commit()
        if (wasCap != ChargeCap.OFF || wasEngaged) {
            showOnTile()
        }
        if (wasEngaged || wasCap == ChargeCap.P80) {
            val controls = runtime.controls
            val done = java.util.concurrent.CountDownLatch(1)
            runtime.prefs.writeAsync {
                try {
                    if (wasEngaged) controls.setChargingSeparation(false)
                    endNoteIfOff()
                    if (wasCap == ChargeCap.P80) writeVendor80(false)
                    tellBox()
                    tellOwed()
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
        // The player had it on before the limit was reached, so it is theirs again and nothing is owed.
        if (state.engaged && lidHeldFirst && !pendingReleaseAfterLid) {
            remember(LimitState())
        }
        if (_cap.value != ChargeCap.OFF) {
            readBatterySticky()?.let { onBattery(it) }
        }
    }

    /** Tries again what failed, unless a release is on its way already. */
    private fun releaseIfOwed() {
        if (pendingReleaseAfterLid && !state.engaged && !lidHoldsOff() && releases.get() == 0) releaseAfterLid()
    }

    /** Takes no lock in the write, because [releaseForReset] waits for the writer. */
    private fun releaseAfterLid() {
        releases.incrementAndGet()
        enqueueWrite {
            // By now it may be the player's, or the limit's again.
            if (pendingReleaseAfterLid && !state.engaged) switchSeparation(false)
            // Asleep no reading may come by itself, and the limit has to stay awake while the battery charges.
            if (_cap.value != ChargeCap.OFF && !screenOn() && !readDirectPower()) {
                awakeLater(OFF_MS) { readBatterySticky()?.let { onBattery(it) } }
            }
            releases.decrementAndGet()
        }
    }

    /**
     * After the screen went off, a charger went in, the limit was reached asleep, or a start: turns Direct Power Supply
     * that is on off and on once, and again while the battery still charges. With the screen on, or with nothing to
     * hold, it only ends what is under way. What the limit has let go is turned off instead, also with the limit off, when no
     * battery reading would try that again.
     */
    @Synchronized internal fun holdWithTheScreenOff(pluggedIn: Boolean = false) {
        val run = ++holdRun
        if (interrupted()) enqueueWrite { resumeSeparation() }
        releaseIfOwed()
        tellAgain()
        holding = shouldHold(pluggedIn)
        if (holding) awakeLater(LOOK_MS) { look(run) }
    }

    private fun shouldHold(pluggedIn: Boolean = false) = !screenOn() && readDirectPower() && mayBeOn() &&
        (pluggedIn || (readBatterySticky()?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)

    /** What the closed lid holds off or the limit has let go is to charge, unless the limit turned it on since. */
    private fun mayBeOn() = state.engaged || !lidHoldsOff() && !pendingReleaseAfterLid

    /**
     * The first time it switches whatever the current is: a weak charger or a hot battery can let none flow now and some
     * later. AYN may write late and the current takes a moment to change, so one look without charging isn't the last.
     */
    @Synchronized private fun look(run: Int, tries: Int = 0, heldBefore: Boolean = false) {
        if (run != holdRun) return
        holding = shouldHold()
        when {
            !holding -> Unit
            tries > 0 && !interrupted() && !batteryCharges() -> if (heldBefore) holding = false else awakeLater(LOOK_MS) { look(run, tries, heldBefore = true) }
            tries == MAX_TRIES -> {
                holding = false
                Log.w(TAG, "the battery still charges on Direct Power Supply after turning it off and on $MAX_TRIES times")
                // With a limit each reading turns on what is still off, so stay awake for them.
                if (interrupted() && _cap.value != ChargeCap.OFF) followAwake(true)
            }
            else -> {
                // Until it is on again: the writer can wait for root while Sleep turns things off.
                stayAwakeToLook(AWAKE_MS)
                enqueueWrite { offAndOn(run, tries) }
            }
        }
    }

    /** Runs on the writer, so it takes no lock, as in [releaseAfterLid]. What was turned off here comes back in any case. */
    private fun offAndOn(run: Int, tries: Int) {
        if (run == holdRun && shouldHold()) {
            switchedAtMs = clockMs()
            interrupt()
        }
        later(OFF_MS) {
            enqueueWrite {
                resumeSeparation()
                awakeLater(LOOK_MS) { look(run, tries + 1) }
            }
        }
    }

    private fun resumeSeparation() {
        if (!interrupted()) return
        switchedAtMs = clockMs()
        resume(mayBeOn())
    }

    private fun awakeLater(ms: Long, step: () -> Unit) {
        stayAwakeToLook(ms + SETTLE_MS)
        later(ms, step)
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
            followAwake(false)
            // One last step with the limit off releases what was engaged, serialized behind any queued engage.
            if (state.engaged) {
                releases.incrementAndGet()
                remember(LimitState())
                enqueueWrite {
                    if (isSeparationOn()) {
                        switchSeparation(false)
                    }
                    endNoteIfOff()
                    tellOwed()
                    releases.decrementAndGet()
                }
            }
        }
    }

    private fun batteryNow(intent: Intent): BatteryNow? {
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        if (level < 0) return null
        return BatteryNow(
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            level = level * 100 / scale,
            directPower = readDirectPower(),
        )
    }

    @Synchronized internal fun onBattery(intent: Intent, raised: Boolean = false) {
        // Before the setting is read, which is still off then although the write is about to land.
        val beingTurnedOn = state.engaged && turningOn && switching
        val now = batteryNow(intent) ?: return
        tickLostBox()
        noticeTurnedOff(now)
        val wasEngaged = state.engaged
        val limit = _cap.value.percent
        val asleep = !screenOn()
        // Asleep no player turns it off, and while Voimathor isn't running the charger may have been out, which ends a
        // press too. So the limit counts again.
        val lost = !state.armed && !now.directPower && !lidHoldsOff() && (offMeansLost || wasOnAsleep && asleep)
        offMeansLost = false
        wasOnAsleep = now.directPower && asleep
        val from = if (lost) LimitState() else state
        val (next, step) = if (raised && limit != null) LimitRule.raised(limit, from, now) else LimitRule.step(limit, from, now)
        val action = if (beingTurnedOn && !next.engaged) LimitAction.RELEASE else step
        val noted = pendingReleaseAfterLid
        if (lidHeldFirst) lidHeldFirst = lidHoldsOff()
        // The lid turns it back on when it opens, and the limiter no longer owns it then. Off for any other reason,
        // the player turned it off, and what they turn on later is theirs. Still on, the lid is about to turn it off:
        // it stores what it gives back before it writes.
        val givesUp = wasEngaged && !next.engaged && (!now.directPower && !beingTurnedOn || !lidHeldFirst)
        val lidOwes = (noted || givesUp) && lidHoldsOff()
        // The lid gave it back or turning it off failed, and nothing has turned it off since.
        val releaseNow = noted && !lidOwes && !wasEngaged && !next.engaged
        val note = lidOwes || releaseNow || action == LimitAction.RELEASE && !lidHoldsOff()
        if (action == LimitAction.RELEASE) releases.incrementAndGet()
        if (next != state || note != noted) {
            state = next
            pendingReleaseAfterLid = note
            // In one edit: a process that ends here leaves either the limit or the note as the owner of the release.
            prefs.edit().putBoolean(KEY_ENGAGED, next.engaged).putBoolean(KEY_ARMED, next.armed)
                .putBoolean(KEY_RELEASE_AFTER_LID, note).apply()
        }
        if (releaseNow && !(now.directPower && justSwitched(RETRY_MS))) releaseIfOwed()
        if (now.directPower) turningOn = false
        // Turning it on again failed, so the battery charges although it counts as on.
        val leftOff = !holding && interrupted()
        if (leftOff) enqueueWrite { resumeSeparation() }
        val charging = action != LimitAction.NONE || (next.armed || turningOn) && !now.directPower || leftOff
        val draining = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_DISCHARGING
        followAwake(limit != null && now.plugged && charging && !draining)
        when (action) {
            LimitAction.ENGAGE -> {
                if (!wasEngaged) lidHeldFirst = !noted && lidHoldsOff()
                turningOn = true
                val gen = writeGen.incrementAndGet()
                enqueueWrite {
                    if (writeGen.get() == gen && state.engaged && _cap.value != ChargeCap.OFF) {
                        switchSeparation(true)
                        if (readDirectPower()) turningOn = false else offMeansLost = true
                        // The screen may have gone off just before.
                        if (!screenOn()) awakeLater(0L) { holdWithTheScreenOff() }
                    }
                }
            }
            LimitAction.RELEASE -> {
                val gen = writeGen.incrementAndGet()
                enqueueWrite {
                    // A reset can advance the generation after the limiter has already given up ownership.
                    if (writeGen.get() == gen || !state.engaged) {
                        switchSeparation(false)
                    }
                    releases.decrementAndGet()
                }
            }
            // It went off elsewhere, another power level was picked, or the last word didn't get through.
            LimitAction.NONE -> if (toldAgainAtMs.let { it == null || clockMs() - it >= RETRY_MS }) tellAgain()
        }
    }

    /** Each reading while charging asks anew. At the end it stays awake long enough for the switch to take effect. */
    private fun followAwake(charging: Boolean) {
        if (charging) stayAwake(AWAKE_MS) else if (keepsAwake) stayAwake(SETTLE_MS)
        keepsAwake = charging
    }

    companion object {
        const val FILE = "voima_charge"
        private const val KEY_CAP = "cap"
        private const val KEY_LAST = "last"
        private const val KEY_ENGAGED = "engaged"
        private const val KEY_ARMED = "armed"
        private const val KEY_BOX_THEIRS = "box_theirs"
        internal const val KEY_RELEASE_AFTER_LID = "release_after_lid"
        private const val KEY_SEPARATION = "is_charging_separation"
        private const val KEY_VENDOR_80 = ThorSystemControls.KEY_PERCENT_80_CHARGE_LIMIT
        /** Longer than the time between two readings on the charger. If they stop, the Thor may sleep again. */
        internal const val AWAKE_MS = 10 * 60_000L
        internal const val SETTLE_MS = 10_000L
        /** At least this long between two tries of what fails, as readings can come every few seconds. */
        internal const val RETRY_MS = 60_000L
        private const val VENDOR_REACTION_MS = 5_000L
        private const val TAG = "VoimaCharge"
        /** AYN writes 1 s after the screen goes off, and the battery charges within 4 s. */
        internal const val LOOK_MS = 5_000L
        private const val OFF_MS = 1_000L
        internal const val MAX_TRIES = 3
        /** Far less than a charger gives, so what is left on Direct Power Supply doesn't count. */
        private const val CHARGING_UA = 100_000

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

/** It only keeps an awake Thor awake and never wakes one. In Doze it counts too, because the panel is a foreground service. */
private fun chargeWakeLock(app: Context, tag: String): (Long) -> Unit {
    val lock = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
    lock.setReferenceCounted(false)
    return { ms -> lock.acquire(ms) }
}
