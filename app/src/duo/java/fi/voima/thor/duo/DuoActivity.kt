package fi.voima.thor.duo

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import fi.voima.thor.BuildConfig
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.ui.components.CardShape
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Mono
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.ui.theme.VoimaType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Duo test 0.2: opens the panel, watches settings, runs play log and optional root probe, and shows the full report. */
class DuoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { VoimaTheme(dark = isSystemInDarkTheme()) { Page() } }
    }

    @Composable
    private fun Page() {
        val scope = rememberCoroutineScope()
        val archive = remember { ReportArchive(applicationContext) }
        var device by remember { mutableStateOf<String?>(null) }
        var logged by remember { mutableStateOf("") }
        var pastReports by remember { mutableStateOf(archive.list()) }
        var nextNumber by remember { mutableStateOf(archive.peekNextNumber()) }
        var pendingSaveBody by remember { mutableStateOf<String?>(null) }
        val trial by PanelTrial.state.collectAsState()
        val open by PanelTrial.open.collectAsState()
        val style by PanelTrial.style.collectAsState()
        val font by PanelTrial.font.collectAsState()
        val logMs by PlayLog.elapsedMs.collectAsState()
        val watch by SettingsWatch.state.collectAsState()
        val rootProbe by RootProbe.state.collectAsState()
        val timeline by Timeline.events.collectAsState()
        val appErrors = remember(device) { ErrorLog.read(applicationContext) }
        val lifecycle = LocalLifecycleOwner.current.lifecycle

        LaunchedEffect(Unit) { device = withContext(Dispatchers.IO) { DuoReport(applicationContext).collect() } }
        LaunchedEffect(logMs == null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                logged = withContext(Dispatchers.IO) { PlayLog.file(applicationContext).takeIf { it.isFile }?.readText().orEmpty() }
            }
        }

        val today = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) }
        val reportBody = device?.let { reportBody(it, trial, watch, rootProbe, logged, timeline, appErrors) }
        val preview = reportBody?.let { "${ReportArchive.headerLine(nextNumber, BuildConfig.VERSION_NAME, today)}\n\n$it" }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            val body = pendingSaveBody
            pendingSaveBody = null
            if (uri != null && body != null) {
                scope.launch {
                    val saved = withContext(Dispatchers.IO) { archive.archive(BuildConfig.VERSION_NAME, body) }
                    pastReports = withContext(Dispatchers.IO) { archive.list() }
                    nextNumber = archive.peekNextNumber()
                    val ok = write(uri, saved.file.readText())
                    toast(if (ok) R.string.duo_saved else R.string.duo_not_saved)
                }
            }
        }

        DuoPage(
            report = preview,
            panelOpen = open != null,
            style = style,
            font = font,
            brightnessOnlyBottom = trial.brightnessOnlyBottom,
            gameKeptRunning = trial.gameKeptRunning,
            gameKeptController = trial.gameKeptController,
            watch = watch,
            logMs = logMs,
            logDone = logged.isNotBlank(),
            panelDone = trial.shownOn != null,
            rootProbe = rootProbe,
            pastReports = pastReports,
            onPanel = { open?.finish() ?: openPanel() },
            onStyle = { PanelTrial.style.value = it },
            onNextFont = {
                val all = PanelFont.entries
                PanelTrial.font.value = all[(all.indexOf(font) + 1) % all.size]
            },
            onBrightnessAnswer = PanelTrial::setBrightnessOnlyBottom,
            onGameRunningAnswer = PanelTrial::setGameKeptRunning,
            onGameControllerAnswer = PanelTrial::setGameKeptController,
            onWatch = { if (watch.running) SettingsWatch.stop() else SettingsWatch.start(applicationContext) },
            onLog = { if (logMs != null) PlayLog.stop() else if (open != null || openPanel()) PlayLog.start(applicationContext) },
            onRootProbe = { RootProbe.start(applicationContext) },
            onShare = {
                if (reportBody != null) {
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) { archive.archive(BuildConfig.VERSION_NAME, reportBody) }
                        pastReports = withContext(Dispatchers.IO) { archive.list() }
                        nextNumber = archive.peekNextNumber()
                        shareFile(saved.file)
                    }
                }
            },
            onSave = {
                if (reportBody != null) {
                    pendingSaveBody = reportBody
                    save.launch(ReportArchive.fileName(nextNumber, BuildConfig.VERSION_NAME, today))
                }
            },
            onShareArchived = { archived -> shareFile(archived.file) },
        )
    }

    private fun openPanel(): Boolean {
        val screen = DuoPanelActivity.secondScreen(this)
        if (screen == null) toast(R.string.duo_no_second_screen)
        else if (DuoPanelActivity.open(this, screen)) return true
        else toast(R.string.duo_panel_refused)
        return false
    }

    private fun toast(text: Int) = Toast.makeText(this, str(text), Toast.LENGTH_SHORT).show()

    private suspend fun write(uri: Uri, report: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(report.toByteArray()) } }.isSuccess
    }

    private fun shareFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, uri) }
        startActivity(Intent.createChooser(send, null))
    }
}

/** Report body without the numbered header line. English in every language, since the maker of the app reads it. */
internal fun reportBody(
    device: String,
    trial: PanelTrial,
    watch: SettingsWatchState = SettingsWatchState(),
    rootProbe: RootProbeState = RootProbeState(),
    log: String = "",
    timeline: List<String> = emptyList(),
    appErrors: String = "",
): String {
    val logTrim = log.trim()
    val logRows = if (logTrim.isEmpty()) 0 else (logTrim.lines().size - 1).coerceAtLeast(0)
    val rootSummary = when {
        !rootProbe.tried -> "not tried"
        rootProbe.running -> "running"
        rootProbe.uidZero == true -> "uid=0 confirmed"
        else -> "did not return uid=0"
    }
    val summary = listOf(
        "- Panel: ${if (trial.shownOn != null) "screen ${trial.shownOn} (${trial.taps} touch(es), ${trial.tileActions} action(s))" else if (trial.asked != null) "refused (${trial.refused})" else "not tried"}",
        "- Answers: brightnessBottomOnly=${PanelTrial.yesNo(trial.brightnessOnlyBottom)}, gameRuns=${PanelTrial.yesNo(trial.gameKeptRunning)}, gameKeepsPad=${PanelTrial.yesNo(trial.gameKeptController)}",
        "- Settings watch: ${if (!watch.tried) "not tried" else "${watch.changes.size} change(s) in ${watch.durationSec}s"}",
        "- Root service (PServerBinder): $rootSummary",
        "- Play log: ${if (logRows > 0) "$logRows row(s)" else "not recorded"} | Timeline: ${timeline.size} event(s) | App errors: ${if (appErrors.isBlank()) "none" else "recorded"}",
    ).joinToString("\n")
    val checklist = listOf(
        "- Panel on second screen: ${if (trial.shownOn != null) "tried (screen ${trial.shownOn}, ${trial.taps} touch(es), ${trial.tileActions} action(s))" else if (trial.asked != null) "refused (${trial.refused})" else "not tried"}",
        "- Brightness only bottom screen: ${PanelTrial.yesNo(trial.brightnessOnlyBottom)}",
        "- Game kept running while touching panel: ${PanelTrial.yesNo(trial.gameKeptRunning)}",
        "- Game kept controller after touching panel: ${PanelTrial.yesNo(trial.gameKeptController)}",
        "- Settings watch (fan/power/layout): ${if (!watch.tried) "not tried" else "${watch.changes.size} change(s) in ${watch.durationSec}s"}",
        "- Root service check (PServerBinder): $rootSummary",
        "- Play log: ${if (logRows > 0) "$logRows row(s)" else "not recorded"}",
    ).joinToString("\n")

    return listOf(
        "## Summary\n$summary",
        device,
        "## Panel on the second screen\n${trial.lines().joinToString("\n")}",
        "## Settings watch\n${watch.lines().joinToString("\n")}",
        "## Root service check (PServerBinder)\n${rootProbe.reportLines().joinToString("\n")}",
        "## Timeline\n${if (timeline.isEmpty()) "No events recorded" else timeline.joinToString("\n")}",
        "## Play log\n${logTrim.ifEmpty { "Not recorded" }}",
        "## Test app errors\n${appErrors.ifBlank { "None recorded" }}",
        "## Checklist\n$checklist",
    ).joinToString("\n\n") + "\n"
}

/** Complete report text with header, used by tests and previews. */
internal fun reportText(
    device: String,
    trial: PanelTrial,
    watch: SettingsWatchState = SettingsWatchState(),
    rootProbe: RootProbeState = RootProbeState(),
    log: String = "",
    number: Int = 1,
    date: String = "2026-12-27",
    timeline: List<String> = emptyList(),
    appErrors: String = "",
): String = "${ReportArchive.headerLine(number, BuildConfig.VERSION_NAME, date)}\n\n${reportBody(device, trial, watch, rootProbe, log, timeline, appErrors)}"

@Composable
internal fun DuoPage(
    report: String?,
    panelOpen: Boolean,
    style: PanelStyle = PanelStyle.VOIMA,
    font: PanelFont = PanelFont.DEFAULT,
    brightnessOnlyBottom: Boolean? = null,
    gameKeptRunning: Boolean? = null,
    gameKeptController: Boolean? = null,
    watch: SettingsWatchState = SettingsWatchState(),
    logMs: Long? = null,
    logDone: Boolean = false,
    panelDone: Boolean = false,
    rootProbe: RootProbeState = RootProbeState(),
    pastReports: List<ArchivedReport> = emptyList(),
    onPanel: () -> Unit = {},
    onStyle: (PanelStyle) -> Unit = {},
    onNextFont: () -> Unit = {},
    onBrightnessAnswer: (Boolean) -> Unit = {},
    onGameRunningAnswer: (Boolean) -> Unit = {},
    onGameControllerAnswer: (Boolean) -> Unit = {},
    onWatch: () -> Unit = {},
    onLog: () -> Unit = {},
    onRootProbe: () -> Unit = {},
    onShare: () -> Unit = {},
    onSave: () -> Unit = {},
    onShareArchived: (ArchivedReport) -> Unit = {},
) {
    var showPast by remember { mutableStateOf(false) }
    val nextAction: Pair<String, () -> Unit> = when {
        !panelDone && !panelOpen -> str(R.string.duo_guide_step1) to onPanel
        !watch.tried && !watch.running -> str(R.string.duo_guide_step2) to onWatch
        watch.running -> str(R.string.duo_watch_stop, clock(watch.remainingMs)) to onWatch
        !logDone && logMs == null -> str(R.string.duo_guide_step3) to onLog
        logMs != null -> str(R.string.duo_stop_log, clock(logMs)) to onLog
        !rootProbe.tried && !rootProbe.running -> str(R.string.duo_guide_step4) to onRootProbe
        rootProbe.running -> str(R.string.duo_root_checking) to {}
        else -> str(R.string.duo_guide_step5) to onShare
    }
    val missing = buildList {
        if (!panelDone) add(str(R.string.duo_miss_panel))
        if (brightnessOnlyBottom == null || gameKeptRunning == null || gameKeptController == null) add(str(R.string.duo_miss_questions))
        if (!watch.tried) add(str(R.string.duo_miss_watch))
        if (!logDone) add(str(R.string.duo_miss_log))
        if (!rootProbe.tried) add(str(R.string.duo_miss_root))
    }
    Row(
        Modifier.fillMaxSize().background(Voima.Surface).safeDrawingPadding().padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            Modifier.width(310.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val wide = Modifier.fillMaxWidth()
            Txt("${str(R.string.duo_app_name)} ${BuildConfig.VERSION_NAME}", style = VoimaType.Title)

            // Guided 1-button walkthrough: resumes automatically after any interruption and flags missing steps.
            Column(
                Modifier.fillMaxWidth().background(Voima.Raised, CardShape).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrimaryButton(nextAction.first, wide, enabled = report != null || !panelDone, onClick = nextAction.second)
                Txt(
                    if (missing.isEmpty()) str(R.string.duo_guide_all_set)
                    else str(R.string.duo_guide_missing, missing.joinToString(", ")),
                    style = VoimaType.Muted,
                )
            }

            // 1. Panel + style + font + quick questions
            Column(
                Modifier.fillMaxWidth().background(Voima.Raised, CardShape).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrimaryButton(str(if (panelOpen) R.string.duo_close_panel else R.string.duo_open_panel), wide, onClick = onPanel)
                Row(wide, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val half = Modifier.weight(1f)
                    if (style == PanelStyle.VOIMA) PrimaryButton(str(R.string.duo_style_voima), half, onClick = { onStyle(PanelStyle.VOIMA) })
                    else SecondaryButton(str(R.string.duo_style_voima), half, onClick = { onStyle(PanelStyle.VOIMA) })
                    if (style == PanelStyle.AYN) PrimaryButton(str(R.string.duo_style_ayn), half, onClick = { onStyle(PanelStyle.AYN) })
                    else SecondaryButton(str(R.string.duo_style_ayn), half, onClick = { onStyle(PanelStyle.AYN) })
                }
                SecondaryButton(str(R.string.duo_font_cycle, font.title), wide, onClick = onNextFont)
                YesNoQuestion(str(R.string.duo_brightness_question), brightnessOnlyBottom, onBrightnessAnswer)
                YesNoQuestion(str(R.string.duo_game_running_question), gameKeptRunning, onGameRunningAnswer)
                YesNoQuestion(str(R.string.duo_game_controller_question), gameKeptController, onGameControllerAnswer)
            }

            // 2. Guided 60s settings watch
            Column(
                Modifier.fillMaxWidth().background(Voima.Raised, CardShape).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SecondaryButton(
                    if (watch.running) str(R.string.duo_watch_stop, clock(watch.remainingMs)) else str(R.string.duo_watch_start),
                    wide,
                    onClick = onWatch,
                )
                Txt(str(R.string.duo_watch_note), style = VoimaType.Muted)
            }

            // 3. Play log
            Column(
                Modifier.fillMaxWidth().background(Voima.Raised, CardShape).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SecondaryButton(
                    if (logMs == null) str(R.string.duo_start_log) else str(R.string.duo_stop_log, clock(logMs)),
                    wide,
                    onClick = onLog,
                )
                Txt(str(R.string.duo_log_note), style = VoimaType.Muted)
            }

            // 4. Optional read-only root service check
            Column(
                Modifier.fillMaxWidth().background(Voima.Raised, CardShape).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SecondaryButton(
                    str(if (rootProbe.running) R.string.duo_root_checking else R.string.duo_root_check),
                    wide,
                    onClick = { if (!rootProbe.running) onRootProbe() },
                )
                Txt(str(R.string.duo_root_note), style = VoimaType.Muted)
            }

            // 5. Share / Save + collapsible Past reports
            PrimaryButton(str(R.string.duo_share), wide, enabled = report != null, onClick = onShare)
            if (report != null) SecondaryButton(str(R.string.duo_save), wide, onClick = onSave)
            if (pastReports.isNotEmpty()) {
                SecondaryButton(str(R.string.duo_past_reports, pastReports.size), wide, onClick = { showPast = !showPast })
                if (showPast) {
                    Column(
                        Modifier.fillMaxWidth().background(Voima.Raised, CardShape).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        pastReports.forEach { item ->
                            SecondaryButton(str(R.string.duo_share_past, item.label), wide, onClick = { onShareArchived(item) })
                        }
                    }
                }
            }
        }

        val lines = remember(report) { report?.lines() ?: listOf(str(R.string.duo_reading)) }
        LazyColumn(Modifier.weight(1f).fillMaxHeight().background(Voima.Raised, CardShape).padding(horizontal = 14.dp, vertical = 10.dp)) {
            items(lines) { line ->
                if (line.startsWith("## ")) Txt(line.removePrefix("## "), Modifier.padding(top = 6.dp, bottom = 2.dp), VoimaType.Heading)
                else Txt(line, style = VoimaType.Muted.copy(fontFamily = Mono, color = Voima.Text))
            }
        }
    }
}

@Composable
private fun YesNoQuestion(question: String, answer: Boolean?, onAnswer: (Boolean) -> Unit) {
    Txt(question, style = VoimaType.Muted)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val half = Modifier.weight(1f)
        if (answer == true) PrimaryButton(str(R.string.duo_yes), half, onClick = { onAnswer(true) })
        else SecondaryButton(str(R.string.duo_yes), half, onClick = { onAnswer(true) })
        if (answer == false) PrimaryButton(str(R.string.duo_no), half, onClick = { onAnswer(false) })
        else SecondaryButton(str(R.string.duo_no), half, onClick = { onAnswer(false) })
    }
}
