package fi.voima.thor.panel.root

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.util.Log

/**
 * Receives the [IBinder]s of the on-demand UID 0 Java worker and of the root helper's [HelperWindowRelay] via
 * `ContentProvider.call`.
 *
 * Security: rejects every caller except UID 0 (root) and this app's own UID.
 */
class PanelBinderProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val callingUid = Binder.getCallingUid()
        if (callingUid != 0 && callingUid != Process.myUid()) {
            Log.w(TAG, "Rejected unauthorized binder registration from uid=$callingUid")
            throw SecurityException("Unauthorized caller uid=$callingUid")
        }
        if (method != METHOD_REGISTER_BINDER && method != METHOD_REGISTER_HELPER) {
            return Bundle.EMPTY
        }
        val binder: IBinder? = extras?.getBinder(EXTRA_BINDER)
        if (binder == null) {
            Log.w(TAG, "$method called without binder extra")
            return Bundle.EMPTY
        }
        val accepted = if (method == METHOD_REGISTER_HELPER) HelperRelay.onReceived(binder) else PanelWorkerClient.onBinderReceived(binder)
        if (!accepted) Log.w(TAG, "Rejected a binder: dead, or a worker no spawn is waiting for ($method)")
        return Bundle().apply { putBoolean(EXTRA_ACCEPTED, accepted) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "PanelBinderProvider"
        const val AUTHORITY: String = fi.voima.thor.BuildConfig.APPLICATION_ID + ".panel.privileged"
        const val METHOD_REGISTER_BINDER: String = "register_binder"
        const val METHOD_REGISTER_HELPER: String = "register_helper"
        const val EXTRA_BINDER: String = "binder"
        const val EXTRA_ACCEPTED: String = "accepted"
    }
}
