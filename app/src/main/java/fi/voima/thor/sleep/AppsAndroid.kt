package fi.voima.thor.sleep

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class AndroidPackages(context: Context) : Packages {
    private val pm = context.applicationContext.packageManager

    override fun find(packageName: String): PackageFacts? = runCatching {
        val info = pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        val label = info.applicationInfo?.loadLabel(pm)?.toString() ?: packageName
        PackageFacts(label, info.versionName, info.longVersionCode)
    }.getOrNull()
}

class AndroidBroadcaster(context: Context) : Broadcaster {
    private val app = context.applicationContext

    override fun send(packageName: String, action: String): Boolean =
        runCatching { app.sendBroadcast(Intent(action).setPackage(packageName)) }.isSuccess
}

class AndroidNetwork(context: Context) : NetworkCheck {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override fun validated(): Boolean = runCatching {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)
}

/** Tailscale's VPN is up, known by its address: Android hides whose VPN it is without the location permission. Asks no root. */
class TailscaleVpn(context: Context) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    @Suppress("DEPRECATION")
    fun up(): Boolean = runCatching {
        cm.allNetworks.any { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true &&
                cm.getLinkProperties(n)?.linkAddresses.orEmpty().any { it.address.hostAddress.orEmpty().startsWith(RANGE) }
        }
    }.getOrDefault(false)

    private companion object {
        /** Tailscale's own IPv6 range, fd7a:115c:a1e0::/48. */
        const val RANGE = "fd7a:115c:a1e0:"
    }
}

class AndroidWakeLock(context: Context) : WakeLock {
    private val power = context.applicationContext.getSystemService(PowerManager::class.java)

    override fun hold(ms: Long): Cancel {
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voima:sleep-sync").apply {
            setReferenceCounted(false)
            acquire(ms)
        }
        return Cancel { if (lock.isHeld) lock.release() }
    }
}

/** BasicSync's `STATE_CHANGED`, registered at runtime and exported because BasicSync sends it. */
object BasicSyncReceiver {
    fun register(context: Context, states: BasicSyncStates): Cancel {
        val app = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action != BasicSync.STATE_CHANGED) return
                val extras = intent.extras ?: return
                @Suppress("DEPRECATION")
                states.heard(BasicSyncState.fromExtras { extras.get(it) })
            }
        }
        app.registerReceiver(receiver, IntentFilter(BasicSync.STATE_CHANGED), Context.RECEIVER_EXPORTED)
        return Cancel { runCatching { app.unregisterReceiver(receiver) } }
    }
}

/**
 * Syncthing-Fork's `/rest/noauth/health` on 127.0.0.1:8384: HTTP, then HTTPS with its self-signed certificate.
 * Any certificate is accepted, but only from 127.0.0.1.
 */
class LocalHealthProbe : SyncthingProbe {
    override fun answers(): Boolean = get("http") || get("https")

    private fun get(scheme: String): Boolean = runCatching {
        val url = URL("$scheme://$HOST:$PORT$PATH")
        check(isLocal(url.host))
        val conn = url.openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) {
            conn.sslSocketFactory = trustAnyLocal
            conn.hostnameVerifier = HostnameVerifier { host, _ -> isLocal(host) }
        }
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.instanceFollowRedirects = false
        try {
            conn.responseCode == 200
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    companion object {
        const val HOST = "127.0.0.1"
        const val PORT = 8384
        const val PATH = "/rest/noauth/health"
        const val TIMEOUT_MS = 500

        /** The only host whose certificate goes unchecked. */
        fun isLocal(host: String?): Boolean = host == HOST

        private val trustAnyLocal: SSLSocketFactory by lazy {
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trustAll), SecureRandom()) }.socketFactory
        }
    }
}
