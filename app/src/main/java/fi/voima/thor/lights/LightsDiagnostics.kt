package fi.voima.thor.lights

import fi.voima.thor.ui.percent
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.core.About
import fi.voima.thor.core.Problem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LightsDiagnosticsData(
    val about: About?,
    val state: LightsState,
    /** The three keys and the brightness read now. */
    val now: Hardware,
    /** Null while no helper answers. */
    val player: PlayerStats?,
    /** `elapsedRealtime` now, to show the last write's age. */
    val elapsedNow: Long,
    val ledger: LightsLedger,
    val problems: List<Problem>,
    /** For the bug report: a preset the player named shows its id. */
    val hidePresetNames: Boolean = false,
)

/** The text Copy lights diagnostics puts on the clipboard. */
object LightsDiagnostics {
    fun text(d: LightsDiagnosticsData): String = buildString {
        fun section(title: String) = append("\n== ").append(title).append(" ==\n")
        fun line(name: String, value: Any?) = append(name).append(": ").append(value ?: "unknown").append('\n')

        val st = d.state
        val s = st.settings
        fun presetName(p: Preset) = if (d.hidePresetNames && !p.builtIn) p.id else p.name
        append("Voimathor lights diagnostics\n")
        line("App version", d.about?.appVersion)
        line("Android", d.about?.android)
        line("Model", d.about?.model)

        section("Settings")
        line("Supported", yesNo(st.supported))
        line("Manage lights", onOff(s.manage))
        line("Effect", s.look.effect.label)
        line("Colors", if (s.look.same) "Same for both" else "Each stick")
        line("Left", s.look.left.hex)
        line("Right", s.look.right.hex)
        line("Speed", s.look.speed.label)
        line("While charging", s.look.whileCharging.label)
        line("While gaming", s.inGame.label)
        line("Flash when a clip is saved", onOff(s.flashOnReplaySave))
        line("Selected preset", st.selected?.let(::presetName) ?: "Custom")
        line("Own presets", s.presets.joinToString(", ", transform = ::presetName).ifEmpty { "none" })

        section("Device now")
        line(LightSettings.KEY_ENABLED, d.now.sticks)
        line(LightSettings.KEY_COLOR, d.now.colour)
        line(LightSettings.KEY_BRIGHTNESS, d.now.brightness)
        line("Brightness", percent(d.now.brightnessPercent))

        section("Running")
        line("In effect", inEffect(st.inEffect))
        line("Why", st.inEffect.line ?: "The global look")
        line("Helper", helper(st.helper))
        line("Frame rate", d.player?.let { "${it.fps} a second" })
        line("Last write", d.player?.let { p -> p.lastWriteAt?.let { "${(d.elapsedNow - it) / 1000} s ago" } ?: "none" })
        line("Settings writes in the last minute", d.player?.writesLastMinute)
        line("Moving frames go to", d.player?.let { if (it.chip) "the light chip" else "the settings" })
        line("Problem now", st.problem ?: "none")

        section("Ledger")
        if (d.ledger.isEmpty) append("empty\n")
        if (d.ledger.colourRecorded) line("Color before", d.ledger.colourBefore ?: "absent")
        d.ledger.brightnessBeforeDim?.let { line("Brightness before", it) }
        d.ledger.sticksOwed?.let { line("Sticks before", if (it == Sticks.BOTH) "on" else it.name.lowercase()) }

        section("Problems")
        if (d.problems.isEmpty()) append("none\n")
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        for (p in d.problems) append(format.format(Date(p.at))).append("  ").append(p.text).append('\n')
    }

    /** `lights`: the debug receiver's state line. */
    fun stateLine(st: LightsState, player: PlayerStats?): String = listOf(
        "manage=${st.manage}",
        "inEffect=${inEffect(st.inEffect)}",
        "why=${st.inEffect.line ?: "-"}",
        "selected=${st.selected?.name ?: "Custom"}",
        "sticks=${st.sticksOn}",
        "brightness=${st.brightness}",
        "helper=${helper(st.helper)}",
        "fps=${player?.fps}",
        "lastWrite=${player?.lastWriteAt}",
        "writesLastMinute=${player?.writesLastMinute}",
        "chip=${player?.chip}",
        "problem=${st.problem}",
    ).joinToString(" ")

    private fun inEffect(e: InEffect) = when (e) {
        InEffect.SticksOff -> "sticks off"
        InEffect.ThorsOwn -> "Thor's own colors"
        is InEffect.Playing -> e.look.effect.label + (if (e.beat) ", battery beat" else "") +
            (if (e.look.effect.usesColours) " ${e.look.colours.keyValue}" else "")
    }

    private fun helper(h: HelperStatus) = when (h) {
        HelperStatus.Stopped -> "stopped"
        HelperStatus.Starting -> "starting"
        is HelperStatus.Up -> "up (connection ${h.connection})"
        is HelperStatus.NotRunning -> "not running: ${h.message}"
    }

    private fun onOff(b: Boolean) = if (b) "on" else "off"
    private fun yesNo(b: Boolean) = if (b) "yes" else "no"
}
