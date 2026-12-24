package fi.voima.thor.ui.screens

import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Thermostat
import fi.voima.thor.R
import android.content.Context
import android.provider.Settings as AndroidSettings
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.core.str
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.PowerMode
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
    ChoiceChips(shownModes(s.mode, advanced()), s.mode, Banner::modeName) { core.setMode(it) }
    val held = st.source == Source.GAME || st.source == Source.STOCK
    powerReason(s.manage, held, if (s.perGame) s.games.size else 0)?.let { Txt(it, style = VoimaType.Muted) }
}

/** The power modes offered: Custom (clock limits) only with Advanced settings on, or while it is the mode. */
internal fun shownModes(current: PowerMode, advanced: Boolean): List<PowerMode> =
    PowerMode.entries.filter { advanced || it != PowerMode.CUSTOM || it == current }

/**
 * Why the mode in effect is not simply the one picked above it, or null when it is: Manage power is off, a game's
 * own settings hold the device right now, or games with their own settings take over while they run.
 */
internal fun powerReason(manage: Boolean, gameHeld: Boolean, gamesWithOwnSettings: Int): String? = when {
    !manage -> str(R.string.manage_power_is_off_so_the_thors_own)
    gameHeld -> str(R.string.a_games_own_settings_apply_until_it_closes)
    gamesWithOwnSettings == 1 -> str(R.string.t_1_game_has_its_own_settings)
    gamesWithOwnSettings > 1 -> str(R.string.x_games_have_their_own_settings, gamesWithOwnSettings)
    else -> null
}

/** Shown where a reading is not available yet; a lone "-" reads as a minus sign. */
internal const val NO_DATA = "–"

/** Home: four live stats with the way to Device health, then power mode, then fan and sleep. */
@Composable
fun HomeScreen(@Suppress("UNUSED_PARAMETER") core: VoimaCore, go: (AppRoute) -> Unit) {
    val ctx = LocalContext.current
    // Collected only while Home is started: the sampler ticks once a second while someone collects it.
    val t by remember { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()
    val power = remember { VoimaPower.of(ctx) }
    val st by power.state.collectAsStateWithLifecycle()

    HomeLiveStatsSection(sample = t, onOpenDeviceHealth = { go(AppRoute(Dest.SYSTEM, SystemPage.HEALTH.name)) })
    if (st.blocked == Blocked.LITE) {
        Section(str(R.string.power_and_fan)) { Txt(LITE_POWER, Modifier.padding(vertical = 12.dp)) }
        Section(str(R.string.sleep)) {
            NavRow(str(R.string.sleep), icon = Icons.Rounded.Bedtime, value = VoimaSleep.summary(ctx)) { go(AppRoute(Dest.SLEEP)) }
        }
        return
    }
    Section(str(R.string.power_mode)) {
        PowerModeChips()
        val games = st.settings.games.size
        NavRow(str(R.string.games), value = if (games == 0) str(R.string.none_set_up) else if (games == 1) str(R.string.t_1_game) else str(R.string.x_games, games), icon = Icons.Rounded.SportsEsports) {
            go(AppRoute(Dest.POWER, PowerTab.GAMES.name))
        }
    }
    Section(str(R.string.fan_and_sleep)) {
        NavRow(str(R.string.fan), icon = Icons.Rounded.Air, value = homeFanSummary(t, if (st.settings.manage) st.settings.fanMode?.let(Banner::fanName) else thorsFan(ctx))) {
            go(AppRoute(Dest.POWER, PowerTab.FAN.name))
        }
        NavRow(str(R.string.sleep), icon = Icons.Rounded.Bedtime, value = VoimaSleep.summary(ctx)) { go(AppRoute(Dest.SLEEP)) }
    }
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
internal fun homeStats(sample: PowerSample): List<Pair<String, String>> = listOf(
    str(R.string.cpu_temp) to (sample.cpuC?.let(::celsius) ?: NO_DATA),
    drawTile(sample).let { (label, value) -> label to (if (sample.watts == null) NO_DATA else value) },
    str(R.string.fan) to (sample.fanPercent?.let(::percent) ?: NO_DATA),
    str(R.string.battery_2) to (sample.batteryPercent?.let(::percent) ?: NO_DATA),
)

private val HomeStatIcons = listOf(Icons.Rounded.Thermostat, Icons.Rounded.Bolt, Icons.Rounded.Air, Icons.Rounded.BatteryStd)

@Composable
internal fun HomeLiveStatsSection(sample: PowerSample, onOpenDeviceHealth: () -> Unit) {
    Section(str(R.string.live_stats)) {
        // Four in a row on the top screen; two by two on the narrow bottom screen.
        val perRow = if (compactWidth()) 2 else 4
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            homeStats(sample).zip(HomeStatIcons).chunked(perRow).forEach { row ->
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

