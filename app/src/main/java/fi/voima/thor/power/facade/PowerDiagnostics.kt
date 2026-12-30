package fi.voima.thor.power.facade

import fi.voima.thor.ui.mhz
import fi.voima.thor.ui.khzAsMhz
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.celsius
import fi.voima.thor.core.ProblemLog
import fi.voima.thor.core.About
import fi.voima.thor.core.Problem
import fi.voima.thor.power.auto.AutoLog
import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.auto.FrameGenText
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.Ledger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** What diagnostics reads from Android and the device when it is copied. */
interface DiagnosticsReads {
    fun about(): About
    /** PServer answers as root; null when unknown. */
    fun rootUp(): Boolean?
    fun now(tables: Tables?): DeviceNow
}

/** The state read now: caps, governors, GPU levels, online cores, fan mode, duty and power state. Null is unreadable. */
data class DeviceNow(
    val capsKhz: Map<Int, String?>,
    val governors: Map<Int, String?>,
    val gpuMaxLevel: String?,
    val gpuMinLevel: String?,
    val online: String?,
    val fanMode: String?,
    val duty: String?,
    val fanState: String?,
) {
    companion object {
        fun read(fs: SysFs, tables: Tables, fanMode: String?): DeviceNow {
            val gpuDir = tables.gpu?.dir ?: ThorLayout.GPU
            val gpuMaxPath = "$gpuDir/max_pwrlevel"
            val gpuMinPath = "$gpuDir/min_pwrlevel"
            val paths = buildList(tables.policies.size * 2 + 5) {
                for (p in tables.policies) {
                    add("${p.dir}/scaling_max_freq")
                    add("${p.dir}/scaling_governor")
                }
                add(gpuMaxPath)
                add(gpuMinPath)
                add(ThorLayout.CPU_ONLINE)
                add(FanNodes.DUTY)
                add(FanNodes.STATE)
            }
            val values = fs.readAll(paths)
            return DeviceNow(
                capsKhz = tables.policies.associate { it.id to values["${it.dir}/scaling_max_freq"] },
                governors = tables.policies.associate { it.id to values["${it.dir}/scaling_governor"] },
                gpuMaxLevel = values[gpuMaxPath],
                gpuMinLevel = values[gpuMinPath],
                online = values[ThorLayout.CPU_ONLINE],
                fanMode = fanMode?.trim(),
                duty = values[FanNodes.DUTY],
                fanState = values[FanNodes.STATE],
            )
        }
    }
}

data class DiagnosticsData(
    val about: About?,
    val state: PowerState,
    val rootUp: Boolean?,
    val ledger: Ledger,
    val now: DeviceNow?,
    val problems: List<Problem>,
    /** What lies behind the problem now, one line per value that didn't take. */
    val problemDetail: String? = null,
    /**
     * For the bug report: name a game in front only when it has its own settings; any other is "a game". A saved setup shows
     * its id, since the player typed its name.
     */
    val nameOnlySavedGames: Boolean = false,
    /** How Auto's last game went, also after it closed. */
    val autoLog: AutoLog? = null,
)

/** The text Copy power diagnostics puts on the clipboard. */
object PowerDiagnostics {
    fun text(d: DiagnosticsData): String = buildString {
        fun section(title: String) = append("\n== ").append(title).append(" ==\n")
        fun line(name: String, value: Any?) = append(name).append(": ").append(value ?: "unknown").append('\n')

        val st = d.state
        val s = st.settings
        val onlySaved = d.nameOnlySavedGames
        fun gameName(pkg: String) = if (!onlySaved || pkg in s.games) pkg else "a game"
        append("Voimathor power diagnostics\n")
        line("App version", d.about?.appVersion)
        line("Android", d.about?.android)
        line("Model", d.about?.model)
        line("SoC", d.about?.soc)

        section("Status")
        line("Blocked", st.blocked?.name?.lowercase() ?: "no")
        line("Helper", helper(st.helper))
        line("PServer", d.rootUp?.let { if (it) "up" else "down" })
        line("Mode in effect", modeName(st.modeInEffect))
        line("Why", st.source?.name?.lowercase() ?: "not running")
        line("GPU controlled by", st.gpuTaker?.let { "DroidDeck (${it.name.lowercase()}), left alone" } ?: "Voimathor, or nobody while power is off")
        line("Problem now", st.problem ?: "none")
        if (st.problem != null) d.problemDetail?.lines()?.forEach { append("  ").append(it).append('\n') }

        section("Settings")
        line("Manage power", onOff(s.manage))
        line("Mode", s.mode.name)
        line("Frame target", s.frameShare.name)
        line("Priority", s.priority.name)
        line("Park big cores", onOff(s.park))
        line("Power limit", wattLimit(s.wattLimit))
        line("Custom limits", limits(s.customLimits))
        line("Custom governor", s.customGovernor.name)
        line("Selected setup", s.selectedSetup?.let { id -> if (onlySaved) id else s.setups.firstOrNull { it.id == id }?.name ?: id } ?: "none")
        line("Lower clocks while asleep", onOff(s.lowerClocksAsleep))
        line("Fan mode", s.fanMode?.name ?: "not managed")
        line("Fan style", s.fanStyle.name)
        line("Fan curve", s.fanCurve.joinToString(", ") { "${celsius(it.tempC)} ${percent(it.percent)}" })
        line("Fan shift", percent(s.fanShift))
        line("Hold temperature", celsius(s.holdTempC))
        line("Fan slider", "${percent(s.fanSlider)}, ${onOff(s.fanSliderOn)}")
        line("Per-game settings", onOff(s.perGame))
        line("Banner", onOff(s.banner))
        line("Overlay", onOff(s.overlay))
        line("Overlay elements", s.overlayElements.joinToString(",") { it.name })
        line("Overlay layout", s.overlayLayout.name)
        line("Overlay size", percent(s.overlaySize))
        line("Overlay opacity", percent(s.overlayOpacity))
        line("Overlay position", s.overlayPosition?.let { "${it.x}, ${it.y}" } ?: "default")
        line("Quick menu", onOff(s.quickMenu))
        line("Button shortcut", s.shortcut.joinToString("+").ifEmpty { "none" })
        line("Usage access", yesNo(st.grants.usageAccess))
        line("Overlay permission", yesNo(st.grants.overlay))

        section("Saved setups")
        if (s.setups.isEmpty()) append("None\n")
        s.setups.forEach { line(if (onlySaved) "Setup" else it.name, "${limits(it.limits)} (${it.id})") }

        section("Tables")
        val t = st.tables
        if (t == null) append("Not read\n")
        t?.policies?.forEach { p ->
            line("policy${p.id}", "cpus ${p.cpus.joinToString(",")}; ${p.freqsKhz.joinToString(" ")} kHz; governors ${p.governors.joinToString(" ")}")
        }
        t?.let { line("GPU", it.gpu?.let { g -> "${g.dir}; " + g.freqsHz.indices.joinToString(", ") { i -> "$i ${khzAsMhz(g.khz(i))}" } } ?: "not read") }
        t?.let { line("Possible cores", it.possible.joinToString(",")) }

        section("Read now")
        val n = d.now
        if (n == null) append("Not read\n")
        n?.capsKhz?.forEach { (id, khz) -> line("policy$id", "max ${khz ?: "unreadable"} kHz, governor ${n.governors[id] ?: "unreadable"}") }
        n?.let {
            line("GPU max_pwrlevel", it.gpuMaxLevel)
            line("GPU min_pwrlevel", it.gpuMinLevel)
            line("Online cores", it.online)
            line("fan_mode", it.fanMode)
            line("Fan duty", it.duty)
            line("Fan state", it.fanState)
        }

        section("Ledger")
        val l = d.ledger
        if (l.isEmpty) append("Empty\n") else {
            line("Governors before", l.governors.entries.joinToString(", ") { "policy${it.key} ${it.value}" }.ifEmpty { "none" })
            line("Frame caps on", l.framePackages.sorted().map(::gameName).joinToString(", ").ifEmpty { "none" })
            line("Fan driven", if (l.fanDriven) "yes, fan_mode before ${l.fanBefore ?: "unreadable"}" else "no")
            line("AYN performance mode to put back", l.perfModeBefore?.let { "performance_mode $it" } ?: "none")
            line("Controller layout to put back", l.layout?.before?.name ?: "none")
            line("Cores offline", l.offlineCores.sorted().joinToString(",").ifEmpty { "none" })
        }

        section("Game and Auto")
        line("Game in front", st.game?.let(::gameName) ?: "none")
        val a = st.auto
        if (a == null) line("Auto", "no session") else {
            line("Auto session", if (onlySaved) gameName(a.pkg) else "${a.pkg} (${a.key})")
            line("GPU level", "${a.gpuLevel}${a.gpuMhz?.let { ", ${mhz(it)}" }.orEmpty()}")
            line("Big core parked", yesNo(a.parked))
            line("Cooling", yesNo(a.cooling))
            line("Not rendering", yesNo(a.notRendering))
            line("Held by the power limit", yesNo(a.powerLimited))
            line("Frame generation", frameGen(a, hideOverlay = onlySaved))
            line("Frame cap", if (a.capHalves) "off, or being checked: it can hold this game at half its speed" else if (a.capLifted) "off for frame generation" else "${a.target.fps} fps")
        }
        line("Holding", st.desired?.let { w -> w.copy(frameCaps = w.frameCaps.mapKeys { gameName(it.key) }) } ?: "nothing")

        section("Auto's last game")
        val played = d.autoLog?.lines { pkg, key -> if (onlySaved) gameName(pkg) else key }.orEmpty()
        if (played.isEmpty()) append("None since Voimathor started\n")
        played.forEach { (name, value) -> line(name, value) }

        section("Frame target")
        val own = st.game?.takeIf { s.perGame }?.let { s.games[it] }?.share
        line("Saved", FrameTarget.name(own ?: s.frameShare) + if (own != null) " (game's own)" else "")
        line("Running", "${st.frameTarget.label} at ${st.frameTarget.screenHz} Hz")
        line("Screen rate", st.screenHz?.let { "$it Hz" })
        line("Offered", st.offers.joinToString(", ") { it.label }.ifEmpty { "none" })

        section("Per-game settings")
        if (s.games.isEmpty()) append("None\n")
        s.games.values.forEach { line(it.pkg, game(it)) }

        section("Last ${ProblemLog.LIMIT} problems")
        if (d.problems.isEmpty()) append("None\n")
        d.problems.forEach { p ->
            append(time(p.at)).append(' ').append(p.text).append('\n')
            p.detail?.lines()?.forEach { append("  ").append(it).append('\n') }
        }
    }

    /** "2x, 30 rendered, 60 handed over, in the game's layer"; "checking without the cap"; "not seen". */
    internal fun frameGen(a: AutoStatus, hideOverlay: Boolean = false): String {
        val g = a.frameGen ?: return if (a.capLifted && !a.capHalves) "checking without the cap" else "not seen"
        val where = when (g.source) {
            FrameGenSource.GAME_LAYER -> "in the game's layer"
            FrameGenSource.OVERLAY -> if (hideOverlay) "from another app's overlay" else "from overlay ${g.overlay}"
        }
        val drop = if (g.droppedPercent >= FrameGenText.DROP_NOTE_PERCENT) " (${g.droppedPercent}% dropped)" else ""
        return "${g.multiplier}x, ${g.realFps.roundToInt()} rendered, ${g.outputFps.roundToInt()} handed over$drop, $where" + if (a.countsOwn) ", target counts the game's own frames" else ""
    }

    private fun helper(h: HelperStatus) = when (h) {
        is HelperStatus.Up -> "up (connection ${h.connection})"
        HelperStatus.Starting -> "starting"
        HelperStatus.Stopped -> "stopped"
        is HelperStatus.NotRunning -> "not running: ${h.message}"
    }

    internal fun modeName(m: GameMode) = when (m) {
        is GameMode.Of -> m.mode.name
        is GameMode.Setup -> "setup ${m.id}"
        GameMode.Stock -> "STOCK"
    }

    private fun limits(l: Limits) = (l.cpuKhz.toSortedMap().map { "policy${it.key} ${it.value} kHz" } + listOfNotNull(l.gpuKhz?.let { "GPU $it kHz" }))
        .joinToString(", ").ifEmpty { "all at top" }

    private fun game(g: GameSettings) = listOfNotNull(
        g.mode?.let { "mode ${modeName(it)}" },
        g.fan?.let { "fan ${it.name}" },
        g.share?.let { "target ${it.name}" },
        g.park?.let { "park ${onOff(it)}" },
        g.priority?.let { "priority ${it.name}" },
        g.overlay?.let { "overlay ${if (it) "show" else "hide"}" },
        g.wattLimit?.let { "power limit ${wattLimit(it)}" },
        g.buttons?.let { "buttons ${it.name}" },
    ).joinToString(", ")

    private fun wattLimit(watts: Int) = if (watts == 0) "off" else "$watts W"
    private fun onOff(on: Boolean) = if (on) "on" else "off"
    private fun yesNo(yes: Boolean) = if (yes) "yes" else "no"
    private fun time(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))
}
