package fi.voima.thor.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.R
import fi.voima.thor.core.CheckItem
import fi.voima.thor.core.CheckStatus
import fi.voima.thor.core.DeviceSelfCheck
import fi.voima.thor.core.DuoDiagnostics
import fi.voima.thor.core.ProblemArea
import fi.voima.thor.core.ProblemReport
import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import fi.voima.thor.panel.overlay.Toasts
import fi.voima.thor.ui.NO_FILE_PICKER
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.Chip
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One-tap problem report & device self-check page.
 * Nothing is sent automatically: the player saves or copies the file and shares it themselves.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProblemReportPage() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rec by DuoDiagnostics.recording.collectAsState()

    var area by rememberSaveable { mutableStateOf(ProblemArea.PANEL) }
    var expected by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var checks by remember { mutableStateOf<List<CheckItem>?>(null) }
    var checking by remember { mutableStateOf(false) }
    var pendingSaveText by remember { mutableStateOf<String?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        val text = pendingSaveText
        pendingSaveText = null
        if (uri == null || text == null) {
            busy = false
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
                }.getOrDefault(false)
            }
            Toasts.show(ctx, str(if (ok) R.string.problem_report_saved else R.string.could_not_save_report))
            busy = false
        }
    }

    Section(str(R.string.record_this_problem)) {
        val subtitle = if (rec.active) {
            str(R.string.recording_ends_in_seconds, rec.remainingSec)
        } else {
            str(R.string.record_this_problem_detail)
        }
        SettingRow(
            label = if (rec.active) str(R.string.stop_recording) else str(R.string.start_recording_2_min),
            detail = subtitle,
            icon = if (rec.active) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord,
            onClick = {
                if (rec.active) DuoDiagnostics.stopRecording(ctx)
                else DuoDiagnostics.startRecording(ctx)
            },
        ) {
            ActionPill(if (rec.active) str(R.string.stop) else str(R.string.record))
        }
    }

    Section(str(R.string.what_failed)) {
        FocusStrip {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ProblemArea.entries.forEach { item ->
                    Chip(item.label, selected = area == item) { area = item }
                }
            }
        }
        TextInputRow(
            label = str(R.string.what_you_expected),
            value = expected,
            placeholder = str(R.string.one_short_line_optional),
            onChange = { if (it.length <= 160) expected = it },
        )
        FocusStrip {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton(
                    text = if (busy) str(R.string.building_report) else str(R.string.save_report_file),
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val text = withContext(Dispatchers.IO) {
                                Words.inEnglish { ProblemReport.build(ctx, area, expected, checks) }
                            }
                            pendingSaveText = text
                            val launched = runCatching { saveLauncher.launch(ProblemReport.suggestedFileName()) }.isSuccess
                            if (!launched) {
                                pendingSaveText = null
                                ctx.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(ClipData.newPlainText("Voimathor problem report", text))
                                Toasts.show(ctx, NO_FILE_PICKER)
                                busy = false
                            }
                        }
                    },
                )
                SecondaryButton(
                    text = str(R.string.copy_report),
                    onClick = {
                        if (!busy) {
                            busy = true
                            scope.launch {
                                val text = withContext(Dispatchers.IO) {
                                    Words.inEnglish { ProblemReport.build(ctx, area, expected, checks) }
                                }
                                ctx.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(ClipData.newPlainText("Voimathor problem report", text))
                                Toasts.show(ctx, str(R.string.report_copied))
                                busy = false
                            }
                        }
                    },
                )
            }
        }
        Txt(
            text = str(R.string.problem_report_privacy_note),
            style = VoimaType.Muted,
            modifier = Modifier.padding(top = 6.dp),
        )
    }

    Section(str(R.string.check_this_device)) {
        SettingRow(
            label = str(R.string.run_self_check),
            detail = str(R.string.tries_each_building_block_safely),
            icon = Icons.Rounded.CheckCircle,
            onClick = {
                if (!checking) {
                    checking = true
                    scope.launch {
                        checks = withContext(Dispatchers.IO) { Words.inEnglish { DeviceSelfCheck.run(ctx) } }
                        checking = false
                    }
                }
            },
        ) {
            ActionPill(if (checking) str(R.string.checking) else str(R.string.check))
        }
        checks?.forEach { item ->
            val dot = when (item.status) {
                CheckStatus.WORKS -> Status.OK
                CheckStatus.REFUSED -> Status.ERROR
                CheckStatus.MISSING -> Status.WARN
            }
            SettingRow(
                label = item.name,
                detail = "${item.status.name.lowercase()} · ${item.detail}",
                icon = Icons.Rounded.BugReport,
            ) {
                StatusDot(dot)
            }
        }
    }
}
