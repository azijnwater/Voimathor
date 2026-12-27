package fi.voima.thor.ui.sleep

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Percent
import androidx.compose.material.icons.rounded.PowerOff
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.ui.Alignment
import fi.voima.thor.core.LocalLanguage
import fi.voima.thor.R
import fi.voima.thor.core.plural
import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import fi.voima.thor.core.ReportScrub
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.overlay.Toasts
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.History
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.sleep.AppStatus
import fi.voima.thor.sleep.BatteryView
import fi.voima.thor.sleep.LidChange
import fi.voima.thor.sleep.LogGroup
import fi.voima.thor.sleep.LogKind
import fi.voima.thor.sleep.SleepApps
import fi.voima.thor.sleep.SleepSession
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.SleepStatus
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.sleep.WakeCause
import fi.voima.thor.sleep.WokenBy
import fi.voima.thor.ui.EnglishLines
import fi.voima.thor.ui.components.dropsIn
import fi.voima.thor.ui.components.holdsFocus
import fi.voima.thor.ui.components.DropPill
import fi.voima.thor.ui.components.showAll
import fi.voima.thor.ui.power.AppToggles
import fi.voima.thor.ui.power.InstalledApp
import fi.voima.thor.ui.power.rememberInstalledApps
import fi.voima.thor.ui.NO_SETTINGS_PAGE
import fi.voima.thor.ui.duration
import fi.voima.thor.ui.fmt1
import fi.voima.thor.ui.openOther
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.focusOnReturn
import androidx.compose.ui.Modifier
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.DangerButton
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.setup.EmptySpot
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.SealWear
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class SubPage(@StringRes private val titleRes: Int) {
    BATTERY(R.string.battery_drain), ACTIVITY(R.string.activity);

    val title: String get() = str(titleRes)
}

/** What the page polls every 3 s, off the main thread. */
private data class Polled(val status: SleepStatus?, val standalone: Boolean)

/**
 * "Sleep": when to sleep and its conditions, what happens during sleep, the lid, apps and sync, then the sleep history.
 * Every setting is on this page; only the history (battery drain and activity) opens as sub-pages (B goes back). Settings are [VoimaSleep]'s own store; each setter applies its own side effects.
 */
@Composable
fun SleepPage(@Suppress("UNUSED_PARAMETER") core: VoimaCore) {
    val ctx = LocalContext.current
    val s by remember { VoimaSleep.settings(ctx) }.collectAsState()
    var polled by remember { mutableStateOf(Polled(null, VoimaSleep.standaloneInstalled(ctx))) }
    var battery by remember { mutableStateOf<BatteryView?>(null) }
    var log by remember { mutableStateOf<List<LogGroup>?>(null) }
    var child by fi.voima.thor.ui.rememberChild()
    val sub = SubPage.entries.find { it.name == child }
    val subState = rememberUpdatedState(sub)

    // Device and app state is slow to read (root, other apps): poll only what the visible page needs, off the main thread.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            VoimaSleep.pageShown(ctx)
            try {
                snapshotFlow { subState.value }.collectLatest { current ->
                    while (true) {
                        when (current) {
                            null -> {
                                val next = withContext(Dispatchers.IO) {
                                    Polled(
                                        runCatching { VoimaSleep.status(ctx) }.getOrNull() ?: polled.status,
                                        VoimaSleep.standaloneInstalled(ctx),
                                    )
                                }
                                polled = next
                                next.status?.let {
                                    battery = it.battery
                                    log = it.log
                                }
                            }
                            SubPage.BATTERY -> {
                                withContext(Dispatchers.IO) { runCatching { VoimaSleep.batteryView(ctx) }.getOrNull() }
                                    ?.let { battery = it }
                            }
                            SubPage.ACTIVITY -> {
                                withContext(Dispatchers.IO) { runCatching { VoimaSleep.activityLog(ctx) }.getOrNull() }
                                    ?.let { log = it }
                            }
                        }
                        delay(3_000)
                    }
                }
            } finally {
                VoimaSleep.pageHidden(ctx)
            }
        }
    }
    val status = polled.status

    when (sub) {
        null -> TopLevel(s, status, polled.standalone, { polled = polled.copy(status = status?.copy(pendingRestore = null)) }) { child = it.name }
        SubPage.BATTERY -> Battery(battery) { child = null }
        SubPage.ACTIVITY -> Activity(log) { child = null }
    }
}

@Composable
private fun TopLevel(s: SleepSettings, status: SleepStatus?, standalone: Boolean, dismissed: () -> Unit, open: (SubPage) -> Unit) {
    val ctx = LocalContext.current
    val otherPowerApp = remember { VoimaPower.standaloneInstalled(ctx) }
    val power = remember { VoimaPower.of(ctx) }
    val powerState by power.state.collectAsState()
    val saveOn = powerState.settings.lowerClocksAsleep && !otherPowerApp
    var confirmForget by rememberSaveable { mutableStateOf(false) }

    if (standalone) {
        Section("") {
            SettingRow(str(R.string.another_sleep_app_is_installed), str(R.string.uninstall_it_to_let_voimathor_manage_sleep), icon = Icons.Rounded.Warning) { StatusDot(Status.WARN) }
        }
    }
    Section("") {
        ToggleRow(str(R.string.manage_sleep), s.enabled, null, icon = Icons.Rounded.Bedtime) { v -> VoimaSleep.setEnabled(ctx, v) }
        status?.pendingRestore?.let { pending ->
            SettingRow(str(R.string.some_settings_were_not_restored_after_wake), pending, icon = Icons.Rounded.Warning) { StatusDot(Status.WARN) }
            SettingRow(str(R.string.forget_pending_changes), onClick = {
                confirmForget = true
            }, icon = Icons.Rounded.DeleteSweep)
        }
    }
    if (confirmForget) {
        val cancelFocus = remember { FocusRequester() }
        Dialog(
            onDismissRequest = { confirmForget = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(
                Modifier
                    .holdsFocus { cancelFocus.requestFocus() }
                    .padding(horizontal = 24.dp)
                    .background(fi.voima.thor.ui.theme.Voima.Raised, RowShape)
                    .padding(24.dp)
                    .widthIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Txt(str(R.string.forget_pending_changes_2), style = fi.voima.thor.ui.theme.VoimaType.Heading)
                Txt(
                    str(R.string.voimathor_will_stop_trying_to_restore_these),
                    style = fi.voima.thor.ui.theme.VoimaType.Body,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                    SecondaryButton(str(R.string.cancel), Modifier.focusRequester(cancelFocus)) {
                        confirmForget = false
                    }
                    DangerButton(str(R.string.forget)) {
                        confirmForget = false
                        VoimaSleep.forgetPendingRestore(ctx)
                        dismissed()
                    }
                }
            }
            LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
        }
    }

    Section(str(R.string.when_to_sleep)) {
        ChoiceRow(
            str(R.string.sleep_after),
            null,
            SleepSettings.DELAYS_MS,
            s.delayMs.takeIf { it in SleepSettings.DELAYS_MS },
            ::delayLabel,
            icon = Icons.Rounded.Timer,
        ) { ms ->
            if (!VoimaSleep.setDelay(ctx, ms)) {
                toast(ctx, str(R.string.allow_alarms_for_voimathor_then_pick_it))
                openSettings(ctx, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")))
            }
        }
        Conditions(s)
    }

    Section(str(R.string.during_sleep)) {
        val root = status?.capabilities?.root != false
        val needsRoot = if (root) null else str(R.string.needs_system_access_see_system_permissions)
        ToggleRow(str(R.string.turn_off_wi_fi), s.wifiOff, needsRoot, enabled = root, icon = Icons.Rounded.WifiOff) { v -> VoimaSleep.setWifiOff(ctx, v) }
        ToggleRow(str(R.string.turn_off_bluetooth), s.bluetoothOff, needsRoot, enabled = root, icon = Icons.Rounded.BluetoothDisabled) { v -> VoimaSleep.setBluetoothOff(ctx, v) }
        ToggleRow(str(R.string.turn_off_location), s.locationOff, needsRoot, enabled = root, icon = Icons.Rounded.LocationOff) { v -> VoimaSleep.setLocationOff(ctx, v) }
        if (status?.capabilities?.batterySaverControl == true) {
            ToggleRow(str(R.string.enable_battery_saver), s.batterySaverOn, null, icon = Icons.Rounded.BatterySaver) { v -> VoimaSleep.setBatterySaverOn(ctx, v) }
        }
        ToggleRow(
            str(R.string.keep_apps_from_waking_it),
            s.deepDoze,
            needsRoot ?: str(R.string.messages_and_downloads_wait_until_you_wake_it),
            enabled = root,
            icon = Icons.Rounded.NightsStay,
        ) { v -> VoimaSleep.setDeepDoze(ctx, v) }
        ToggleRow(
            str(R.string.pause_the_game),
            s.pauseGame,
            needsRoot ?: str(R.string.freezes_the_game_in_front_so_it_cant_keep),
            enabled = root,
            icon = Icons.Rounded.PauseCircle,
        ) { v -> VoimaSleep.setPauseGame(ctx, v) }
        PauseApps(s.pausedApps, needsRoot)
        if (!Thor.isLite()) ToggleRow(
            str(R.string.slow_down_the_processor),
            saveOn,
            if (otherPowerApp) str(R.string.not_available_while_another_power_app_is) else null,
            enabled = !otherPowerApp,
            icon = Icons.Rounded.Memory,
        ) { v -> power.setLowerClocksAsleep(v) }
        ChoiceRow(
            str(R.string.turn_the_thor_off_at),
            needsRoot,
            SleepSettings.POWER_OFF_AT,
            s.powerOffAt,
            { if (it == 0) str(R.string.never) else percent(it) },
            icon = Icons.Rounded.PowerSettingsNew,
        ) { VoimaSleep.setPowerOffAt(ctx, it) }
    }

    LidSection(s, status)

    AppsAndSync(s, status)

    Section(str(R.string.sleep_history)) {
        status?.battery?.last?.let { last ->
            SettingRow(str(R.string.last_sleep), last.wokenBy?.let { endedBy(ctx, it) }, icon = Icons.Rounded.Bedtime) {
                Txt(sleepSummary(last), style = VoimaType.Muted)
            }
        }
        NavRow(
            SubPage.BATTERY.title,
            status?.battery?.averages?.let { str(R.string.average_over_the_last_7_days) },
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

/** The apps to pause besides the game in front, as a list that opens under its row. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PauseApps(paused: Set<String>, needsRoot: String?) {
    val ctx = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    val whole = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = open) { open = false }
    Column(Modifier.bringIntoViewRequester(whole)) {
        SettingRow(str(R.string.pause_other_apps), needsRoot, onClick = {
            open = !open
            if (open) scope.launch { whole.showAll() }
        }, icon = Icons.Rounded.Apps) {
            DropPill(
                when (paused.size) {
                    0 -> str(R.string.none)
                    else -> plural(R.plurals.apps, paused.size)
                },
                open,
            )
        }
        if (open) {
            val installed = rememberInstalledApps()
            val apps by produceState<List<InstalledApp>?>(null, installed) {
                value = withContext(Dispatchers.IO) { installed?.filter { it.packageName in paused || VoimaSleep.canPause(ctx, it.packageName) } }
            }
            Column(Modifier.fillMaxWidth().dropsIn().padding(top = 2.dp)) {
                apps?.let { AppToggles(it, paused) { pkg, on -> VoimaSleep.setPaused(ctx, pkg, on) } }
                    ?: Txt(str(R.string.loading_apps), style = VoimaType.Muted)
            }
        }
    }
}

/**
 * Shown only when the lid sensor is found. Direct Power Supply keeps the battery from charging, so pausing it only means
 * something while it is on.
 */
@Composable
private fun LidSection(s: SleepSettings, status: SleepStatus?) {
    val ctx = LocalContext.current
    val caps = status?.capabilities ?: return
    if (!caps.lidFound) {
        if (caps.isThor) {
            Section(str(R.string.lid)) {
                SettingRow(str(R.string.lid_sensor_not_found), str(R.string.turn_off_force_selinux_in_the_thors_settings), icon = Icons.Rounded.SensorsOff) { StatusDot(Status.WARN) }
            }
        }
        return
    }
    Section(str(R.string.lid)) {
        ToggleRow(str(R.string.stay_asleep_with_the_lid_closed), s.lidStayAsleep, null, icon = Icons.Rounded.Laptop) { v ->
            if (VoimaSleep.setLidProtection(ctx, v) == LidChange.NO_SENSOR) toast(ctx, str(R.string.lid_sensor_not_found_2))
        }
        if (caps.chargingSeparationControl && (s.lidCharge || status.switches.chargingSeparation == true)) {
            ToggleRow(str(R.string.charge_with_the_lid_closed), s.lidCharge, null, icon = Icons.Rounded.BatteryChargingFull) { v -> VoimaSleep.setLidCharge(ctx, v) }
        }
    }
}

// ---- Conditions ------------------------------------------------------------------------------------------------

/** The rules that hold sleep back, as rows of the "When to sleep" card. */
@Composable
private fun Conditions(s: SleepSettings) {
    val ctx = LocalContext.current
    ToggleRow(str(R.string.only_below_a_battery_level), s.batteryCondition, icon = Icons.Rounded.BatteryStd) { v -> VoimaSleep.setBatteryCondition(ctx, v) }
    if (s.batteryCondition) {
        Stepper(
            str(R.string.battery_below),
            percent(s.batteryBelow),
            onDec = { VoimaSleep.setBatteryBelow(ctx, s.batteryBelow - 5) },
            onInc = { VoimaSleep.setBatteryBelow(ctx, s.batteryBelow + 5) },
            icon = Icons.Rounded.Percent,
        )
    }
    ToggleRow(str(R.string.only_when_not_charging), s.notChargingOnly, icon = Icons.Rounded.PowerOff) { v -> VoimaSleep.setNotChargingOnly(ctx, v) }
    ToggleRow(str(R.string.only_at_certain_times), s.timeCondition, icon = Icons.Rounded.Schedule) { v -> VoimaSleep.setTimeCondition(ctx, v) }
    if (s.timeCondition) {
        Stepper(
            str(R.string.from),
            clock(s.fromMinute),
            onDec = { VoimaSleep.setFrom(ctx, stepMinutes(s.fromMinute, -1)) },
            onInc = { VoimaSleep.setFrom(ctx, stepMinutes(s.fromMinute, +1)) },
            icon = Icons.Rounded.HourglassTop,
        )
        Stepper(
            str(R.string.until),
            clock(s.untilMinute),
            onDec = { VoimaSleep.setUntil(ctx, stepMinutes(s.untilMinute, -1)) },
            onInc = { VoimaSleep.setUntil(ctx, stepMinutes(s.untilMinute, +1)) },
            icon = Icons.Rounded.HourglassBottom,
        )
    }
}

// ---- Apps and sync -----------------------------------------------------------------------------------------------

private enum class SleepAppRow(val title: String) {
    SYNCTHING("Syncthing-Fork"), BASICSYNC("BasicSync"), TAILSCALE("Tailscale"), KEYMAPPER("Key Mapper"),
}

/**
 * The apps Voimathor pauses and wakes around sleep. Shown only once one of them is installed (or sync around sleep is
 * still on), since it offers nothing otherwise.
 */
@Composable
private fun AppsAndSync(s: SleepSettings, status: SleepStatus?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps = status?.apps ?: return
    val rows = listOf(
        Triple(SleepAppRow.SYNCTHING, apps.syncthing, s.syncthing),
        Triple(SleepAppRow.BASICSYNC, apps.basicSync, s.basicSync),
        Triple(SleepAppRow.TAILSCALE, apps.tailscale, s.tailscale),
        Triple(SleepAppRow.KEYMAPPER, apps.keyMapper, s.keyMapper),
    )
    // With Wi-Fi off in sleep, Tailscale is always paused: there is nothing to choose.
    val installed = rows.filter { (row, app) -> app.installed && !(row == SleepAppRow.TAILSCALE && s.wifiOff) }
    if (installed.isEmpty() && !s.syncAroundSleep) return
    Section(str(R.string.apps_and_sync)) {
        installed.forEach { (row, a, on) ->
            AppToggle(row.title, a, on) { v ->
                scope.launch {
                    val error = withContext(Dispatchers.IO) {
                        when (row) {
                            SleepAppRow.SYNCTHING -> VoimaSleep.setSyncthing(ctx, v)
                            SleepAppRow.BASICSYNC -> VoimaSleep.setBasicSync(ctx, v)
                            SleepAppRow.TAILSCALE -> VoimaSleep.setTailscale(ctx, v)
                            SleepAppRow.KEYMAPPER -> VoimaSleep.setKeyMapper(ctx, v)
                        }
                    }
                    when {
                        error != null -> toast(ctx, error)
                        v && row == SleepAppRow.SYNCTHING -> toast(ctx, SleepApps.SYNCTHING_TOAST)
                    }
                }
            }
            val choices = apps.syncthingChoices
            if (row == SleepAppRow.SYNCTHING && choices.size > 1) {
                ChoiceRow(
                    str(R.string.which_syncthing_fork),
                    null,
                    choices,
                    choices.firstOrNull { it.packageName == apps.syncthingPick },
                    { it.label },
                    icon = Icons.Rounded.Sync,
                ) { c -> VoimaSleep.setSyncthingPackage(ctx, c.packageName) }
            }
        }
        // Only a sync app makes the sync row mean anything. It can always be turned off; turning it on needs BasicSync
        // 3.19 or newer, on.
        if (apps.syncthing.installed || apps.basicSync.installed || s.syncAroundSleep) {
            val syncReady = apps.syncReady
            ToggleRow(str(R.string.sync_before_sleep_and_after_wake), s.syncAroundSleep, null, enabled = syncReady || s.syncAroundSleep, icon = Icons.Rounded.Sync) { v ->
                scope.launch {
                    withContext(Dispatchers.IO) { VoimaSleep.setSyncAroundSleep(ctx, v) }?.let { toast(ctx, it) }
                }
            }
            if (!syncReady) Txt(syncNeeds(apps.basicSync, s.basicSync), style = VoimaType.Muted)
        }
    }
}

/** Why sync around sleep can't be turned on yet, naming what is missing: the app, its version, or its switch. */
internal fun syncNeeds(basicSync: AppStatus, on: Boolean): String = when {
    !basicSync.installed -> str(R.string.needs_basicsync_3_19_or_newer_which_is_not)
    !on -> str(R.string.turn_on_basicsync_above_first)
    else -> str(R.string.needs_basicsync_3_19_or_newer_x_is_installed, basicSync.version?.let { str(R.string.version_x, it) } ?: str(R.string.an_older_version))
}

/** An app the owner has switched on can always be switched off, even while it isn't answering. */
@Composable
private fun AppToggle(title: String, a: AppStatus, on: Boolean, onChange: (Boolean) -> Unit) {
    ToggleRow(
        title,
        on,
        listOfNotNull(str(R.string.paused_while_asleep), a.state).joinToString(" · "),
        enabled = a.usable || on,
        onChange = onChange,
        icon = Icons.Rounded.Pause,
    )
}

// ---- Battery -----------------------------------------------------------------------------------------------------

@Composable
private fun Battery(b: BatteryView?, back: () -> Unit) {
    val ctx = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    var cleared by remember { mutableStateOf(false) }
    SubPageHeader(str(R.string.sleep), SubPage.BATTERY.title, back)
    if (b == null) {
        Section("") { Txt(str(R.string.reading_the_battery), style = VoimaType.Muted) }
        return
    }
    Section(str(R.string.while_asleep_last_7_days)) {
        val a = b.averages
        if (a == null) {
            Txt(str(R.string.shows_up_after_a_sleep_of_3_hours_or_more), style = VoimaType.Muted)
        } else {
            SettingRow(
                str(R.string.average_drain),
                listOfNotNull(str(R.string.x_an_hour, percent(a.drainPerHour, 2)), a.mahPerHour?.let { str(R.string.x_mah_an_hour, fmt1(it)) }).joinToString(" · "),
                icon = Icons.AutoMirrored.Rounded.TrendingDown,
            )
            a.deepSleepPercent?.let { SettingRow(str(R.string.deep_sleep), str(R.string.x_of_the_time, percent(it)), icon = Icons.Rounded.NightsStay) }
            SettingRow(str(R.string.best_and_worst), str(R.string.x_to_x_an_hour, percent(a.bestPerHour, 2), percent(a.worstPerHour, 2)), icon = Icons.Rounded.SwapVert)
            SettingRow(str(R.string.measured_sleep), duration(a.measuredMs), icon = Icons.Rounded.Straighten)
            SettingRow(
                str(R.string.standby_time),
                listOfNotNull(
                    a.hoursFromNow?.let { str(R.string.x_from_now, hours(it)) },
                    a.hoursFromFull?.let { str(R.string.x_from_full, hours(it)) },
                ).joinToString(" · ").ifEmpty { str(R.string.not_enough_data_yet) },
                icon = Icons.Rounded.HourglassBottom,
            )
            Txt(
                plural(R.plurals.from_sleeps_of_3_hours_or_more, a.sessions),
                style = VoimaType.Muted,
            )
        }
    }
    Section(str(R.string.now)) {
        SettingRow(
            str(R.string.charge),
            listOfNotNull(
                b.precisePercent?.let { percent(it) } ?: b.percent?.let(::percent),
                b.chargeMah?.let { mah -> b.capacityMah?.let { str(R.string.x_of_about_x_mah, mah, it) } ?: "$mah mAh" },
            ).joinToString(" · ").ifEmpty { str(R.string.unknown) },
            icon = Icons.Rounded.BatteryStd,
        )
        SettingRow(str(R.string.battery_health), b.healthPercent?.let { str(R.string.x_of_its_design_capacity, percent(it)) } ?: str(R.string.not_reported), icon = Icons.Rounded.Favorite)
    }
    b.last?.let { last -> LastSleep(last) }
    Section("") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cleared) {
                Txt(str(R.string.battery_history_cleared), style = VoimaType.Muted)
            } else if (confirmClear) {
                SecondaryButton(str(R.string.keep_it)) { confirmClear = false }
                PrimaryButton(str(R.string.clear_it)) {
                    VoimaSleep.clearBatteryHistory(ctx)
                    cleared = true
                }
            } else {
                SecondaryButton(str(R.string.clear_battery_history)) { confirmClear = true }
            }
        }
    }
}

/** "7 h 40 min · 3% used". Without the battery part when it charged. */
internal fun sleepSummary(s: SleepSession): String =
    listOfNotNull(duration(s.durationMs), str(R.string.x_used, percent(s.drainPercent)).takeIf { !s.charged }).joinToString(" · ")

/** "Woken by the power button", or by an app, with its name while it is installed. */
internal fun endedBy(ctx: Context, by: WokenBy): String = when (by.cause) {
    WakeCause.TURNED_OFF -> str(R.string.turned_off_with_the_battery_nearly_empty)
    WakeCause.POWER_BUTTON -> str(R.string.woken_by_the_power_button)
    WakeCause.LID -> str(R.string.woken_by_opening_the_lid)
    WakeCause.CHARGER -> str(R.string.woken_by_the_charger)
    WakeCause.BUTTON -> str(R.string.woken_by_a_button)
    WakeCause.APP -> str(
        R.string.woken_by_x,
        runCatching { ctx.packageManager.getApplicationInfo(by.pkg!!, 0).loadLabel(ctx.packageManager).toString() }.getOrDefault(by.pkg!!),
    )
}

/** "82% to 79%, used 3.0% (150 mAh)". Without what it used when it charged. */
internal fun batteryUse(s: SleepSession): String {
    val from = percent(s.startPercent)
    val to = percent(s.endPercent)
    val used = s.drainPercent.takeIf { !s.charged && it > 0 }?.let { percent(it) }
    val mah = s.drainMah?.takeIf { !s.charged }?.toInt()
    return when {
        used != null && mah != null -> str(R.string.x_to_x_used_x_x_mah, from, to, used, mah)
        used != null -> str(R.string.x_to_x_used_x, from, to, used)
        mah != null -> str(R.string.x_to_x_x_mah, from, to, mah)
        else -> str(R.string.x_to_x, from, to)
    }
}

@Composable
private fun LastSleep(last: SleepSession) {
    Section(str(R.string.last_sleep)) {
        SleepSky(last)
        SettingRow(str(R.string.t_when), str(R.string.x_for_x, dateTime(last.startedAt), duration(last.durationMs)), icon = Icons.Rounded.Schedule)
        SettingRow(
            str(R.string.battery_2),
            batteryUse(last),
            icon = Icons.Rounded.BatteryStd,
        )
        last.drainPerHour?.let {
            SettingRow(str(R.string.drain), str(if (last.notCountedReason != null) R.string.x_an_hour_not_in_the_7_day_average else R.string.x_an_hour, percent(it, 2)), icon = Icons.AutoMirrored.Rounded.TrendingDown)
        }
        last.deepSleepPercent?.let { SettingRow(str(R.string.deep_sleep), str(R.string.x_of_the_time, percent(it)), icon = Icons.Rounded.NightsStay) }
        last.wokenBy?.let { SettingRow(str(R.string.end), endedBy(LocalContext.current, it), icon = Icons.Rounded.WbSunny) }
        if (last.falseWakes > 0) SettingRow(str(R.string.woke_with_the_lid_closed), plural(R.plurals.times_sent_back_to_sleep, last.falseWakes), icon = Icons.Rounded.Laptop)
        last.notCountedReason?.let { Txt(it, style = VoimaType.Muted) }
    }
}

// ---- Activity ----------------------------------------------------------------------------------------------------

@Composable
private fun Activity(log: List<LogGroup>?, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var copying by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(setOf<Long>()) }
    val text = remember(LocalLanguage.current) { EnglishLines(R.array.sleep_log) }
    SubPageHeader(str(R.string.sleep), SubPage.ACTIVITY.title, back)
    Section(str(R.string.recent)) {
        val groups = log.orEmpty()
        if (log == null) Txt(str(R.string.reading), style = VoimaType.Muted)
        else if (groups.isEmpty()) EmptySpot(SealMood.SLEEPY, str(R.string.nothing_yet_turn_the_screen_off_once_and), SealWear.NIGHTCAP)
        groups.forEach { g ->
            val open = g.startedAt in expanded
            val steps = remember(g) { g.steps.map(text::of) }
            // Focusable so the D-pad walks the list; pressing shows every step in full, or folds them again.
            SettingRow(
                "${kindLabel(g.kind)} · ${dateTime(g.startedAt)}",
                if (open) null else activityPreview(steps),
                onClick = { expanded = if (open) expanded - g.startedAt else expanded + g.startedAt },
            )
            if (open) Txt(steps.joinToString("\n"), Modifier.dropsIn().padding(bottom = 8.dp), style = VoimaType.Muted)
        }
    }
    if (fi.voima.thor.ui.components.advanced()) Section(str(R.string.diagnostics)) {
        SettingRow(str(R.string.copy_diagnostics), onClick = {
            if (!copying) {
                copying = true
                scope.launch {
                    val report = withContext(Dispatchers.IO) { ReportScrub.diagnostics { VoimaSleep.diagnostics(ctx) } }
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor sleep diagnostics", report))
                    toast(ctx, str(R.string.diagnostics_copied))
                    copying = false
                }
            }
        }, icon = Icons.Rounded.ContentCopy) { ActionPill(if (copying) str(R.string.copying) else str(R.string.copy)) }
    }
}

/** A folded log group: its first step and how many more a press shows. */
internal fun activityPreview(steps: List<String>): String = when (steps.size) {
    0 -> str(R.string.no_steps)
    1 -> steps[0]
    else -> plural(R.plurals.more_steps, steps.size - 1, steps[0])
}

private fun kindLabel(kind: LogKind): String = when (kind) {
    LogKind.SLEEP -> str(R.string.sleep)
    LogKind.WAKE -> str(R.string.wake)
    LogKind.LID -> str(R.string.lid)
    LogKind.RECOVERY -> str(R.string.recovery)
    LogKind.SYSTEM -> str(R.string.system)
}

// ---- Formatting ------------------------------------------------------------------------------------------------

private fun toast(context: Context, text: String) = Toasts.show(context, text)

private fun openSettings(context: Context, intent: Intent) {
    context.openOther(NO_SETTINGS_PAGE) { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun delayLabel(ms: Long): String = when {
    ms == 0L -> str(R.string.no_wait)
    ms < 60_000L -> str(R.string.x_s, ms / 1000)
    ms < 3_600_000L -> str(R.string.x_min, ms / 60_000)
    else -> str(R.string.t_1_hour)
}

/** Steps a clock time by 15 minutes, snapping to the quarter hour and wrapping round midnight. */
internal fun stepMinutes(minutes: Int, direction: Int): Int {
    val snapped = if (direction > 0) (minutes / 15 + 1) * 15 else ((minutes + 14) / 15 - 1) * 15
    return snapped.mod(24 * 60)
}

private fun clock(minutes: Int) = String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)


private fun hours(h: Double): String = duration((h * 3_600_000).toLong())

internal fun dateTime(ms: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT, Words.locale).format(java.util.Date(ms))

private fun ago(ms: Long): String {
    val minutes = ((System.currentTimeMillis() - ms) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> str(R.string.just_now)
        minutes < 60 -> str(R.string.x_min_ago, minutes)
        minutes < 48 * 60 -> str(R.string.x_h_ago, minutes / 60)
        else -> plural(R.plurals.days_ago, (minutes / (24 * 60)).toInt())
    }
}
