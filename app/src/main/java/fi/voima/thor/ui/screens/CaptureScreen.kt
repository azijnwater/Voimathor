package fi.voima.thor.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.SaveFolderRows
import fi.voima.thor.replay.ShortcutsSection
import fi.voima.thor.replay.Replay
import fi.voima.thor.replay.ReplaySettingsRows
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.assistant.AssistantTab
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.ScreenshotSection
import fi.voima.thor.ui.assistant.TileLocatorRow
import fi.voima.thor.ui.power.PowerTab

/** Capture: instant replay and screenshots, each with where its panel tile is. */
@Composable
fun CaptureScreen() {
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val replay = remember { Replay.get(ctx) }
    val prefs by replay.settings.state.collectAsStateWithLifecycle()
    val status by replay.status.collectAsStateWithLifecycle()
    val power by remember { VoimaPower.state(ctx) }.collectAsStateWithLifecycle()
    val panel = remember { PanelSettings(ctx) }
    val snap by panel.snapshot.collectAsStateWithLifecycle()
    val layout by panel.runtime.layout.collectAsStateWithLifecycle()
    // The editor opens on the tile, or holds it ready to place when it is not on the panel yet.
    val locate: (String) -> Unit = { key -> nav?.go(AppRoute(Dest.BOTTOM_SCREEN, AssistantTab.QUICK_TOGGLES.name, key)) }

    ReplaySettingsRows(
        prefs,
        status.state,
        openAccess = nav?.let { n -> { n.go(AppRoute(Dest.SYSTEM)) } },
        yourGamesCount = power.settings.games.size,
        openYourGames = nav?.let { n -> { n.go(AppRoute(Dest.POWER, PowerTab.GAMES.name)) } },
        tile = { TileLocatorRow(PanelTile.INSTANT_REPLAY.key, snap, layout, locate) },
        update = replay.settings::update,
    )
    ScreenshotSection(panel, snap, layout, locate)
    ShortcutsSection(prefs, replay.settings::update)
    SaveFolderRows(prefs, replay.settings::update)
}

