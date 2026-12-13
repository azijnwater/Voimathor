package fi.voima.thor.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.dual.Assistant
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Source
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.Banner
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.Metric
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.power.drawTile
import fi.voima.thor.ui.theme.VoimaType

@Composable
internal fun PowerModeChips() {
    val ctx = LocalContext.current
    val core = remember { VoimaPower.of(ctx) }
    val st by core.state.collectAsStateWithLifecycle()
    val s = st.settings
    ChoiceChips(PowerMode.entries, s.mode, Banner::modeName) { core.setMode(it) }
    val held = st.source == Source.GAME || st.source == Source.STOCK
    powerReason(s.manage, held, if (s.perGame) s.games.size else 0)?.let { Txt(it, style = VoimaType.Muted) }
}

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(@Suppress("UNUSED_PARAMETER") core: VoimaCore, go: (Dest) -> Unit) {
    val ctx = LocalContext.current
    // Collected only while Home is started: the sampler ticks once a second while someone collects it.
    val t by remember { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()

    Section("") {
        val tiles = listOf(
            "CPU" to (t.cpuMhz.values.maxOrNull()?.let { "$it MHz" } ?: "-"),
            "CPU temp" to (t.cpuC?.let { "$it °C" } ?: "-"),
            "GPU temp" to (t.gpuC?.let { "$it °C" } ?: "-"),
            "Fan" to (t.fanPercent?.let { "$it%" } ?: "-"),
            "Battery" to (t.batteryPercent?.let { "$it%" } ?: "-"),
            drawTile(t),
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            tiles.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (label, value) -> Metric(label, value, Modifier.weight(1f)) }
                }
            }
        }
    }
    Section("Power mode") { PowerModeChips() }
    Section("") {
        NavRow("Sleep", icon = Icons.Rounded.Bedtime, value = VoimaSleep.summary(ctx)) { go(Dest.SLEEP) }
        SettingRow("Bottom screen panel", icon = Icons.Rounded.ViewAgenda) { SmallButton("Show") { Assistant.show(ctx) } }
    }
}

/** "Power": Performance, Fan, Games, Overlay and Device; see ui/power. */
@Composable
fun PowerScreen(@Suppress("UNUSED_PARAMETER") core: VoimaCore) {
    fi.voima.thor.ui.power.PowerPage()
}

