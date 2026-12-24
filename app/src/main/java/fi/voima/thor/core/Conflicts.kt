package fi.voima.thor.core

import androidx.annotation.StringRes
import fi.voima.thor.R
import android.content.Context

/**
 * Other apps that drive the same hardware as a part of Voimathor. While one is installed and enabled, power or sleep
 * stays off and the app says why with [label]. The bottom panel stays on and says so at its switch: players also use
 * those apps for other things than the panel.
 */
enum class Conflict(val pkgs: Set<String>, @StringRes private val labelRes: Int) {
    POWER(setOf("com.kei.pulse", "com.aure.clustertune"), R.string.another_power_app),
    SLEEP(setOf("com.med.sleepmanager", "io.github.acrylicus.bettersuspend"), R.string.another_sleep_app),
    PANEL(
        setOf("com.stormpanda.betterdualscreenassistant", "app.wayfinder", "com.thorwayfinder.app"),
        R.string.another_bottom_screen_app,
    ),
    ;

    val label: String get() = str(labelRes)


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

/**
 * The fixed list of apps the bug report says are installed, package to why it matters: every [Conflict] package, and
 * Key Mapper, which remaps the same buttons the panel listens to. Only these packages are ever named.
 */
object ReportedApps {
    private const val KEY_MAPPER = "remaps buttons"

    val packages: Map<String, String> = Conflict.entries.flatMap { c -> c.pkgs.map { it to c.label } }.toMap() + mapOf(
        "io.github.sds100.keymapper" to KEY_MAPPER,
        "io.github.sds100.keymapper.debug" to KEY_MAPPER,
        "io.github.sds100.keymapper.ci" to KEY_MAPPER,
    )

    /** `package (why)` for each installed package on the list, `, disabled` when it is turned off. */
    fun installed(context: Context): List<String> = packages.mapNotNull { (pkg, why) ->
        val info = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null
        "$pkg ($why${if (info.enabled) "" else ", disabled"})"
    }
}
