package fi.voima.thor.sleep

import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.provider.Settings
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.panel.service.PanelRuntime
import java.net.Inet4Address

/**
 * Root-backed hardware & Android system setting controls for sleep.
 * Keeps every root command under PServerBinder's ~255-character limit.
 */
class DeviceControls(
    private val app: Context,
    private val root: RootExec = RootClient.shared,
) {
    fun hasRoot(): Boolean = root.exec("echo 1").getOrNull()?.trim() == "1"

    // ---- Wi-Fi & Wi-Fi scanning -----------------------------------------------------------------------------

    /** Android calls a radio off until it is fully on. Its setting is 1 as soon as it was asked for, in airplane mode 2 or 3. */
    fun isWifiOn(): Boolean? = if (readGlobalInt("wifi_on") == 1) true else runCatching {
        @Suppress("DEPRECATION")
        app.getSystemService(WifiManager::class.java)?.isWifiEnabled
    }.getOrNull() ?: readGlobalInt("wifi_on")?.let { it != 0 }

    fun setWifi(on: Boolean): Boolean {
        val state = if (on) "enabled" else "disabled"
        return root.exec("cmd wifi set-wifi-enabled $state").isSuccess
    }

    fun isWifiScanOn(): Boolean? = readGlobalInt("wifi_scan_always_enabled")?.let { it == 1 }

    fun setWifiScan(on: Boolean): Boolean = putSetting("global", "wifi_scan_always_enabled", if (on) "1" else "0")

    fun hasWifiIpv4(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        cm.allNetworks.any { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                cm.getLinkProperties(n)?.linkAddresses?.any { it.address is Inet4Address } == true
        }
    }.getOrDefault(false)

    // ---- Bluetooth & BLE scanning ---------------------------------------------------------------------------

    fun isBluetoothOn(): Boolean? = if (readGlobalInt("bluetooth_on") == 1) true else runCatching {
        app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled
    }.getOrNull() ?: readGlobalInt("bluetooth_on")?.let { it != 0 }

    fun setBluetooth(on: Boolean): Boolean {
        val cmd = if (on) "cmd bluetooth_manager enable" else "cmd bluetooth_manager disable"
        return root.exec(cmd).isSuccess
    }

    fun isBleScanOn(): Boolean? = readGlobalInt("ble_scan_always_enabled")?.let { it == 1 }

    fun setBleScan(on: Boolean): Boolean = putSetting("global", "ble_scan_always_enabled", if (on) "1" else "0")

    // ---- Location -------------------------------------------------------------------------------------------

    fun readLocationMode(): Int? = runCatching {
        Settings.Secure.getInt(app.contentResolver, Settings.Secure.LOCATION_MODE)
    }.getOrNull()

    fun setLocationMode(mode: Int): Boolean = putSetting("secure", "location_mode", mode.toString())

    // ---- Battery Saver (preserving custom constants, blocking dark theme switch, clearing sticky) -----------

    fun isBatterySaverOn(): Boolean? = runCatching {
        Settings.Global.getInt(app.contentResolver, "low_power") == 1
    }.getOrNull() ?: runCatching {
        app.getSystemService(PowerManager::class.java)?.isPowerSaveMode
    }.getOrNull()

    fun readBatterySaverConstants(): String? = runCatching {
        Settings.Global.getString(app.contentResolver, "battery_saver_constants")
    }.getOrNull()

    fun canControlBatterySaver(): Boolean =
        root.exec("settings get global low_power").isSuccess

    /**
     * Enables Battery Saver while preserving any existing keys in `battery_saver_constants`
     * and ensuring `enable_night_mode=false` so Android doesn't flip the app theme on sleep.
     */
    fun enableBatterySaver(): Pair<Boolean, String?> {
        val prevConstants = readBatterySaverConstants()
        val updated = mergeBatterySaverConstants(prevConstants)
        if (updated != prevConstants) {
            putSetting("global", "battery_saver_constants", updated)
        }
        val ok = putSetting("global", "low_power", "1")
        return ok to prevConstants
    }

    /**
     * Disables Battery Saver, clears Android's `low_power_sticky` memory so unplugging from a
     * charger later does not re-enable Battery Saver, and restores `battery_saver_constants`.
     */
    fun disableBatterySaver(previousConstants: String?): Boolean {
        val off = putSetting("global", "low_power", "0")
        val sticky = putSetting("global", "low_power_sticky", "0")
        val constants = restoreBatterySaverConstants(previousConstants)
        return off && sticky && constants
    }

    fun restoreBatterySaverConstants(previousConstants: String?): Boolean =
        if (previousConstants == null) {
            root.exec("settings delete global battery_saver_constants").isSuccess
        } else {
            putSetting("global", "battery_saver_constants", previousConstants)
        }

    // ---- Deep Doze ------------------------------------------------------------------------------------------

    /** The time until Android's first maintenance window when someone changed it, else null. Fails when root doesn't answer. */
    fun readDozeWindow(): Result<String?> =
        root.exec("device_config get device_idle idle_to").map { v -> v?.trim()?.takeIf { it.toLongOrNull() != null } }

    /** Holds maintenance windows off during sleep. Android 13 no longer reads the `device_idle_constants` setting. */
    fun holdDozeWindows(): Boolean {
        // Cancel any pending background dexopt job before forcing idle so installd does not spin.
        root.exec("cmd package bg-dexopt-job --cancel")
        return root.exec("device_config put device_idle idle_to $HELD_IDLE_MS").isSuccess
    }

    /** Anything but a number is what an older version saved for `device_idle_constants`. */
    fun restoreDozeWindows(previous: String?): Boolean {
        val ms = previous?.toLongOrNull()
        return root.exec(if (ms == null) "device_config delete device_idle idle_to" else "device_config put device_idle idle_to $ms").isSuccess
    }

    /** `filter|cutoff` of Android's idle compile, or null when either is missing: an empty filter would crash Android. */
    fun readIdleCompile(): String? =
        root.exec("echo \"$(getprop $COMPILE_FILTER)|$(getprop $COMPILE_CUTOFF)\"").getOrNull()?.trim()
            ?.takeIf { v -> v.count { it == '|' } == 1 && v.split('|').none { it.isBlank() } }

    /**
     * The firmware compiles its favourite apps as deep Doze begins, unless the filter is `speed`. The cutoff goes first: at 0
     * Android's own idle job gives up at once, which would otherwise compile every app that way.
     */
    fun holdIdleCompile(): Boolean = root.exec("setprop $COMPILE_CUTOFF 0; setprop $COMPILE_FILTER speed").isSuccess

    fun restoreIdleCompile(previous: String): Boolean {
        val (filter, cutoff) = previous.split('|')
        return root.exec("setprop $COMPILE_FILTER ${RootClient.quote(filter)}; setprop $COMPILE_CUTOFF ${RootClient.quote(cutoff)}").isSuccess
    }

    /** AYN ships the Thor with Android's Doze switched off, and Android refuses to force what is off. Null when unknown. */
    fun isDozeEnabled(): Boolean? = when (root.exec("dumpsys deviceidle enabled deep").getOrNull()?.trim()) {
        "1" -> true
        "0" -> false
        else -> null
    }

    fun setDozeEnabled(on: Boolean): Boolean =
        root.exec("dumpsys deviceidle ${if (on) "enable" else "disable"} deep").isSuccess

    fun forceDeepDoze(): Boolean {
        if (forceIdle()) return true
        // Second try: step once and force again if the first attempt didn't stick.
        root.exec("dumpsys deviceidle step deep")
        return forceIdle()
    }

    /** The command itself always succeeds; only its answer tells whether Android did it. */
    private fun forceIdle(): Boolean =
        root.exec("dumpsys deviceidle force-idle deep").getOrNull()?.contains("Now forced in to deep idle", ignoreCase = true) == true

    fun unforceDeepDoze(): Boolean = root.exec("dumpsys deviceidle unforce").isSuccess

    fun isDeepIdle(): Boolean = root.exec("dumpsys deviceidle get deep").getOrNull()?.trim() == "IDLE"

    // ---- What keeps the Thor awake --------------------------------------------------------------------------

    fun heldLocks(): List<HeldLock> =
        HeldLock.parse(root.exec("dumpsys power | grep 'PARTIAL_WAKE_LOCK.*uid=' | tr '\\n' '|'").getOrNull())

    /** Kernel wakeup sources that are active now, such as a driver that never finished. */
    fun activeKernelSources(): List<String> =
        root.exec("cd /sys/class/wakeup; for f in $(grep -lv '^0$' */active_time_ms); do cat ${'$'}{f%/*}/name; done | tr '\\n' '|'")
            .getOrNull().orEmpty().split('|').filter { it.isNotBlank() }

    /** Suspends that worked and that failed since the Thor started, and the device that made the last one fail. */
    fun suspendStats(): String? =
        root.exec("cd /sys/power/suspend_stats && cat success fail last_failed_dev | tr '\\n' ' '").getOrNull()?.trim()

    fun isFrostyInstalled(): Boolean = root.exec("[ -d /data/adb/modules/Frosty ] && echo 1").getOrNull()?.trim() == "1"

    // ---- Wireless Debugging ---------------------------------------------------------------------------------

    fun isWirelessDebuggingOn(): Boolean? = readGlobalInt("adb_wifi_enabled")?.let { it == 1 }

    fun setWirelessDebugging(on: Boolean): Boolean =
        putSetting("global", "adb_wifi_enabled", if (on) "1" else "0")

    /** Outcome of checking whether the current Wi-Fi network is trusted for wireless debugging. */
    enum class AdbWifiTrust { TRUSTED, UNTRUSTED, UNREADABLE }

    /**
     * Checks whether the current Wi-Fi network is in Android's trusted wireless debugging store
     * (`/data/misc/adb/adb_temp_keys.xml`). Distinguishes unreadable/missing data ([AdbWifiTrust.UNREADABLE])
     * from a valid store that does not list the current BSSID ([AdbWifiTrust.UNTRUSTED]).
     * Never logs or returns addresses, network names, or keys.
     */
    fun checkWifiTrustForAdb(): Pair<AdbWifiTrust, String?> {
        if (!hasWifiIpv4()) return AdbWifiTrust.UNREADABLE to null
        val bssid = currentWifiBssid() ?: return AdbWifiTrust.UNREADABLE to null
        val xml = readAdbTempKeysXml() ?: return AdbWifiTrust.UNREADABLE to bssid
        if ("<keystore" !in xml.lowercase()) return AdbWifiTrust.UNREADABLE to bssid
        val trusted = bssid.lowercase() in xml.lowercase()
        return (if (trusted) AdbWifiTrust.TRUSTED else AdbWifiTrust.UNTRUSTED) to bssid
    }

    internal fun currentWifiBssid(): String? {
        val out = root.exec("cmd wifi status | grep -i BSSID | head -n 1").getOrNull() ?: return null
        return BSSID_REGEX.find(out)?.value
    }

    internal fun readAdbTempKeysXml(): String? {
        // PServerBinder returns only the first line of stdout, so flatten newlines with `tr`.
        val decoded = root.exec("abx2xml /data/misc/adb/adb_temp_keys.xml - 2>/dev/null | tr '\\n' ' '").getOrNull()
        if (!decoded.isNullOrBlank()) return decoded
        return root.exec("cat /data/misc/adb/adb_temp_keys.xml 2>/dev/null | tr '\\n' ' '").getOrNull()
    }

    /** Returns the active wireless debugging TLS port if adbd is listening, or null. */
    fun readWirelessDebuggingPort(): String? =
        root.exec("getprop service.adb.tls.port").getOrNull()?.trim()?.takeIf { it.isNotEmpty() && it != "0" }

    /**
     * Enables wireless debugging and verifies for up to [verifyMs] that `adb_wifi_enabled` stays on
     * and adbd publishes a non-zero TLS port. Returns true if active with a port, false if Android
     * turned it back off, or null if still starting.
     */
    fun enableAndVerifyWirelessDebugging(verifyMs: Long = 3_000L, stepMs: Long = 300L): Boolean? {
        if (!setWirelessDebugging(true)) return null
        val steps = (verifyMs / stepMs).coerceAtLeast(1L).toInt()
        for (i in 0 until steps) {
            runCatching { Thread.sleep(stepMs) }
            val stillOn = isWirelessDebuggingOn()
            if (stillOn == false) return false
            if (stillOn == true && readWirelessDebuggingPort() != null) return true
        }
        return if (isWirelessDebuggingOn() == false) false else null
    }

    // ---- Direct Power Supply (charging separation) ----------------------------------------------------------

    fun chargingSeparationSwitch(): Switch = object : Switch {
        override fun read(): Boolean? = runCatching {
            Settings.System.getInt(app.contentResolver, KEY_CHARGING_SEPARATION) == 1 ||
                PanelRuntime.get(app).prefs.chargingSeparationInterrupted
        }.getOrNull()

        override fun set(on: Boolean): Boolean =
            putSetting("system", KEY_CHARGING_SEPARATION, if (on) "1" else "0")
    }

    // ---- Sleep key & shutdown -------------------------------------------------------------------------------

    fun sleepKey(): SleepKey = SleepKey { root.exec("input keyevent 223").isSuccess }

    fun shutdown(): Boolean = root.exec("svc power shutdown").isSuccess

    fun readWakeReasonDump(): String? =
        root.exec("dumpsys power | grep -E 'mLastWakeReason|wakeReason' | tr '\\n' '|'").getOrNull()

    // ---- Helpers --------------------------------------------------------------------------------------------

    private fun readGlobalInt(key: String): Int? = runCatching {
        Settings.Global.getInt(app.contentResolver, key)
    }.getOrNull()

    private fun putSetting(namespace: String, key: String, value: String): Boolean =
        root.exec("settings put $namespace $key ${RootClient.quote(value)}").isSuccess

    companion object {
        const val KEY_CHARGING_SEPARATION = "is_charging_separation"
        private const val HELD_IDLE_MS = 86_400_000L
        private const val COMPILE_FILTER = "pm.dexopt.bg-dexopt"
        private const val COMPILE_CUTOFF = "dalvik.vm.dexopt.thermal-cutoff"
        private val BSSID_REGEX = Regex("""([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}""")

        /** Preserves existing comma-separated key=value entries while setting `enable_night_mode=false`. */
        internal fun mergeBatterySaverConstants(existing: String?): String {
            val entries = linkedMapOf<String, String>()
            if (!existing.isNullOrBlank() && existing != "null") {
                for (part in existing.split(',')) {
                    val eq = part.indexOf('=')
                    if (eq > 0) {
                        entries[part.substring(0, eq).trim()] = part.substring(eq + 1).trim()
                    }
                }
            }
            entries["enable_night_mode"] = "false"
            return entries.entries.joinToString(",") { "${it.key}=${it.value}" }
        }
    }
}
