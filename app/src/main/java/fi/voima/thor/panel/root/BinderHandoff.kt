package fi.voima.thor.panel.root

import android.content.AttributionSource
import android.os.Binder
import android.os.Bundle
import android.os.IBinder

/** Gives a Binder of a root process to the app through [PanelBinderProvider]. */
internal object BinderHandoff {
    /** True when the app took [binder]. Waits for the system and for the app; throws when either can't be reached. */
    fun deliver(binder: IBinder, method: String): Boolean {
        val activity = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "activity") as IBinder? ?: error("activity service unavailable")
        val am = Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java)
            .invoke(null, activity) ?: error("activity service unavailable")
        val token = Binder()
        val holder = am.javaClass
            .getMethod("getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java)
            .invoke(am, PanelBinderProvider.AUTHORITY, 0, token, "*voima*") ?: error("ContentProviderHolder was null")
        try {
            val provider = holder.javaClass.getField("provider").get(holder) ?: error("IContentProvider was null")
            val extras = Bundle().apply { putBinder(PanelBinderProvider.EXTRA_BINDER, binder) }
            val caller = AttributionSource.Builder(0).setPackageName("com.android.shell").build()
            val result = provider.javaClass
                .getMethod("call", AttributionSource::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java)
                .invoke(provider, caller, PanelBinderProvider.AUTHORITY, method, null, extras) as? Bundle
            return result?.getBoolean(PanelBinderProvider.EXTRA_ACCEPTED, false) == true
        } finally {
            runCatching {
                am.javaClass
                    .getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.javaPrimitiveType)
                    .invoke(am, PanelBinderProvider.AUTHORITY, token, 0)
            }
        }
    }
}
