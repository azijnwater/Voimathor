package fi.voima.thor.ui.screens

import fi.voima.thor.panel.overlay.Toasts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.core.settings.AppConfigBackup
import fi.voima.thor.core.settings.AppConfigResetter
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.ConfigImportResult
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.ui.assistant.PanelConnection
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.DangerButton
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
import fi.voima.thor.ui.focusOnReturn
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.lights.LightsDiagnosticsRow
import fi.voima.thor.ui.power.DevicePage
import fi.voima.thor.ui.power.PowerDiagnosticsRow
import fi.voima.thor.ui.rememberChild
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.setup.AccessRows
import fi.voima.thor.ui.setup.REQUIRED
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** System's pages, each one step from its first screen. */
enum class SystemPage(val label: String) {
    ACCESS("Permissions and setup"),
    HEALTH("Device health"),
    CHANGELOG("Changelog"),
    CREDITS("Credits"),
    DIAGNOSTICS("Diagnostics"),
}

/**
 * "System": appearance, advanced settings, updates, this Thor's permissions and health, backup & reset, and about.
 * Diagnostics shows only with Advanced settings on.
 */
@Composable
fun SystemScreen(
    rerunSetup: () -> Unit,
    onResetAll: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var child by rememberChild()
    val page = SystemPage.entries.find { it.name == child }
    if (page != null) {
        SubPageHeader("System", page.label) { child = null }
        when (page) {
            SystemPage.ACCESS -> AccessPage(rerunSetup)
            SystemPage.HEALTH -> DevicePage(remember { VoimaPower.of(ctx) })
            SystemPage.CHANGELOG -> ChangelogScreen()
            SystemPage.CREDITS -> CreditsPage()
            SystemPage.DIAGNOSTICS -> DiagnosticsPage()
        }
        return
    }
    val settings = remember { VoimaSettings.get(ctx) }
    val advanced = advanced()
    val status = rememberAccess()
    @Composable
    fun Open(p: SystemPage, detail: String? = null, value: String? = null) =
        NavRow(p.label, detail, value = value, modifier = Modifier.focusOnReturn(p.name)) { child = p.name }

    val app by settings.state.collectAsState()
    Section("Appearance", Modifier.changeTarget("app-theme")) {
        ChoiceRow("App theme", options = AppTheme.entries, selected = app.appTheme, optionLabel = { it.label }) { theme ->
            settings.update { it.copy(appTheme = theme) }
        }
    }
    Section("") {
        ToggleRow("Advanced settings", advanced, "Show tuning and diagnostic options") { on ->
            settings.update { it.copy(advancedSettings = on) }
        }
    }
    UpdatesSection()
    Section("This Thor") {
        Open(SystemPage.ACCESS, value = accessSummary(status))
        Open(SystemPage.HEALTH, "Battery, storage, charging, displays and cooling")
        if (advanced) Open(SystemPage.DIAGNOSTICS, "Reports and the bottom screen panel's connection")
    }
    BackupAndResetSection(
        onResetAll = onResetAll ?: { AppConfigResetter.resetAll(ctx) },
    )
    Section("About") {
        // The version sits at the top of Updates.
        Open(SystemPage.CHANGELOG)
        BugReportRow()
        Open(SystemPage.CREDITS)
        if (advanced) {
            SettingRow(
                "Debug tools",
                if (BuildConfig.DEBUG) "This is a debug build: the debug receiver answers adb broadcasts" else "Off in release builds",
            ) { StatusDot(if (BuildConfig.DEBUG) Status.WARN else Status.OK) }
        }
    }
}

/** Backup & reset card on the System hub: Save config, Load config, and Reset & start fresh. */
@Composable
internal fun BackupAndResetSection(
    onResetAll: () -> Unit,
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
                runCatching {
                    val json = AppConfigBackup.exportJson(ctx)
                    val out = ctx.contentResolver.openOutputStream(uri) ?: error("Could not open file for writing.")
                    out.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
            }
            if (result.isSuccess) {
                notify("Config backup saved.")
            } else {
                notify("Could not save config backup.", isError = true)
            }
        }
    }

    val loadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = ctx.contentResolver.openInputStream(uri) ?: return@runCatching null
                    stream.use { input ->
                        val maxBytes = 1_048_576
                        val buf = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(chunk)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) {
                                return@runCatching ConfigImportResult.Error("This file is too large to be a Voimathor backup.") to null
                            }
                            buf.write(chunk, 0, n)
                        }
                        val text = buf.toString(Charsets.UTF_8.name())
                        AppConfigBackup.validate(text) to text
                    }
                }.getOrNull()
            }
            if (loaded == null) {
                notify("Could not read that file.", isError = true)
                return@launch
            }
            val (check, json) = loaded
            when (check) {
                is ConfigImportResult.Success -> if (json != null) pendingImportJson = json
                is ConfigImportResult.Error -> notify(check.message, isError = true)
            }
        }
    }

    Section("Backup & reset") {
        SettingRow(
            "Save config",
            "Export your Voimathor settings to a JSON file",
            onClick = {
                if (onSaveRequest != null) onSaveRequest()
                else saveLauncher.launch(AppConfigBackup.suggestedFileName())
            },
        ) {
            ActionPill("Save")
        }
        SettingRow(
            "Load config",
            "Restore settings from a saved JSON backup",
            onClick = {
                if (onLoadRequest != null) onLoadRequest()
                else loadLauncher.launch(arrayOf("application/json", "*/*"))
            },
        ) {
            ActionPill("Load")
        }
        SettingRow(
            "Reset & start fresh",
            "Wipe all Voimathor settings and return to first-run setup",
            onClick = { confirmReset = true },
        ) {
            ActionPill("Reset")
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
            Column(
                Modifier
                    .padding(horizontal = 24.dp)
                    .background(Voima.Raised, RowShape)
                    .padding(24.dp)
                    .widthIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Txt("Replace your current settings with this backup?", style = VoimaType.Heading)
                Txt(
                    "Your panel layout and look, power and fan profiles, sleep, lights, and capture settings will be replaced. Android permissions, saved screenshots and clips stay untouched.",
                    style = VoimaType.Muted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Cancel", Modifier.focusRequester(cancelFocus)) {
                        pendingImportJson = null
                    }
                    PrimaryButton("Load config") {
                        pendingImportJson = null
                        when (val r = AppConfigBackup.importJson(ctx, json)) {
                            is ConfigImportResult.Success -> notify(AppConfigBackup.RESTORED)
                            is ConfigImportResult.Error -> notify(r.message, isError = true)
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
            Column(
                Modifier
                    .padding(horizontal = 24.dp)
                    .background(Voima.Raised, RowShape)
                    .padding(24.dp)
                    .widthIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Txt("Reset all settings?", style = VoimaType.Heading)
                Txt(
                    "This resets your panel layout & look, power, fan and per-game profiles, sleep, lights, and replay settings, then takes you back to the fresh setup guide.",
                    style = VoimaType.Body,
                )
                Txt(
                    "Your Android permissions and saved screenshots or replays are kept.",
                    style = VoimaType.Muted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Cancel", Modifier.focusRequester(cancelFocus)) {
                        confirmReset = false
                    }
                    DangerButton("Reset & start fresh") {
                        confirmReset = false
                        onResetAll()
                    }
                }
            }
            LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
        }
    }
}

/** The access status, read again whenever Voimathor comes back from a system page. */
@Composable
private fun rememberAccess(): Map<Grant, Boolean> {
    val ctx = LocalContext.current
    var status by remember { mutableStateOf(Privileges.status(ctx)) }
    LifecycleResumeEffect(Unit) {
        status = Privileges.status(ctx)
        onPauseOrDispose {}
    }
    return status
}

/** The Permissions and setup row's value: what is still missing, required before optional. */
internal fun accessSummary(status: Map<Grant, Boolean>): String {
    val missing = Grant.entries.filter { status[it] != true }
    val required = missing.count { it in REQUIRED }
    return when {
        required > 0 -> "$required required to allow"
        missing.isNotEmpty() -> "${missing.size} optional to allow"
        else -> "Everything allowed"
    }
}

/** Missing grants (required, then optional) in the order they had when the page opened, so rows never jump. */
internal fun accessOrder(status: Map<Grant, Boolean>): Pair<List<Grant>, List<Grant>> {
    val missing = Grant.entries.filter { status[it] != true }.sortedBy { it !in REQUIRED }
    return missing to Grant.entries.filter { it !in missing }
}

/**
 * Permissions and setup: what is missing comes first; what is allowed sits in a list that opens on request. Below, what Run
 * setup again does, then the button.
 */
@Composable
private fun AccessPage(rerunSetup: () -> Unit) {
    val ctx = LocalContext.current
    var status by remember { mutableStateOf(Privileges.status(ctx)) }
    LifecycleResumeEffect(Unit) {
        status = Privileges.status(ctx)
        onPauseOrDispose {}
    }
    AccessContent(status, { status = it }, rerunSetup)
}

/** The Permissions and setup page for a given [status]; the order is fixed when it opens. */
@Composable
internal fun AccessContent(status: Map<Grant, Boolean>, onStatus: (Map<Grant, Boolean>) -> Unit, rerunSetup: () -> Unit) {
    val (missing, allowed) = remember { accessOrder(status) }
    var showAllowed by rememberSaveable { mutableStateOf(false) }
    if (missing.isEmpty()) {
        Section("Access") { SettingRow("Everything is allowed") { StatusDot(Status.OK) } }
    } else {
        Section("Still to allow") { AccessRows(status, missing, onStatus = onStatus) }
    }
    if (allowed.isNotEmpty()) {
        Section("Allowed") {
            SettingRow("${allowed.size} allowed", onClick = { showAllowed = !showAllowed }) {
                ActionPill(if (showAllowed) "Hide" else "Show")
            }
            if (showAllowed) AccessRows(status, allowed, summary = false, onStatus = onStatus)
        }
    }
    Section("Setup") {
        Txt(SETUP_AGAIN, Modifier.padding(vertical = 8.dp), style = VoimaType.Muted)
        Row(Modifier.padding(bottom = 8.dp)) { SecondaryButton("Run setup again") { rerunSetup() } }
    }
}

internal const val SETUP_AGAIN =
    "Setup walks through access, power, fan, lights, the bottom screen and its tiles, instant replay, sleep and " +
        "updates; steps that do not apply here are left out. Each change applies as you make it, Skip puts back what " +
        "a step changed, and Exit setup returns here."

/** System > Diagnostics (Advanced settings): the reports to copy, then the bottom screen panel's connection. */
@Composable
private fun DiagnosticsPage() {
    val ctx = LocalContext.current
    Section("Reports") {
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
    SettingRow("Copy report for a bug", BUG_REPORT_NOTE, onClick = {
        if (!copying) {
            copying = true
            scope.launch {
                val text = withContext(Dispatchers.IO) { BugReport.read(ctx) }
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor bug report", text))
                Toasts.show(ctx, "Report copied")
                copying = false
            }
        }
    }) { ActionPill(if (copying) "Copying…" else "Copy") }
}

internal const val BUG_REPORT_NOTE = "Settings, this Thor's state and recent events. No personal data"

@Composable
private fun CreditsPage() {
    Section("") {
        listOf(
            "Voimathor" to "Free software under the GNU GPL, version 3",
            "Nunito, Fredoka and JetBrains Mono" to "via Nori-Oppi/brand · SIL OFL 1.1",
            "Atkinson Hyperlegible Next" to "Braille Institute and Applied Design Works · SIL OFL 1.1",
        ).forEach { (n, d) -> SettingRow(n, d) }
        Txt(
            "Inspired by earlier apps for the bottom screen, power and sleep; it contains none of their code. " +
                "See NOTICE.md for the full notices.",
            style = VoimaType.Muted,
        )
    }
}
