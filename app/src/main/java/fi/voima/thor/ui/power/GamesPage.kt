@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package fi.voima.thor.ui.power

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import fi.voima.thor.core.LocalLanguage
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.ui.percent
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.gyro.GyroConfig
import fi.voima.thor.power.gyro.GyroHoldButton
import fi.voima.thor.power.gyro.GyroMode
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.ui.components.AppIcons
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.GuardDraft
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.components.rowsToBuild
import fi.voima.thor.ui.components.showWithBelow
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.rememberDraftGate
import fi.voima.thor.ui.rememberEditing
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SliderRow
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.components.faceButtons
import fi.voima.thor.ui.setup.EmptySpot
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.SealWear
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class InstalledApp(val packageName: String, val label: String)

/** Every app with an icon in a launcher but Voimathor, by name; null while they load. [launchers]: also those without an icon. */
@Composable
internal fun rememberInstalledApps(launchers: Boolean = false): List<InstalledApp>? {
    val ctx = LocalContext.current
    DisposableEffect(Unit) { onDispose { AppIcons.clear() } }
    val apps by produceState<List<InstalledApp>?>(null, LocalLanguage.current) {
        value = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            fun starts(category: String, flags: Int = 0) = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), PackageManager.MATCH_ALL or flags)
            // Below 0 is Android's stand-in launcher for while the Thor starts.
            (starts(Intent.CATEGORY_LAUNCHER) + if (launchers) starts(Intent.CATEGORY_HOME, PackageManager.MATCH_DEFAULT_ONLY).filter { it.priority >= 0 } else emptyList())
                .asSequence()
                .map { it.activityInfo }
                .filter { it.packageName != ctx.packageName }
                .distinctBy { it.packageName }
                .map { InstalledApp(it.packageName, it.loadLabel(pm).toString()) }
                .sortedBy { it.label.lowercase() }
                .toList()
        }
    }
    return apps
}

/** The Games tab: the per-game switch, the games with their own settings, then every other app to add. */
@Composable
internal fun GamesPage(core: PowerCore, st: PowerState) {
    val ctx = LocalContext.current
    val s = st.settings
    val apps = rememberInstalledApps()
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberEditing()
    val scrolled = (LocalNav.current?.let { it.scrolls[it.route.scrollKey]?.value } ?: 0) > 0

    val editApp = editing?.let { pkg -> apps?.let { all -> all.firstOrNull { it.packageName == pkg } ?: InstalledApp(pkg, pkg) } }
    if (editApp != null) {
        GameEditor(core, st, editApp, s.games[editApp.packageName]) { editing = null }
        return
    }

    Section("") {
        ToggleRow(str(R.string.per_game_settings), s.perGame, icon = Icons.Rounded.SportsEsports) { ctx.openGrant(core.setPerGame(it)) }
        ToggleRow(str(R.string.banner_when_settings_switch), s.banner, icon = Icons.Rounded.Notifications) { core.setBanner(it) }
    }
    val loaded = apps
    if (loaded == null) {
        Section("") { Txt(str(R.string.loading_apps), style = VoimaType.Muted) }
        return
    }
    val (configured, others) = loaded.partition { it.packageName in s.games }
    // Settings of a game that was uninstalled, or that came in with Load config: only here can they be removed.
    val gone = s.games.keys - loaded.map { it.packageName }.toSet()
    Section(str(R.string.your_games)) {
        (configured + gone.map { InstalledApp(it, it) }).forEach { app ->
            key(app.packageName) {
                val detail = if (app.packageName in gone) str(R.string.not_installed) else s.games[app.packageName]?.let { gameSummary(it, s, st.screenHz) }
                NavRow(app.label, detail, value = str(R.string.edit), app = app.packageName) {
                    editing = app.packageName
                }
            }
        }
        if (s.games.isEmpty()) EmptySpot(SealMood.PLAYFUL, str(R.string.no_game_has_its_own_settings_yet_add_one), SealWear.SHADES)
    }
    Section(str(R.string.add_game)) {
        val q = query.trim()
        val shown = if (q.isEmpty()) others else others.filter { it.label.contains(q, ignoreCase = true) }
        // The section is at the bottom of the page: what was found has to come up from under the edge.
        val row = remember { BringIntoViewRequester() }
        val room = with(LocalDensity.current) { (56.dp * (1 + shown.size.coerceAtMost(4))).toPx() }
        var typed by remember { mutableStateOf(false) }
        LaunchedEffect(q) { if (typed && q.isNotEmpty()) row.showWithBelow(room) }
        TextInputRow(str(R.string.search), query, str(R.string.app_name_hint), Modifier.bringIntoViewRequester(row)) {
            typed = true
            query = it
        }
        AppRows(shown, allAtOnce = scrolled && !typed) { editing = it.packageName }
        if (shown.isEmpty()) {
            if (q.isNotEmpty()) EmptySpot(SealMood.PEEKING, str(R.string.no_app_called_x, q)) else EmptySpot(SealMood.PROUD, str(R.string.every_app_already_has_its_own_settings))
        }
    }
}

/** A row per app, built over several frames unless [allAtOnce] is set so a scrolled list returns to its place. */
@Composable
internal fun AppRows(apps: List<InstalledApp>, allAtOnce: Boolean = false, onPick: (InstalledApp) -> Unit) {
    val shown = if (allAtOnce) apps else apps.take(rowsToBuild(apps.size, apps))
    shown.forEach { app ->
        key(app.packageName) { SettingRow(app.label, onClick = { onPick(app) }, app = app.packageName) }
    }
}

/** Search and a switch per app. Shows the apps in [chosen] first, also uninstalled ones: only here can they be taken out. */
@Composable
internal fun AppToggles(apps: List<InstalledApp>, chosen: Set<String>, onChange: (String, Boolean) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    // In the order the list opened with: a row that moved when switched would take the focus along.
    val first = remember { chosen }
    TextInputRow(str(R.string.search), query, placeholder = str(R.string.app_name_hint)) { query = it }
    val q = query.trim()
    val gone = remember(apps) { first - apps.map { it.packageName }.toSet() }
    val shown = remember(apps, q) {
        (apps + gone.map { InstalledApp(it, it) }).filter { it.label.contains(q, ignoreCase = true) }.sortedByDescending { it.packageName in first }
    }
    shown.take(rowsToBuild(shown.size, shown)).forEach { app ->
        key(app.packageName) {
            val detail = if (app.packageName in gone) str(R.string.not_installed) else null
            ToggleRow(app.label, app.packageName in chosen, detail, app = app.packageName) { on -> onChange(app.packageName, on) }
        }
    }
    if (shown.isEmpty() && q.isNotEmpty()) EmptySpot(SealMood.PEEKING, str(R.string.no_app_called_x, q))
}

/** What a game with its own settings uses: "Auto 60 fps · Fan Sport", "Max", "30 fps · Priority Smooth". */
internal fun gameSummary(g: GameSettings, s: PowerSettings, screenHz: Int?): String = buildList {
    val mode = g.mode
    if (mode != null) add(Banner.modeText(mode, g.share ?: s.frameShare, s, screenHz))
    else g.share?.let { add(FrameTarget.resolve(it, screenHz).label) }
    g.fan?.let { add(str(R.string.fan_x, g.fanSpeed?.let { p -> percent(p) } ?: Banner.fanName(it))) }
    g.priority?.let { add(str(R.string.auto_favours_x, priorityName(it))) }
    g.park?.let { add(str(R.string.rest_the_fastest_core_x, onOff(it))) }
    g.wattLimit?.let { add(str(R.string.power_limit_x, wattLimitName(it))) }
    g.overlay?.let { add(if (it) str(R.string.overlay_shown) else str(R.string.overlay_hidden)) }
    g.buttons?.let { add(str(R.string.x_buttons, Banner.buttonsName(it))) }
    if (g.gyro?.active == true) add(str(R.string.gyro_aiming))
}.joinToString(" · ").ifEmpty { str(R.string.t_default) }

/** An inherited choice, named with the value it inherits now: "Use global (Auto)". */
internal fun inherited(global: String) = str(R.string.use_global_x, global)

internal fun onOff(on: Boolean) = if (on) str(R.string.on) else str(R.string.off)

/**
 * The per-game editor, inline. Every row but Target fps can follow the global setting, and says what that is now.
 * Save and Cancel sit at the top, so they are in view on entry. Leaving with unsaved changes asks first.
 */
@Composable
internal fun GameEditor(core: PowerCore, st: PowerState, app: InstalledApp, existing: GameSettings?, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val s = st.settings
    // No global choice for the target: pre-filled from the global one and always saved as the game's own share.
    val stored = (existing ?: GameSettings(app.packageName)).let { it.copy(share = it.share ?: s.frameShare) }
    var start by rememberSaveable(app.packageName) { mutableStateOf(stored) }
    var mode by rememberSaveable(app.packageName) { mutableStateOf(start.mode) }
    var fan by rememberSaveable(app.packageName) { mutableStateOf(start.fan) }
    var share by rememberSaveable(app.packageName) { mutableStateOf(start.share) }
    var park by rememberSaveable(app.packageName) { mutableStateOf(start.park) }
    var priority by rememberSaveable(app.packageName) { mutableStateOf(start.priority) }
    var wattLimit by rememberSaveable(app.packageName) { mutableStateOf(start.wattLimit) }
    var overlay by rememberSaveable(app.packageName) { mutableStateOf(start.overlay) }
    var buttons by rememberSaveable(app.packageName) { mutableStateOf(start.buttons) }
    var gyro by rememberSaveable(app.packageName) { mutableStateOf(start.gyro ?: GyroConfig()) }
    var showGyroPreview by remember(app.packageName) { mutableStateOf(false) }
    var confirmRemove by remember(app.packageName) { mutableStateOf(false) }
    // The quick menu can write the same entry while this is open: the rows the player hasn't changed here follow it.
    if (stored != start) {
        if (mode == start.mode) mode = stored.mode
        if (fan == start.fan) fan = stored.fan
        if (share == start.share) share = stored.share
        if (park == start.park) park = stored.park
        if (priority == start.priority) priority = stored.priority
        if (wattLimit == start.wattLimit) wattLimit = stored.wattLimit
        if (overlay == start.overlay) overlay = stored.overlay
        if (buttons == start.buttons) buttons = stored.buttons
        if (gyro == (start.gyro ?: GyroConfig())) gyro = stored.gyro ?: GyroConfig()
        start = stored
    }

    val modes: List<GameMode?> = buildList {
        add(null)
        s.offeredModes((mode as? GameMode.Of)?.mode, custom = true).forEach { add(GameMode.Of(it)) }
        s.setups.forEach { add(GameMode.Setup(it.id)) }
        add(GameMode.Stock)
    }
    val auto = (mode ?: GameMode.Of(s.mode)) == GameMode.Of(PowerMode.AUTO)
    fun draft() = toSave(GameSettings(app.packageName, mode, fan, share, park, priority, overlay, wattLimit, buttons, stored.fanSpeed.takeIf { fan == stored.fan }, gyro.takeIf { it.active }?.normalized()))
    val dirty = draft() != toSave(start)
    val gate = rememberDraftGate()
    // The first game turns Per-game settings on: saving it would do nothing otherwise.
    val save = {
        core.saveGame(draft())
        if (s.games.isEmpty() && !s.perGame) ctx.openGrant(core.setPerGame(true))
    }
    GuardDraft(gate, app.label, dirty) { save(); true }
    BackHandler { gate.leave(onDone) }

    val advanced = advanced()
    Section(app.label) {
        FocusStrip {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                SecondaryButton(str(R.string.cancel), onClick = onDone)
                PrimaryButton(str(R.string.save)) {
                    save()
                    onDone()
                }
            }
        }
        val hasPower = fi.voima.thor.core.Thor.has(fi.voima.thor.core.Feature.POWER)
        if (hasPower) {
            ChoiceRow(str(R.string.mode), null, modes, mode, { it?.let { m -> gameModeName(m, s) } ?: inherited(Banner.modeName(s.mode)) }, icon = Icons.Rounded.Bolt) { mode = it }
            ChoiceRow(
                str(R.string.fan),
                null,
                listOf<FanMode?>(null) + FanMode.PROFILES + listOfNotNull(fan?.takeIf { it !in FanMode.PROFILES }),
                fan,
                { it?.let(Banner::fanName) ?: inherited(s.fanMode?.let(Banner::fanName) ?: str(R.string.thors_own)) },
                icon = Icons.Rounded.Air,
            ) { fan = it }
            if (auto) {
                val offers = st.screenHz?.let { FrameTarget.offered(it) }.orEmpty()
                FrameTargetRow(offers, FrameTarget.resolve(share ?: s.frameShare, st.screenHz).running, frameGenNote(st).takeIf { st.auto?.pkg == app.packageName }) { share = it }
                // Tuning rows show with Advanced settings, or while this game has its own value for them.
                if (advanced || park != null) {
                    ChoiceRow(str(R.string.park_big_cores), PARK_DETAIL, listOf(null, false, true), park, { it?.let(::onOff) ?: inherited(onOff(s.park)) }, icon = Icons.Rounded.Memory) { park = it }
                }
                if (advanced || priority != null) {
                    ChoiceRow(str(R.string.priority), null, listOf<Priority?>(null) + Priority.entries, priority, { it?.let(::priorityName) ?: inherited(priorityName(s.priority)) }, icon = Icons.Rounded.Balance) {
                        priority = it
                    }
                }
                if (advanced || wattLimit != null) {
                    ChoiceRow(
                        str(R.string.power_limit),
                        wattLimitDetail(wattLimit ?: s.wattLimit),
                        listOf(null, 0) + PowerSettings.WATT_LIMITS.reversed(),
                        wattLimit,
                        { it?.let(::wattLimitName) ?: inherited(wattLimitName(s.wattLimit)) },
                        icon = Icons.Rounded.VerticalAlignTop,
                    ) { wattLimit = it }
                }
            }
            ChoiceRow(
                str(R.string.overlay),
                null,
                listOf(null, false, true),
                overlay,
                { when (it) { null -> inherited(if (s.overlay) str(R.string.show) else str(R.string.hide)); true -> str(R.string.show); false -> str(R.string.hide) } },
                icon = Icons.Rounded.Layers,
            ) { overlay = it }
        }
        if (hasPower || remember(ctx) { fi.voima.thor.core.VendorFirmware.of(ctx).offers(fi.voima.thor.panel.model.PanelTile.CONTROLLER_STYLE) }) {
            val usual = faceButtons().style
            ChoiceRow(
                str(R.string.buttons_work_like),
                null,
                listOf(null, ControllerStyle.ODIN, ControllerStyle.XBOX),
                buttons,
                { it?.let(Banner::buttonsName) ?: inherited(Banner.buttonsName(usual)) },
                icon = Icons.Rounded.SportsEsports,
            ) { buttons = it }
        }
        ChoiceRow(
            str(R.string.gyro_aiming),
            if (fi.voima.thor.core.Thor.isDuo() || fi.voima.thor.core.Thor.isLite()) str(R.string.untested_on_this_device) else null,
            GyroMode.entries,
            gyro.mode,
            { it.label },
            icon = Icons.Rounded.ScreenRotation,
        ) { gyro = gyro.copy(mode = it) }
        if (gyro.mode == GyroMode.WHILE_HELD) {
            ChoiceRow(
                str(R.string.activation_button),
                null,
                GyroHoldButton.entries,
                gyro.hold,
                { it.label },
                icon = Icons.Rounded.TouchApp,
            ) { gyro = gyro.copy(hold = it) }
        }
        if (gyro.active) {
            SliderRow(
                str(R.string.sensitivity),
                gyro.sensitivity,
                GyroConfig.MIN_SENSITIVITY..GyroConfig.MAX_SENSITIVITY,
                step = 1,
                valueText = { "$it" },
                onChange = { gyro = gyro.copy(sensitivity = it) },
                icon = Icons.Rounded.Speed,
            )
            ToggleRow(
                str(R.string.invert_y_axis),
                gyro.invertY,
                icon = Icons.Rounded.SwapVert,
            ) { gyro = gyro.copy(invertY = it) }
            FocusStrip {
                Row {
                    SecondaryButton(str(R.string.test_gyro)) { showGyroPreview = true }
                }
            }
        }
        if (showGyroPreview && gyro.active) {
            GyroPreviewDialog(
                config = gyro,
                onChange = { gyro = it },
                onClose = { showGyroPreview = false },
            )
        }
        if (existing != null) {
            if (confirmRemove) {
                Txt(str(R.string.remove_x_s_own_settings_it_follows_the, app.label), style = VoimaType.Muted)
                FocusStrip {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(str(R.string.keep_them)) { confirmRemove = false }
                        SecondaryButton(str(R.string.remove)) {
                            core.removeGame(app.packageName)
                            onDone()
                        }
                    }
                }
            } else {
                FocusStrip { Row { SecondaryButton(str(R.string.remove_from_your_games)) { confirmRemove = true } } }
            }
        }
    }
}

/**
 * What Save writes for the rows in [g]. A game that follows the global mode keeps its own values while that mode hides
 * them: it can be Auto again at any time.
 */
private fun toSave(g: GameSettings): GameSettings =
    if (g.mode == null || g.mode == GameMode.Of(PowerMode.AUTO)) g else g.copy(share = null, park = null, priority = null, wattLimit = null)

internal fun gameModeName(mode: GameMode?, s: PowerSettings): String = when (mode) {
    null -> str(R.string.t_default)
    GameMode.Stock -> str(R.string.thors_own)
    is GameMode.Setup -> s.setups.firstOrNull { it.id == mode.id }?.name ?: str(R.string.saved_profile)
    is GameMode.Of -> Banner.modeName(mode.mode)
}
