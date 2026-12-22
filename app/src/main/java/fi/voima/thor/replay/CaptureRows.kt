package fi.voima.thor.replay

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.NO_FILE_PICKER
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.openOther
import fi.voima.thor.ui.power.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where clips and screenshots go: the default folders, or any folder picked with the system folder picker. A picked
 * folder that is gone (SD card out, access removed) shows here, and saves go to the default meanwhile.
 */
@Composable
internal fun SaveFolderRows(prefs: ReplayPrefs, update: ((ReplayPrefs) -> ReplayPrefs) -> Unit) {
    val ctx = LocalContext.current
    var picking by rememberSaveable { mutableStateOf<CaptureKind?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val kind = picking ?: return@rememberLauncherForActivityResult
        picking = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (!CaptureFolders.keep(ctx, uri)) {
            ctx.toast(str(R.string.voimathor_cant_save_to_that_folder_pick))
            return@rememberLauncherForActivityResult
        }
        val picked = uri.toString()
        update { p ->
            val old = p.tree(kind)
            val next = p.withTree(kind, picked)
            if (old != null && old != picked && old != next.tree(kind.other())) CaptureFolders.release(ctx, old)
            next
        }
    }
    Section(str(R.string.save_folders)) {
        for (kind in CaptureKind.entries) {
            val tree = prefs.tree(kind)
            FolderRow(
                kind,
                tree,
                pick = {
                    picking = kind
                    ctx.openOther(NO_FILE_PICKER) { picker.launch(tree?.let(::treeStart) ?: defaultStart(kind)) }
                },
                reset = {
                    update { p ->
                        val old = p.tree(kind)
                        val next = p.withTree(kind, null)
                        if (old != null && old != next.tree(kind.other())) CaptureFolders.release(ctx, old)
                        next
                    }
                },
            )
        }
    }
}

@Composable
private fun FolderRow(kind: CaptureKind, tree: String?, pick: () -> Unit, reset: () -> Unit) {
    val ctx = LocalContext.current
    // Both read the provider, so they run off the main thread; a default folder needs neither.
    val label by produceState(if (tree == null) kind.defaultFolder else "", tree) {
        value = if (tree == null) kind.defaultFolder else withContext(Dispatchers.IO) { CaptureFolders.label(ctx, kind, tree) }
    }
    val available by produceState(true, tree) {
        value = tree == null || withContext(Dispatchers.IO) { CaptureFolders.available(ctx, tree) }
    }
    val title = if (kind == CaptureKind.CLIP) str(R.string.clips) else str(R.string.screenshots)
    val detail = if (available) label else str(R.string.x_is_not_available_saving_to_x_until_its, label, kind.defaultFolder)
    SettingRow(title, detail) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton(str(R.string.change), onClick = pick)
            if (tree != null) SmallButton(str(R.string.t_default), onClick = reset)
        }
    }
}

private fun CaptureKind.other(): CaptureKind = if (this == CaptureKind.CLIP) CaptureKind.SHOT else CaptureKind.CLIP

private fun ReplayPrefs.tree(kind: CaptureKind): String? = if (kind == CaptureKind.CLIP) clipTree else shotTree

private fun ReplayPrefs.withTree(kind: CaptureKind, tree: String?): ReplayPrefs =
    if (kind == CaptureKind.CLIP) copy(clipTree = tree) else copy(shotTree = tree)

/** The picker opens in the current folder... */
private fun treeStart(tree: String): Uri? = runCatching {
    val uri = Uri.parse(tree)
    DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
}.getOrNull()

/** ...or in Movies or Pictures. */
private fun defaultStart(kind: CaptureKind): Uri =
    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + kind.defaultFolder.substringBefore('/'))
