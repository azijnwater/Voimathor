package fi.voima.thor.panel.controls

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import fi.voima.thor.core.Thor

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
 * Client for Android's Quickstep `IOverviewProxy` to toggle Recents on Display 4 (bottom screen),
 * falling back to `input -d 4 keyevent 187` via [PrivilegedControlBackend].
 */
class OverviewProxyBinder(
    private val context: Context,
    private val backend: PrivilegedControlBackend,
) {
    private val binding = KeptBinding(context, { Intent(ACTION_QUICKSTEP_SERVICE).setPackage(resolveHomePackage(context)) })

    fun bind(): Boolean = binding.bind()

    fun unbind() = binding.unbind()

    /**
     * Triggers Recents on Display 4 via oneway `IOverviewProxy` transaction `6`,
     * falling back to `input -d 4 keyevent 187` if the proxy is unavailable.
     */
    fun toggleBottomRecents(): Boolean {
        val binder = binding.binder
        if (binder != null && binder.isBinderAlive) {
            if (sendOverviewToggle(binder, Thor.BOTTOM_DISPLAY, context.packageName)) {
                return true
            }
        }
        val sent = backend.sendInputKeyEvent(Thor.BOTTOM_DISPLAY, KEYCODE_APP_SWITCH)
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
 * Binder client for Thor's `com.ro.mapping.action.MAPPING_SERVICE` (`IServerApi`) to listen for
 * physical `"HOME"` button presses and dismiss the bottom-screen overlay when visible.
 */
class MappingServiceBinder(
    private val context: Context,
    private val onHomePressed: () -> Boolean,
) {
    private val inputListener = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == IBinder.FIRST_CALL_TRANSACTION) {
                return handleInputEventParcel(data, reply, onHomePressed)
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private val binding = KeptBinding(
        context, { Intent(ACTION_MAPPING_SERVICE).setPackage(FALLBACK_MAPPING_PACKAGE) },
        onConnected = { registerListener(it, inputListener) },
    )

    /** Does nothing while it is connected, so it can be called whenever the listener is about to matter. */
    fun connect(): Boolean = binding.bind()

    fun disconnect() {
        binding.binder?.takeIf { it.isBinderAlive }?.let { unregisterListener(it, inputListener) }
        binding.unbind()
    }

    companion object {
        const val ACTION_MAPPING_SERVICE = "com.ro.mapping.action.MAPPING_SERVICE"
        const val FALLBACK_MAPPING_PACKAGE = "com.odin.mapping"
        const val DESCRIPTOR_SERVER_API = "com.ro.mapping.sdk.IServerApi"
        const val DESCRIPTOR_INPUT_LISTENER = "com.ro.mapping.sdk.listener.OnInputEventListener"
        const val TX_REGISTER_LISTENER = 2
        const val TX_UNREGISTER_LISTENER = 3
        const val INPUT_ID_HOME = "HOME"

        fun registerListener(server: IBinder, listener: IBinder): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_SERVER_API)
                data.writeStrongBinder(listener)
                data.writeStringArray(arrayOf(INPUT_ID_HOME))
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
         * Handles an incoming `OnInputEventListener` (`FIRST_CALL_TRANSACTION`) parcel.
         * When `inputId == "HOME"` and press value is non-zero, invokes [onHomePressed] and writes
         * `1` (consumed) or `0` to [reply].
         */
        fun handleInputEventParcel(
            data: Parcel,
            reply: Parcel?,
            onHomePressed: () -> Boolean,
        ): Boolean {
            return try {
                data.enforceInterface(DESCRIPTOR_INPUT_LISTENER)
                val inputId = data.readString()
                val pressValue = data.readInt()
                val consumed = if (inputId == INPUT_ID_HOME && pressValue != 0) {
                    onHomePressed()
                } else {
                    false
                }
                reply?.writeNoException()
                reply?.writeInt(if (consumed) 1 else 0)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}
