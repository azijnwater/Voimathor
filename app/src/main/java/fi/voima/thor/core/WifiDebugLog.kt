package fi.voima.thor.core

import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec

/**
 * Controls the stock `vendor.cnss_diag` Wi-Fi firmware/driver logger, which writes ~1 GB/h to
 * `/data/vendor/wifi/wlan_logs` on Thor firmware. Stopping it via `ctl.stop` keeps Wi-Fi working
 * while eliminating those flash writes; it resets on reboot so Voimathor re-applies when enabled.
 */
object WifiDebugLog {
    const val SERVICE = "vendor.cnss_diag"
    const val PROP_STATE = "init.svc.$SERVICE"
    const val CMD_STOP = "setprop ctl.stop $SERVICE"
    const val CMD_START = "setprop ctl.start $SERVICE"

    fun status(root: RootExec = RootClient.shared): String? {
        val prop = readSystemProperty(PROP_STATE)?.trim()?.ifEmpty { null }
        if (prop != null) return prop
        return root.exec("getprop $PROP_STATE").getOrNull()?.trim()?.ifEmpty { null }
    }

    fun apply(stop: Boolean, root: RootExec = RootClient.shared): Boolean =
        root.exec(if (stop) CMD_STOP else CMD_START).isSuccess

    private fun readSystemProperty(key: String): String? = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        sp.getMethod("get", String::class.java, String::class.java).invoke(null, key, "") as? String
    }.getOrNull()
}
