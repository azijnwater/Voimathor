package fi.voima.thor.sleep

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * Tailscale VPN integration using Tailscale's public broadcast intents.
 * Root is queried only when a VPN network with a Tailscale address is active.
 */
object Tailscale {
    const val PACKAGE = "com.tailscale.ipn"
    const val CONNECT = "com.tailscale.ipn.CONNECT_VPN"
    const val DISCONNECT = "com.tailscale.ipn.DISCONNECT_VPN"
    const val CONNECTED = "connected"
    const val DISCONNECTED = "disconnected"

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getApplicationInfo(PACKAGE, 0).enabled
    }.getOrDefault(false)

    /**
     * Returns true if a VPN carrying a Tailscale IPv6 (`fd7a:115c:a1e0::/48`) or CGNAT (`100.64.0.0/10`)
     * address is active AND Tailscale's service is running. Returns null if root cannot answer when needed.
     */
    fun isConnected(context: Context, root: RootExec = RootClient.shared): Boolean? {
        if (!isInstalled(context)) return false
        if (!hasTailscaleVpnNetwork(context)) return false
        val out = root.exec("dumpsys activity services $PACKAGE | grep -c IPNService").getOrNull()?.trim()
            ?: return null
        return (out.toIntOrNull() ?: 0) > 0
    }

    @Suppress("DEPRECATION")
    fun hasTailscaleVpnNetwork(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        cm.allNetworks.any { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@any false
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@any false
            cm.getLinkProperties(net)?.linkAddresses.orEmpty().any { isTailscaleAddress(it.address) }
        }
    }.getOrDefault(false)

    internal fun isTailscaleAddress(addr: java.net.InetAddress): Boolean = when (addr) {
        is Inet6Address -> {
            val b = addr.address
            b.size == 16 &&
                (b[0].toInt() and 0xFF) == 0xFD &&
                (b[1].toInt() and 0xFF) == 0x7A &&
                (b[2].toInt() and 0xFF) == 0x11 &&
                (b[3].toInt() and 0xFF) == 0x5C &&
                (b[4].toInt() and 0xFF) == 0xA1 &&
                (b[5].toInt() and 0xFF) == 0xE0
        }
        is Inet4Address -> {
            val b = addr.address
            b.size == 4 && (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64
        }
        else -> false
    }

    fun send(context: Context, connect: Boolean) {
        context.sendBroadcast(Intent(if (connect) CONNECT else DISCONNECT).setPackage(PACKAGE))
    }

    /** Sends connect/disconnect and polls up to [timeoutMs] for the VPN state to match. */
    fun toggleAndWait(
        context: Context,
        connect: Boolean,
        root: RootExec = RootClient.shared,
        timeoutMs: Long = 6_000L,
    ): Boolean {
        send(context, connect)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (isConnected(context, root) == connect) return true
            runCatching { Thread.sleep(150) }
        }
        return isConnected(context, root) == connect
    }
}

/**
 * Minimal one-shot upgrade recovery: if an update lands while an older Voimathor build had stopped
 * Syncthing-Fork, BasicSync, or Key Mapper during sleep, send their public start/resume broadcast
 * once and clear the legacy ledger entry.
 */
internal object LegacyAppRecovery {
    fun recover(app: Context, record: CycleRecord, steps: MutableList<String>) {
        record.changes[Item.LEGACY_SYNCTHING]?.let { ch ->
            val pkg = ch.before.takeIf { '.' in it } ?: "com.github.catfriend1.syncthingandroid"
            runCatching { app.sendBroadcast(Intent("$pkg.action.START").setPackage(pkg)) }
            record.remove(Item.LEGACY_SYNCTHING)
            steps += "Syncthing-Fork started"
        }
        record.changes[Item.LEGACY_BASICSYNC]?.let { ch ->
            val pkg = "com.chiller3.basicsync"
            val action = if ("start" in ch.before.lowercase()) "$pkg.START" else "$pkg.AUTO_MODE"
            runCatching { app.sendBroadcast(Intent(action).setPackage(pkg)) }
            record.remove(Item.LEGACY_BASICSYNC)
            steps += "BasicSync resumed"
        }
        record.changes[Item.LEGACY_KEYMAPPER]?.let { ch ->
            val pkg = ch.before.takeIf { '.' in it } ?: "io.github.sds100.keymapper"
            runCatching {
                app.sendBroadcast(
                    Intent("io.github.sds100.keymapper.ACTION_RESUME_MAPPINGS").setComponent(
                        ComponentName(pkg, "io.github.sds100.keymapper.api.PauseMappingsBroadcastReceiver"),
                    ),
                )
            }
            record.remove(Item.LEGACY_KEYMAPPER)
            steps += "Key Mapper resumed"
        }
    }
}
