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
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.GuardDraft
import fi.voima.thor.ui.rememberDraftGate
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class InstalledApp(val packageName: String, val label: String)

/** The Games tab: the per-game switch, the games with their own settings, then every other app to add (section 9). */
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
    val loaded = apps
    if (loaded == null) {
        Section("") { Txt("Loading apps…", style = VoimaType.Muted) }
        return
    }
    val (configured, others) = loaded.partition { it.packageName in s.games }
    Section("Your games") {
        configured.forEach { app ->
            key(app.packageName) {
                NavRow(app.label, s.games[app.packageName]?.let { gameSummary(it, s, st.screenHz) }, value = "Edit") {
                    editing = app.packageName
                }
            }
        }
        if (configured.isEmpty()) Txt("No game has its own settings yet. Add one below.", style = VoimaType.Muted)
    }
    Section("Add game") {
        TextInputRow("Search", query, placeholder = "App name") { query = it }
        val q = query.trim()
        val shown = if (q.isEmpty()) others else others.filter { it.label.contains(q, ignoreCase = true) }
        shown.forEach { app ->
            key(app.packageName) { SettingRow(app.label, onClick = { editing = app.packageName }) }
        }
        if (shown.isEmpty()) {
            Txt(if (q.isNotEmpty()) "No app called \"$q\"." else "Every app already has its own settings.", style = VoimaType.Muted)
        }
    }
}

/** What a game with its own settings uses: "Auto 60 fps · Fan Sport", "Max", "Stock". */
internal fun gameSummary(g: GameSettings, s: PowerSettings, screenHz: Int?): String = buildList {
    g.mode?.let { add(Banner.modeText(it, g.share ?: s.frameShare, s, screenHz)) }
    g.fan?.let { add("Fan " + Banner.fanName(it)) }
    g.overlay?.let { add(if (it) "Overlay shown" else "Overlay hidden") }
}.joinToString(" · ").ifEmpty { "Default" }

/** An inherited choice, named with the value it inherits now: "Use global (Auto)". */
internal fun inherited(global: String) = "Use global ($global)"

internal fun onOff(on: Boolean) = if (on) "On" else "Off"

/**
 * The per-game editor, inline. Every row but Target fps can follow the global setting, and says what that is now.
 * Save and Cancel sit at the top, so they are in view on entry. Leaving with unsaved changes asks first.
 */
@Composable
internal fun GameEditor(core: PowerCore, st: PowerState, app: InstalledApp, existing: GameSettings?, onDone: () -> Unit) {
    val s = st.settings
    val start = existing ?: GameSettings(app.packageName)
    var mode by remember(app.packageName) { mutableStateOf(start.mode) }
    var fan by remember(app.packageName) { mutableStateOf(start.fan) }
    // No global choice for the target: pre-filled from the global one and always saved as the game's own share.
    var share by remember(app.packageName) { mutableStateOf(start.share ?: s.frameShare) }
    var park by remember(app.packageName) { mutableStateOf(start.park) }
    var priority by remember(app.packageName) { mutableStateOf(start.priority) }
    var overlay by remember(app.packageName) { mutableStateOf(start.overlay) }
    var confirmRemove by remember(app.packageName) { mutableStateOf(false) }

    val modes: List<GameMode?> = buildList {
        add(null)
        PowerMode.entries.forEach { add(GameMode.Of(it)) }
        s.setups.forEach { add(GameMode.Setup(it.id)) }
        add(GameMode.Stock)
    }
    val auto = (mode ?: GameMode.Of(s.mode)) == GameMode.Of(PowerMode.AUTO)
    fun draft() = GameSettings(
        pkg = app.packageName,
        mode = mode,
        fan = fan,
        share = share.takeIf { auto },
        park = park.takeIf { auto },
        priority = priority.takeIf { auto },
        overlay = overlay,
    )
    // What Save would write on entry; any difference from it is unsaved.
    val initial = remember(app.packageName) { draft() }
    val dirty = draft() != initial
    val gate = rememberDraftGate()
    GuardDraft(gate, app.label, dirty) { core.saveGame(draft()); true }
    BackHandler { gate.leave(onDone) }

    val advanced = advanced()
    Section(app.label) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Save") {
                core.saveGame(draft())
                onDone()
            }
            SecondaryButton("Cancel", onClick = onDone)
        }
        ChoiceRow("Mode", null, modes, mode, { it?.let { m -> gameModeName(m, s) } ?: inherited(Banner.modeName(s.mode)) }) { mode = it }
        ChoiceRow(
            "Fan",
            null,
            listOf<FanMode?>(null) + FanMode.PROFILES,
            fan,
            { it?.let(Banner::fanName) ?: inherited(s.fanMode?.let(Banner::fanName) ?: "Thor's own") },
        ) { fan = it }
        if (auto) {
            val offers = st.screenHz?.let { FrameTarget.offered(it) }.orEmpty()
            FrameTargetRow(offers, FrameTarget.resolve(share, st.screenHz).running, frameGenNote(st).takeIf { st.auto?.pkg == app.packageName }) { share = it }
            if (offers.isNotEmpty()) Txt("Auto keeps this game's own target, starting from the global one.", style = VoimaType.Muted)
            // Tuning rows show with Advanced settings, or while this game has its own value for them.
            if (advanced || park != null) {
                ChoiceRow("Park big cores", PARK_DETAIL, listOf(null, true, false), park, { it?.let(::onOff) ?: inherited(onOff(s.park)) }) { park = it }
            }
            if (advanced || priority != null) {
                ChoiceRow("Priority", null, listOf<Priority?>(null) + Priority.entries, priority, { it?.let(::priorityName) ?: inherited(priorityName(s.priority)) }) {
                    priority = it
                }
            }
        }
        ChoiceRow(
            "Overlay",
            null,
            listOf(null, true, false),
            overlay,
            { when (it) { null -> inherited(if (s.overlay) "Show" else "Hide"); true -> "Show"; false -> "Hide" } },
        ) { overlay = it }
        if (existing != null) {
            if (confirmRemove) {
                Txt("Remove ${app.label}'s own settings? It follows the global settings again.", style = VoimaType.Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Remove") {
                        core.removeGame(app.packageName)
                        onDone()
                    }
                    SecondaryButton("Keep them") { confirmRemove = false }
                }
            } else {
                Row { SecondaryButton("Remove from Your games") { confirmRemove = true } }
            }
        }
    }
}

internal fun gameModeName(mode: GameMode?, s: PowerSettings): String = when (mode) {
    null -> "Default"
    GameMode.Stock -> "Stock (don't tune)"
    is GameMode.Setup -> s.setups.firstOrNull { it.id == mode.id }?.name ?: "Saved profile"
    is GameMode.Of -> Banner.modeName(mode.mode)
}
