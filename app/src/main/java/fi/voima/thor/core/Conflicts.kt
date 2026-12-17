package fi.voima.thor.core

import android.content.Context

/**
 * Other apps that drive the same hardware as a part of Voimathor. While one is installed and enabled, that part stays
 * off and the app says why with [label].
 */
enum class Conflict(val pkgs: Set<String>, val label: String) {
    POWER(setOf("com.kei.pulse", "com.aure.clustertune"), "another power app"),
    SLEEP(setOf("com.med.sleepmanager"), "another sleep app"),
    PANEL(
        setOf("com.stormpanda.betterdualscreenassistant", "app.wayfinder", "com.thorwayfinder.app"),
        "another bottom-screen app",
    ),
    ;

    val pkg: String get() = pkgs.first()

    fun installed(context: Context): Boolean = pkgs.any { id ->
        runCatching {
            context.packageManager.getApplicationInfo(id, 0).enabled
        }.getOrDefault(false)
    }

    companion object {
        fun installed(context: Context): List<Conflict> = entries.filter { it.installed(context) }
    }
}
