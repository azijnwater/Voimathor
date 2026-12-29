package fi.voima.thor.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.ui.Alignment
import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fi.voima.thor.update.Release
import fi.voima.thor.update.UpdateAction
import fi.voima.thor.update.UpdateChannel
import fi.voima.thor.update.UpdateState
import fi.voima.thor.update.Updater
import fi.voima.thor.update.Version
import fi.voima.thor.update.offered
import fi.voima.thor.update.row
import fi.voima.thor.ui.components.holdsFocus
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.WithFocusNavigation
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

/** The Updates section bound to the app's [Updater]. */
@Composable
fun UpdatesSection() {
    val updater = Updater.get(LocalContext.current)
    val state by updater.state.collectAsState()
    val auto by updater.autoUpdate.collectAsState()
    val channel by updater.channel.collectAsState()
    UpdatesSection(updater.installed, state, auto, channel, updater::checkNow, { updater.install(it.key) }, updater::setAutoUpdate, updater::setChannel)
}

@Composable
fun UpdatesSection(
    installed: Version,
    state: UpdateState,
    autoUpdate: Boolean,
    channel: UpdateChannel,
    onCheck: () -> Unit,
    onInstall: (Release) -> Unit,
    onAutoUpdate: (Boolean) -> Unit,
    onChannel: (UpdateChannel) -> Unit,
) {
    // Update, Install and Switch ask first; the release is the one the row showed.
    var confirm by remember { mutableStateOf<Release?>(null) }
    Section(str(R.string.updates), Modifier.changeTarget("updates")) {
        SettingRow(str(R.string.version), icon = Icons.Rounded.Info) { Txt(installed.toString(), style = VoimaType.BodyStrong) }
        if (state !is UpdateState.Off) {
            ChoiceRow(str(R.string.channel), channel.detail, UpdateChannel.entries, channel, { it.label }, icon = Icons.AutoMirrored.Rounded.AltRoute) { onChannel(it) }
        }
        val row = state.row()
        // Always focusable, so focus stays here while a check or download runs.
        SettingRow(row.title, row.detail, onClick = {
            when (row.action) {
                null -> Unit
                UpdateAction.CHECK -> onCheck()
                else -> confirm = state.offered()
            }
        }, icon = Icons.Rounded.SystemUpdate) {
            when {
                row.progress != null -> Txt(row.progress, style = VoimaType.BodyStrong.copy(color = Voima.Muted))
                row.action != null -> ActionPill(row.action.label, accent = row.action != UpdateAction.CHECK)
            }
        }
        if (state !is UpdateState.Off) ToggleRow(str(R.string.download_updates_automatically), autoUpdate, detail = str(R.string.asks_before_installing), icon = Icons.Rounded.Download) { onAutoUpdate(it) }
    }
    confirm?.let { release ->
        UpdateDialog(release, dismissLabel = str(R.string.cancel), focusInstall = true, onInstall = { confirm = null; onInstall(release) }, onDismiss = { confirm = null })
    }
}

/**
 * Asks about the updater's [Updater.waiting] release when Voimathor opens: once per [open], and gone as soon as it is
 * installed or snoozed anywhere. Later (or B) snoozes it until the next day's check, like the notification's Later.
 */
@Composable
fun UpdatePrompt(open: Int) {
    val updater = Updater.get(LocalContext.current)
    val waiting by updater.waiting.collectAsState()
    UpdatePrompt(open, waiting, onInstall = { updater.install(it.key) }, onLater = { updater.later(it.key) })
}

@Composable
fun UpdatePrompt(open: Int, waiting: Release?, onInstall: (Release) -> Unit, onLater: (Release) -> Unit) {
    var askedIn by remember { mutableStateOf(-1) }
    val release = waiting?.takeIf { askedIn != open } ?: return
    UpdateDialog(
        release, dismissLabel = str(R.string.later), focusInstall = false,
        onInstall = { askedIn = open; onInstall(release) },
        onDismiss = { askedIn = open; onLater(release) },
    )
}

/** "Install Voimathor X.Y.Z?" (or "Switch to Stable X.Y.Z?") with what happens, the release notes, and the buttons. */
@Composable
fun UpdateDialog(release: Release, dismissLabel: String, focusInstall: Boolean, onInstall: () -> Unit, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        UpdateCard(release, dismissLabel, focusInstall, first, onInstall, onDismiss)
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }
}

/** The [UpdateDialog]'s card; [first] goes on the button that takes focus. */
@Composable
internal fun UpdateCard(
    release: Release,
    dismissLabel: String,
    focusInstall: Boolean,
    first: FocusRequester,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    WithFocusNavigation {
        FocusArea {
            Column(
                Modifier.holdsFocus { first.requestFocus() }.padding(horizontal = 24.dp).background(Voima.Raised, RowShape).padding(24.dp).widthIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Txt(
                        if (release.toStable) str(R.string.switch_to_stable_x, release.version) else str(R.string.install_voimathor_x, release.version),
                        Modifier.weight(1f),
                        style = VoimaType.Heading,
                    )
                    UpdateParcel(release.version.isNightly && !release.toStable)
                }
                Txt(
                    str(if (release.toStable) R.string.voimathor_closes_and_opens_again_with_a_copy else R.string.voimathor_closes_and_opens_again_in_a_few),
                    style = VoimaType.Body,
                )
                if (release.notes.isNotBlank()) {
                    Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                        Txt(release.notes, style = VoimaType.Muted)
                    }
                }
                FocusStrip {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                        val install = if (release.toStable) str(R.string.t_switch) else str(R.string.install)
                        SecondaryButton(dismissLabel, if (focusInstall) Modifier else Modifier.focusRequester(first), onClick = onDismiss)
                        PrimaryButton(install, if (focusInstall) Modifier.focusRequester(first) else Modifier, onClick = onInstall)
                    }
                }
            }
        }
    }
}
