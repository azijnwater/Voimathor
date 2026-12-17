package fi.voima.thor.ui.screens

import android.content.Context
import android.os.Build
import fi.voima.thor.BuildConfig
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.assistant.PanelStatus

/**
 * System > Diagnostics > "Copy report for a bug": the app and device, then power's, sleep's and lights' own copied
 * diagnostics and the panel connection, in one text. It holds nothing the per-section copies don't.
 */
internal object BugReport {
    /** Reads the device, root and the helpers; off the main thread. A section that fails says so and the rest still copy. */
    fun read(context: Context): String = text(
        about = listOf(
            "App version" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            "Build type" to BuildConfig.BUILD_TYPE,
            "Model" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "SoC" to "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}",
            "Android" to "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            "Build fingerprint" to Build.FINGERPRINT,
        ),
        panel = section { panelText(PanelStatus.read(PanelRuntime.get(context))) },
        power = section { VoimaPower.diagnosticsText(context) },
        sleep = section { VoimaSleep.diagnostics(context) },
        lights = section { VoimaLights.diagnosticsText(context) },
    )

    fun text(about: List<Pair<String, String>>, panel: String, power: String, sleep: String, lights: String): String = buildString {
        append("Voimathor bug report\n")
        about.forEach { (name, value) -> append(name).append(": ").append(value).append('\n') }
        listOf("Panel connection" to panel, "Power" to power, "Sleep" to sleep, "Lights" to lights).forEach { (title, body) ->
            append("\n-------- ").append(title).append(" --------\n")
            append(body.trimEnd()).append('\n')
        }
    }

    fun panelText(s: PanelStatus): String = buildString {
        append("Panel helper: ").append(if (s.helperConnected) "connected" else "disconnected").append('\n')
        append("Root access: ").append(if (s.rootAvailable) "available" else "unavailable").append('\n')
        val stock = when {
            !s.helperConnected -> "unknown"
            s.stockDisabled -> "replaced"
            else -> "active"
        }
        append("Stock assistant: ").append(stock).append('\n')
    }

    private inline fun section(read: () -> String): String = runCatching(read).getOrElse { "Could not read: $it" }
}
