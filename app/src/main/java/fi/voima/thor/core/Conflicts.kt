package fi.voima.thor.core

import androidx.annotation.StringRes
import fi.voima.thor.R
import android.content.Context

/**
 * Other apps that drive the same hardware as a part of Voimathor. While one is installed and enabled, power, sleep or
 * Better speakers stays off and the app says why with [label]. The bottom panel stays on and says so at its switch: players
 * also use those apps for other things than the panel. An app that does both power and sleep is in both.
 */
enum class Conflict(val pkgs: Set<String>, @StringRes private val labelRes: Int) {
    POWER(setOf("com.kei.pulse", "com.aure.clustertune", "dev.claude.thortuner"), R.string.another_power_app),
    SLEEP(setOf("com.med.sleepmanager", "io.github.acrylicus.bettersuspend", "dev.claude.thortuner"), R.string.another_sleep_app),
    PANEL(
        setOf(
            "com.stormpanda.betterdualscreenassistant",
            "app.wayfinder",
            "com.thorwayfinder.app",
            "jr.brian.commandpannel",
        ),
        R.string.another_bottom_screen_app,
    ),
    /** JamesDSP with root and without. Both have an effect of their own, so Android can't tell that they are at work. */
    SOUND(setOf("james.dsp", "me.timschneeberger.rootlessjamesdsp"), R.string.another_sound_app),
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
 * The fixed list of apps the bug report says are installed, package to why it matters: every [Conflict] package,
 * Key Mapper, which remaps the same buttons the panel listens to, and apps that change Android's Doze. Only these packages are ever named.
 */
object ReportedApps {
    private const val KEY_MAPPER = "remaps buttons"
    private const val THOR_GUARD = "memory, clocks, sound"
    private const val DOZE = "changes Android's Doze"

    val packages: Map<String, String> = Conflict.entries.flatMap { c -> c.pkgs.map { it to c.label } }
        .groupBy({ it.first }, { it.second }).mapValues { (_, why) -> why.joinToString(", ") } + mapOf(
        "com.thorguard.app" to THOR_GUARD,
        "com.akylas.enforcedoze" to DOZE,
        "com.franco.doze" to DOZE,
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
