package fi.voima.thor.panel.root

import android.content.Context
import android.content.pm.PackageManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.os.SystemClock
import android.util.Log
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Client for the native C++ PIE daemon (`libvoima_panel_daemon.so`) over Linux abstract
 * `AF_UNIX` socket `\0voima_panel_helper_v1`.
 *
 * - Keeps one persistent control socket (3 s timeout) for registration, fast RPCs, and EOF death
 *   detection.
 * - Opens transient sockets (10 s timeout) for slow subprocess RPCs so they never block fast
 *   control ops or the Android 13 broadcast thaw/refreeze path.
 * - Bootstraps the daemon via `RootClient` (`PServerBinder`) with single-flight protection and a
 *   1.5 s spawn cooldown.
 */
class PanelDaemonClient(
    private val context: Context,
    private val root: RootClient = RootClient.shared,
    private val serviceComponent: String = DEFAULT_SERVICE_COMPONENT,
    private val startAction: String = DEFAULT_START_ACTION,
) {
    private val controlLock = Any()
    private var controlSocket: LocalSocket? = null
    private val reqIdGen = AtomicInteger(1)

    private val spawning = AtomicBoolean(false)
    private val spawnGeneration = AtomicInteger(0)
    @Volatile private var lastSpawnAttemptElapsedMs: Long = 0L
    @Volatile private var permissionsBootstrapped: Boolean = false
    @Volatile private var lastReplaceStock: Boolean = true

    val isConnected: Boolean
        get() = synchronized(controlLock) { controlSocket?.isConnected == true }

    /**
     * Ensures the native daemon is running and this client is registered on the persistent
     * `control_fd`. Grants any missing startup permissions once via `PServerBinder`.
     */
    fun ensureConnected(replaceStockPreferred: Boolean = true): Boolean {
        lastReplaceStock = replaceStockPreferred
        if (isConnected && ping() != null) {
            return true
        }
        if (tryConnectAndRegister(replaceStockPreferred)) {
            return true
        }
        bootstrapPermissionsOnce()
        if (!spawnDaemon()) {
            return false
        }
        repeat(SPAWN_POLL_ATTEMPTS) {
            SystemClock.sleep(SPAWN_POLL_INTERVAL_MS)
            if (tryConnectAndRegister(replaceStockPreferred)) {
                return true
            }
        }
        return false
    }

    fun disconnect() {
        synchronized(controlLock) {
            runCatching { controlSocket?.close() }
            controlSocket = null
        }
    }

    /** Grants only missing startup permissions and Doze whitelist via `PServerBinder`. */
    fun bootstrapPermissionsOnce() {
        if (permissionsBootstrapped) return
        val pkg = context.packageName
        val statements = mutableListOf<String>()

        // AppOps: always safe & idempotent to set when bootstrapping.
        statements += "appops set $pkg SYSTEM_ALERT_WINDOW allow"
        statements += "appops set --uid $pkg SYSTEM_ALERT_WINDOW allow"
        statements += "appops set $pkg WRITE_SETTINGS allow"
        statements += "appops set --uid $pkg WRITE_SETTINGS allow"
        statements += "appops set $pkg GET_USAGE_STATS allow"

        val runtimePerms = listOf(
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.PACKAGE_USAGE_STATS",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.BLUETOOTH_CONNECT",
        )
        for (perm in runtimePerms) {
            if (context.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
                statements += "pm grant $pkg $perm"
            }
        }
        statements += "dumpsys deviceidle whitelist +$pkg"

        if (root.runAll(statements)) {
            permissionsBootstrapped = true
        }
    }

    fun ping(): Pair<Int, Int>? {
        val resp = callControl(DaemonOp.PING) ?: return null
        if (!resp.isOk) return null
        return runCatching {
            val r = PayloadReader(resp.payload)
            r.readI32() to r.readI32()
        }.getOrNull()
    }

    fun updateWatchdogState(replaceStock: Boolean, osThemeActive: Boolean = false): Boolean {
        lastReplaceStock = replaceStock
        val payload = PayloadWriter()
            .writeBool(replaceStock)
            .writeBool(osThemeActive)
            .toByteArray()
        return callControl(DaemonOp.UPDATE_WATCHDOG_STATE, payload)?.isOk == true
    }

    fun setDeviceInteractive(interactive: Boolean): Boolean {
        val payload = PayloadWriter().writeBool(interactive).toByteArray()
        return callControl(DaemonOp.SET_DEVICE_INTERACTIVE, payload)?.isOk == true
    }

    fun readFile(path: String): String? {
        if (!WatchdogPolicy.isAllowedReadPath(path)) return null
        val payload = PayloadWriter().writeString(path).toByteArray()
        val resp = callControl(DaemonOp.READ_FILE, payload) ?: return null
        if (!resp.isOk) return null
        return runCatching { PayloadReader(resp.payload).readString() }.getOrNull()
    }

    fun getSystemProp(key: String, defaultValue: String = ""): String? {
        if (key.isEmpty()) return defaultValue
        val payload = PayloadWriter().writeString(key).writeString(defaultValue).toByteArray()
        val resp = callControl(DaemonOp.GET_SYSTEM_PROP, payload) ?: return null
        if (!resp.isOk) return null
        return runCatching { PayloadReader(resp.payload).readString() }.getOrNull()
    }

    fun setSystemProp(key: String, value: String): Boolean {
        if (!WatchdogPolicy.isAllowedWritableProp(key)) return false
        val payload = PayloadWriter().writeString(key).writeString(value).toByteArray()
        return callControl(DaemonOp.SET_SYSTEM_PROP, payload)?.isOk == true
    }

    fun putSystemSetting(namespace: String, key: String, value: String): Boolean {
        if (!WatchdogPolicy.isValidSettingNamespace(namespace) || !WatchdogPolicy.isValidSettingKey(key)) {
            return false
        }
        val payload = PayloadWriter()
            .writeString(namespace)
            .writeString(key)
            .writeString(value)
            .toByteArray()
        return callTransient(DaemonOp.PUT_SYSTEM_SETTING, payload)?.isOk == true
    }

    fun setStockSuppressionActive(active: Boolean): Boolean {
        val payload = PayloadWriter().writeBool(active).toByteArray()
        return callControl(DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE, payload)?.isOk == true
    }

    fun isStockAssistantActive(): Boolean? {
        val resp = callTransient(DaemonOp.IS_STOCK_ASSISTANT_ACTIVE) ?: return null
        if (!resp.isOk) return null
        return runCatching { PayloadReader(resp.payload).readBool() }.getOrNull()
    }

    fun suppressStockAssistant(): Boolean {
        val resp = callTransient(DaemonOp.SUPPRESS_STOCK_ASSISTANT) ?: return false
        if (!resp.isOk) return false
        return runCatching { PayloadReader(resp.payload).readBool() }.getOrDefault(false)
    }

    /**
     * Turns suppression off and hands the AYN button back to the stock assistant. Returns `true` only
     * once the daemon has verified that the stock TccServices is running again.
     */
    fun resumeStockAssistant(): Boolean {
        val resp = callTransient(DaemonOp.RESUME_STOCK_ASSISTANT) ?: return false
        if (!resp.isOk) return false
        return runCatching { PayloadReader(resp.payload).readBool() }.getOrDefault(false)
    }

    fun setStockFrozenForBroadcast(frozen: Boolean): Boolean {
        val payload = PayloadWriter().writeBool(frozen).toByteArray()
        val resp = callControl(DaemonOp.SET_STOCK_FROZEN_FOR_BROADCAST, payload) ?: return false
        if (!resp.isOk) return false
        return runCatching { PayloadReader(resp.payload).readBool() }.getOrDefault(false)
    }

    fun forceStopPackage(packageName: String): Boolean {
        if (!WatchdogPolicy.isValidPackageName(packageName)) return false
        val payload = PayloadWriter().writeString(packageName).toByteArray()
        return callTransient(DaemonOp.FORCE_STOP_PACKAGE, payload)?.isOk == true
    }

    fun lockScreen(): Boolean {
        return callTransient(DaemonOp.LOCK_SCREEN)?.isOk == true
    }

    fun getSurfaceFlingerFlips(): Int? {
        val resp = callTransient(DaemonOp.GET_SF_FLIPS) ?: return null
        if (!resp.isOk) return null
        val flips = runCatching { PayloadReader(resp.payload).readI32() }.getOrNull() ?: return null
        return flips.takeIf { it >= 0 }
    }

    fun getDiagnostics(): DaemonDiagnostics? {
        val resp = callControl(DaemonOp.GET_DIAGNOSTICS) ?: return null
        if (!resp.isOk) return null
        return runCatching {
            val r = PayloadReader(resp.payload)
            DaemonDiagnostics(
                pid = r.readI32(),
                stockPid = r.readI32(),
                suppressionActive = r.readBool(),
                interactive = r.readBool(),
            )
        }.getOrNull()
    }

    fun shutdown(): Boolean {
        val ok = callControl(DaemonOp.SHUTDOWN)?.isOk == true
        disconnect()
        return ok
    }

    private fun tryConnectAndRegister(replaceStockPreferred: Boolean): Boolean {
        synchronized(controlLock) {
            runCatching { controlSocket?.close() }
            controlSocket = null
            val sock = openSocket(CONTROL_TIMEOUT_MS) ?: return false
            return try {
                val payload = PayloadWriter()
                    .writeString(context.packageName)
                    .writeString(Thor.STOCK_ASSISTANT)
                    .writeBool(replaceStockPreferred)
                    .writeBool(false) // osThemeActive dropped
                    .toByteArray()
                val req = DaemonRequest(DaemonOp.REGISTER_CLIENT, reqIdGen.getAndIncrement(), payload)
                DaemonCodec.writeRequest(sock.outputStream, req)
                val resp = DaemonCodec.readResponse(sock.inputStream)
                if (!resp.isOk || resp.reqId != req.reqId) {
                    runCatching { sock.close() }
                    false
                } else {
                    val version = PayloadReader(resp.payload).readI32()
                    if (version != DaemonProtocol.PROTOCOL_VERSION) {
                        Log.w(TAG, "Daemon protocol version mismatch: $version")
                        runCatching { sock.close() }
                        false
                    } else {
                        controlSocket = sock
                        true
                    }
                }
            } catch (e: IOException) {
                runCatching { sock.close() }
                false
            }
        }
    }

    private fun spawnDaemon(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSpawnAttemptElapsedMs < SPAWN_COOLDOWN_MS) {
            return false
        }
        if (!spawning.compareAndSet(false, true)) {
            return false
        }
        try {
            lastSpawnAttemptElapsedMs = now
            spawnGeneration.incrementAndGet()
            val binary = File(context.applicationInfo.nativeLibraryDir, DAEMON_BINARY_NAME)
            if (!binary.isFile) {
                Log.w(TAG, "Native daemon binary missing at ${binary.absolutePath}")
                return false
            }
            val deDir = context.createDeviceProtectedStorageContext().filesDir
            val scriptBody = buildString {
                append("#!/system/bin/sh\n")
                append("nohup ")
                append(RootClient.quote(binary.absolutePath))
                append(" --app-pkg=").append(RootClient.quote(context.packageName))
                append(" --app-uid=").append(Process.myUid())
                append(" --stock-pkg=").append(RootClient.quote(Thor.STOCK_ASSISTANT))
                append(" --service-component=").append(RootClient.quote(serviceComponent))
                append(" --start-action=").append(RootClient.quote(startAction))
                append(" </dev/null >/dev/null 2>&1 &\n")
            }
            val res = root.runScript(deDir, LAUNCHER_SCRIPT_NAME, scriptBody)
            if (res.isFailure) {
                Log.w(TAG, "Failed to launch native daemon", res.exceptionOrNull())
                return false
            }
            return true
        } finally {
            spawning.set(false)
        }
    }

    private fun callControl(op: Int, payload: ByteArray = ByteArray(0)): DaemonResponse? {
        synchronized(controlLock) {
            val sock = controlSocket ?: return null
            val req = DaemonRequest(op, reqIdGen.getAndIncrement(), payload)
            return try {
                DaemonCodec.writeRequest(sock.outputStream, req)
                val resp = DaemonCodec.readResponse(sock.inputStream)
                if (resp.reqId != req.reqId) null else resp
            } catch (e: IOException) {
                // The daemon reads a closed control socket as this app dying and starts crash
                // recovery, so register again at once on a fresh socket.
                Log.w(TAG, "Control call op=$op failed; re-registering", e)
                runCatching { sock.close() }
                controlSocket = null
                tryConnectAndRegister(lastReplaceStock)
                null
            }
        }
    }

    private fun callTransient(op: Int, payload: ByteArray = ByteArray(0)): DaemonResponse? {
        val sock = openSocket(TRANSIENT_TIMEOUT_MS) ?: return null
        return try {
            val req = DaemonRequest(op, reqIdGen.getAndIncrement(), payload)
            DaemonCodec.writeRequest(sock.outputStream, req)
            val resp = DaemonCodec.readResponse(sock.inputStream)
            if (resp.reqId != req.reqId) null else resp
        } catch (e: IOException) {
            null
        } finally {
            runCatching { sock.close() }
        }
    }

    private fun openSocket(timeoutMs: Int): LocalSocket? {
        val sock = LocalSocket()
        return try {
            sock.connect(LocalSocketAddress(DaemonProtocol.SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT))
            sock.soTimeout = timeoutMs
            sock
        } catch (_: IOException) {
            runCatching { sock.close() }
            null
        }
    }

    companion object {
        private const val TAG = "PanelDaemonClient"
        const val DAEMON_BINARY_NAME: String = "libvoima_panel_daemon.so"
        const val LAUNCHER_SCRIPT_NAME: String = "launch_panel_daemon.sh"
        const val CONTROL_TIMEOUT_MS: Int = 3_000
        const val TRANSIENT_TIMEOUT_MS: Int = 10_000
        const val SPAWN_COOLDOWN_MS: Long = 1_500L
        const val SPAWN_POLL_ATTEMPTS: Int = 15
        const val SPAWN_POLL_INTERVAL_MS: Long = 50L
        const val DEFAULT_SERVICE_COMPONENT: String = "fi.voima.thor/fi.voima.thor.panel.service.PanelService"
        const val DEFAULT_START_ACTION: String = "fi.voima.thor.panel.action.START"
    }
}
