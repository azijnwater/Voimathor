package fi.voima.thor.sleep

import android.content.Context
import fi.voima.thor.R
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.Feature
import fi.voima.thor.core.Thor
import fi.voima.thor.core.str
import kotlinx.coroutines.flow.StateFlow

/**
 * Public entry point for Voimathor's sleep subsystem.
 * Connects the UI, panel tiles, shortcuts, backup/reset, charge limiter, and power module to [SleepHost].
 */
object VoimaSleep {
    @Volatile var onSleepStarted: ((Context) -> Unit)? = null
    @Volatile var onRealWake: ((Context) -> Unit)? = null

    @Volatile private var cachedHost: SleepHost? = null
    @Volatile private var cachedApp: Context? = null

    internal fun host(context: Context): SleepHost {
        val app = context.applicationContext
        cachedHost?.takeIf { cachedApp === app }?.let { return it }
        return synchronized(this) {
            cachedHost?.takeIf { cachedApp === app } ?: SleepHost(app).also {
                cachedHost = it
                cachedApp = app
            }
        }
    }

    fun start(context: Context) {
        if (!Thor.has(Feature.SLEEP)) return
        host(context).start()
    }

    fun reset(context: Context) = host(context).reset()

    fun settings(context: Context): StateFlow<SleepSettings> = host(context).settings

    fun hasSavedSettings(context: Context): Boolean = host(context).hasSavedSettings()

    fun applySetup(context: Context, settings: SleepSettings) = host(context).replaceSettings(settings)

    fun replaceSettings(context: Context, settings: SleepSettings) = host(context).replaceSettings(settings)

    fun standaloneInstalled(context: Context): Boolean = Conflict.SLEEP.installed(context)

    fun summary(context: Context): String = host(context).summary()

    fun status(context: Context): SleepStatus = host(context).status()

    fun switchStates(context: Context): SwitchStates = host(context).switchStates()

    fun batteryView(context: Context): BatteryView = host(context).batteryView()

    fun activityLog(context: Context): List<LogGroup> = host(context).journal.recent()

    fun pageShown(context: Context) = Unit

    fun pageHidden(context: Context) = Unit

    fun forgetPendingRestore(context: Context) = host(context).forgetPendingRestore()

    fun clearBatteryHistory(context: Context) = host(context).sessionStore.clear()

    fun diagnostics(context: Context, logLimit: Int = 20, nameOnlyPickedApps: Boolean = false): String =
        host(context).diagnostics(logLimit = logLimit, nameOnlyPickedApps = nameOnlyPickedApps)

    fun holdsDirectPowerOff(context: Context): Boolean =
        Item.CHARGING_SEPARATION in host(context).record.changes

    fun forgetWirelessDebugging(context: Context) = host(context).forgetWirelessDebugging()

    fun canPause(context: Context, packageName: String): Boolean = host(context).freezer.canPause(packageName)

    // ---- Tailscale tile / shortcut helpers ------------------------------------------------------------------

    fun tailscaleInstalled(context: Context): Boolean = Tailscale.isInstalled(context)

    fun tailscaleConnected(context: Context): Boolean? = Tailscale.isConnected(context)

    fun connectTailscale(context: Context, connect: Boolean): Boolean {
        if (!connect) host(context).onManualTailscaleDisconnect()
        val ok = Tailscale.toggleAndWait(context, connect)
        if (!connect && ok) host(context).onManualTailscaleDisconnect()
        return ok
    }

    // ---- Settings setters -----------------------------------------------------------------------------------

    fun setEnabled(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(enabled = on) }
    }

    fun setDelay(context: Context, ms: Long): Boolean {
        val h = host(context)
        if (ms >= 60_000L && !h.canScheduleExactAlarms()) return false
        h.updateSettings { it.copy(delayMs = ms) }
        return true
    }

    fun setWifiOff(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(wifiOff = on) }
    }

    fun setBluetoothOff(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(bluetoothOff = on) }
    }

    fun setLocationOff(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(locationOff = on) }
    }

    fun setBatterySaverOn(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(batterySaverOn = on) }
    }

    fun setDeepDoze(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(deepDoze = on) }
    }

    fun setPauseGame(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(pauseGame = on) }
    }

    fun setPaused(context: Context, packageName: String, on: Boolean) {
        host(context).updateSettings { s ->
            val updated = if (on) s.pausedApps + packageName else s.pausedApps - packageName
            s.copy(pausedApps = updated)
        }
    }

    fun setPowerOffAt(context: Context, percent: Int) {
        host(context).updateSettings { it.copy(powerOffAt = percent) }
    }

    fun setBatteryCondition(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(batteryCondition = on) }
    }

    fun setBatteryBelow(context: Context, percent: Int) {
        host(context).updateSettings { it.copy(batteryBelow = percent) }
    }

    fun setNotChargingOnly(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(notChargingOnly = on) }
    }

    fun setTimeCondition(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(timeCondition = on) }
    }

    fun setFrom(context: Context, minute: Int) {
        host(context).updateSettings { it.copy(fromMinute = minute) }
    }

    fun setUntil(context: Context, minute: Int) {
        host(context).updateSettings { it.copy(untilMinute = minute) }
    }

    fun setLidProtection(context: Context, on: Boolean): LidChange {
        val h = host(context)
        if (on && h.inputDevices.lid() == null) return LidChange.NO_SENSOR
        h.updateSettings { it.copy(lidStayAsleep = on) }
        return LidChange.OK
    }

    fun setLidCharge(context: Context, on: Boolean) {
        host(context).updateSettings { it.copy(lidCharge = on) }
    }

    fun setTailscale(context: Context, on: Boolean): String? {
        if (on && !Tailscale.isInstalled(context)) return str(R.string.tailscale_is_not_installed)
        host(context).updateSettings { it.copy(tailscale = on) }
        return null
    }
}
