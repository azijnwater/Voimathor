package fi.voima.thor.panel.controls

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import fi.voima.thor.core.Feature
import fi.voima.thor.core.Thor
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Abstraction for Thor's vendor fan control provider (`IFanControlProvider`) for clean testability.
 */
interface FanControlClient {
    fun getMinSpeed(): Int
    fun getMaxSpeed(): Int
    fun getSpeedPercentage(): Float
    fun getFanSpeedValue(): Int
}

/**
 * Binder client for Thor's `SettingsController` -> `IExternalControlManager` ("FanProvider") ->
 * `com.ro.settings.IFanControlProvider`.
 *
 * Transactions:
 * - `1`: `getMinSpeed(): Int` (fallback `35`)
 * - `2`: `getMaxSpeed(): Int` (fallback `100`)
 * - `3`: `getSpeedPercentage(): Float` (`0.0f..1.0f`, fallback `0f`)
 * - `10`: `getFanSpeedValue(): Int` (fallback `0`)
 */
class FanControlBinder(
    private val serviceLookup: (String) -> IBinder? = ::defaultGetService,
) : FanControlClient {

    @Volatile
    private var cachedProvider: IBinder? = null

    override fun getMinSpeed(): Int {
        val provider = resolveProvider() ?: return FALLBACK_MIN_SPEED
        return transactInt(provider, TX_GET_MIN_SPEED, FALLBACK_MIN_SPEED)
    }

    override fun getMaxSpeed(): Int {
        val provider = resolveProvider() ?: return FALLBACK_MAX_SPEED
        return transactInt(provider, TX_GET_MAX_SPEED, FALLBACK_MAX_SPEED)
    }

    override fun getSpeedPercentage(): Float {
        val provider = resolveProvider() ?: return FALLBACK_SPEED_PERCENTAGE
        return transactFloat(provider, TX_GET_SPEED_PERCENTAGE, FALLBACK_SPEED_PERCENTAGE).coerceIn(0f, 1f)
    }

    override fun getFanSpeedValue(): Int {
        val provider = resolveProvider() ?: return FALLBACK_FAN_SPEED_VALUE
        return transactInt(provider, TX_GET_FAN_SPEED_VALUE, FALLBACK_FAN_SPEED_VALUE)
    }

    private fun resolveProvider(): IBinder? {
        // Nobody has measured what this service does to a Duo's fan, so it isn't asked anything.
        if (Thor.isDuo()) return null
        val existing = cachedProvider
        if (existing != null && existing.isBinderAlive) return existing
        val manager = serviceLookup(SERVICE_SETTINGS_CONTROLLER) ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR_EXTERNAL_CONTROL_MANAGER)
            data.writeString(PROVIDER_FAN)
            if (!manager.transact(TX_GET_PROVIDER, data, reply, 0)) return null
            reply.readException()
            val binder = reply.readStrongBinder()
            cachedProvider = binder
            binder
        } catch (_: Throwable) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun transactInt(binder: IBinder, code: Int, fallback: Int): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR_FAN_CONTROL_PROVIDER)
            if (!binder.transact(code, data, reply, 0)) return fallback
            reply.readException()
            reply.readInt()
        } catch (_: Throwable) {
            cachedProvider = null
            fallback
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun transactFloat(binder: IBinder, code: Int, fallback: Float): Float {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR_FAN_CONTROL_PROVIDER)
            if (!binder.transact(code, data, reply, 0)) return fallback
            reply.readException()
            reply.readFloat()
        } catch (_: Throwable) {
            cachedProvider = null
            fallback
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    companion object {
        const val SERVICE_SETTINGS_CONTROLLER = "SettingsController"
        const val DESCRIPTOR_EXTERNAL_CONTROL_MANAGER = "com.ro.settings.IExternalControlManager"
        const val PROVIDER_FAN = "FanProvider"
        const val DESCRIPTOR_FAN_CONTROL_PROVIDER = "com.ro.settings.IFanControlProvider"

        const val TX_GET_PROVIDER = 1
        const val TX_GET_MIN_SPEED = 1
        const val TX_GET_MAX_SPEED = 2
        const val TX_GET_SPEED_PERCENTAGE = 3
        const val TX_GET_FAN_SPEED_VALUE = 10

        const val FALLBACK_MIN_SPEED = 35
        const val FALLBACK_MAX_SPEED = 100
        const val FALLBACK_SPEED_PERCENTAGE = 0f
        const val FALLBACK_FAN_SPEED_VALUE = 0

        private val getServiceMethod by lazy {
            runCatching {
                Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            }.getOrNull()
        }

        private fun defaultGetService(name: String): IBinder? {
            return runCatching { getServiceMethod?.invoke(null, name) as? IBinder }.getOrNull()
        }
    }
}

/**
 * A service of another app that stays bound until [unbind]. Android starts a crashed one again by itself, but gives up
 * on the binding when the app is updated, and refuses it before the first unlock or while the update is installed. The
 * first is bound again here; after a refusal the next [bind] tries again.
 */
internal class KeptBinding(
    private val context: Context,
    private val intent: () -> Intent,
    private val onConnected: (IBinder) -> Unit = {},
    private val onLost: () -> Unit = {},
) {
    /** Null while the service is away. */
    @Volatile var binder: IBinder? = null
        private set
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binder = service
            service?.let(onConnected)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
            onLost()
        }

        override fun onBindingDied(name: ComponentName?) = synchronized(this@KeptBinding) {
            if (bound) {
                unbind()
                bind()
            }
        }
    }

    @Synchronized fun bind(): Boolean {
        if (bound) return true
        val app = context.applicationContext
        bound = runCatching { app.bindService(intent(), connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        // Android remembers a refused connection too, until it is given back.
        if (!bound) runCatching { app.unbindService(connection) }
        return bound
    }

    @Synchronized fun unbind() {
        if (!bound) return
        bound = false
        binder = null
        runCatching { context.applicationContext.unbindService(connection) }
    }
}

/**
 * Client for Android's Quickstep `IOverviewProxy` to toggle Recents on one of the screens,
 * falling back to `input -d <display> keyevent 187` via [PrivilegedControlBackend].
 */
class OverviewProxyBinder(
    private val context: Context,
    private val backend: PrivilegedControlBackend,
) {
    private val binding = KeptBinding(context, { Intent(ACTION_QUICKSTEP_SERVICE).setPackage(resolveHomePackage(context)) })

    fun bind(): Boolean = binding.bind()

    fun unbind() = binding.unbind()

    fun toggleBottomRecents(): Boolean = toggleRecents(Thor.BOTTOM_DISPLAY)

    /**
     * Triggers Recents on [display] via oneway `IOverviewProxy` transaction `6`,
     * falling back to `input -d <display> keyevent 187` if the proxy is unavailable.
     */
    fun toggleRecents(display: Int): Boolean {
        val binder = binding.binder
        if (binder != null && binder.isBinderAlive) {
            if (sendOverviewToggle(binder, display, context.packageName)) {
                return true
            }
        }
        val sent = backend.sendInputKeyEvent(display, KEYCODE_APP_SWITCH)
        // Refused earlier, for example during the launcher's update: ready for the next press.
        binding.bind()
        return sent
    }

    companion object {
        const val ACTION_QUICKSTEP_SERVICE = "android.intent.action.QUICKSTEP_SERVICE"
        const val DESCRIPTOR_OVERVIEW_PROXY = "com.android.systemui.shared.recents.IOverviewProxy"
        const val FALLBACK_LAUNCHER_PACKAGE = "com.android.launcher3"
        const val TX_TOGGLE_OVERVIEW_DISPLAY = 6
        const val KEYCODE_APP_SWITCH = 187

        fun resolveHomePackage(context: Context): String {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = runCatching {
                context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo?.packageName
            }.getOrNull()
            return resolved?.takeIf { it.isNotBlank() && it != "android" } ?: FALLBACK_LAUNCHER_PACKAGE
        }

        fun sendOverviewToggle(binder: IBinder, displayId: Int, callerPackage: String): Boolean {
            val data = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_OVERVIEW_PROXY)
                data.writeInt(displayId)
                data.writeString(callerPackage)
                binder.transact(TX_TOGGLE_OVERVIEW_DISPLAY, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: Throwable) {
                false
            } finally {
                data.recycle()
            }
        }
    }
}

/**
 * Binder client for Thor's `com.ro.mapping.action.MAPPING_SERVICE` (`IServerApi`), which asks about each press and release
 * of the buttons it was given by name before anything else gets them. [onButton] answers whether to keep one. It offers Home,
 * Back and the gamepad's buttons, but not L2 and R2. A service that refuses the list with Back is asked for the rest.
 *
 * Since firmware 492 the service is `singleUser`, for which Android closes it to other apps. [fromRoot] then gets the running
 * one. It may wait for the root worker, so it is only called from [later].
 */
class MappingServiceBinder(
    private val context: Context,
    /** The buttons the service asks about now, by its names; empty while it is away. */
    private val onListening: (Set<String>) -> Unit = {},
    private val fromRoot: (() -> IBinder?)? = null,
    private val later: (delayMs: Long, block: () -> Unit) -> Unit = Background()::run,
    private val onButton: (name: String, down: Boolean) -> Boolean,
) {
    private val inputListener = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == IBinder.FIRST_CALL_TRANSACTION) {
                return handleInputEventParcel(data, reply, onButton)
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private var names: Set<String> = setOf(INPUT_ID_HOME)
    /** The service as root found it, while Android refuses the binding. */
    private var found: IBinder? = null
    private var asking = false
    private var stopped = false

    private val binding = KeptBinding(
        context, { Intent(ACTION_MAPPING_SERVICE).setPackage(Thor.profile.mappingPackage) },
        onConnected = { register(it) },
        onLost = { onListening(emptySet()) },
    )

    /** Asks for [next] instead. The service asks about nothing else, so an untouched button stays as fast as it was. */
    @Synchronized fun listen(next: Set<String>) {
        if (next == names) return
        names = next
        connect()
    }

    /**
     * Listens, and registers again when it already did: AYN's panel has a listener too, and the service can stop asking
     * this one. Without AYN's button service, as on LineageOS, nothing is looked for.
     */
    @Synchronized fun connect(): Boolean {
        if (!Thor.has(Feature.MAKER_BUTTON)) return false
        stopped = false
        live()?.let {
            unregisterListener(it, inputListener)
            return register(it)
        }
        if (binding.bind()) return true
        askRoot(ROOT_TRIES)
        return false
    }

    private fun live(): IBinder? = (binding.binder ?: found)?.takeIf { it.isBinderAlive }

    @Synchronized private fun register(server: IBinder): Boolean =
        listOf(names, names - INPUT_ID_BACK).distinct().firstOrNull { it.isNotEmpty() && registerListener(server, inputListener, it) }
            .also { onListening(it.orEmpty()) } != null

    @Synchronized private fun askRoot(tries: Int, delayMs: Long = 0L) {
        val ask = fromRoot ?: return
        if (asking) return
        asking = true
        later(delayMs) {
            val service = ask()
            synchronized(this) {
                asking = false
                when {
                    stopped || live() != null -> Unit
                    service != null && linked(service) -> {
                        found = service
                        register(service)
                    }
                    // AYN's service starts after the panel at boot, and again by itself after a crash.
                    tries > 1 -> askRoot(tries - 1, ROOT_RETRY_MS)
                }
            }
        }
    }

    private fun linked(service: IBinder): Boolean = runCatching { service.linkToDeath({ lost(service) }, 0) }.isSuccess

    @Synchronized private fun lost(service: IBinder) {
        if (found !== service) return
        found = null
        onListening(emptySet())
        if (!stopped) askRoot(ROOT_TRIES, ROOT_RETRY_MS)
    }

    @Synchronized fun disconnect() {
        stopped = true
        live()?.let { unregisterListener(it, inputListener) }
        found = null
        binding.unbind()
        onListening(emptySet())
    }

    /** One thread that ends when nothing waits. */
    private class Background {
        private val executor = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "voima-buttons").apply { isDaemon = true } }.apply {
            setKeepAliveTime(IDLE_S, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }

        fun run(delayMs: Long, block: () -> Unit) {
            executor.schedule(block, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    companion object {
        const val ACTION_MAPPING_SERVICE = "com.ro.mapping.action.MAPPING_SERVICE"
        val COMPONENT get() = ComponentName(Thor.profile.mappingPackage, "com.ro.mapping.service.ApiService")
        const val DESCRIPTOR_SERVER_API = "com.ro.mapping.sdk.IServerApi"
        const val DESCRIPTOR_INPUT_LISTENER = "com.ro.mapping.sdk.listener.OnInputEventListener"
        const val TX_REGISTER_LISTENER = 2
        const val TX_UNREGISTER_LISTENER = 3
        const val INPUT_ID_HOME = "HOME"
        const val INPUT_ID_BACK = "BACK"
        private const val ROOT_TRIES = 6
        private const val ROOT_RETRY_MS = 5_000L
        private const val IDLE_S = 10L

        fun registerListener(server: IBinder, listener: IBinder, names: Set<String> = setOf(INPUT_ID_HOME)): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_SERVER_API)
                data.writeStrongBinder(listener)
                data.writeStringArray(names.toTypedArray())
                if (!server.transact(TX_REGISTER_LISTENER, data, reply, 0)) return false
                reply.readException()
                true
            } catch (_: Throwable) {
                false
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun unregisterListener(server: IBinder, listener: IBinder): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_SERVER_API)
                data.writeStrongBinder(listener)
                if (!server.transact(TX_UNREGISTER_LISTENER, data, reply, 0)) return false
                reply.readException()
                true
            } catch (_: Throwable) {
                false
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        /**
         * Handles an incoming `OnInputEventListener` (`FIRST_CALL_TRANSACTION`) parcel: a 1 (the event is not null), the
         * button's name, 1 for down or 0 for up, and values for sticks. Writes 1 to [reply] to keep the event from the
         * system.
         */
        fun handleInputEventParcel(
            data: Parcel,
            reply: Parcel?,
            onButton: (name: String, down: Boolean) -> Boolean,
        ): Boolean {
            return try {
                data.enforceInterface(DESCRIPTOR_INPUT_LISTENER)
                val consumed = data.readInt() != 0 && data.readString()?.let { onButton(it, data.readInt() != 0) } == true
                reply?.writeNoException()
                reply?.writeInt(if (consumed) 1 else 0)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}
