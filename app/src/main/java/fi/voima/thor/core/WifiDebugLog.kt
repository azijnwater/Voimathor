package fi.voima.thor.core

import android.content.Context
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.core.settings.VoimaSettings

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

    @Synchronized fun apply(stop: Boolean, root: RootExec = RootClient.shared): Boolean =
        root.exec(if (stop) CMD_STOP else CMD_START).isSuccess

    /**
     * Makes the logger do what [stop] says at each attempt, so a late one never undoes a newer choice. Root can be late
     * after a start. Blocks.
     */
    fun applyWithRetries(
        stop: () -> Boolean,
        root: RootExec = RootClient.shared,
        retriesMs: List<Long> = RETRIES_MS,
        pause: (Long) -> Unit = Thread::sleep,
    ): Boolean {
        if (applyNow(stop, root)) return true
        return retriesMs.any { ms ->
            pause(ms)
            applyNow(stop, root)
        }
    }

    /** [applyWithRetries] for the saved setting, on a thread of its own. [done] runs there too. */
    fun applySetting(context: Context, done: (Boolean) -> Unit = {}) {
        val settings = VoimaSettings.get(context)
        Thread({ done(applyWithRetries({ settings.value.stopWifiDebugLog })) }, "voima-wifi-log")
            .apply { isDaemon = true }.start()
    }

    @Synchronized private fun applyNow(stop: () -> Boolean, root: RootExec) = apply(stop(), root)

    private val RETRIES_MS = listOf(5_000L, 30_000L)

    private fun readSystemProperty(key: String): String? = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        sp.getMethod("get", String::class.java, String::class.java).invoke(null, key, "") as? String
    }.getOrNull()
}
