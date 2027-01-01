package fi.voima.thor.ui.screens

import fi.voima.thor.ui.setup.DUO_NOTE
import fi.voima.thor.core.Feature
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.components.SliderRow
import fi.voima.thor.display.ScreenColors
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import fi.voima.thor.core.LocalLanguage
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.components.focusClick
import android.content.Intent
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import fi.voima.thor.core.Words
import fi.voima.thor.core.AppLanguage
import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.core.readPickedText
import fi.voima.thor.core.replaceText
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.overlay.Toasts
import fi.voima.thor.panel.service.PanelRuntime
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.core.settings.AppConfigBackup
import fi.voima.thor.core.settings.AppConfigResetter
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.ConfigImportResult
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.ui.components.holdsFocus
import fi.voima.thor.ui.NO_FILE_PICKER
import fi.voima.thor.ui.assistant.PanelConnection
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.sound.VoimaSpeakers
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.DangerButton
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.WithFocusNavigation
import fi.voima.thor.ui.focusOnReturn
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.lights.LightsDiagnosticsRow
import fi.voima.thor.ui.openOther
import fi.voima.thor.ui.power.DevicePage
import fi.voima.thor.ui.power.PowerDiagnosticsRow
import fi.voima.thor.ui.rememberChild
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.setup.AccessRows
import fi.voima.thor.ui.setup.REQUIRED
import fi.voima.thor.ui.setup.accessTitle
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** System's pages, each one step from its first screen. */
enum class SystemPage(@StringRes private val labelRes: Int, val icon: ImageVector) {
    ACCESS(R.string.permissions, Icons.Rounded.Security),
    HEALTH(R.string.device_health, Icons.Rounded.MonitorHeart),
    CHANGELOG(R.string.changelog, Icons.Rounded.NewReleases),
    CREDITS(R.string.credits, Icons.Rounded.Favorite),
    DIAGNOSTICS(R.string.diagnostics, Icons.Rounded.BugReport),
    PROBLEM_REPORT(R.string.report_a_problem, Icons.Rounded.BugReport);

    val label: String get() = str(labelRes)
}

/**
 * "System": appearance, advanced settings, updates, the screens, this Thor's permissions and health, backup & reset, and about.
 * Diagnostics shows only with Advanced settings on.
 */
@Composable
fun SystemScreen(
    rerunSetup: () -> Unit,
    onResetAll: (() -> Unit)? = null,
    hasUltraBlack: Boolean = rememberHasUltraBlack(),
) {
    val ctx = LocalContext.current
    var child by rememberChild()
    val page = SystemPage.entries.find { it.name == child }
    if (page != null) {
        SubPageHeader(str(R.string.system), page.label) { child = null }
        when (page) {
            SystemPage.ACCESS -> AccessPage()
            SystemPage.HEALTH -> DevicePage(remember { VoimaPower.of(ctx) })
            SystemPage.CHANGELOG -> ChangelogScreen()
            SystemPage.CREDITS -> CreditsPage()
            SystemPage.DIAGNOSTICS -> DiagnosticsPage { child = SystemPage.PROBLEM_REPORT.name }
            SystemPage.PROBLEM_REPORT -> ProblemReportPage()
        }
        return
    }
    val settings = remember { VoimaSettings.get(ctx) }
    val advanced = advanced()
    val status by rememberAccess()
    @Composable
    fun Open(p: SystemPage, detail: String? = null, value: String? = null) =
        NavRow(p.label, detail, icon = p.icon, value = value, modifier = Modifier.focusOnReturn(p.name)) { child = p.name }

    val app by settings.state.collectAsState()
    Section(str(R.string.appearance), Modifier.changeTarget("app-theme")) {
        ChoiceRow(str(R.string.app_theme), options = AppTheme.entries, selected = app.appTheme, optionLabel = { it.label }, icon = Icons.Rounded.DarkMode) { theme ->
            settings.update { it.copy(appTheme = theme) }
        }
        LanguageRows()
        ToggleRow(str(R.string.sounds), app.sounds, icon = Icons.AutoMirrored.Rounded.VolumeUp) { on ->
            settings.update { it.copy(sounds = on) }
        }
    }
    Section("") {
        ToggleRow(str(R.string.advanced_settings), advanced, str(R.string.show_tuning_and_diagnostic_options), icon = Icons.Rounded.Tune) { on ->
            settings.update { it.copy(advancedSettings = on) }
        }
    }
    UpdatesSection()
    val speakers by VoimaSpeakers.state.collectAsState()
    Section(str(R.string.screens)) {
        if (hasUltraBlack) UltraBlackRow(remember { PanelRuntime.get(ctx) })
        SliderRow(
            str(R.string.color_strength), app.saturation, ScreenColors.LEAST..ScreenColors.FULL, step = 5, ::percent, icon = Icons.Rounded.Palette,
        ) { percent -> settings.update { it.copy(saturation = percent) } }
    }
    Section(if (Thor.isDuo()) str(R.string.this_device) else str(R.string.this_thor)) {
        if (Thor.has(Feature.SOUND)) BetterSpeakers(app.betterSpeakers, speakers, equalizer = { SpeakerEqualizer(settings) }) { on -> settings.update { it.copy(betterSpeakers = on) } }
        LinkVolumeRow(remember { PanelRuntime.get(ctx) })
        Open(SystemPage.ACCESS, value = status.takeIf { it.isNotEmpty() }?.let(::accessSummary))
        Open(SystemPage.HEALTH, str(R.string.battery_storage_charging_displays_and))
        if (advanced) Open(SystemPage.DIAGNOSTICS, str(R.string.reports_and_the_bottom_screen_panels))
    }
    BackupAndResetSection(
        rerunSetup = rerunSetup,
        onResetAll = onResetAll ?: { AppConfigResetter.resetAll(ctx) },
    )
    Section(str(R.string.about)) {
        if (Thor.isLite()) SettingRow(str(R.string.thor_lite_support_is_experimental), LITE_ABOUT, icon = Icons.Rounded.Info) { StatusDot(Status.WARN) }
        if (Thor.isDuo()) SettingRow(str(R.string.retroid_pocket_duo_test), DUO_NOTE, icon = Icons.Rounded.Info) { StatusDot(Status.WARN) }
        LinksRow()
        if (Thor.underTest()) Open(SystemPage.PROBLEM_REPORT, str(R.string.save_or_copy_a_problem_report_and_self_check))
        BugReportRow()
        Open(SystemPage.CHANGELOG)
        Open(SystemPage.CREDITS)
    }
}

@Composable
private fun rememberHasUltraBlack(): Boolean {
    val ctx = LocalContext.current
    return remember { VendorFirmware.of(ctx).offers(PanelTile.ULTRA_BLACK) }
}

/** The Thor's own setting for its screens, written as the panel's tile writes it. */
@Composable
internal fun UltraBlackRow(runtime: PanelRuntime) {
    val thor by runtime.controls.state.collectAsStateWithLifecycle()
    // Nothing tells when AYN's settings change it. With them on the other screen this one stays resumed, and only the
    // focus shows that the player came back.
    LifecycleResumeEffect(runtime, LocalWindowInfo.current.isWindowFocused) {
        runtime.prefs.writeAsync { runtime.controls.refreshUltraBlack() }
        onPauseOrDispose {}
    }
    ToggleRow(str(R.string.ultra_black), thor.ultraBlack, icon = Icons.Rounded.Contrast) { runtime.pressTile(PanelTile.ULTRA_BLACK) }
}

@Composable
private fun LinkVolumeRow(runtime: PanelRuntime) {
    val revision by runtime.prefs.revision.collectAsStateWithLifecycle()
    val linked = remember(revision) { runtime.linkVolume }
    ToggleRow(str(R.string.volume_buttons_change_both_screens), linked, icon = Icons.Rounded.Link, modifier = Modifier.changeTarget("link-volume")) { on -> runtime.linkVolume = on }
}

@Composable
private fun LanguageRows() {
    val ctx = LocalContext.current
    var picked by remember(LocalLanguage.current) { mutableStateOf(AppLanguage.picked(ctx)) }
    LifecycleResumeEffect(Unit) {
        picked = AppLanguage.picked(ctx)
        onPauseOrDispose {}
    }
    ChoiceRow(
        str(R.string.language), options = AppLanguage.entries, selected = picked,
        optionLabel = { it.label },
        icon = Icons.Rounded.Language,
        inline = false, columns = if (compactWidth()) 1 else 2,
    ) { language ->
        picked = language
        AppLanguage.pick(ctx, language)
    }
    val inUse by Words.language.collectAsState()
    if (AppLanguage.shown(inUse) != AppLanguage.ENGLISH) {
        SettingRow(str(R.string.translation), str(R.string.tell_us_what_reads_wrong), onClick = {
            ctx.openOther(str(R.string.no_browser)) { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TRANSLATION_FEEDBACK))) }
        }, icon = Icons.Rounded.Translate) { ActionPill(str(R.string.report)) }
    }
}

/** Where Voimathor is online: three buttons beside each other, under each other on the narrow bottom screen. */
@Composable
private fun LinksRow() {
    val ctx = LocalContext.current
    val links = listOf(
        Triple(painterResource(R.drawable.ic_link_discord), str(R.string.discord), DISCORD),
        Triple(rememberVectorPainter(Icons.Rounded.Public), str(R.string.website), WEBSITE),
        Triple(painterResource(R.drawable.ic_link_github), str(R.string.github), "https://github.com/${BuildConfig.UPDATE_REPO}"),
    )
    @Composable
    fun Link(icon: Painter, name: String, url: String, modifier: Modifier) = Row(
        modifier.heightIn(min = 48.dp)
            .focusClick(RowShape) { ctx.openOther(str(R.string.no_browser)) { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
            .background(Voima.Sunken, RowShape),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = Voima.Accent)
        Txt(name, style = VoimaType.RowTitle, maxLines = 1)
    }
    FocusStrip {
        if (compactWidth()) Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            links.forEach { (icon, name, url) -> Link(icon, name, url, Modifier.fillMaxWidth()) }
        } else Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            links.forEach { (icon, name, url) -> Link(icon, name, url, Modifier.weight(1f)) }
        }
    }
}

private const val DISCORD = "https://discord.gg/MhmtnArs3f"
private const val WEBSITE = "https://voimathor.app"

private const val TRANSLATION_FEEDBACK = "https://github.com/${BuildConfig.UPDATE_REPO}/issues"

internal val LITE_ABOUT: String get() = str(R.string.it_has_never_been_tested_on_a_lite_a_bug)

/** Backup & reset card on the System hub: Save config, Load config, and Reset & start fresh. */
@Composable
internal fun BackupAndResetSection(
    onResetAll: () -> Unit,
    rerunSetup: () -> Unit = {},
    onSaveRequest: (() -> Unit)? = null,
    onLoadRequest: (() -> Unit)? = null,
    initialPendingImportJson: String? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }
    var pendingImportJson by remember { mutableStateOf(initialPendingImportJson) }
    var confirmReset by remember { mutableStateOf(false) }

    fun notify(message: String, isError: Boolean = false) {
        feedback = message
        feedbackIsError = isError
        Toasts.show(ctx, message)
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.replaceText(uri, AppConfigBackup.exportJson(ctx)) }
            }
            if (result.isSuccess) {
                notify(str(R.string.config_backup_saved))
            } else {
                notify(str(R.string.could_not_save_config_backup), isError = true)
            }
        }
    }

    val loadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    when (val text = ctx.contentResolver.readPickedText(uri)) {
                        null -> ConfigImportResult.Error(str(R.string.this_file_is_too_large_to_be_a_voimathor)) to null
                        else -> AppConfigBackup.validate(text) to text
                    }
                }.getOrNull()
            }
            if (loaded == null) {
                notify(str(R.string.could_not_read_that_file), isError = true)
                return@launch
            }
            val (check, json) = loaded
            when (check) {
                is ConfigImportResult.Success -> if (json != null) pendingImportJson = json
                is ConfigImportResult.Error -> notify(check.message, isError = true)
            }
        }
    }

    Section(str(R.string.backup_reset)) {
        SettingRow(
            str(R.string.save_config),
            str(R.string.export_your_voimathor_settings_to_a_json),
            onClick = {
                if (onSaveRequest != null) onSaveRequest()
                else ctx.openOther(NO_FILE_PICKER) { saveLauncher.launch(AppConfigBackup.suggestedFileName()) }
            },
            icon = Icons.Rounded.Save,
        ) {
            ActionPill(str(R.string.save))
        }
        SettingRow(
            str(R.string.load_config),
            str(R.string.restore_settings_from_a_saved_json_backup),
            onClick = {
                if (onLoadRequest != null) onLoadRequest()
                else ctx.openOther(NO_FILE_PICKER) { loadLauncher.launch(arrayOf("application/json", "*/*")) }
            },
            icon = Icons.Rounded.FileOpen,
        ) {
            ActionPill(str(R.string.load_2))
        }
        SettingRow(str(R.string.run_setup_again), str(R.string.your_settings_stay_as_they_are), onClick = rerunSetup, icon = Icons.Rounded.AutoFixHigh) {
            ActionPill(str(R.string.start))
        }
        SettingRow(
            str(R.string.reset_start_fresh),
            str(R.string.wipe_all_voimathor_settings_and_return_to),
            onClick = { confirmReset = true },
            icon = Icons.Rounded.RestartAlt,
        ) {
            ActionPill(str(R.string.reset))
        }
        feedback?.let { msg ->
            Txt(
                msg,
                Modifier.padding(top = 4.dp),
                style = VoimaType.Muted.copy(color = if (feedbackIsError) Voima.Error else Voima.Ok),
            )
        }
    }

    pendingImportJson?.let { json ->
        val cancelFocus = remember { FocusRequester() }
        Dialog(
            onDismissRequest = { pendingImportJson = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            WithFocusNavigation {
                FocusArea {
                    Column(
                        Modifier
                            .holdsFocus { cancelFocus.requestFocus() }
                            .padding(horizontal = 24.dp)
                            .background(Voima.Raised, RowShape)
                            .padding(24.dp)
                            .widthIn(max = 460.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Txt(str(R.string.replace_your_current_settings_with_this), style = VoimaType.Heading)
                        Txt(
                            str(R.string.your_panel_layout_and_look_power_and_fan),
                            style = VoimaType.Muted,
                        )
                        FocusStrip {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                                SecondaryButton(str(R.string.cancel), Modifier.focusRequester(cancelFocus)) {
                                    pendingImportJson = null
                                }
                                PrimaryButton(str(R.string.load_config)) {
                                    pendingImportJson = null
                                    when (val r = AppConfigBackup.importJson(ctx, json)) {
                                        is ConfigImportResult.Success -> notify(AppConfigBackup.RESTORED)
                                        is ConfigImportResult.Error -> notify(r.message, isError = true)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
        }
    }

    if (confirmReset) {
        val cancelFocus = remember { FocusRequester() }
        Dialog(
            onDismissRequest = { confirmReset = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            WithFocusNavigation {
                FocusArea {
                    Column(
                        Modifier
                            .holdsFocus { cancelFocus.requestFocus() }
                            .padding(horizontal = 24.dp)
                            .background(Voima.Raised, RowShape)
                            .padding(24.dp)
                            .widthIn(max = 480.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Txt(str(R.string.reset_all_settings), style = VoimaType.Heading)
                        Txt(
                            str(R.string.this_resets_your_panel_layout_look_power),
                            style = VoimaType.Body,
                        )
                        Txt(
                            str(R.string.your_android_permissions_and_saved),
                            style = VoimaType.Muted,
                        )
                        FocusStrip {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                                SecondaryButton(str(R.string.cancel), Modifier.focusRequester(cancelFocus)) {
                                    confirmReset = false
                                }
                                DangerButton(str(R.string.reset_start_fresh)) {
                                    confirmReset = false
                                    onResetAll()
                                }
                            }
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
        }
    }
}

/** The access status, read again whenever Voimathor comes back from a system page. Empty until root first answers. */
@Composable
private fun rememberAccess(): MutableState<Map<Grant, Boolean>> {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val status = remember { mutableStateOf(Privileges.last) }
    LifecycleResumeEffect(Unit) {
        val reading = scope.launch { status.value = withContext(Dispatchers.IO) { Privileges.status(ctx) } }
        onPauseOrDispose { reading.cancel() }
    }
    return status
}

/** The Permissions row's value: what is still missing, required before optional. */
internal fun accessSummary(status: Map<Grant, Boolean>): String {
    val missing = Grant.entries.filter { status[it] != true }
    val required = missing.count { it in REQUIRED }
    return when {
        required > 0 -> plural(R.plurals.permissions_required, required)
        missing.isNotEmpty() -> plural(R.plurals.permissions_optional, missing.size)
        else -> str(R.string.everything_allowed)
    }
}

/** Missing grants (required, then optional) in the order they had when the page opened, so rows never jump. */
internal fun accessOrder(status: Map<Grant, Boolean>): Pair<List<Grant>, List<Grant>> {
    val missing = Grant.entries.filter { status[it] != true }.sortedBy { it !in REQUIRED }
    return missing to Grant.entries.filter { it !in missing }
}

/**
 * Permissions: what is missing comes first; what is allowed sits in a list that opens on request.
 */
@Composable
private fun AccessPage() {
    var status by rememberAccess()
    if (status.isEmpty()) Section(str(R.string.access)) { Txt(str(R.string.checking), Modifier.padding(vertical = 8.dp), style = VoimaType.Muted) }
    else AccessContent(status) { status = it }
}

/** The Permissions page for a given [status]. The order is fixed when it opens, until an allowed one is taken away. */
@Composable
internal fun AccessContent(status: Map<Grant, Boolean>, onStatus: (Map<Grant, Boolean>) -> Unit) {
    var order by remember { mutableStateOf(accessOrder(status)) }
    if (order.second.any { status[it] != true }) order = accessOrder(status)
    val (missing, allowed) = order
    var showAllowed by rememberSaveable { mutableStateOf(false) }
    val sought = LocalNav.current?.sought
    LaunchedEffect(sought) { if (sought != null && allowed.any { accessTitle(it) in sought.names }) showAllowed = true }
    if (missing.isEmpty()) {
        Section(str(R.string.access)) { SettingRow(str(R.string.everything_is_allowed), icon = Icons.Rounded.CheckCircle) { StatusDot(Status.OK) } }
    } else {
        Section(str(R.string.still_to_allow)) { AccessRows(status, missing, onStatus = onStatus) }
    }
    if (allowed.isNotEmpty()) {
        Section(str(R.string.allowed)) {
            SettingRow(plural(R.plurals.permissions_allowed, allowed.size), onClick = { showAllowed = !showAllowed }, icon = Icons.Rounded.CheckCircle) {
                ActionPill(if (showAllowed) str(R.string.hide) else str(R.string.show))
            }
            if (showAllowed) AccessRows(status, allowed, summary = false, onStatus = onStatus)
        }
    }
}

/** System > Diagnostics (Advanced settings): the reports to copy, then the bottom screen panel's connection. */
@Composable
private fun DiagnosticsPage(onOpenProblemReport: () -> Unit = {}) {
    val ctx = LocalContext.current
    Section(str(R.string.reports)) {
        if (Thor.underTest()) NavRow(str(R.string.report_a_problem), str(R.string.save_or_copy_a_problem_report_and_self_check), icon = Icons.Rounded.BugReport) {
            onOpenProblemReport()
        }
        BugReportRow()
        PowerDiagnosticsRow()
        if (remember { VoimaLights.of(ctx).state.value.supported }) LightsDiagnosticsRow()
    }
    PanelConnection(remember { PanelSettings(ctx) })
}

/** One text with everything a bug report needs; its note says it holds no personal data. */
@Composable
private fun BugReportRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var copying by remember { mutableStateOf(false) }
    SettingRow(str(R.string.copy_report_for_a_bug), BUG_REPORT_NOTE, onClick = {
        if (!copying) {
            copying = true
            scope.launch {
                val text = withContext(Dispatchers.IO) { Words.inEnglish { BugReport.read(ctx) } }
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor bug report", text))
                Toasts.show(ctx, str(R.string.report_copied))
                copying = false
            }
        }
    }, icon = Icons.Rounded.ContentCopy) { ActionPill(if (copying) str(R.string.copying) else str(R.string.copy)) }
}

internal val BUG_REPORT_NOTE: String get() = str(if (Thor.isDuo()) R.string.settings_this_devices_state_and_recent else R.string.settings_this_thors_state_and_recent_events)

@Composable
private fun CreditsPage() {
    Section("") {
        listOf(
            "Voimathor" to str(R.string.free_software_under_the_gnu_gpl_version_2),
            "Nunito, Fredoka and JetBrains Mono" to "via Nori-Oppi/brand · SIL OFL 1.1",
            "Atkinson Hyperlegible Next" to "Braille Institute and Applied Design Works · SIL OFL 1.1",
            "Pixelify Sans" to "The Pixelify Sans Project Authors · SIL OFL 1.1",
        ).forEach { (n, d) -> SettingRow(n, d) }
        Txt(
            str(R.string.inspired_by_earlier_apps_for_the_bottom),
            style = VoimaType.Muted,
        )
    }
}
