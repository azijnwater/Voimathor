package fi.voima.thor.sleep

/** What the setters check before storing a value. Blockers may block for up to about 2 s. */
interface SleepChecks {
    fun onboardingDone(): Boolean
    /** Another sleep app is installed and enabled. */
    fun standaloneInstalled(): Boolean
    /** The lid sensor is found and the app can read it. */
    fun lidSensorFound(): Boolean
    fun exactAlarmsAllowed(): Boolean
    fun syncthingBlocker(): String?
    fun basicSyncBlocker(): String?
    fun tailscaleBlocker(): String? = null
    fun keyMapperBlocker(): String? = null
    fun syncBlocker(s: SleepSettings): String?
}

/** The running side (the host). Called only while sleep may run. */
interface SleepRuntime {
    /** A setting changed: start, stop or give back now as section 6 says. */
    fun settingsChanged(before: SleepSettings, after: SleepSettings)
    /** Entries left after a wake (section 6), in restore order. */
    fun pendingRestore(): List<Item>
}

enum class LidChange { DONE, NO_SENSOR }

/**
 * Section 3's rules between settings, and what a setter does: store the value, then, while sleep may run, hand the
 * change to the runtime. Before setup is finished, or while another sleep app is installed, it only stores.
 */
class SleepControl(
    private val store: SleepSettingsStore,
    private val checks: SleepChecks,
    private val runtime: SleepRuntime,
) {
    val settings: SleepSettings get() = store.value

    /** Section 3's run conditions, apart from Manage sleep itself. */
    fun mayRun(): Boolean = checks.onboardingDone() && !checks.standaloneInstalled()

    fun setEnabled(on: Boolean): String? {
        if (on && settings.lidStayAsleep && !checks.lidSensorFound()) return LID_SENSOR_MISSING
        change { it.copy(enabled = on) }
        return null
    }

    internal fun applySetup(pick: SleepSettings): String? {
        if (!pick.enabled) return setEnabled(false)
        if (!settings.enabled && settings.lidStayAsleep && !checks.lidSensorFound()) return LID_SENSOR_MISSING
        change {
            it.copy(
                enabled = true, wifiOff = pick.wifiOff, bluetoothOff = pick.bluetoothOff,
                locationOff = pick.locationOff, batterySaverOn = pick.batterySaverOn,
                deepDoze = pick.deepDoze, pauseGame = pick.pauseGame,
            )
        }
        return null
    }

    fun setWifiOff(on: Boolean) = change { it.copy(wifiOff = on) }
    fun setBluetoothOff(on: Boolean) = change { it.copy(bluetoothOff = on) }
    fun setBatterySaverOn(on: Boolean) = change { it.copy(batterySaverOn = on) }
    fun setLocationOff(on: Boolean) = change { it.copy(locationOff = on) }
    fun setDeepDoze(on: Boolean) = change { it.copy(deepDoze = on) }
    fun setPauseGame(on: Boolean) = change { it.copy(pauseGame = on) }

    /** False, and nothing stored, for a delay of a minute or more without the exact-alarm permission. */
    fun setDelay(ms: Long): Boolean {
        if (ms >= SleepCycle.ALARM_FROM_MS && !checks.exactAlarmsAllowed()) return false
        change { it.copy(delayMs = ms) }
        return true
    }

    fun setBatteryCondition(on: Boolean) = change { it.copy(batteryCondition = on) }
    fun setBatteryBelow(percent: Int) = change { it.copy(batteryBelow = percent) }
    fun setNotChargingOnly(on: Boolean) = change { it.copy(notChargingOnly = on) }
    fun setTimeCondition(on: Boolean) = change { it.copy(timeCondition = on) }
    fun setFrom(minute: Int) = change { it.copy(fromMinute = minute) }
    fun setUntil(minute: Int) = change { it.copy(untilMinute = minute) }

    fun setLidProtection(on: Boolean): LidChange {
        if (on && !checks.lidSensorFound()) return LidChange.NO_SENSOR
        change { it.copy(lidStayAsleep = on) }
        return LidChange.DONE
    }

    fun setLidCharge(on: Boolean) = change { it.copy(lidCharge = on) }

    fun setSyncthing(on: Boolean): String? {
        if (on) checks.syncthingBlocker()?.let { return it }
        change { it.copy(syncthing = on) }
        return null
    }

    fun setTailscale(on: Boolean): String? {
        if (on) checks.tailscaleBlocker()?.let { return it }
        change { it.copy(tailscale = on) }
        return null
    }

    fun setKeyMapper(on: Boolean): String? {
        if (on) checks.keyMapperBlocker()?.let { return it }
        change { it.copy(keyMapper = on) }
        return null
    }

    fun setSyncthingPackage(packageName: String) = change { it.copy(syncthingPackage = packageName) }

    /** Turning BasicSync off also turns the sync option off. */
    fun setBasicSync(on: Boolean): String? {
        if (on) checks.basicSyncBlocker()?.let { return it }
        change { it.copy(basicSync = on, syncAroundSleep = it.syncAroundSleep && on) }
        return null
    }

    fun setSyncAroundSleep(on: Boolean): String? {
        if (on) checks.syncBlocker(settings)?.let { return it }
        change { it.copy(syncAroundSleep = on) }
        return null
    }

    /** Home's one word. */
    fun summary(): String = when {
        checks.standaloneInstalled() -> "Off: another sleep app is installed"
        !settings.enabled -> "Off"
        runtime.pendingRestore().isNotEmpty() -> "On, restore pending"
        else -> "On"
    }

    @Synchronized private fun change(transform: (SleepSettings) -> SleepSettings) {
        val before = store.value
        store.update(transform)
        val after = store.value
        if (after != before && mayRun()) runtime.settingsChanged(before, after)
    }

    companion object {
        const val LID_SENSOR_MISSING = "Lid sensor not found. Turn off the lid option or Force SELinux."
    }
}
