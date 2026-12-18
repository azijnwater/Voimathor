package fi.voima.thor.ui.screens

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
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Source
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
    !manage -> "Manage power is off, so the Thor's own settings apply."
    gameHeld -> "A game's own settings apply until it closes."
    gamesWithOwnSettings == 1 -> "1 game has its own settings."
    gamesWithOwnSettings > 1 -> "$gamesWithOwnSettings games have their own settings."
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
    Section("Power mode") {
        PowerModeChips()
        val games = st.settings.games.size
        NavRow("Games", value = if (games == 0) "None set up" else if (games == 1) "1 game" else "$games games") {
            go(AppRoute(Dest.POWER, PowerTab.GAMES.name))
        }
    }
    Section("Fan and sleep") {
        NavRow("Fan", icon = Icons.Rounded.Air, value = homeFanSummary(t, st.settings.fanMode)) {
            go(AppRoute(Dest.POWER, PowerTab.FAN.name))
        }
        NavRow("Sleep", icon = Icons.Rounded.Bedtime, value = VoimaSleep.summary(ctx)) { go(AppRoute(Dest.SLEEP)) }
    }
}

/** "Auto, 38%": the fan profile, then the live speed. */
internal fun homeFanSummary(sample: PowerSample, fanMode: FanMode?): String? =
    listOfNotNull(fanMode?.let(Banner::fanName), sample.fanPercent?.let(::percent)).joinToString().ifEmpty { null }

/** The four readings Home shows; Device health has the full set. */
internal fun homeStats(sample: PowerSample): List<Pair<String, String>> = listOf(
    "CPU temp" to (sample.cpuC?.let(::celsius) ?: NO_DATA),
    drawTile(sample).let { (label, value) -> label to (if (sample.watts == null) NO_DATA else value) },
    "Fan" to (sample.fanPercent?.let(::percent) ?: NO_DATA),
    "Battery" to (sample.batteryPercent?.let(::percent) ?: NO_DATA),
)

@Composable
internal fun HomeLiveStatsSection(sample: PowerSample, onOpenDeviceHealth: () -> Unit) {
    Section("Live stats") {
        // Four in a row on the top screen; two by two on the narrow bottom screen.
        val perRow = if (compactWidth()) 2 else 4
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            homeStats(sample).chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (label, value) -> Metric(label, value, Modifier.weight(1f)) }
                }
            }
        }
        NavRow("Device health", value = "Clocks, temperatures, battery") { onOpenDeviceHealth() }
    }
}

/** "Power": Performance, Fan, Games and Overlay; see ui/power. */
@Composable
fun PowerScreen(@Suppress("UNUSED_PARAMETER") core: VoimaCore) {
    fi.voima.thor.ui.power.PowerPage()
}

