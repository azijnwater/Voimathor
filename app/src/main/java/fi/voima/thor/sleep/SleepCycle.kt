package fi.voima.thor.sleep

import android.content.Context
import java.util.Calendar
import java.util.Locale

/**
 * Executes the individual steps of going to sleep, waking up, and recovering after a crash or reboot.
 *
 * Invariants:
 * - Every device mutation is durably committed to [record] *before* touching the device.
 * - Items the player already had off are never recorded and never turned on at wake.
 * - Wake prioritizes thawing frozen apps and restoring Wi-Fi/Doze before slower steps (Bluetooth,
 *   location, Battery Saver, Tailscale, Wireless Debugging).
 */
internal class SleepCycleRunner(
    private val app: Context,
    private val record: CycleRecord,
    private val controls: DeviceControls,
    private val freezer: ProcessFreezer,
) {
    fun checkConditions(s: SleepSettings, snap: BatterySnapshot, nowCal: Calendar = Calendar.getInstance()): String? {
        if (s.notChargingOnly && snap.plugged) return "Charging"
        if (s.batteryCondition) {
            val pct = snap.percent
            if (pct == null) return "Battery level unknown (needs below ${s.batteryBelow}%)"
            if (pct >= s.batteryBelow) return "Battery is $pct% (needs below ${s.batteryBelow}%)"
        }
        if (s.timeCondition) {
            val nowMin = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)
            if (!isInTimeWindow(nowMin, s.fromMinute, s.untilMinute)) {
                return "Outside ${formatMinute(s.fromMinute)} to ${formatMinute(s.untilMinute)}"
            }
        }
        return null
    }

    /** Applies all enabled sleep actions and returns the English log steps taken. */
    fun enterSleep(s: SleepSettings): List<String> {
        val steps = mutableListOf<String>()
        if (!record.setActive(true)) return steps

        // 1. Tailscale: always disconnect when sleep turns Wi-Fi off, or when Tailscale sleep toggle is on.
        if ((s.wifiOff || s.tailscale) && Tailscale.isInstalled(app)) {
            if (Tailscale.isConnected(app) == true) {
                if (record.put(Item.TAILSCALE, Change(Tailscale.CONNECTED, Tailscale.DISCONNECTED))) {
                    Tailscale.send(app, connect = false)
                    steps += "Tailscale disconnected"
                }
            }
        }

        // 2. Wireless debugging: record before Wi-Fi turns off, remembering the current BSSID so waking
        //    on the same network restores it even if Android's trust XML is temporarily unreadable.
        if (s.wifiOff && controls.isWirelessDebuggingOn() == true) {
            val savedBssid = controls.currentWifiBssid()
            record.put(Item.WIRELESS_DEBUGGING, Change(savedBssid ?: Change.ON, Change.OFF))
        }

        // 3. Battery Saver (blocking dark-theme switch while preserving custom constants).
        if (s.batterySaverOn && controls.isBatterySaverOn() == false) {
            val prevConst = controls.readBatterySaverConstants()
            if (record.put(Item.BATTERY_SAVER, Change(Change.OFF, Change.ON))) {
                record.put(Item.BATTERY_SAVER_CONSTANTS, Change(prevConst ?: NULL_MARKER, "enable_night_mode=false"))
                val (ok, _) = controls.enableBatterySaver()
                if (ok) {
                    steps += "Battery Saver turned on"
                } else {
                    record.remove(Item.BATTERY_SAVER)
                    // battery_saver_constants may already have been written before low_power failed; keep in ledger if restore fails.
                    if (controls.restoreBatterySaverConstants(prevConst)) {
                        record.remove(Item.BATTERY_SAVER_CONSTANTS)
                    }
                    steps += "Battery Saver could not be turned on"
                }
            }
        }

        // 4. Wi-Fi & Wi-Fi scanning.
        if (s.wifiOff) {
            if (controls.isWifiOn() == true && record.put(Item.WIFI, Change(Change.ON, Change.OFF))) {
                if (controls.setWifi(false)) {
                    steps += "Wi-Fi turned off"
                } else {
                    record.remove(Item.WIFI)
                    steps += "Wi-Fi could not be turned off"
                }
            }
            if (controls.isWifiScanOn() == true && record.put(Item.WIFI_SCAN, Change(Change.ON, Change.OFF))) {
                if (controls.setWifiScan(false)) {
                    steps += "Wi-Fi scanning turned off"
                } else {
                    record.remove(Item.WIFI_SCAN)
                }
            }
        }

        // 5. Bluetooth & BLE scanning.
        if (s.bluetoothOff) {
            if (controls.isBluetoothOn() == true && record.put(Item.BLUETOOTH, Change(Change.ON, Change.OFF))) {
                if (controls.setBluetooth(false)) {
                    steps += "Bluetooth turned off"
                } else {
                    record.remove(Item.BLUETOOTH)
                    steps += "Bluetooth could not be turned off"
                }
            }
            if (controls.isBleScanOn() == true && record.put(Item.BLE_SCAN, Change(Change.ON, Change.OFF))) {
                if (controls.setBleScan(false)) {
                    steps += "Bluetooth scanning turned off"
                } else {
                    record.remove(Item.BLE_SCAN)
                }
            }
        }

        // 6. Location.
        if (s.locationOff) {
            val loc = controls.readLocationMode()
            if (loc != null && loc != 0 && record.put(Item.LOCATION, Change(loc.toString(), "0"))) {
                if (controls.setLocationMode(0)) {
                    steps += "Location turned off"
                } else {
                    record.remove(Item.LOCATION)
                    steps += "Location could not be turned off"
                }
            }
        }

        // 7. Deep Doze.
        if (s.deepDoze) {
            val prevDoze = controls.readDozeConstants()
            if (record.put(Item.DOZE_CONSTANTS, Change(prevDoze ?: NULL_MARKER, "held"))) {
                val (held, _) = controls.holdDozeWindows()
                if (held) steps += "Doze windows held off" else record.remove(Item.DOZE_CONSTANTS)
            }
            if (record.put(Item.DEEP_DOZE, Change(Change.OFF, Change.ON))) {
                if (controls.forceDeepDoze()) {
                    steps += "Deep Doze on"
                } else {
                    record.remove(Item.DEEP_DOZE)
                    steps += "Deep Doze could not be turned on"
                }
            }
        }

        // 8. Pause the foreground game (verify live PIDs before recording; safety-thaw on freeze failure).
        if (s.pauseGame) {
            val gamePkg = freezer.foregroundPausableApp()
            val uid = gamePkg?.let { freezer.uidOf(it) }
            if (gamePkg == null || uid == null || !freezer.hasLiveProcesses(uid)) {
                steps += "No game in front"
            } else {
                val token = "$gamePkg:$uid"
                if (record.put(Item.GAME, Change(token, "frozen"))) {
                    if (freezer.freezeUid(uid)) {
                        steps += "Game paused ($gamePkg)"
                    } else {
                        freezer.thawToken(token)
                        record.remove(Item.GAME)
                        steps += "No game in front"
                    }
                }
            }
        }

        // 9. Pause chosen apps (verify live PIDs before recording; safety-thaw on freeze failure).
        if (s.pausedApps.isNotEmpty()) {
            val frozenTokens = mutableListOf<String>()
            for (pkg in s.pausedApps.sorted()) {
                val uid = freezer.uidOf(pkg) ?: continue
                if (!freezer.hasLiveProcesses(uid)) continue
                val token = "$pkg:$uid"
                val nextList = (frozenTokens + token).joinToString(",")
                if (!record.put(Item.PAUSED_APPS, Change(nextList, "frozen"))) break
                if (freezer.freezeUid(uid)) {
                    frozenTokens += token
                } else {
                    freezer.thawToken(token)
                    if (frozenTokens.isEmpty()) record.remove(Item.PAUSED_APPS)
                    else record.put(Item.PAUSED_APPS, Change(frozenTokens.joinToString(","), "frozen"))
                }
            }
            if (frozenTokens.isNotEmpty()) {
                steps += "Paused ${frozenTokens.size} apps"
            }
        }

        return steps
    }

    /**
     * Restores everything in [record.changes] in low-latency order:
     * 1. Thaw frozen game & paused apps FIRST (prevents ANRs on touch).
     * 2. Request Wi-Fi ON immediately (before Doze and never waiting on Bluetooth).
     * 3. End Deep Doze & restore Doze constants.
     * 4. Request Bluetooth ON.
     * 5. Restore Location, Wi-Fi/BLE scans, Battery Saver (+ clear sticky).
     * 6. Attempt Tailscale & Wireless Debugging (remaining items retry asynchronously).
     * 7. One-shot legacy recovery for removed companion apps if present in an old ledger.
     */
    fun restoreRecorded(isRecovery: Boolean): List<String> {
        val steps = mutableListOf<String>()
        val changes = record.changes

        // 1. Thaw frozen game and paused apps first.
        changes[Item.GAME]?.let { ch ->
            if (freezer.thawToken(ch.before)) {
                record.remove(Item.GAME)
                steps += "Game resumed"
            }
        }
        changes[Item.PAUSED_APPS]?.let { ch ->
            val allOk = ch.before.split(',').filter { it.isNotBlank() }.all { freezer.thawToken(it) }
            if (allOk) {
                record.remove(Item.PAUSED_APPS)
                steps += "Paused apps resumed"
            }
        }

        // 2. Request Wi-Fi immediately before ending Deep Doze or touching Bluetooth.
        changes[Item.WIFI]?.let {
            if (controls.setWifi(true)) {
                record.remove(Item.WIFI)
                steps += "Wi-Fi back on"
            }
        }

        // 3. End Deep Doze and restore maintenance window constants.
        changes[Item.DEEP_DOZE]?.let {
            if (controls.unforceDeepDoze()) {
                record.remove(Item.DEEP_DOZE)
                steps += "Deep Doze off"
            }
        }
        changes[Item.DOZE_CONSTANTS]?.let { ch ->
            val prev = ch.before.takeUnless { it == NULL_MARKER }
            if (controls.restoreDozeWindows(prev)) {
                record.remove(Item.DOZE_CONSTANTS)
                steps += "Doze windows back"
            }
        }

        // 4. Request Bluetooth after Wi-Fi and Doze so slow BT stacks never delay them.
        changes[Item.BLUETOOTH]?.let {
            if (controls.setBluetooth(true)) {
                record.remove(Item.BLUETOOTH)
                steps += "Bluetooth back on"
            }
        }

        // 5. Location, scans, Battery Saver.
        changes[Item.LOCATION]?.let { ch ->
            val mode = ch.before.toIntOrNull() ?: 3
            if (controls.setLocationMode(mode)) {
                record.remove(Item.LOCATION)
                steps += "Location back on"
            }
        }
        changes[Item.WIFI_SCAN]?.let {
            if (controls.setWifiScan(true)) record.remove(Item.WIFI_SCAN)
        }
        changes[Item.BLE_SCAN]?.let {
            if (controls.setBleScan(true)) record.remove(Item.BLE_SCAN)
        }
        changes[Item.BATTERY_SAVER]?.let {
            val prevConst = changes[Item.BATTERY_SAVER_CONSTANTS]?.before?.takeUnless { it == NULL_MARKER }
            if (controls.disableBatterySaver(prevConst)) {
                record.remove(Item.BATTERY_SAVER)
                record.remove(Item.BATTERY_SAVER_CONSTANTS)
                steps += "Battery Saver back off"
            }
        } ?: changes[Item.BATTERY_SAVER_CONSTANTS]?.let { ch ->
            val prevConst = ch.before.takeUnless { it == NULL_MARKER }
            if (controls.restoreBatterySaverConstants(prevConst)) {
                record.remove(Item.BATTERY_SAVER_CONSTANTS)
            }
        }

        // 6. Tailscale & Wireless Debugging (non-blocking; deferred to async retry if Wi-Fi not ready).
        changes[Item.TAILSCALE]?.let {
            if (controls.hasWifiIpv4() || Item.WIFI !in record.changes) {
                Tailscale.send(app, connect = true)
                if (Tailscale.isConnected(app) == true) {
                    record.remove(Item.TAILSCALE)
                    steps += "Tailscale reconnected"
                }
            }
        }
        changes[Item.WIRELESS_DEBUGGING]?.let {
            tryRestoreWirelessDebugging(steps)
        }

        // 7. One-shot upgrade recovery if an older build left removed companion apps stopped.
        LegacyAppRecovery.recover(app, record, steps)

        val remaining = record.changes.keys - Item.CHARGING_SEPARATION
        if (remaining.isNotEmpty() && !isRecovery) {
            steps += "Not given back: ${remaining.joinToString(", ") { it.englishName() }}"
        }
        return steps
    }

    /** Retries pending async-capable items (radios, Tailscale, Wireless Debugging) while awake. */
    fun retryPendingAsync(): List<String> {
        val steps = mutableListOf<String>()
        val pending = record.changes.keys.filter { it in ASYNC_RETRY_ITEMS }
        for (item in pending) {
            when (item) {
                Item.WIFI -> {
                    if (controls.isWifiOn() == true || controls.setWifi(true)) {
                        record.remove(Item.WIFI)
                        steps += "Wi-Fi back on"
                    }
                }
                Item.BLUETOOTH -> {
                    if (controls.isBluetoothOn() == true || controls.setBluetooth(true)) {
                        record.remove(Item.BLUETOOTH)
                        steps += "Bluetooth back on"
                    }
                }
                Item.TAILSCALE -> {
                    Tailscale.send(app, connect = true)
                    if (Tailscale.isConnected(app) == true) {
                        record.remove(Item.TAILSCALE)
                        steps += "Tailscale reconnected"
                    }
                }
                Item.WIRELESS_DEBUGGING -> tryRestoreWirelessDebugging(steps)
                else -> Unit
            }
        }
        return steps
    }

    fun hasPendingAsyncRetries(): Boolean = record.changes.keys.any { it in ASYNC_RETRY_ITEMS }

    private fun tryRestoreWirelessDebugging(steps: MutableList<String>) {
        val saved = record.changes[Item.WIRELESS_DEBUGGING]?.before
        if (controls.isWirelessDebuggingOn() == true && controls.readWirelessDebuggingPort() != null) {
            record.remove(Item.WIRELESS_DEBUGGING)
            steps += "Wireless debugging already on"
            return
        }
        if (!controls.hasWifiIpv4()) {
            steps += "Wireless debugging waits for Wi-Fi"
            return
        }
        val (trust, currentBssid) = controls.checkWifiTrustForAdb()
        val sameNetworkAsSleep = saved != null && saved != Change.ON && currentBssid != null && saved.equals(currentBssid, ignoreCase = true)
        when {
            trust == DeviceControls.AdbWifiTrust.TRUSTED || sameNetworkAsSleep -> {
                when (controls.enableAndVerifyWirelessDebugging()) {
                    true -> {
                        record.remove(Item.WIRELESS_DEBUGGING)
                        steps += "Wireless debugging back on"
                    }
                    false -> {
                        record.remove(Item.WIRELESS_DEBUGGING)
                        steps += "Wireless debugging stays off"
                    }
                    null -> {
                        // Still starting or root call failed; keep in ledger for next retry.
                        steps += "Wireless debugging waits for Wi-Fi"
                    }
                }
            }
            trust == DeviceControls.AdbWifiTrust.UNREADABLE -> {
                // Failed/empty read or missing BSSID: keep retrying, never drop.
                steps += "Wireless debugging waits for Wi-Fi"
            }
            else -> {
                // Valid XML, different network, not trusted -> leave off.
                record.remove(Item.WIRELESS_DEBUGGING)
                steps += "Wireless debugging stays off"
            }
        }
    }

    private fun Item.englishName(): String = when (this) {
        Item.WIFI -> "Wi-Fi"
        Item.WIFI_SCAN -> "Wi-Fi scanning"
        Item.BLUETOOTH -> "Bluetooth"
        Item.BLE_SCAN -> "Bluetooth scanning"
        Item.LOCATION -> "Location"
        Item.BATTERY_SAVER, Item.BATTERY_SAVER_CONSTANTS -> "Battery Saver"
        Item.DEEP_DOZE, Item.DOZE_CONSTANTS -> "Deep Doze"
        Item.CHARGING_SEPARATION -> "Direct Power Supply"
        Item.GAME -> "Game"
        Item.PAUSED_APPS -> "Paused apps"
        Item.TAILSCALE -> "Tailscale"
        Item.WIRELESS_DEBUGGING -> "Wireless debugging"
        Item.LEGACY_SYNCTHING -> "Syncthing-Fork"
        Item.LEGACY_BASICSYNC -> "BasicSync"
        Item.LEGACY_KEYMAPPER -> "Key Mapper"
    }

    companion object {
        private const val NULL_MARKER = "__NULL__"
        internal val ASYNC_RETRY_ITEMS = setOf(Item.WIFI, Item.BLUETOOTH, Item.TAILSCALE, Item.WIRELESS_DEBUGGING)

        internal fun isInTimeWindow(nowMin: Int, fromMin: Int, untilMin: Int): Boolean {
            if (fromMin == untilMin) return true
            return if (fromMin < untilMin) {
                nowMin in fromMin until untilMin
            } else {
                nowMin >= fromMin || nowMin < untilMin
            }
        }

        internal fun formatMinute(min: Int): String =
            String.format(Locale.US, "%02d:%02d", (min / 60).mod(24), min.mod(60))
    }
}
