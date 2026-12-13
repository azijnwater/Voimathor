package fi.voima.thor.core

import android.content.Context

/**
 * Other apps that drive the same hardware as a part of Voimathor. While one is installed and enabled, that part stays
 * off and the app says why with [label].
 */
enum class Conflict(val pkg: String, val label: String) {
    POWER("com.kei.pulse", "another power app"),
    SLEEP("com.med.sleepmanager", "another sleep app"),
    PANEL("com.stormpanda.betterdualscreenassistant", "another bottom-screen app"),
    ;

    fun installed(context: Context): Boolean = runCatching {
        context.packageManager.getApplicationInfo(pkg, 0).enabled
    }.getOrDefault(false)

    companion object {
        fun installed(context: Context): List<Conflict> = entries.filter { it.installed(context) }
    }
}
