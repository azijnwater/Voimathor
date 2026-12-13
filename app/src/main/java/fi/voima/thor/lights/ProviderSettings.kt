package fi.voima.thor.lights

import android.content.AttributionSource
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import java.io.Closeable
import java.lang.reflect.Method

/**
 * The helper's [SettingsWriter]: calls the settings provider in this process, as `content call` does, so no process
 * starts per write (section 6). The provider is acquired at the first write and kept; a failed call drops it and the
 * next write acquires it again. Runs as uid 0, which the provider lets write.
 */
class ProviderSettings : SettingsWriter, Closeable {
    private val token: IBinder = Binder()
    private val extras = Bundle().apply { putInt(USER, 0) }
    private var am: Any? = null
    private var provider: Any? = null
    private var call: Method? = null
    private var attribution: AttributionSource? = null

    @Synchronized override fun put(key: String, value: String?): Boolean = runCatching {
        val p = provider ?: acquire()
        if (value == null) {
            call!!.invoke(p, attribution, AUTHORITY, DELETE, key, null)
        } else {
            extras.putString(VALUE, value)
            call!!.invoke(p, attribution, AUTHORITY, PUT, key, extras)
        }
    }.onFailure { release() }.isSuccess

    @Synchronized override fun close() = release()

    private fun acquire(): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "activity") as IBinder
        val service = Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        val holder = service.javaClass
            .getMethod("getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java)
            .invoke(service, AUTHORITY, 0, token, TAG) ?: error("no settings provider")
        am = service
        val p = holder.javaClass.getField("provider").get(holder) ?: error("no settings provider")
        call = p.javaClass.getMethod("call", AttributionSource::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java)
        val uid = Process.myUid()
        attribution = AttributionSource.Builder(uid).setPackageName(if (uid == 0) "root" else "com.android.shell").build()
        provider = p
        return p
    }

    private fun release() {
        val service = am ?: return
        am = null
        provider = null
        runCatching {
            service.javaClass.getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.javaPrimitiveType)
                .invoke(service, AUTHORITY, token, 0)
        }
    }

    private companion object {
        const val AUTHORITY = "settings"
        const val PUT = "PUT_system"
        const val DELETE = "DELETE_system"
        const val VALUE = "value"
        const val USER = "_user"
        const val TAG = "voima-lights"
    }
}
