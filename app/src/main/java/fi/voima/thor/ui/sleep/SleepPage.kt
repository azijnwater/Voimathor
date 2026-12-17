package fi.voima.thor.ui.sleep

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.History
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.sleep.AppStatus
import fi.voima.thor.sleep.LidChange
import fi.voima.thor.sleep.LogKind
import fi.voima.thor.sleep.SleepApps
import fi.voima.thor.sleep.SleepSession
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.SleepStatus
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.duration
import fi.voima.thor.ui.fmt1
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.focusOnReturn
import androidx.compose.ui.Modifier
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class SubPage(val title: String) { CONDITIONS("Conditions"), APPS("Apps & sync"), BATTERY("Battery drain"), ACTIVITY("Activity") }

/** What the page polls every 3 s, off the main thread. */
private data class Polled(val status: SleepStatus?, val standalone: Boolean)

/**
 * "Sleep": when to sleep, what happens during sleep, the lid, apps and sync, then the sleep history (battery drain
 * and activity). A short top level with summaries; detail opens as sub-pages (B goes back). Settings are [VoimaSleep]'s own store; each setter applies its own side effects.
 */
@Composable
fun SleepPage(@Suppress("UNUSED_PARAMETER") core: VoimaCore) {
    val ctx = LocalContext.current
    val s by remember { VoimaSleep.settings(ctx) }.collectAsState()
    var polled by remember { mutableStateOf(Polled(null, VoimaSleep.standaloneInstalled(ctx))) }
    var child by fi.voima.thor.ui.rememberChild()
    val sub = SubPage.entries.find { it.name == child }

    // Device and app state is slow to read (root, other apps): poll it off the main thread while the page is visible.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            VoimaSleep.pageShown(ctx)
            try {
                while (true) {
                    polled = withContext(Dispatchers.IO) {
                        Polled(runCatching { VoimaSleep.status(ctx) }.getOrNull() ?: polled.status, VoimaSleep.standaloneInstalled(ctx))
                    }
                    delay(3_000)
                }
            } finally {
                VoimaSleep.pageHidden(ctx)
            }
        }
    }
    val status = polled.status

    when (sub) {
        null -> TopLevel(s, status, polled.standalone, { polled = polled.copy(status = status?.copy(pendingRestore = null)) }) { child = it.name }
        SubPage.CONDITIONS -> Conditions(s) { child = null }
        SubPage.APPS -> AppsAndSync(s, status) { child = null }
        SubPage.BATTERY -> Battery(status) { child = null }
        SubPage.ACTIVITY -> Activity(status) { child = null }
    }
}

@Composable
private fun TopLevel(s: SleepSettings, status: SleepStatus?, standalone: Boolean, dismissed: () -> Unit, open: (SubPage) -> Unit) {
    val ctx = LocalContext.current
    val otherPowerApp = remember { VoimaPower.standaloneInstalled(ctx) }
    val power = remember { VoimaPower.of(ctx) }
    val powerState by power.state.collectAsState()
    val saveOn = powerState.settings.lowerClocksAsleep && !otherPowerApp

    if (standalone) {
        Section("") {
            SettingRow("Another sleep app is installed", "Uninstall it to let Voimathor manage sleep") { StatusDot(Status.WARN) }
        }
    }
    Section("") {
        ToggleRow("Manage sleep", s.enabled, null) { v ->
            VoimaSleep.setEnabled(ctx, v)?.let { toast(ctx, it) }
        }
        status?.pendingRestore?.let { pending ->
            SettingRow("Some settings were not restored after wake", pending) { StatusDot(Status.WARN) }
            SettingRow("Dismiss", onClick = {
                VoimaSleep.forgetPendingRestore(ctx)
                dismissed()
            })
        }
    }

    Section("When to sleep") {
        ChoiceRow(
            "Sleep after",
            null,
            SleepSettings.DELAYS_MS,
            s.delayMs.takeIf { it in SleepSettings.DELAYS_MS },
            ::delayLabel,
        ) { ms ->
            if (!VoimaSleep.setDelay(ctx, ms)) {
                toast(ctx, "Allow alarms for Voimathor, then pick it again.")
                openSettings(ctx, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")))
            }
        }
        NavRow("Conditions", conditionSummary(s), modifier = Modifier.focusOnReturn(SubPage.CONDITIONS.name)) { open(SubPage.CONDITIONS) }
    }

    Section("During sleep") {
        val root = status?.capabilities?.root != false
        val needsRoot = if (root) null else "The Thor's built-in root isn't answering, see System > Access & setup"
        ToggleRow("Turn off Wi-Fi", s.wifiOff, needsRoot, enabled = root) { v -> VoimaSleep.setWifiOff(ctx, v) }
        ToggleRow("Turn off Bluetooth", s.bluetoothOff, needsRoot, enabled = root) { v -> VoimaSleep.setBluetoothOff(ctx, v) }
        if (status?.capabilities?.batterySaverControl == true) {
            ToggleRow("Enable Battery Saver", s.batterySaverOn, null) { v -> VoimaSleep.setBatterySaverOn(ctx, v) }
        }
        ToggleRow(
            "Lower clocks",
            saveOn,
            if (otherPowerApp) "Not available while another power app is installed" else null,
            enabled = !otherPowerApp,
        ) { v -> power.setLowerClocksAsleep(v) }
    }

    LidSection(s, status)

    Section("") {
        val apps = listOf(s.syncthing, s.basicSync).count { it }
        NavRow(SubPage.APPS.title, null, icon = Icons.Rounded.Apps, value = if (apps == 0) "None" else "$apps on", modifier = Modifier.focusOnReturn(SubPage.APPS.name)) { open(SubPage.APPS) }
    }

    Section("Sleep history") {
        NavRow(
            SubPage.BATTERY.title,
            status?.battery?.averages?.let { "Average over the last 7 days" },
            icon = Icons.Rounded.BatteryStd,
            value = status?.battery?.averages?.drainPerHour?.let { "${percent(it, 2)}/h" },
            modifier = Modifier.focusOnReturn(SubPage.BATTERY.name),
        ) { open(SubPage.BATTERY) }
        NavRow(
            SubPage.ACTIVITY.title,
            null,
            icon = Icons.Rounded.History,
            value = status?.lastLogAt?.takeIf { it > 0 }?.let(::ago),
            modifier = Modifier.focusOnReturn(SubPage.ACTIVITY.name),
        ) { open(SubPage.ACTIVITY) }
    }
}

/** The Conditions row's line: every rule that is on, or "Any time". */
internal fun conditionSummary(s: SleepSettings): String = listOfNotNull(
    "battery below ${percent(s.batteryBelow)}".takeIf { s.batteryCondition },
    "not charging".takeIf { s.notChargingOnly },
    "${clock(s.fromMinute)} to ${clock(s.untilMinute)}".takeIf { s.timeCondition },
).joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { "Any time" }

/**
 * Shown only when the lid sensor is found (section 11). "Stay asleep with the lid closed" now covers the undocked and
 * power-button cases too, so those switches are gone.
 */
@Composable
private fun LidSection(s: SleepSettings, status: SleepStatus?) {
    val ctx = LocalContext.current
    val caps = status?.capabilities ?: return
    if (!caps.lidFound) {
        if (caps.isThor) {
            Section("Lid") {
                SettingRow("Lid sensor not found", "Turn off Force SELinux in the Thor's settings") { StatusDot(Status.WARN) }
            }
        }
        return
    }
    Section("Lid") {
        ToggleRow("Stay asleep with the lid closed", s.lidStayAsleep, null) { v ->
            if (VoimaSleep.setLidProtection(ctx, v) == LidChange.NO_SENSOR) toast(ctx, "Lid sensor not found.")
        }
        if (caps.chargingSeparationControl) {
            ToggleRow("Charge with the lid closed", s.lidCharge, null) { v -> VoimaSleep.setLidCharge(ctx, v) }
        }
    }
}

// ---- Conditions ------------------------------------------------------------------------------------------------

@Composable
private fun Conditions(s: SleepSettings, back: () -> Unit) {
    val ctx = LocalContext.current
    SubPageHeader("Sleep", SubPage.CONDITIONS.title, back)
    Section("Battery") {
        ToggleRow("Only below a battery level", s.batteryCondition) { v -> VoimaSleep.setBatteryCondition(ctx, v) }
        if (s.batteryCondition) {
            Stepper(
                "Battery below",
                percent(s.batteryBelow),
                onDec = { VoimaSleep.setBatteryBelow(ctx, s.batteryBelow - 5) },
                onInc = { VoimaSleep.setBatteryBelow(ctx, s.batteryBelow + 5) },
            )
        }
        ToggleRow("Only when not charging", s.notChargingOnly) { v -> VoimaSleep.setNotChargingOnly(ctx, v) }
    }
    Section("Time") {
        ToggleRow("Only at certain times", s.timeCondition) { v -> VoimaSleep.setTimeCondition(ctx, v) }
        if (s.timeCondition) {
            Stepper(
                "From",
                clock(s.fromMinute),
                onDec = { VoimaSleep.setFrom(ctx, stepMinutes(s.fromMinute, -1)) },
                onInc = { VoimaSleep.setFrom(ctx, stepMinutes(s.fromMinute, +1)) },
            )
            Stepper(
                "Until",
                clock(s.untilMinute),
                onDec = { VoimaSleep.setUntil(ctx, stepMinutes(s.untilMinute, -1)) },
                onInc = { VoimaSleep.setUntil(ctx, stepMinutes(s.untilMinute, +1)) },
            )
        }
    }
}

// ---- Apps and sync -----------------------------------------------------------------------------------------------

private enum class SleepAppRow(val title: String) { SYNCTHING("Syncthing-Fork"), BASICSYNC("BasicSync") }

@Composable
private fun AppsAndSync(s: SleepSettings, status: SleepStatus?, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    SubPageHeader("Sleep", SubPage.APPS.title, back)
    val apps = status?.apps
    val rows = if (apps == null) emptyList() else listOf(
        Triple(SleepAppRow.SYNCTHING, apps.syncthing, s.syncthing),
        Triple(SleepAppRow.BASICSYNC, apps.basicSync, s.basicSync),
    )
    val installed = rows.filter { it.second.installed }
    Section("Apps") {
        if (apps == null) Txt("Checking…", style = VoimaType.Muted)
        installed.forEach { (row, a, on) ->
            AppToggle(row.title, a, on) { v ->
                scope.launch {
                    val error = withContext(Dispatchers.IO) {
                        when (row) {
                            SleepAppRow.SYNCTHING -> VoimaSleep.setSyncthing(ctx, v)
                            SleepAppRow.BASICSYNC -> VoimaSleep.setBasicSync(ctx, v)
                        }
                    }
                    when {
                        error != null -> toast(ctx, error)
                        v && row == SleepAppRow.SYNCTHING -> toast(ctx, SleepApps.SYNCTHING_TOAST)
                    }
                }
            }
            val choices = apps?.syncthingChoices.orEmpty()
            if (row == SleepAppRow.SYNCTHING && choices.size > 1) {
                ChoiceRow(
                    "Which Syncthing-Fork",
                    null,
                    choices,
                    choices.firstOrNull { it.packageName == apps?.syncthingPick },
                    { it.label },
                ) { c -> VoimaSleep.setSyncthingPackage(ctx, c.packageName) }
            }
        }
        val missing = rows.filter { !it.second.installed }.map { it.first.title }
        if (missing.isNotEmpty()) {
            Txt((if (installed.isEmpty()) "Works with " else "Also works with ") + "${missing.joinToString()}.", style = VoimaType.Muted)
        }
    }
    val syncReady = apps?.syncReady == true
    Section("Sync") {
        // It can always be turned off; turning it on needs BasicSync 3.19 or newer, on.
        ToggleRow("Sync before sleep and after wake", s.syncAroundSleep, null, enabled = syncReady || s.syncAroundSleep) { v ->
            scope.launch {
                withContext(Dispatchers.IO) { VoimaSleep.setSyncAroundSleep(ctx, v) }?.let { toast(ctx, it) }
            }
        }
        if (!syncReady && apps != null) Txt(syncNeeds(apps.basicSync, s.basicSync), style = VoimaType.Muted)
    }
}

/** Why sync around sleep can't be turned on yet, naming what is missing: the app, its version, or its switch. */
internal fun syncNeeds(basicSync: AppStatus, on: Boolean): String = when {
    !basicSync.installed -> "Needs BasicSync 3.19 or newer, which is not installed."
    !on -> "Turn on BasicSync above first."
    else -> "Needs BasicSync 3.19 or newer; ${basicSync.version?.let { "version $it" } ?: "an older version"} is installed."
}

/** An app the owner has switched on can always be switched off, even while it isn't answering. */
@Composable
private fun AppToggle(title: String, a: AppStatus, on: Boolean, onChange: (Boolean) -> Unit) {
    ToggleRow(
        title,
        on,
        listOfNotNull("Paused while asleep", a.state).joinToString(" · "),
        enabled = a.usable || on,
        onChange = onChange,
    )
}

// ---- Battery -----------------------------------------------------------------------------------------------------

@Composable
private fun Battery(status: SleepStatus?, back: () -> Unit) {
    val ctx = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    var cleared by remember { mutableStateOf(false) }
    SubPageHeader("Sleep", SubPage.BATTERY.title, back)
    val b = status?.battery
    if (b == null) {
        Section("") { Txt("Reading the battery…", style = VoimaType.Muted) }
        return
    }
    Section("While asleep, last 7 days") {
        val a = b.averages
        if (a == null) {
            Txt("Shows up after a sleep of 3 hours or more without charging.", style = VoimaType.Muted)
        } else {
            SettingRow(
                "Average drain",
                listOfNotNull("${percent(a.drainPerHour, 2)} an hour", a.mahPerHour?.let { "${fmt1(it)} mAh an hour" }).joinToString(" · "),
            )
            a.deepSleepPercent?.let { SettingRow("Deep sleep", "${percent(it)} of the time") }
            SettingRow("Best and worst", "${percent(a.bestPerHour, 2)} to ${percent(a.worstPerHour, 2)} an hour")
            SettingRow("Measured sleep", duration(a.measuredMs))
            SettingRow(
                "Standby time",
                listOfNotNull(
                    a.hoursFromNow?.let { "${hours(it)} from now" },
                    a.hoursFromFull?.let { "${hours(it)} from full" },
                ).joinToString(" · ").ifEmpty { "Not enough data yet" },
            )
            Txt(
                "From ${a.sessions} ${if (a.sessions == 1) "sleep" else "sleeps"} of 3 hours or more without charging. Estimates only.",
                style = VoimaType.Muted,
            )
        }
    }
    Section("Now") {
        SettingRow(
            "Charge",
            listOfNotNull(
                b.precisePercent?.let { percent(it) } ?: b.percent?.let(::percent),
                b.chargeMah?.let { mah -> b.capacityMah?.let { "$mah of about $it mAh" } ?: "$mah mAh" },
            ).joinToString(" · ").ifEmpty { "Unknown" },
        )
        SettingRow("Battery health", b.healthPercent?.let { "${percent(it)} of its design capacity" } ?: "Not reported")
    }
    b.last?.let { last -> LastSleep(last) }
    Section("") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cleared) {
                Txt("Battery history cleared.", style = VoimaType.Muted)
            } else if (confirmClear) {
                PrimaryButton("Clear it") {
                    VoimaSleep.clearBatteryHistory(ctx)
                    cleared = true
                }
                SecondaryButton("Keep it") { confirmClear = false }
            } else {
                SecondaryButton("Clear battery history") { confirmClear = true }
            }
        }
    }
}

@Composable
private fun LastSleep(last: SleepSession) {
    Section("Last sleep") {
        SettingRow("When", "${dateTime(last.startedAt)}, for ${duration(last.durationMs)}")
        SettingRow(
            "Battery",
            buildString {
                append("${percent(last.startPercent)} to ${percent(last.endPercent)}")
                if (!last.charged) {
                    last.drainPercent.takeIf { it > 0 }?.let { append(", used ${percent(it)}") }
                    last.drainMah?.let { append(" (${it.toInt()} mAh)") }
                }
            },
        )
        last.drainPerHour?.let {
            SettingRow("Drain", "${percent(it, 2)} an hour" + if (last.notCountedReason != null) " · not in the 7-day average" else "")
        }
        last.deepSleepPercent?.let { SettingRow("Deep sleep", "${percent(it)} of the time") }
        if (last.falseWakes > 0) SettingRow("Woke with the lid closed", "${last.falseWakes} times, sent back to sleep")
        last.notCountedReason?.let { Txt(it, style = VoimaType.Muted) }
    }
}

// ---- Activity ----------------------------------------------------------------------------------------------------

@Composable
private fun Activity(status: SleepStatus?, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var copying by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(setOf<Long>()) }
    SubPageHeader("Sleep", SubPage.ACTIVITY.title, back)
    Section("Recent") {
        val groups = status?.log.orEmpty()
        if (status == null) Txt("Reading…", style = VoimaType.Muted)
        else if (groups.isEmpty()) Txt("Nothing yet. Turn the screen off once and come back.", style = VoimaType.Muted)
        groups.forEach { g ->
            val open = g.startedAt in expanded
            // Focusable so the D-pad walks the list; pressing shows every step in full, or folds them again.
            SettingRow(
                "${kindLabel(g.kind)} · ${dateTime(g.startedAt)}",
                if (open) null else activityPreview(g.steps),
                onClick = { expanded = if (open) expanded - g.startedAt else expanded + g.startedAt },
            )
            if (open) Txt(g.steps.joinToString("\n"), Modifier.padding(bottom = 8.dp), style = VoimaType.Muted)
        }
    }
    Section("Diagnostics") {
        SettingRow("Copy diagnostics", onClick = {
            if (!copying) {
                copying = true
                scope.launch {
                    val text = withContext(Dispatchers.IO) { runCatching { VoimaSleep.diagnostics(ctx) }.getOrElse { "Diagnostics failed: $it" } }
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor sleep diagnostics", text))
                    toast(ctx, "Diagnostics copied.")
                    copying = false
                }
            }
        }) { ActionPill(if (copying) "Copying…" else "Copy") }
    }
}

/** A folded log group: its first step and how many more a press shows. */
internal fun activityPreview(steps: List<String>): String = when (steps.size) {
    0 -> "No steps"
    1 -> steps[0]
    else -> "${steps[0]}\n${steps.size - 1} more. Press to show all."
}

private fun kindLabel(kind: LogKind): String = when (kind) {
    LogKind.SLEEP -> "Sleep"
    LogKind.WAKE -> "Wake"
    LogKind.LID -> "Lid"
    LogKind.RECOVERY -> "Recovery"
    LogKind.SYSTEM -> "System"
}

// ---- Formatting ------------------------------------------------------------------------------------------------

private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

private fun openSettings(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { toast(context, "Could not open Android's settings.") }
}

private fun delayLabel(ms: Long): String = when {
    ms == 0L -> "No wait"
    ms < 60_000L -> "${ms / 1000} s"
    ms < 3_600_000L -> "${ms / 60_000} min"
    else -> "1 hour"
}

/** Steps a clock time by 15 minutes, snapping to the quarter hour and wrapping round midnight. */
internal fun stepMinutes(minutes: Int, direction: Int): Int {
    val snapped = if (direction > 0) (minutes / 15 + 1) * 15 else ((minutes + 14) / 15 - 1) * 15
    return snapped.mod(24 * 60)
}

private fun clock(minutes: Int) = String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)


private fun hours(h: Double): String = duration((h * 3_600_000).toLong())

private fun dateTime(ms: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(ms))

private fun ago(ms: Long): String {
    val minutes = ((System.currentTimeMillis() - ms) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 48 * 60 -> "${minutes / 60} h ago"
        else -> "${minutes / (24 * 60)} days ago"
    }
}
