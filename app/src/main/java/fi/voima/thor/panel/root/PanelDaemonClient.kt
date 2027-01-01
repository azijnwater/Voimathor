package fi.voima.thor.panel.root

import fi.voima.thor.core.HardwareGate
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.system.StructPollfd
import android.util.Log
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.core.hangUp
import fi.voima.thor.core.root.RootClient
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One connection to the daemon; a test puts its own daemon behind it. */
internal class DaemonConnection(
    val input: InputStream,
    val output: OutputStream,
    /** How long a read may wait, in milliseconds; 0 waits for ever. */
    val setTimeout: (Int) -> Unit = {},
    /** Returns once either side has hung up, and takes nothing from [input]. */
    val awaitEnd: () -> Unit = {},
    private val end: () -> Unit,
) : Closeable {
    override fun close() = end()
}

/** Null when no daemon listens. */
private fun connectToDaemon(timeoutMs: Int): DaemonConnection? {
    val sock = LocalSocket()
    return try {
        sock.connect(LocalSocketAddress(DaemonProtocol.SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT))
        sock.soTimeout = timeoutMs
        DaemonConnection(sock.inputStream, sock.outputStream, { sock.soTimeout = it }, { awaitHangUp(sock) }) { sock.hangUp() }
    } catch (_: IOException) {
        runCatching { sock.close() }
        null
    }
}

/** Asking for no events leaves only the hang-up, so a reply that comes in stays for the request that waits for it. */
private fun awaitHangUp(sock: LocalSocket) {
    runCatching {
        // A descriptor of its own: the socket's could be closed meanwhile, and its number belong to another file.
        ParcelFileDescriptor.dup(sock.fileDescriptor).use { own ->
            val end = StructPollfd().apply { fd = own.fileDescriptor }
            do { Os.poll(arrayOf(end), -1) } while (end.revents.toInt() == 0)
        }
    }
}

/**
 * Client for the native C++ PIE daemon (`libvoima_panel_daemon.so`) over Linux abstract
 * `AF_UNIX` socket named by [DaemonProtocol.SOCKET_NAME].
 *
 * - Keeps one persistent control socket (3 s timeout) for registration, fast RPCs, and EOF death
 *   detection.
 * - Opens transient sockets (10 s timeout) for slow subprocess RPCs so they never block fast
 *   control ops or the Android 13 broadcast thaw/refreeze path.
 * - Bootstraps the daemon via `RootClient` (`PServerBinder`) with single-flight protection and a
 *   1.5 s spawn cooldown.
 */
class PanelDaemonClient internal constructor(
    private val context: Context,
    private val root: RootClient = RootClient.shared,
    private val serviceComponent: String = DEFAULT_SERVICE_COMPONENT,
    private val startAction: String = DEFAULT_START_ACTION,
    private val connect: (timeoutMs: Int) -> DaemonConnection? = ::connectToDaemon,
) {
    private val controlLock = Any()
    private var controlSocket: DaemonConnection? = null
    private val reqIdGen = AtomicInteger(1)

    private val spawning = AtomicBoolean(false)
    private val spawnAttempts = AtomicInteger(0)
    @Volatile private var lastSpawnAttemptElapsedMs: Long = 0L
    @Volatile private var permissionsBootstrapped: Boolean = false
    @Volatile private var lastReplaceStock: Boolean = true
    private val _connection = MutableStateFlow(false)

    /** Follows [isConnected], also when a retry or a wake brings the daemon back. */
    val connection: StateFlow<Boolean> = _connection.asStateFlow()

    /** Changes with every install, so it tells a daemon this app started from one an earlier install left running. */
    private val installId: String by lazy {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString() }.getOrDefault("")
    }
    @Volatile private var daemonInstallId: String = ""
    private val replacedOutdated = AtomicBoolean(false)

    // What this process last asked of the daemon, null before it asked. A newly started daemon has to hear it, and one
    // that lives on may have missed it with the socket, so every registration repeats it ([repeatState]).
    @Volatile private var suppressionActive: Boolean? = null
    @Volatile private var interactive: Boolean? = null

    /** "Takeover off" has not reached a daemon yet. It starts the stock service each time, so it isn't repeated without need. */
    @Volatile private var handBackLost = false

    val isConnected: Boolean
        get() = _connection.value

    @Volatile private var onEnd: (() -> Unit)? = null
    private val waitingForEnd = AtomicBoolean(false)

    /**
     * Calls [onEnd] when the daemon ends, also while nothing asks it anything. A daemon that only lost the socket and takes a
     * new one hasn't ended. Null stops it. False when there is no daemon now.
     */
    fun watchEnd(onEnd: (() -> Unit)?): Boolean {
        this.onEnd = onEnd
        if (onEnd == null) return true
        if (!isConnected) return false
        if (waitingForEnd.compareAndSet(false, true)) Thread(::waitForEnd, "voima-daemon-end").apply { isDaemon = true }.start()
        return true
    }

    private fun waitForEnd() {
        var socket = synchronized(controlLock) { controlSocket }
        while (socket != null) {
            socket.awaitEnd()
            // On a dead socket this registers again, if the daemon still runs.
            ping()
            val next = synchronized(controlLock) { controlSocket }
            socket = if (next === socket) null else next
        }
        waitingForEnd.set(false)
        onEnd?.invoke()
    }

    /** How often this process tried to start the daemon. */
    internal val startAttempts: Int get() = spawnAttempts.get()

    /** Records a real change of the control connection for the bug report's recent events. */
    private fun markConnected(now: Boolean) {
        if (_connection.value == now) return
        _connection.value = now
        PanelEvents.record("Panel helper", if (now) "connected" else "disconnected")
    }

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
            if (daemonInstallId == installId || !replacedOutdated.compareAndSet(false, true)) return true
            if (!endOutdatedDaemon()) {
                // Even a refused shutdown closes the control socket. Restore takeover only after reconnecting.
                return isConnected || tryConnectAndRegister(replaceStockPreferred)
            }
        }
        bootstrapPermissionsOnce()
        if (!spawnDaemon()) {
            return false
        }
        repeat(SPAWN_POLL_ATTEMPTS) {
            SystemClock.sleep(SPAWN_POLL_INTERVAL_MS)
            if (tryConnectAndRegister(replaceStockPreferred)) return true
        }
        return false
    }

    /**
     * An app update leaves the old daemon running, and only one can hold the socket. It gives the stock panel back
     * first: nothing thaws that one for the screen broadcasts until the new daemon runs. False when the old daemon stays,
     * because it didn't answer that or didn't exit: an old daemon is better than none beside a frozen stock panel.
     */
    private fun endOutdatedDaemon(): Boolean {
        Log.i(TAG, "The daemon belongs to another install; replacing it")
        if (!requestStockResume() || !shutdown()) {
            Log.w(TAG, "The old daemon stays")
            return false
        }
        repeat(EXIT_POLL_ATTEMPTS) {
            val still = connect(TRANSIENT_TIMEOUT_MS) ?: return true
            runCatching { still.close() }
            SystemClock.sleep(SPAWN_POLL_INTERVAL_MS)
        }
        return false
    }

    fun disconnect() {
        synchronized(controlLock) {
            runCatching { controlSocket?.close() }
            controlSocket = null
            markConnected(false)
        }
    }

    /** Grants only missing startup permissions and Doze whitelist via `PServerBinder`. */
    fun bootstrapPermissionsOnce() {
        if (permissionsBootstrapped) return
        val pkg = context.packageName
        val statements = mutableListOf<String>()

        if (!runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)) {
            statements += "appops set $pkg SYSTEM_ALERT_WINDOW allow"
            statements += "appops set --uid $pkg SYSTEM_ALERT_WINDOW allow"
        }

        if (!runCatching { Settings.System.canWrite(context) }.getOrDefault(false)) {
            statements += "appops set $pkg WRITE_SETTINGS allow"
            statements += "appops set --uid $pkg WRITE_SETTINGS allow"
        }

        val hasUsageStats = runCatching {
            val ops = context.getSystemService(AppOpsManager::class.java)
            ops?.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), pkg) == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
        if (!hasUsageStats) {
            statements += "appops set $pkg GET_USAGE_STATS allow"
        }

        val runtimePerms = listOf(
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.PACKAGE_USAGE_STATS",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.BLUETOOTH_CONNECT",
        )
        for (perm in runtimePerms) {
            val granted = runCatching {
                context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            if (!granted) {
                statements += "pm grant $pkg $perm"
            }
        }

        val ignoringBattery = runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm?.isIgnoringBatteryOptimizations(pkg) == true
        }.getOrDefault(false)
        if (!ignoringBattery) {
            statements += "dumpsys deviceidle whitelist +$pkg"
        }

        if (statements.isEmpty()) {
            permissionsBootstrapped = true
            return
        }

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

    fun updateWatchdogState(replaceStock: Boolean): Boolean {
        lastReplaceStock = replaceStock
        val payload = buildUpdateWatchdogStatePayload(replaceStock)
        return callControl(DaemonOp.UPDATE_WATCHDOG_STATE, payload)?.isOk == true
    }

    fun setDeviceInteractive(interactive: Boolean): Boolean {
        this.interactive = interactive
        val payload = PayloadWriter().writeBool(interactive).toByteArray()
        return callControl(DaemonOp.SET_DEVICE_INTERACTIVE, payload)?.isOk == true
    }

    fun readFile(path: String): String? {
        if (!WatchdogPolicy.isAllowedReadPath(path) || !HardwareGate.mayRead(path)) return null
        val payload = PayloadWriter().writeString(path).toByteArray()
        val resp = callControl(DaemonOp.READ_FILE, payload) ?: return null
        if (!resp.isOk) return null
        return runCatching { PayloadReader(resp.payload).readString() }.getOrNull()
    }

    fun readFilesBatch(paths: List<String>): List<String?>? {
        if (paths.isEmpty()) return emptyList()
        if (paths.size > MAX_BATCH_READ_COUNT || !paths.all { HardwareGate.mayRead(it) }) return null
        val payload = buildReadFilesBatchPayload(paths)
        val resp = callControl(DaemonOp.READ_FILES_BATCH, payload) ?: return null
        if (!resp.isOk) return null
        return runCatching { decodeReadFilesBatchPayload(resp.payload, paths.size) }.getOrNull()
    }

    fun samplePower(
        gpuBusyPath: String?,
        cpuZonePaths: List<String>,
        gpuZonePaths: List<String>,
        battZonePaths: List<String>,
        skinZonePaths: List<String>,
        fanDutyPath: String?,
        readProcStat: Boolean = true,
    ): NativePowerSample? {
        if (cpuZonePaths.size > MAX_SAMPLE_ZONES_PER_GROUP ||
            gpuZonePaths.size > MAX_SAMPLE_ZONES_PER_GROUP ||
            battZonePaths.size > MAX_SAMPLE_ZONES_PER_GROUP ||
            skinZonePaths.size > MAX_SAMPLE_ZONES_PER_GROUP
        ) {
            return null
        }
        val payload = buildSamplePowerPayload(
            gpuBusyPath = gpuBusyPath,
            cpuZonePaths = cpuZonePaths,
            gpuZonePaths = gpuZonePaths,
            battZonePaths = battZonePaths,
            skinZonePaths = skinZonePaths,
            fanDutyPath = fanDutyPath,
            readProcStat = readProcStat,
        )
        val resp = callControl(DaemonOp.SAMPLE_POWER, payload) ?: return null
        if (!resp.isOk) return null
        return runCatching { decodeSamplePowerPayload(resp.payload) }.getOrNull()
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
        suppressionActive = active
        handBackLost = !active
        val payload = PayloadWriter().writeBool(active).toByteArray()
        val resp = callControl(DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE, payload) ?: return false
        handBackLost = false
        return resp.isOk
    }

    fun isStockAssistantActive(): Boolean? {
        val resp = callTransient(DaemonOp.IS_STOCK_ASSISTANT_ACTIVE) ?: return null
        if (!resp.isOk) return null
        return runCatching { PayloadReader(resp.payload).readBool() }.getOrNull()
    }

    /** The key itself, whatever Android has reported about it so far. Null without an answer. */
    fun isAynButtonDown(): Boolean? {
        val resp = callControl(DaemonOp.IS_AYN_BUTTON_DOWN) ?: return null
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
        suppressionActive = false
        handBackLost = true
        return requestStockResume()
    }

    /** The reply status covers the request. Its payload says whether the stock service actually started. */
    private fun requestStockResume(): Boolean {
        val resp = callTransient(DaemonOp.RESUME_STOCK_ASSISTANT) ?: return false
        handBackLost = false
        if (!resp.isOk) return false
        return runCatching { PayloadReader(resp.payload).readBool() }.getOrDefault(false)
    }

    /**
     * Makes the virtual keyboard and mouse. They live as long as the connection this returns, which takes
     * [KeyboardRecord]s. Null when the daemon can't make them.
     */
    internal fun openKeyboard(ourInputMethod: String, playersInputMethod: String): DaemonConnection? {
        val connection = connect(CONTROL_TIMEOUT_MS) ?: return null
        val opened = runCatching {
            val payload = PayloadWriter().writeString(ourInputMethod).writeString(playersInputMethod).toByteArray()
            DaemonCodec.writeRequest(connection.output, DaemonRequest(DaemonOp.OPEN_KEYBOARD, reqIdGen.getAndIncrement(), payload))
            val resp = DaemonCodec.readResponse(connection.input)
            if (resp.isOk && resp.payload.firstOrNull() == 0.toByte()) PanelEvents.record("Keyboard", "no key map, so Q types nothing outside text fields")
            resp.isOk
        }.getOrDefault(false)
        if (opened) return connection
        runCatching { connection.close() }
        return null
    }

    /** Lets the stock panel run for a broadcast. [ordered]: one receiver after another, and [refreezeStock] follows at its end. */
    fun thawStock(ordered: Boolean): Boolean = stockFrozen(PayloadWriter().writeBool(false).writeBool(ordered).toByteArray())

    fun refreezeStock(): Boolean = stockFrozen(PayloadWriter().writeBool(true).toByteArray())

    private fun stockFrozen(payload: ByteArray): Boolean {
        val resp = callControl(DaemonOp.SET_STOCK_FROZEN_FOR_BROADCAST, payload) ?: return false
        if (!resp.isOk) return false
        return runCatching { PayloadReader(resp.payload).readBool() }.getOrDefault(false)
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
                stockReturns = runCatching {
                    StockReturns(r.readI32(), r.readI32(), StockReturn.entries.getOrNull(r.readU8() - 1))
                }.getOrNull(),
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
            markConnected(false)
            val sock = connect(CONTROL_TIMEOUT_MS) ?: return false
            return try {
                val payload = buildRegisterClientPayload(
                    appPackage = context.packageName,
                    stockPackage = Thor.STOCK_ASSISTANT,
                    replaceStockPreferred = replaceStockPreferred,
                )
                val req = DaemonRequest(DaemonOp.REGISTER_CLIENT, reqIdGen.getAndIncrement(), payload)
                DaemonCodec.writeRequest(sock.output, req)
                val resp = DaemonCodec.readResponse(sock.input)
                if (!resp.isOk || resp.reqId != req.reqId) {
                    runCatching { sock.close() }
                    false
                } else {
                    val reply = PayloadReader(resp.payload)
                    val version = reply.readI32()
                    if (version != DaemonProtocol.PROTOCOL_VERSION) {
                        Log.w(TAG, "Daemon protocol version mismatch: $version")
                        runCatching { sock.close() }
                        false
                    } else {
                        daemonInstallId = if (reply.remaining > 0) reply.readString() else ""
                        repeatState(sock)
                        controlSocket = sock
                        markConnected(true)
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
            spawnAttempts.incrementAndGet()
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
                if (Thor.isLineageThor) append(" --leave-stock-alone --thor-os-socket")
                append(" --app-pkg=").append(RootClient.quote(context.packageName))
                append(" --app-uid=").append(Process.myUid())
                append(" --stock-pkg=").append(RootClient.quote(Thor.STOCK_ASSISTANT))
                append(" --service-component=").append(RootClient.quote(serviceComponent))
                append(" --start-action=").append(RootClient.quote(startAction))
                append(" --install=").append(RootClient.quote(installId))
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

    /** Says again what the daemon may have missed. With the takeover on, its own check then freezes the stock panel within 5 s. */
    private fun repeatState(sock: DaemonConnection) {
        interactive?.let { exchange(sock, DaemonOp.SET_DEVICE_INTERACTIVE, PayloadWriter().writeBool(it).toByteArray()) }
        val takeover = suppressionActive ?: return
        if (!takeover && !handBackLost) return
        exchange(sock, DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE, PayloadWriter().writeBool(takeover).toByteArray())
        handBackLost = false
    }

    /** One request and its reply on [sock]. Null when the reply belongs to another request. */
    private fun exchange(sock: DaemonConnection, op: Int, payload: ByteArray): DaemonResponse? {
        val req = DaemonRequest(op, reqIdGen.getAndIncrement(), payload)
        DaemonCodec.writeRequest(sock.output, req)
        return DaemonCodec.readResponse(sock.input).takeIf { it.reqId == req.reqId }
    }

    private fun callControl(op: Int, payload: ByteArray = ByteArray(0)): DaemonResponse? {
        synchronized(controlLock) {
            val sock = controlSocket ?: return null
            return try {
                exchange(sock, op, payload)
            } catch (e: IOException) {
                // The daemon reads a closed control socket as this app dying and starts crash
                // recovery, so register again at once on a fresh socket.
                Log.w(TAG, "Control call op=$op failed; re-registering", e)
                runCatching { sock.close() }
                controlSocket = null
                markConnected(false)
                tryConnectAndRegister(lastReplaceStock)
                null
            }
        }
    }

    private fun callTransient(op: Int, payload: ByteArray = ByteArray(0)): DaemonResponse? {
        val sock = connect(TRANSIENT_TIMEOUT_MS) ?: return null
        return try {
            exchange(sock, op, payload)
        } catch (e: IOException) {
            null
        } finally {
            runCatching { sock.close() }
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
        /** The daemon finishes the stock step it is in before it exits, which can take a few seconds. */
        private const val EXIT_POLL_ATTEMPTS: Int = 80
        const val DEFAULT_SERVICE_COMPONENT: String = fi.voima.thor.BuildConfig.APPLICATION_ID + "/fi.voima.thor.panel.service.ThorPanelService"
        const val DEFAULT_START_ACTION: String = "fi.voima.thor.panel.action.START"
        const val MAX_BATCH_READ_COUNT: Int = 128
        const val MAX_SAMPLE_ZONES_PER_GROUP: Int = 64
        private const val MAX_SAMPLE_CORES: Int = 256

        internal fun buildReadFilesBatchPayload(paths: List<String>): ByteArray {
            val w = PayloadWriter().writeI32(paths.size)
            for (path in paths) {
                w.writeString(path)
            }
            return w.toByteArray()
        }

        internal fun decodeReadFilesBatchPayload(payload: ByteArray, expectedCount: Int): List<String?> {
            val r = PayloadReader(payload)
            return List(expectedCount) {
                val ok = r.readBool()
                val text = r.readString()
                if (ok) text else null
            }
        }

        internal fun buildSamplePowerPayload(
            gpuBusyPath: String?,
            cpuZonePaths: List<String>,
            gpuZonePaths: List<String>,
            battZonePaths: List<String>,
            skinZonePaths: List<String>,
            fanDutyPath: String?,
            readProcStat: Boolean,
        ): ByteArray {
            val w = PayloadWriter().writeString(gpuBusyPath.orEmpty())
            fun writeList(list: List<String>) {
                w.writeI32(list.size)
                for (item in list) w.writeString(item)
            }
            writeList(cpuZonePaths)
            writeList(gpuZonePaths)
            writeList(battZonePaths)
            writeList(skinZonePaths)
            w.writeString(fanDutyPath.orEmpty())
            w.writeBool(readProcStat)
            return w.toByteArray()
        }

        internal fun decodeSamplePowerPayload(payload: ByteArray): NativePowerSample {
            val r = PayloadReader(payload)
            val gpuBusy = r.readI32().takeIf { it >= 0 }
            val cpuC = r.readI32().takeIf { it != Int.MIN_VALUE }
            val gpuC = r.readI32().takeIf { it != Int.MIN_VALUE }
            val battMilliC = r.readI32().takeIf { it != Int.MIN_VALUE }
            val skinMilliC = r.readI32().takeIf { it != Int.MIN_VALUE }
            val fanDuty = r.readI32().takeIf { it >= 0 }
            val coreCount = r.readI32()
            if (coreCount < 0 || coreCount > MAX_SAMPLE_CORES) {
                throw IOException("Invalid core count: $coreCount")
            }
            val cores = List(coreCount) {
                NativeCoreStat(
                    cpuId = r.readI32(),
                    busyJiffies = r.readI64(),
                    totalJiffies = r.readI64(),
                )
            }
            return NativePowerSample(
                gpuBusy = gpuBusy,
                cpuC = cpuC,
                gpuC = gpuC,
                battMilliC = battMilliC,
                skinMilliC = skinMilliC,
                fanDuty = fanDuty,
                cores = cores,
            )
        }

        /**
         * Wire payload for `REGISTER_CLIENT`. Includes the trailing reserved `false` byte
         * (legacy `osThemeActive`) so live upgrades over an older running daemon still register cleanly.
         */
        internal fun buildRegisterClientPayload(
            appPackage: String,
            stockPackage: String,
            replaceStockPreferred: Boolean,
        ): ByteArray = PayloadWriter()
            .writeString(appPackage)
            .writeString(stockPackage)
            .writeBool(replaceStockPreferred)
            .writeBool(false) // reserved (legacy osThemeActive)
            .toByteArray()

        /**
         * Wire payload for `UPDATE_WATCHDOG_STATE`. Includes the trailing reserved `false` byte
         * (legacy `osThemeActive`) for live-upgrade compatibility with older running daemons.
         */
        internal fun buildUpdateWatchdogStatePayload(replaceStock: Boolean): ByteArray = PayloadWriter()
            .writeBool(replaceStock)
            .writeBool(false) // reserved (legacy osThemeActive)
            .toByteArray()
    }
}
