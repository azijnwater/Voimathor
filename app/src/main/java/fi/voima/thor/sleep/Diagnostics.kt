package fi.voima.thor.sleep

import fi.voima.thor.ui.percent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What this Thor can do for sleep. */
data class Capabilities(
    val root: Boolean,
    /** The lid sensor's node and how it was found, or null. */
    val lid: InputNode?,
    /** The node can be opened by the app (Force SELinux off). */
    val lidReadable: Boolean,
    val isThor: Boolean,
    val powerButton: InputNode?,
    val docked: Boolean,
    val batterySaverControl: Boolean,
    val chargingSeparationControl: Boolean,
) {
    /** Found and readable: the lid rows show and the lid options can be turned on. */
    val lidFound: Boolean get() = lid != null && lidReadable
}

/** The state of the things sleep changes, right now. Null is unreadable. */
data class SwitchStates(
    val wifi: Boolean?,
    val bluetooth: Boolean?,
    val batterySaver: Boolean?,
    val chargingSeparation: Boolean?,
    val location: Boolean? = null,
    val wifiScan: Boolean? = null,
    val bluetoothScan: Boolean? = null,
)

/** Everything the Sleep page polls. */
data class SleepStatus(
    val capabilities: Capabilities,
    val switches: SwitchStates,
    val apps: AppsStatus,
    val battery: BatteryView,
    /** Newest first. */
    val log: List<LogGroup>,
    val lastLogAt: Long?,
    /** "Wi-Fi, Syncthing-Fork" for "Some settings were not restored after wake", or null. */
    val pendingRestore: String?,
)

data class DiagnosticsData(
    val appVersion: String,
    val android: String,
    val model: String,
    val settings: SleepSettings,
    val capabilities: Capabilities,
    val switches: SwitchStates,
    /** Deep Doze and the two Doze constants as read now, or null. */
    val doze: String? = null,
    /** The app in front and whether its processes are frozen, as read now, or null. */
    val game: String? = null,
    val apps: AppsStatus,
    val record: CycleState,
    val battery: BatteryNow,
    val sessions: List<SleepSession>,
    val log: List<LogGroup>,
    /** Older activity log groups left out of [log]. */
    val logOmitted: Int = 0,
    /** For the bug report: name only the apps picked to pause; the game in front and any other is "an app". */
    val nameOnlyPickedApps: Boolean = false,
)

/** The text Copy diagnostics on the Sleep page puts on the clipboard. */
object Diagnostics {
    /** An app's package name. Versions and node paths don't match it. */
    private val PACKAGE = Regex("""\b[A-Za-z]\w*(?:\.[A-Za-z]\w*)+""")

    fun text(d: DiagnosticsData): String = buildString {
        fun section(title: String) = append("\n== ").append(title).append(" ==\n")
        fun line(name: String, value: Any?) = append(name).append(": ").append(value ?: "unknown").append('\n')

        val picked = d.settings.pausedApps
        fun named(text: String) =
            if (!d.nameOnlyPickedApps) text else PACKAGE.replace(text) { if (it.value in picked) it.value else "an app" }

        append("Voimathor sleep diagnostics\n")
        line("App version", d.appVersion)
        line("Android", d.android)
        line("Model", d.model)

        section("Settings")
        val s = d.settings
        line("Manage sleep", onOff(s.enabled))
        line("Turn off Wi-Fi", onOff(s.wifiOff))
        line("Turn off Bluetooth", onOff(s.bluetoothOff))
        line("Turn off location", onOff(s.locationOff))
        line("Turn on Battery Saver", onOff(s.batterySaverOn))
        line("Deep Doze", onOff(s.deepDoze))
        line("Pause the game", onOff(s.pauseGame))
        line("Pause other apps", s.pausedApps.sorted().joinToString().ifEmpty { "none" })
        line("Turn off at", if (s.powerOffAt > 0) percent(s.powerOffAt) else "never")
        line("Sleep after (ms)", s.delayMs)
        line("Only below a battery level", "${onOff(s.batteryCondition)}, below ${percent(s.batteryBelow)}")
        line("Only when not charging", onOff(s.notChargingOnly))
        line("Only at certain times", "${onOff(s.timeCondition)}, ${clock(s.fromMinute)} to ${clock(s.untilMinute)}")
        line("Go back to sleep if it wakes while closed", onOff(s.lidStayAsleep))
        line("Pause Direct Power Supply while closed", onOff(s.lidCharge))
        line("Syncthing-Fork", "${onOff(s.syncthing)}, pick ${s.syncthingPackage ?: "none"}")
        line("BasicSync", onOff(s.basicSync))
        line("Sync before sleep and after wake", onOff(s.syncAroundSleep))
        line("Tailscale", onOff(s.tailscale))
        line("Key Mapper", onOff(s.keyMapper))

        section("Capabilities")
        val c = d.capabilities
        line("Root", yesNo(c.root))
        line("Thor", yesNo(c.isThor))
        line("Lid sensor", c.lid?.let { "${it.path}, found by ${it.foundBy.name.lowercase()}, ${if (c.lidReadable) "readable" else "not readable"}" } ?: "not found")
        line("Power button", c.powerButton?.path ?: "not found")
        line("External display now", yesNo(c.docked))
        line("Battery Saver control", yesNo(c.batterySaverControl))
        line("Direct Power Supply control", yesNo(c.chargingSeparationControl))

        section("Now")
        line("Wi-Fi", d.switches.wifi?.let(::onOff))
        line("Bluetooth", d.switches.bluetooth?.let(::onOff))
        line("Location", d.switches.location?.let(::onOff))
        line("Wi-Fi scanning", d.switches.wifiScan?.let(::onOff))
        line("Bluetooth scanning", d.switches.bluetoothScan?.let(::onOff))
        line("Battery Saver", d.switches.batterySaver?.let(::onOff))
        line("Direct Power Supply", d.switches.chargingSeparation?.let(::onOff))
        line("Doze", d.doze)
        line("Game in front", d.game?.let(::named))

        section("Apps")
        line("Syncthing-Fork", app(d.apps.syncthing))
        line("Syncthing-Fork packages", d.apps.syncthingChoices.joinToString { it.packageName }.ifEmpty { "none" })
        line("Syncthing-Fork pick", d.apps.syncthingPick ?: "none")
        line("BasicSync", app(d.apps.basicSync))
        line("Sync ready", yesNo(d.apps.syncReady))
        line("Tailscale", app(d.apps.tailscale))
        line("Key Mapper", app(d.apps.keyMapper))

        section("Cycle record")
        line("Active", yesNo(d.record.active))
        line("Charging separation held by the lid", yesNo(d.record.separationHeld))
        if (d.record.changes.isEmpty()) append("No entries\n")
        d.record.changes.forEach { (item, change) ->
            val was = if (item == Item.GAME || item == Item.APPS) named(change.earlier) else change.earlier
            line(item.label, "$was -> ${change.setTo}")
        }
        line("Pending restore", Item.labels(d.record.pending).ifEmpty { "none" })

        section("Battery")
        val b = d.battery
        val cap = b.capacity
        line("Percent", b.percent)
        line("Charging", yesNo(b.charging))
        line("Charge (uAh)", b.chargeUah)
        line("Learned full (uAh)", b.fullUah)
        line("Design as read (uAh)", b.designRawUah)
        line("Design used (uAh)", cap.designUah)
        line("Design taken as 10x", yesNo(cap.designScaled))
        line("Capacity (uAh)", "${cap.capacityUah ?: "unknown"} from ${cap.source.text}")
        line("Precise percent", b.precisePercent?.let { "%.1f".format(Locale.US, it) })
        line("Health", b.healthPercent?.let { percent(it) } ?: "not reported")

        section("Last 5 sessions")
        if (d.sessions.isEmpty()) append("None\n")
        d.sessions.take(5).forEach { append(named(session(it))).append('\n') }

        section("Activity log")
        if (d.log.isEmpty()) append("Empty\n")
        if (d.logOmitted > 0) append("Newest ${d.log.size}; ${d.logOmitted} older left out\n")
        d.log.forEach { g ->
            append(time(g.startedAt)).append(' ').append(g.kind.name.lowercase()).append('\n')
            g.steps.forEach { append("  ").append(named(it)).append('\n') }
        }
    }

    private fun session(s: SleepSession) = buildString {
        append(time(s.startedAt)).append(", ").append(s.durationMs / 60_000).append(" min, ")
        append(percent(s.startPercent)).append(" to ").append(percent(s.endPercent))
        if (s.charged) append(", charged")
        if (s.falseWakes > 0) append(", ").append(s.falseWakes).append(" false wakes")
        s.deepSleepPercent?.let { append(", deep sleep ${percent(it)}") }
        s.drainMah?.let { append(", %.0f mAh".format(Locale.US, it)) }
        s.preciseDrainPercent?.let { append(", precise drain ${percent(it, 2)}") }
        s.wokenBy?.let { append(", ended by ").append(it) }
        append(if (s.counts) ", counts" else ", not counted")
    }

    private fun app(a: AppStatus) =
        if (!a.installed) "not installed" else listOfNotNull(a.version, a.state, if (a.usable) "usable" else "not usable").joinToString(", ")

    private fun onOff(on: Boolean) = if (on) "on" else "off"
    private fun yesNo(yes: Boolean) = if (yes) "yes" else "no"
    private fun clock(minute: Int) = "%02d:%02d".format(Locale.US, minute / 60, minute % 60)
    private fun time(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))
}
