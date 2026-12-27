package fi.voima.thor.sleep

import fi.voima.thor.core.Conflict
import fi.voima.thor.core.Thor
import android.content.Context
import fi.voima.thor.core.settings.VoimaSettings
import kotlinx.coroutines.flow.StateFlow

/**
 * Everything the app calls. The Sleep page, setup's Sleep step, Home, the panel's tiles, the Access card, `VoimaService`,
 * and the debug receiver use this object and nothing else in the package.
 *
 * Calls marked "blocks" wait on root, other apps or BasicSync (up to about 2 s): call them off the main thread.
 */
object VoimaSleep {
    @Volatile private var instance: SleepHost? = null
    @Volatile private var instanceApp: Context? = null

    /** Called once a cycle passes its conditions ("Lower clocks while asleep": `VoimaPower.onSleepStarted`). */
    @Volatile var onSleepStarted: ((Context) -> Unit)? = null

    /** Called on every real wake (`VoimaPower.onRealWake`). */
    @Volatile var onRealWake: ((Context) -> Unit)? = null

    /**
     * One host per application. The application never changes in the app process; under Robolectric each test gets a
     * new one, and a host built on the previous one would carry its settings over.
     */
    internal fun host(context: Context): SleepHost {
        val app = context.applicationContext
        instance?.takeIf { instanceApp === app }?.let { return it }
        return synchronized(this) {
            instance?.takeIf { instanceApp === app } ?: SleepHost(app).also { h ->
                instance?.shutdown()
                h.cycle.onSleepStarted = { onSleepStarted?.invoke(app) }
                h.cycle.onRealWake = { onRealWake?.invoke(app) }
                instance = h
                instanceApp = app
            }
        }
    }

    private fun control(context: Context) = host(context).control

    // ---- Start ----------------------------------------------------------------------------------------------------

    /**
     * Safe to call repeatedly. Does nothing off a Thor, and until setup is finished, no other sleep app is installed
     * and Manage sleep is on.
     */
    fun start(context: Context) {
        if (Thor.supported()) host(context).start()
    }

    /** Another sleep app is installed and enabled. */
    fun standaloneInstalled(context: Context): Boolean = Conflict.SLEEP.installed(context)

    /** Setup is finished and no other sleep app is installed. */
    fun ready(context: Context): Boolean =
        VoimaSettings.get(context).value.onboardingDone && !standaloneInstalled(context)

    // ---- Settings -------------------------------------------------------------------------------------------------

    internal fun applySetup(context: Context, pick: SleepSettings) = control(context).applySetup(pick)
    internal fun hasSavedSettings(context: Context) = host(context).store.hasSavedSettings
    fun settings(context: Context): StateFlow<SleepSettings> = host(context).store.state

    fun setEnabled(context: Context, on: Boolean) = control(context).setEnabled(on)
    fun setWifiOff(context: Context, on: Boolean) = control(context).setWifiOff(on)
    fun setBluetoothOff(context: Context, on: Boolean) = control(context).setBluetoothOff(on)
    fun setBatterySaverOn(context: Context, on: Boolean) = control(context).setBatterySaverOn(on)
    fun setLocationOff(context: Context, on: Boolean) = control(context).setLocationOff(on)
    fun setDeepDoze(context: Context, on: Boolean) = control(context).setDeepDoze(on)
    fun setPauseGame(context: Context, on: Boolean) = control(context).setPauseGame(on)
    /** Whether sleep may pause this app: not a launcher, Settings, Voimathor or part of Google Play services. */
    fun canPause(context: Context, packageName: String): Boolean = host(context).canPause(packageName)
    /** An app to pause while asleep, or no longer. */
    fun setPaused(context: Context, packageName: String, on: Boolean) = control(context).setPaused(packageName, on)

    fun setPowerOffAt(context: Context, percent: Int) = control(context).setPowerOffAt(percent)

    /** False when the delay needs the exact-alarm permission and it is missing; nothing is stored then. */
    fun setDelay(context: Context, ms: Long): Boolean = control(context).setDelay(ms)

    fun setBatteryCondition(context: Context, on: Boolean) = control(context).setBatteryCondition(on)
    fun setBatteryBelow(context: Context, percent: Int) = control(context).setBatteryBelow(percent)
    fun setNotChargingOnly(context: Context, on: Boolean) = control(context).setNotChargingOnly(on)
    fun setTimeCondition(context: Context, on: Boolean) = control(context).setTimeCondition(on)
    fun setFrom(context: Context, minute: Int) = control(context).setFrom(minute)
    fun setUntil(context: Context, minute: Int) = control(context).setUntil(minute)

    fun setLidProtection(context: Context, on: Boolean): LidChange = control(context).setLidProtection(on)
    fun setLidCharge(context: Context, on: Boolean) = control(context).setLidCharge(on)

    /** Blocks. Null, or why it can't be turned on. */
    fun setSyncthing(context: Context, on: Boolean): String? = control(context).setSyncthing(on)
    fun setSyncthingPackage(context: Context, packageName: String) = control(context).setSyncthingPackage(packageName)

    /** Blocks. Null, or why it can't be turned on. Turning it off also turns the sync option off. */
    fun setBasicSync(context: Context, on: Boolean): String? = control(context).setBasicSync(on)

    /** Blocks. Null, or why it can't be turned on. */
    fun setSyncAroundSleep(context: Context, on: Boolean): String? = control(context).setSyncAroundSleep(on)
    fun setTailscale(context: Context, on: Boolean): String? = control(context).setTailscale(on)
    fun setKeyMapper(context: Context, on: Boolean): String? = control(context).setKeyMapper(on)

    // ---- Status ---------------------------------------------------------------------------------------------------

    /** Blocks. The top-level Sleep page polls it every 3 s. */
    fun status(context: Context): SleepStatus = host(context).status()

    /** Live battery view with cached session history. The Battery sub-page polls it every 3 s. */
    fun batteryView(context: Context): BatteryView = host(context).batteryView()

    /** Activity log groups, newest first. The Activity sub-page polls it every 3 s. */
    fun activityLog(context: Context): List<LogGroup> = host(context).activityLog()

    /** Blocks. Live radio and switch states for diagnostics and debug commands. */
    fun switchStates(context: Context): SwitchStates = host(context).switchStates()

    /** The Sleep page became visible: BasicSync's state receiver is kept registered and its last state cleared. */
    fun pageShown(context: Context) = host(context).pageShown()
    fun pageHidden(context: Context) = host(context).pageHidden()

    // ---- The panel's Tailscale tile --------------------------------------------------------------------------------

    fun tailscaleInstalled(context: Context): Boolean = host(context).tailscaleInstalled()

    /** Blocks, on root only while a VPN is up. Null when it can't be read. */
    fun tailscaleConnected(context: Context): Boolean? = host(context).tailscaleConnected()

    /** Blocks for up to 5 s. Whether Tailscale is connected, or disconnected, as asked. */
    fun connectTailscale(context: Context, on: Boolean): Boolean = host(context).connectTailscale(on)

    // ---- Actions --------------------------------------------------------------------------------------------------

    fun forgetPendingRestore(context: Context) = host(context).forgetPendingRestore()
    fun clearBatteryHistory(context: Context) = host(context).sessions.clear()

    /** Blocks. The "Copy diagnostics" text. */
    fun diagnostics(context: Context, logLimit: Int = Int.MAX_VALUE, nameOnlyPickedApps: Boolean = false): String =
        host(context).diagnostics(logLimit, nameOnlyPickedApps)

    /** The closed lid turned Direct Power Supply off, and it is still to be given back. */
    fun holdsDirectPowerOff(context: Context): Boolean = Item.CHARGING_SEPARATION in host(context).record.state.changes

    /** Home: "On", "Off", "On, restore pending" or "Off: another sleep app is installed". */
    fun summary(context: Context): String = control(context).summary()

    /** From [SleepAlarmReceiver]; returns before its step runs. */
    internal fun alarmFired(context: Context, action: String?) = host(context).alarmFired(action)

    /** Replaces all sleep settings at once (e.g. config import). */
    fun replaceSettings(context: Context, next: SleepSettings) = host(context).replaceSettings(next)

    /** Resets live sleep state if initialized, or clears all `voima_sleep*` preference files directly. */
    fun reset(context: Context) {
        val app = context.applicationContext
        val live = instance?.takeIf { instanceApp === app }
        if (live != null) {
            live.reset()
            return
        }
        for (file in SleepHost.SLEEP_PREFS_FILES) {
            app.getSharedPreferences(file, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
