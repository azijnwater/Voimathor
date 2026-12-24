package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.ui.Dest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** Opens the panel on the bottom screen with a page that is about the panel. The player closes it. */
@Composable
internal fun ShowPanelAlong(runtime: PanelRuntime, bothScreens: Boolean = bothScreensLive(runtime)) {
    LifecycleStartEffect(runtime, bothScreens) {
        if (bothScreens) runtime.showForApp()
        onStopOrDispose {}
    }
}

/**
 * Opens the panel when something changes in section [dest] that the panel has a tile for, on the page with that tile. Once
 * for each visit, so a panel the player closes meanwhile stays closed.
 */
@Composable
internal fun PanelFollows(dest: Dest) {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val bothScreens = bothScreensLive(runtime)
    LaunchedEffect(dest, bothScreens) {
        if (!bothScreens) return@LaunchedEffect
        fun <T> Flow<T>.changing(tile: PanelTile) = distinctUntilChanged().drop(1).map { tile }
        val changes = when (dest) {
            Dest.POWER -> VoimaPower.of(ctx).state.map { it.settings }.let { s ->
                merge(s.map { it.mode }.changing(PanelTile.PERFORMANCE_MODE), s.map { it.fanMode }.changing(PanelTile.FAN_CONTROL))
            }
            Dest.LIGHTS -> VoimaLights.of(ctx).state.map { Triple(it.manage, it.look, it.sticksOn) }.changing(PanelTile.AMBIENT_LIGHT)
            Dest.CAPTURE -> ReplaySettings.get(ctx).state.map { it.enabled }.changing(PanelTile.INSTANT_REPLAY)
            else -> return@LaunchedEffect
        }
        runtime.showTileForApp(changes.first())
    }
}

@Composable
private fun bothScreensLive(runtime: PanelRuntime): Boolean {
    val ctx = LocalContext.current
    val mode = runtime.displayMode()
    return remember(ctx, mode) { canEditOnBothScreens(ctx, mode) }
}
