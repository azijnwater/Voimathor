package fi.voima.thor.ui.screens

import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.power.gyro.GyroConfig
import fi.voima.thor.power.gyro.GyroMode
import fi.voima.thor.ui.power.GyroPreviewDialog
import kotlinx.coroutines.flow.map
import fi.voima.thor.dual.Assistant
import fi.voima.thor.core.Thor
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Thermostat
import fi.voima.thor.core.LocalLanguage
import fi.voima.thor.R
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.engine.Source
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.Banner
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.celsius
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Metric
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.power.LITE_POWER
import fi.voima.thor.ui.power.PowerTab
import fi.voima.thor.ui.power.drawTile
import fi.voima.thor.ui.theme.VoimaType

@Composable
internal fun PowerModeChips() {
    val ctx = LocalContext.current
    val core = remember { VoimaPower.of(ctx) }
    val st by core.state.collectAsStateWithLifecycle()
    val s = st.settings
    ModePicker(s, advanced()) { core.setMode(it) }
    val held = st.source == Source.GAME || st.source == Source.STOCK
    powerReason(s.manage, held, if (s.perGame) s.games.size else 0)?.let { Txt(it, style = VoimaType.Muted) }
}

/**
 * The modes in one strip, and the underclocks the player shows in a row of their own: with them the strip would run off the screen.
 * [titled] can put a title beside the strip.
 */
@Composable
internal fun ModePicker(s: PowerSettings, advanced: Boolean, titled: @Composable (strip: @Composable () -> Unit) -> Unit = { it() }, onPick: (PowerMode) -> Unit) {
    val (underclocks, modes) = shownModes(s, advanced).partition { it in PowerMode.UNDERCLOCKS }
    titled { ChoiceChips(modes, s.mode, Banner::modeName, onSelect = onPick) }
    if (underclocks.isNotEmpty()) {
        ChoiceRow(str(R.string.underclock), null, underclocks, s.mode.takeIf { it in underclocks }, ::underclockName, icon = Icons.Rounded.Speed, onSelect = onPick)
    }
}

/** Without the word underclock, for under that title. */
internal fun underclockName(mode: PowerMode): String = when (mode) {
    PowerMode.UNDERCLOCK_SMALL -> str(R.string.small)
    PowerMode.UNDERCLOCK_MEDIUM -> str(R.string.medium)
    PowerMode.UNDERCLOCK_LARGE -> str(R.string.large)
    else -> Banner.modeName(mode)
}

/** The power modes offered: Custom (clock limits) only with Advanced settings on, or while it is the mode. */
internal fun shownModes(s: PowerSettings, advanced: Boolean): List<PowerMode> = s.offeredModes(s.mode, custom = advanced)

/**
 * Why the mode in effect is not simply the one picked above it, or null when it is: Manage power is off, a game's
 * own settings hold the device right now, or games with their own settings take over while they run.
 */
internal fun powerReason(manage: Boolean, gameHeld: Boolean, gamesWithOwnSettings: Int): String? = when {
    !manage -> str(R.string.manage_power_is_off_so_the_thors_own)
    gameHeld -> str(R.string.a_games_own_settings_apply_until_it_closes)
    gamesWithOwnSettings > 0 -> plural(R.plurals.games_have_their_own_settings, gamesWithOwnSettings)
    else -> null
}

/** Shown where a reading is not available yet; a lone "-" reads as a minus sign. */
internal const val NO_DATA = "–"

/** Home: four live stats with the way to Device health, then power mode, then fan and sleep. */
@Composable
fun HomeScreen(@Suppress("UNUSED_PARAMETER") core: VoimaCore, go: (AppRoute) -> Unit) {
    val ctx = LocalContext.current
    val power = remember(ctx) { VoimaPower.of(ctx) }
    val st by power.state.collectAsStateWithLifecycle()
    val resumeCount = rememberResumeCount()
    val sleepSettings by remember(ctx) { VoimaSleep.settings(ctx) }.collectAsStateWithLifecycle()
    val sleepSummary = remember(ctx, sleepSettings, resumeCount, LocalLanguage.current) { VoimaSleep.summary(ctx) }

    HomeLiveStats(onOpenDeviceHealth = { go(AppRoute(Dest.SYSTEM, SystemPage.HEALTH.name)) })
    if (!Dest.POWER.offered) {
        Section(str(R.string.bottom_screen)) {
            NavRow(str(R.string.open_the_panel), icon = Icons.Rounded.ViewAgenda) { Assistant.show(ctx) }
            NavRow(str(R.string.report_a_problem), str(R.string.save_or_copy_a_problem_report_and_self_check), icon = Icons.Rounded.BugReport) {
                go(AppRoute(Dest.SYSTEM, SystemPage.PROBLEM_REPORT.name))
            }
        }
        HomeArcheryRow()
        return
    }
    if (st.blocked == Blocked.LITE) {
        if (Thor.isDuo()) {
            Section(str(R.string.bottom_screen)) {
                NavRow(str(R.string.open_the_panel), icon = Icons.Rounded.ViewAgenda) { Assistant.show(ctx) }
            }
        } else {
            Section(str(R.string.power_and_fan)) { Txt(LITE_POWER, Modifier.padding(vertical = 12.dp)) }
        }
        Section(str(R.string.sleep)) {
            NavRow(str(R.string.sleep), icon = Icons.Rounded.Bedtime, value = sleepSummary) { go(AppRoute(Dest.SLEEP)) }
            NavRow(str(R.string.report_a_problem), str(R.string.save_or_copy_a_problem_report_and_self_check), icon = Icons.Rounded.BugReport) {
                go(AppRoute(Dest.SYSTEM, SystemPage.PROBLEM_REPORT.name))
            }
        }
        HomeArcheryRow()
        return
    }
    val stockFan = if (st.settings.manage) null else rememberThorsFan(resumeCount)
    val fanName = if (st.settings.manage) st.settings.fanMode?.let(Banner::fanName) else stockFan
    Section(str(R.string.power_mode)) {
        PowerModeChips()
        val games = st.settings.games.size
        NavRow(str(R.string.games), value = if (games == 0) str(R.string.none_set_up) else plural(R.plurals.games, games), icon = Icons.Rounded.SportsEsports) {
            go(AppRoute(Dest.POWER, PowerTab.GAMES.name))
        }
    }
    Section(str(R.string.fan_and_sleep)) {
        HomeFanRow(fan = fanName) { go(AppRoute(Dest.POWER, PowerTab.FAN.name)) }
        NavRow(str(R.string.sleep), icon = Icons.Rounded.Bedtime, value = sleepSummary) { go(AppRoute(Dest.SLEEP)) }
    }
    HomeArcheryRow()
}

/** One-tap entry to the archery game with default gyro settings that never touch any game's saved config. */
@Composable
private fun HomeArcheryRow() {
    val ctx = LocalContext.current
    val settings = remember(ctx) { VoimaSettings.get(ctx) }
    val best by settings.state.map { it.archeryRecord }.collectAsState(settings.value.archeryRecord)
    var showArchery by remember { mutableStateOf(false) }
    var openedOnce by remember { mutableStateOf(false) }
    var archeryConfig by remember { mutableStateOf(GyroConfig(mode = GyroMode.ALWAYS)) }
    val archeryFocus = remember { FocusRequester() }
    LaunchedEffect(showArchery) {
        if (showArchery) openedOnce = true
        else if (openedOnce) runCatching { archeryFocus.requestFocus() }
    }
    Section("") {
        NavRow(
            str(R.string.archery),
            icon = Icons.Rounded.GpsFixed,
            value = if (best > 0) str(R.string.best_score, best) else null,
            modifier = Modifier.focusRequester(archeryFocus),
        ) { showArchery = true }
    }
    if (showArchery) {
        GyroPreviewDialog(
            config = archeryConfig,
            onChange = { archeryConfig = it },
            onClose = { showArchery = false },
        )
    }
}

/** Counts resumes after a pause so system reads refresh on return without duplicating the first composition's read. */
@Composable
private fun rememberResumeCount(): Int {
    var count by remember { mutableIntStateOf(0) }
    val paused = remember { BooleanArray(1) }
    LifecycleResumeEffect(Unit) {
        if (paused[0]) {
            paused[0] = false
            count++
        }
        onPauseOrDispose { paused[0] = true }
    }
    return count
}

/** Read again when it changes: the bottom panel can switch the fan mode while Home stays open on the top screen. */
@Composable
private fun rememberThorsFan(resumeCount: Int): String? {
    val ctx = LocalContext.current
    var changes by remember { mutableIntStateOf(0) }
    DisposableEffect(ctx) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                changes++
            }
        }
        ctx.contentResolver.registerContentObserver(AndroidSettings.System.getUriFor(FanPlans.KEY_MODE), false, observer)
        onDispose { ctx.contentResolver.unregisterContentObserver(observer) }
    }
    return remember(ctx, resumeCount, changes, LocalLanguage.current) { thorsFan(ctx) }
}

@Composable
private fun HomeLiveStats(onOpenDeviceHealth: () -> Unit) {
    val ctx = LocalContext.current
    // Collected only while Home is started: the sampler ticks once a second while someone collects it.
    val t by remember(ctx) { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()
    HomeLiveStatsSection(sample = t, onOpenDeviceHealth = onOpenDeviceHealth)
}

@Composable
private fun HomeFanRow(fan: String?, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val t by remember(ctx) { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()
    NavRow(str(R.string.fan), icon = Icons.Rounded.Air, value = homeFanSummary(t, fan), onClick = onClick)
}

/** The Thor's own fan mode, which runs while Manage power is off, named as on the panel. */
private fun thorsFan(ctx: Context): String? {
    val mode = runCatching { AndroidSettings.System.getInt(ctx.contentResolver, FanPlans.KEY_MODE) }.getOrNull()
    return PowerPanelContract.STOCK_FAN_OPTIONS.firstOrNull { it.id == mode }?.label
}

/** "Auto, 38%": the fan mode's name, then the live speed. */
internal fun homeFanSummary(sample: PowerSample, fan: String?): String? =
    listOfNotNull(fan, sample.fanPercent?.let(::percent)).joinToString().ifEmpty { null }

/** The four readings Home shows; Device health has the full set. */
internal fun homeStats(sample: PowerSample): List<Pair<String, String>> = listOfNotNull(
    str(R.string.cpu_temp) to (sample.shownCpuC?.let(::celsius) ?: NO_DATA),
    drawTile(sample).let { (label, value) -> label to (if (sample.watts == null) NO_DATA else value) },
    (str(R.string.fan) to (sample.fanPercent?.let(::percent) ?: NO_DATA)).takeIf { showsFan() },
    str(R.string.battery_2) to (sample.batteryPercent?.let(::percent) ?: NO_DATA),
)

/** The fan of a Duo or with LineageOS is never read. */
private fun showsFan() = !Thor.isDuo() && !Thor.isLineageThor

private fun homeStatIcons() =
    listOfNotNull(Icons.Rounded.Thermostat, Icons.Rounded.Bolt, Icons.Rounded.Air.takeIf { showsFan() }, Icons.Rounded.BatteryStd)

@Composable
internal fun HomeLiveStatsSection(sample: PowerSample, onOpenDeviceHealth: () -> Unit) {
    Section(str(R.string.live_stats)) {
        // Four in a row on the top screen; two by two on the narrow bottom screen.
        val perRow = if (compactWidth()) 2 else 4
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            homeStats(sample).zip(homeStatIcons()).chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (stat, icon) -> Metric(stat.first, stat.second, icon, Modifier.weight(1f)) }
                }
            }
        }
        NavRow(str(R.string.device_health), value = str(R.string.clocks_temperatures_battery), icon = Icons.Rounded.MonitorHeart) { onOpenDeviceHealth() }
    }
}

/** "Power": Performance, Fan, Games and Overlay; see ui/power. */
@Composable
fun PowerScreen(@Suppress("UNUSED_PARAMETER") core: VoimaCore) {
    fi.voima.thor.ui.power.PowerPage()
}

