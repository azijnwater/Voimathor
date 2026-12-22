package fi.voima.thor.replay

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log

/** What gets saved, with the folder it goes to when the user hasn't picked one. */
enum class CaptureKind(val mime: String, val defaultFolder: String) {
    CLIP("video/mp4", "Movies/Voimathor"),
    SHOT("image/png", "Pictures/Screenshots");

    internal fun collection(): Uri = when (this) {
        CLIP -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        SHOT -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }
}

/**
 * A file being written: write into [pfd], then [commit] (it shows in the gallery) or [abort] (it is deleted).
 * [missing] is set when the picked folder couldn't be used and the file went to the default instead; [lost] when that
 * is because Voimathor no longer has access to it (not just a removed SD card), so the pick should be cleared.
 */
class CaptureOutput internal constructor(
    val pfd: ParcelFileDescriptor,
    val folder: String,
    val missing: Boolean,
    val lost: Boolean,
    private val onCommit: () -> Unit,
    private val onAbort: () -> Unit,
) {
    fun commit() {
        pfd.close()
        onCommit()
    }

    fun abort() {
        runCatching { pfd.close() }
        runCatching { onAbort() }
    }
}

/**
 * Where clips and screenshots are saved: the default MediaStore folder, or a folder the user picked with the system
 * folder picker (a document tree with a persisted write grant), on any storage the picker offers.
 */
object CaptureFolders {
    private const val TAG = "VoimaCaptureFolders"
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    private const val GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    /** Creates [name] in [tree], or in [kind]'s default folder when [tree] is null or can't be used. */
    fun open(context: Context, kind: CaptureKind, tree: String?, name: String): CaptureOutput {
        if (tree != null) {
            val uri = Uri.parse(tree)
            val granted = hasGrant(context, uri)
            if (granted) {
                runCatching { openInTree(context, kind, uri, name) }
                    .onFailure { Log.w(TAG, "picked folder unusable", it) }
                    .getOrNull()?.let { return it }
            }
            return openDefault(context, kind, name, missing = true, lost = !granted)
        }
        return openDefault(context, kind, name, missing = false, lost = false)
    }

    /** The folder as the user knows it: "Movies/Voimathor", "SD card/Clips", or a provider's folder name. */
    fun label(context: Context, kind: CaptureKind, tree: String?): String {
        tree ?: return kind.defaultFolder
        val uri = Uri.parse(tree)
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return str(R.string.unknown_folder)
        describe(uri.authority, id)?.let { return it }
        return runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(uri, id)
            context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: str(R.string.picked_folder)
    }

    /** Readable path of an external-storage document id (`primary:Movies/Clips`, `1234-ABCD:DCIM`); null for others. */
    fun describe(authority: String?, docId: String): String? {
        if (authority != EXTERNAL_STORAGE) return null
        val root = docId.substringBefore(':')
        val path = docId.substringAfter(':', "").trim('/')
        val volume = if (root == "primary") str(R.string.internal_storage) else str(R.string.sd_card)
        return if (path.isEmpty()) volume else if (root == "primary") path else "$volume/$path"
    }

    /** The file path behind an external-storage document id, for a media scan; null for others. */
    internal fun realPath(authority: String?, docId: String): String? {
        if (authority != EXTERNAL_STORAGE) return null
        val root = docId.substringBefore(':')
        val path = docId.substringAfter(':', "").trim('/')
        val base = if (root == "primary") "/storage/emulated/0" else "/storage/$root"
        return if (path.isEmpty()) base else "$base/$path"
    }

    /** The picked folder can be written now: the grant is there and its storage is mounted. */
    fun available(context: Context, tree: String): Boolean {
        val uri = Uri.parse(tree)
        if (!hasGrant(context, uri)) return false
        return runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
                c.moveToFirst() && c.getInt(0) and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0
            } ?: false
        }.getOrDefault(false)
    }

    /** Keeps write access to a folder the picker returned. False when the system refused. */
    fun keep(context: Context, tree: Uri): Boolean =
        runCatching { context.contentResolver.takePersistableUriPermission(tree, GRANT) }.isSuccess

    /** Lets go of a folder no longer used, so grants don't pile up. */
    fun release(context: Context, tree: String?) {
        tree ?: return
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(tree), GRANT) }
    }

    private fun hasGrant(context: Context, uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }

    private fun openInTree(context: Context, kind: CaptureKind, tree: Uri, name: String): CaptureOutput {
        val resolver = context.contentResolver
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, treeId)
        val doc = DocumentsContract.createDocument(resolver, parent, kind.mime, name) ?: error("the folder refused $name")
        val pfd = runCatching { resolver.openFileDescriptor(doc, "rw") }.getOrNull()
            ?: runCatching { resolver.openFileDescriptor(doc, "w") }.getOrNull()
        if (pfd == null) {
            runCatching { DocumentsContract.deleteDocument(resolver, doc) }
            error("could not open $name")
        }
        val docId = runCatching { DocumentsContract.getDocumentId(doc) }.getOrNull()
        val path = docId?.let { realPath(doc.authority, it) }
        return CaptureOutput(
            pfd,
            folder = label(context, kind, tree.toString()),
            missing = false,
            lost = false,
            onCommit = {
                // Files written through the storage provider are indexed by the media provider on their own; the
                // scan only makes sure the gallery has them at once.
                if (path != null) runCatching { MediaScannerConnection.scanFile(context, arrayOf(path), arrayOf(kind.mime), null) }
            },
            onAbort = { DocumentsContract.deleteDocument(resolver, doc) },
        )
    }

    private fun openDefault(context: Context, kind: CaptureKind, name: String, missing: Boolean, lost: Boolean): CaptureOutput {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, kind.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, kind.defaultFolder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(kind.collection(), values) ?: error("MediaStore refused $name")
        val pfd = runCatching { resolver.openFileDescriptor(uri, "rw") }.getOrNull()
        if (pfd == null) {
            runCatching { resolver.delete(uri, null, null) }
            error("could not open $name")
        }
        return CaptureOutput(
            pfd,
            folder = kind.defaultFolder,
            missing = missing,
            lost = lost,
            onCommit = {
                val updated = resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                if (updated <= 0) throw java.io.IOException("MediaStore failed to publish $name")
            },
            onAbort = { resolver.delete(uri, null, null) },
        )
    }
}
