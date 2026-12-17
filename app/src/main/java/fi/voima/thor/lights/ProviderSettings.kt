package fi.voima.thor.lights

import android.content.AttributionSource
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import java.io.Closeable
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * The helper's [SettingsWriter]: calls the settings provider in this process, as `content call` does, so no process
 * starts per write (section 6). The provider is acquired at the first write and kept; a failed call drops it and the
 * next write acquires it again. Runs as uid 0, which the provider lets write.
 */
class ProviderSettings : SettingsWriter, Closeable {
    private val token: IBinder = Binder()
    private val extras = Bundle(2).apply { putInt(USER, 0) }
    private var am: Any? = null
    private var provider: Any? = null
    private var call: Method? = null
    private var attribution: AttributionSource? = null

    @Synchronized override fun put(key: String, value: String?): Boolean = try {
        val p = provider ?: acquire()
        val m = call!!
        if (value == null) {
            m.invoke(p, attribution, AUTHORITY, DELETE, key, null)
        } else {
            extras.putString(VALUE, value)
            m.invoke(p, attribution, AUTHORITY, PUT, key, extras)
        }
        true
    } catch (_: Throwable) {
        release()
        false
    }

    @Synchronized override fun close() = release()

    private fun acquire(): Any {
        val binder = getServiceMethod.invoke(null, "activity") as IBinder
        val service = asInterfaceMethod.invoke(null, binder)!!
        val getProvider = getContentProviderMethod ?: service.javaClass
            .getMethod("getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java)
            .also { getContentProviderMethod = it }
        val holder = getProvider.invoke(service, AUTHORITY, 0, token, TAG) ?: error("no settings provider")
        am = service
        val field = holderProviderField ?: holder.javaClass.getField("provider").also { holderProviderField = it }
        val p = field.get(holder) ?: error("no settings provider")
        call = providerCallMethod ?: p.javaClass
            .getMethod("call", AttributionSource::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java)
            .also { providerCallMethod = it }
        if (attribution == null) {
            val uid = Process.myUid()
            attribution = AttributionSource.Builder(uid).setPackageName(if (uid == 0) "root" else "com.android.shell").build()
        }
        provider = p
        return p
    }

    private fun release() {
        val service = am ?: return
        am = null
        provider = null
        try {
            val removeProvider = removeContentProviderMethod ?: service.javaClass
                .getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.javaPrimitiveType)
                .also { removeContentProviderMethod = it }
            removeProvider.invoke(service, AUTHORITY, token, 0)
        } catch (_: Throwable) {
            // Best-effort cleanup on provider drop/close.
        }
    }

    private companion object {
        const val AUTHORITY = "settings"
        const val PUT = "PUT_system"
        const val DELETE = "DELETE_system"
        const val VALUE = "value"
        const val USER = "_user"
        const val TAG = "voima-lights"

        val getServiceMethod: Method by lazy(LazyThreadSafetyMode.PUBLICATION) {
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
        }
        val asInterfaceMethod: Method by lazy(LazyThreadSafetyMode.PUBLICATION) {
            Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java)
        }

        @Volatile var getContentProviderMethod: Method? = null
        @Volatile var removeContentProviderMethod: Method? = null
        @Volatile var holderProviderField: Field? = null
        @Volatile var providerCallMethod: Method? = null
    }
}
