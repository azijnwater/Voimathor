package fi.voima.thor.ui.power

import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class InstalledApp(val packageName: String, val label: String)

/** The Games tab: the per-game switch, the app list and the per-game editor (section 9). */
@Composable
internal fun GamesPage(core: PowerCore, st: PowerState) {
    val ctx = LocalContext.current
    val s = st.settings
    val apps by produceState<List<InstalledApp>?>(null) {
        value = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL)
                .asSequence()
                .map { it.activityInfo }
                .filter { it.packageName != ctx.packageName }
                .distinctBy { it.packageName }
                .map { InstalledApp(it.packageName, it.loadLabel(pm).toString()) }
                .sortedBy { it.label.lowercase() }
                .toList()
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    val editApp = editing?.let { pkg -> apps?.firstOrNull { it.packageName == pkg } }
    if (editApp != null) {
        GameEditor(core, st, editApp, s.games[editApp.packageName]) { editing = null }
        return
    }

    Section("") {
        ToggleRow("Per-game settings", s.perGame) { ctx.openGrant(core.setPerGame(it)) }
        ToggleRow("Banner when settings switch", s.banner) { core.setBanner(it) }
    }
    Section("Apps") {
        val loaded = apps
        if (loaded == null) {
            Txt("Loading apps…", style = VoimaType.Muted)
            return@Section
        }
        TextInputRow("Search", query, placeholder = "App name") { query = it }
        val q = query.trim()
        val shown = (if (q.isEmpty()) loaded else loaded.filter { it.label.contains(q, ignoreCase = true) })
            .sortedByDescending { it.packageName in s.games }
        shown.forEach { app ->
            key(app.packageName) {
                // Only games with their own settings carry a line: it says what they use.
                SettingRow(app.label, s.games[app.packageName]?.let { gameSummary(it, s, st.screenHz) }, onClick = { editing = app.packageName })
            }
        }
        if (shown.isEmpty() && q.isNotEmpty()) Txt("No app called \"$q\".", style = VoimaType.Muted)
    }
}

/** What a game with its own settings uses: "Auto Half (60) · Fan Sport", "Max", "Stock". */
internal fun gameSummary(g: GameSettings, s: PowerSettings, screenHz: Int?): String = buildList {
    g.mode?.let { add(Banner.modeText(it, g.share ?: s.frameShare, s, screenHz)) }
    g.fan?.let { add("Fan " + Banner.fanName(it)) }
    g.overlay?.let { add(if (it) "Overlay shown" else "Overlay hidden") }
}.joinToString(" · ").ifEmpty { "Default" }

/** The per-game editor, inline. Every row but Target fps has a Default that follows the global setting. */
@Composable
private fun GameEditor(core: PowerCore, st: PowerState, app: InstalledApp, existing: GameSettings?, onDone: () -> Unit) {
    val s = st.settings
    val start = existing ?: GameSettings(app.packageName)
    var mode by remember(app.packageName) { mutableStateOf(start.mode) }
    var fan by remember(app.packageName) { mutableStateOf(start.fan) }
    // No Default for the target: pre-filled from the global one and always saved as the game's own share.
    var share by remember(app.packageName) { mutableStateOf(start.share ?: s.frameShare) }
    var park by remember(app.packageName) { mutableStateOf(start.park) }
    var priority by remember(app.packageName) { mutableStateOf(start.priority) }
    var overlay by remember(app.packageName) { mutableStateOf(start.overlay) }
    BackHandler(onBack = onDone)

    val modes: List<GameMode?> = buildList {
        add(null)
        PowerMode.entries.forEach { add(GameMode.Of(it)) }
        s.setups.forEach { add(GameMode.Setup(it.id)) }
        add(GameMode.Stock)
    }
    val auto = (mode ?: GameMode.Of(s.mode)) == GameMode.Of(PowerMode.AUTO)

    Section(app.label) {
        ChoiceRow("Mode", null, modes, mode, { gameModeName(it, s) }) { mode = it }
        ChoiceRow("Fan", null, listOf<FanMode?>(null) + FAN_MODES, fan, { it?.let(Banner::fanName) ?: "Default" }) { fan = it }
        if (auto) {
            val offers = st.screenHz?.let { FrameTarget.offered(it) }.orEmpty()
            FrameTargetRow(offers, FrameTarget.resolve(share, st.screenHz).running) { share = it }
            ChoiceRow("Park big cores", null, listOf(null, true, false), park, { when (it) { null -> "Default"; true -> "On"; false -> "Off" } }) { park = it }
            ChoiceRow("Priority", null, listOf<Priority?>(null) + Priority.entries, priority, { it?.let(::priorityName) ?: "Default" }) { priority = it }
        }
        ChoiceRow("Overlay", null, listOf(null, true, false), overlay, { when (it) { null -> "Default"; true -> "Show"; false -> "Hide" } }) { overlay = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Save") {
                val game = GameSettings(
                    pkg = app.packageName,
                    mode = mode,
                    fan = fan,
                    share = share.takeIf { auto },
                    park = park.takeIf { auto },
                    priority = priority.takeIf { auto },
                    overlay = overlay,
                )
                core.saveGame(game)
                onDone()
            }
            if (existing != null) {
                SecondaryButton("Remove") {
                    core.removeGame(app.packageName)
                    onDone()
                }
            }
            SecondaryButton("Cancel", onClick = onDone)
        }
    }
}

internal fun gameModeName(mode: GameMode?, s: PowerSettings): String = when (mode) {
    null -> "Default"
    GameMode.Stock -> "Stock (don't tune)"
    is GameMode.Setup -> s.setups.firstOrNull { it.id == mode.id }?.name ?: "Saved setup"
    is GameMode.Of -> Banner.modeName(mode.mode)
}
