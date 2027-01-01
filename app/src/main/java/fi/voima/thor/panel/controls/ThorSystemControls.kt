package fi.voima.thor.panel.controls

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.MediaRouter
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.panel.media.outputsInUse
import fi.voima.thor.panel.root.WatchdogPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ControllerStyle(val modeValue: Int, val flipButtonLayout: Int, val noCreateGamepadLayout: Int) {
    XBOX(modeValue = 0, flipButtonLayout = 1, noCreateGamepadLayout = 0),
    ODIN(modeValue = 1, flipButtonLayout = 0, noCreateGamepadLayout = 0),
    DISABLED(modeValue = 2, flipButtonLayout = 0, noCreateGamepadLayout = 1),
    ;

    companion object {
        fun fromModeValue(value: Int): ControllerStyle = entries.firstOrNull { it.modeValue == value } ?: ODIN
    }
}

enum class TriggerMode(val value: Int) {
    ANALOG(0),
    DIGITAL(1),
    BOTH(2),
    ;

    companion object {
        fun fromValue(value: Int): TriggerMode = entries.firstOrNull { it.value == value } ?: BOTH
    }
}

enum class MicMuteState {
    UNMUTED,
    MUTED,
    UNKNOWN,
}

data class ClearMemoryResult(
    /** -1 when it failed. */
    val killedCount: Int,
    val availableRamGbFormatted: String,
)

/** Which volume a step of [ThorSystemControls.stepVolume] is for. */
enum class VolumeStep { TOP, BOTTOM, BOTH }

data class FocusLock(val mode: Int, val keyFlag: Int) {
    val label: String get() = "${ThorSystemControls.focusLockName(mode)} (key=$keyFlag)"
}

data class FocusLockHold(val before: FocusLock, val during: FocusLock, val overridden: Boolean)

data class FocusLockOutcome(val after: FocusLock, val reason: String)

data class ThorControlState(
    val displayMode: Int = ThorSystemControls.DISPLAY_MODE_DUAL,
    val focusLock: Int = ThorSystemControls.FOCUS_LOCK_AUTO,
    val systemKeyFocusLock: Int = 0,
    val touchLock: Boolean = false,
    /** The bottom screen went off by itself because nobody used it. A touch or the next wake turns it on again. */
    val bottomUnused: Boolean = false,
    val topBrightness: Int = 50,
    val bottomBrightness: Int = 50,
    val dualBrightness: Int = ThorSystemControls.DEFAULT_DUAL_BRIGHTNESS,
    val isDualBrightnessActive: Boolean = false,
    val primaryVolume: Int = 50,
    val secondaryVolume: Int = 50,
    val dualVolume: Int = 50,
    val isDualVolumeActive: Boolean = false,
    val stockLightsOn: Boolean = true,
    val stockLightsBrightness: Int = 50,
    val wifiEnabled: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val dndEnabled: Boolean = false,
    val airplaneModeEnabled: Boolean = false,
    val screenCast: ScreenCastInfo = ScreenCastInfo(active = false),
    val controllerStyle: ControllerStyle = ControllerStyle.ODIN,
    val chargingSeparation: Boolean = false,
    val vibrationEnabled: Boolean = true,
    val forceLandscape: Boolean = true,
    val triggerMode: TriggerMode = TriggerMode.BOTH,
    val chargeLimit80: Boolean = false,
    /** Voimathor's own charge limit in percent ([fi.voima.thor.power.charge.ChargeLimiter]), or null when off. */
    val chargeCap: Int? = null,
    val gamepadMouseMode: Boolean = false,
    val keyMapperEnabled: Boolean = true,
    val keepScreenOn: Boolean = false,
    val ultraBlack: Boolean = false,
    /** The Extra Dim tile: [fi.voima.thor.panel.overlay.ExtraDim] over both screens. Never stored. */
    val extraDim: Boolean = false,
    /** The brightness of the top and the bottom screen up to which Extra Dim stays on. Null until both are known. */
    val dimUpTo: Pair<Int, Int>? = null,
    val preventAccidentalHome: Boolean = true,
    val micMuted: Boolean = false,
    val micMuteState: MicMuteState = MicMuteState.UNMUTED,
)

/**
 * Platform gateway abstracting Android system services, ContentResolver, and broadcasts so
 * [ThorSystemControls] can be thoroughly unit-tested on the JVM.
 */
interface ThorPlatformGateway {
    fun getIntSetting(namespace: SettingsNamespace, key: String, defaultValue: Int): Int
    fun getFloatSetting(namespace: SettingsNamespace, key: String, defaultValue: Float): Float
    fun getStringSetting(namespace: SettingsNamespace, key: String): String?
    fun putIntSettingDirect(namespace: SettingsNamespace, key: String, value: Int): Boolean
    fun putFloatSettingDirect(namespace: SettingsNamespace, key: String, value: Float): Boolean
    fun putStringSettingDirect(namespace: SettingsNamespace, key: String, value: String): Boolean

    fun getSystemPropertyReflection(key: String): String?

    fun isInteractive(): Boolean
    fun isKeyguardLocked(): Boolean

    /** Whether a PIN, pattern or password unlocks the Thor. */
    fun isDeviceSecure(): Boolean = true

    fun getDisplayBrightnessInfoReflection(displayId: Int): DisplayBrightnessInfo?
    fun setDisplayBrightnessReflection(displayId: Int, linear: Float, temporary: Boolean): Boolean

    fun getMusicVolumeRange(): Pair<Int, Int>
    fun getMusicVolume(): Int
    fun setMusicVolume(step: Int)

    /** Ends Android's own mute, which kept the volume unless another app set one meanwhile. False when it wasn't on. */
    fun unmuteMusic(): Boolean = false

    /** Android's own mute. */
    fun muteMusic() = Unit

    /** The outputs that media plays on now. Android keeps a volume for each. */
    fun getMusicOutputs(): Set<Int> = emptySet()

    fun sendTargetedBroadcast(action: String, targetPackage: String, extraKey: String, extraValue: Boolean)

    fun isWifiEnabledDirect(): Boolean?
    fun setWifiEnabledDirect(enabled: Boolean): Boolean
    fun isBluetoothEnabledDirect(): Boolean?
    fun setBluetoothEnabledDirect(enabled: Boolean): Boolean
    fun isDndEnabledDirect(): Boolean?
    /** AYN's OLED Ultra Black Mode, or null where the Thor doesn't have it. */
    fun isUltraBlackDirect(): Boolean? = null
    fun isMicrophoneMutedDirect(): Boolean?
    fun setMicrophoneMutedDirect(muted: Boolean): Boolean
    fun getMediaRouterCastInfo(): ScreenCastInfo?
    fun unselectMediaRouterCast()

    fun getAvailableRamBytes(): Long
}

class AndroidThorPlatformGateway(
    private val context: Context,
) : ThorPlatformGateway {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val firmware = VendorFirmware.of(app)
    private val powerManager = app.getSystemService(PowerManager::class.java)
    private val keyguardManager = app.getSystemService(KeyguardManager::class.java)
    private val displayManager = app.getSystemService(DisplayManager::class.java)
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val wifiManager = app.getSystemService(WifiManager::class.java)
    private val bluetoothManager = app.getSystemService(BluetoothManager::class.java)
    private val notificationManager = app.getSystemService(NotificationManager::class.java)
    private val activityManager = app.getSystemService(ActivityManager::class.java)
    private val mediaRouter = app.getSystemService(MediaRouter::class.java)

    override fun getIntSetting(namespace: SettingsNamespace, key: String, defaultValue: Int): Int {
        return runCatching {
            when (namespace) {
                SettingsNamespace.SYSTEM -> Settings.System.getInt(resolver, key, defaultValue)
                SettingsNamespace.GLOBAL -> Settings.Global.getInt(resolver, key, defaultValue)
                SettingsNamespace.SECURE -> Settings.Secure.getInt(resolver, key, defaultValue)
            }
        }.getOrDefault(defaultValue)
    }

    override fun getFloatSetting(namespace: SettingsNamespace, key: String, defaultValue: Float): Float {
        return runCatching {
            when (namespace) {
                SettingsNamespace.SYSTEM -> Settings.System.getFloat(resolver, key, defaultValue)
                SettingsNamespace.GLOBAL -> Settings.Global.getFloat(resolver, key, defaultValue)
                SettingsNamespace.SECURE -> Settings.Secure.getFloat(resolver, key, defaultValue)
            }
        }.getOrDefault(defaultValue)
    }

    override fun getStringSetting(namespace: SettingsNamespace, key: String): String? {
        return runCatching {
            when (namespace) {
                SettingsNamespace.SYSTEM -> Settings.System.getString(resolver, key)
                SettingsNamespace.GLOBAL -> Settings.Global.getString(resolver, key)
                SettingsNamespace.SECURE -> Settings.Secure.getString(resolver, key)
            }
        }.getOrNull()
    }

    override fun putIntSettingDirect(namespace: SettingsNamespace, key: String, value: Int): Boolean {
        if (!mayWrite(namespace, key)) return false
        return runCatching {
            when (namespace) {
                SettingsNamespace.SYSTEM -> Settings.System.putInt(resolver, key, value)
                SettingsNamespace.GLOBAL -> Settings.Global.putInt(resolver, key, value)
                SettingsNamespace.SECURE -> Settings.Secure.putInt(resolver, key, value)
            }
        }.getOrDefault(false)
    }

    override fun putFloatSettingDirect(namespace: SettingsNamespace, key: String, value: Float): Boolean {
        if (!mayWrite(namespace, key)) return false
        return runCatching {
            when (namespace) {
                SettingsNamespace.SYSTEM -> Settings.System.putFloat(resolver, key, value)
                SettingsNamespace.GLOBAL -> Settings.Global.putFloat(resolver, key, value)
                SettingsNamespace.SECURE -> Settings.Secure.putFloat(resolver, key, value)
            }
        }.getOrDefault(false)
    }

    override fun putStringSettingDirect(namespace: SettingsNamespace, key: String, value: String): Boolean {
        if (!mayWrite(namespace, key)) return false
        return runCatching {
            when (namespace) {
                SettingsNamespace.SYSTEM -> Settings.System.putString(resolver, key, value)
                SettingsNamespace.GLOBAL -> Settings.Global.putString(resolver, key, value)
                SettingsNamespace.SECURE -> Settings.Secure.putString(resolver, key, value)
            }
        }.getOrDefault(false)
    }

    private fun mayWrite(namespace: SettingsNamespace, key: String) = namespace != SettingsNamespace.SYSTEM || firmware.has(key)

    override fun getSystemPropertyReflection(key: String): String? {
        return runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val get = clazz.getMethod("get", String::class.java, String::class.java)
            (get.invoke(null, key, "") as? String)?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    override fun isInteractive(): Boolean = runCatching { powerManager?.isInteractive ?: true }.getOrDefault(true)

    override fun isKeyguardLocked(): Boolean = runCatching { keyguardManager?.isKeyguardLocked ?: false }.getOrDefault(false)

    override fun isDeviceSecure(): Boolean = runCatching { keyguardManager?.isDeviceSecure ?: true }.getOrDefault(true)

    override fun getDisplayBrightnessInfoReflection(displayId: Int): DisplayBrightnessInfo? {
        return runCatching {
            val display = displayManager?.getDisplay(displayId) ?: return null
            val info = display.javaClass.getMethod("getBrightnessInfo").invoke(display) ?: return null
            val cls = info.javaClass
            val brightness = cls.getField("brightness").getFloat(info)
            val min = cls.getField("brightnessMinimum").getFloat(info)
            val max = cls.getField("brightnessMaximum").getFloat(info)
            val adjusted = runCatching { cls.getField("adjustedBrightness").getFloat(info) }.getOrDefault(brightness)
            DisplayBrightnessInfo(brightness = brightness, min = min, max = max, adjustedBrightness = adjusted)
        }.getOrNull()
    }

    override fun setDisplayBrightnessReflection(displayId: Int, linear: Float, temporary: Boolean): Boolean {
        val dm = displayManager ?: return false
        val methodName = if (temporary) "setTemporaryBrightness" else "setBrightness"
        return runCatching {
            val method = dm.javaClass.getMethod(methodName, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType)
            method.invoke(dm, displayId, linear)
            true
        }.getOrDefault(false)
    }

    override fun getMusicVolumeRange(): Pair<Int, Int> {
        val am = audioManager ?: return 0 to 15
        val min = runCatching { am.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        val max = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(15)
        return min to max.coerceAtLeast(min + 1)
    }

    override fun getMusicVolume(): Int {
        return runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 7 }.getOrDefault(7)
    }

    override fun setMusicVolume(step: Int) {
        runCatching { audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0) }
    }

    override fun unmuteMusic(): Boolean = runCatching {
        val am = audioManager ?: return false
        if (!am.isStreamMute(AudioManager.STREAM_MUSIC)) return false
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        true
    }.getOrDefault(false)

    override fun muteMusic() {
        runCatching { audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0) }
    }

    override fun getMusicOutputs(): Set<Int> = runCatching { audioManager?.outputsInUse() }.getOrNull().orEmpty()

    override fun sendTargetedBroadcast(
        action: String,
        targetPackage: String,
        extraKey: String,
        extraValue: Boolean,
    ) {
        val intent = Intent(action)
            .setPackage(targetPackage)
            .putExtra(extraKey, extraValue)
        runCatching { app.sendBroadcast(intent) }
    }

    override fun isWifiEnabledDirect(): Boolean? = runCatching { wifiManager?.isWifiEnabled }.getOrNull()

    @Suppress("DEPRECATION")
    override fun setWifiEnabledDirect(enabled: Boolean): Boolean {
        return runCatching { wifiManager?.setWifiEnabled(enabled) ?: false }.getOrDefault(false)
    }

    override fun isBluetoothEnabledDirect(): Boolean? = runCatching { bluetoothManager?.adapter?.isEnabled }.getOrNull()

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun setBluetoothEnabledDirect(enabled: Boolean): Boolean {
        val adapter = bluetoothManager?.adapter ?: return false
        return runCatching { if (enabled) adapter.enable() else adapter.disable() }.getOrDefault(false)
    }

    override fun isDndEnabledDirect(): Boolean? {
        return runCatching {
            notificationManager?.let { it.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL }
        }.getOrNull()
    }

    override fun isUltraBlackDirect(): Boolean? =
        runCatching { File(ThorSystemControls.NODE_ULTRA_BLACK).readText().trim() == "1" }.getOrNull()

    override fun isMicrophoneMutedDirect(): Boolean? {
        return runCatching { audioManager?.isMicrophoneMute }.getOrNull()
    }

    override fun setMicrophoneMutedDirect(muted: Boolean): Boolean {
        val am = audioManager ?: return false
        return runCatching {
            am.isMicrophoneMute = muted
            true
        }.getOrDefault(false)
    }

    override fun getMediaRouterCastInfo(): ScreenCastInfo? {
        val mr = mediaRouter ?: return null
        return runCatching {
            val route = mr.getSelectedRoute(ROUTE_TYPE_REMOTE_DISPLAY) ?: return null
            if (route == mr.defaultRoute) return ScreenCastInfo(active = false)
            val connecting = runCatching {
                route.javaClass.getMethod("isConnecting").invoke(route) as? Boolean ?: false
            }.getOrDefault(false)
            ScreenCastInfo(
                active = true,
                connecting = connecting,
                deviceName = route.name?.toString(),
            )
        }.getOrNull()
    }

    override fun unselectMediaRouterCast() {
        runCatching {
            mediaRouter?.selectRoute(ROUTE_TYPE_REMOTE_DISPLAY, mediaRouter.defaultRoute)
        }
    }

    override fun getAvailableRamBytes(): Long {
        val am = activityManager ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem
    }

    companion object {
        const val ROUTE_TYPE_REMOTE_DISPLAY = 4
    }
}

/** One requested brightness change for a display: a slider position and whether it is a drag preview. */
data class BrightnessWrite(val percent: Int, val temporary: Boolean)

/**
 * Latest-value-wins brightness writes. Each display has one pending slot; a new request replaces the
 * pending one, so after a stall the display jumps to the newest value instead of replaying every step
 * of a drag. Slots drain on [executor], which must be serial, so writes for one display stay in order
 * and the drag-end commit, always submitted last, is never followed by an older value.
 */
class ConflatedBrightnessWriter(
    private val executor: Executor,
    private val write: (displayId: Int, BrightnessWrite) -> Unit,
) {
    private val pending = ConcurrentHashMap<Int, BrightnessWrite>()

    fun submit(displayId: Int, request: BrightnessWrite) {
        if (pending.put(displayId, request) == null) {
            executor.execute { pending.remove(displayId)?.let { write(displayId, it) } }
        }
    }

    fun hasPending(displayId: Int): Boolean = pending.containsKey(displayId)
}

/**
 * Testable controller for the Thor's Android 13 hardware and OS controls the panel uses.
 *
 * Brightness setters may be called from any thread: they update [state] at once and hand the display
 * write to [brightnessExecutor], a thread of its own, so slider drags never wait behind [refreshAll]
 * or other panel work.
 */
class ThorSystemControls(
    private val platform: ThorPlatformGateway,
    private val backend: PrivilegedControlBackend,
    private val prefs: PanelPrefs,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
    private val brightnessExecutor: Executor = defaultBrightnessExecutor(),
) {
    private val _state = MutableStateFlow(ThorControlState())
    val state: StateFlow<ThorControlState> = _state.asStateFlow()

    @Volatile var onNotice: ((String) -> Unit)? = null

    @Volatile private var topBrightnessInitialized = false
    @Volatile private var bottomBrightnessInitialized = false
    @Volatile private var isDraggingBrightness = false
    @Volatile private var isDraggingVolume = false
    private val lastSelfBrightnessWriteMs = AtomicLong(Long.MIN_VALUE / 2)
    private val brightnessRanges = ConcurrentHashMap<Int, ClosedFloatingPointRange<Float>>()
    private val brightnessWriter: ConflatedBrightnessWriter = ConflatedBrightnessWriter(brightnessExecutor) { displayId, request ->
        val ok = applyDisplayBrightness(displayId, request.percent, request.temporary)
        markSelfBrightnessWrite()
        if (!ok && !request.temporary && !isDraggingBrightness && !brightnessWriter.hasPending(displayId)) {
            val actual = readDisplayBrightnessPercentForce(displayId)
            prefs.dualBrightnessActive = false
            _state.update { prev ->
                if (displayId == Thor.TOP_DISPLAY) {
                    prev.copy(topBrightness = actual, isDualBrightnessActive = false)
                } else {
                    prev.copy(bottomBrightness = actual, isDualBrightnessActive = false)
                }
            }
            onNotice?.invoke(
                if (displayId == Thor.TOP_DISPLAY) str(R.string.couldnt_set_top_brightness) else str(R.string.couldnt_set_bottom_brightness),
            )
        }
    }
    private val volumePending = ConcurrentHashMap<Int, VolumeWrite>()
    private var lastPrimaryVolumeStep: Int = Int.MIN_VALUE
    private var lastSecondaryVolumeStep: Int = Int.MIN_VALUE
    private var castDisconnectUntilMs = Long.MIN_VALUE / 2

    private data class TempFocusLock(val before: FocusLock, val temporary: FocusLock)

    private val focusLockGuard = Any()
    @Volatile private var recentsFocusLock: TempFocusLock? = null

    init {
        // Seed only display mode and touch lock synchronously on the calling (main) thread so
        // ScreenBlankingHost has the right state before ThorPanelService's background writer runs
        // refreshAll(includePrivilegedCast = false). An unset property reads as null here; asking root what that
        // means can take seconds right after a start, so refreshAll does it.
        seedDisplayAndTouch(platform.getSystemPropertyReflection(PROP_TEMP_DISABLED_TOUCH))
    }

    /**
     * Ensures the controller reaches the top screen while recent apps is open. Leaves the setting alone unless it is
     * locked to the bottom screen, and hides the temporary value from the panel's Focus tile and saved dual-screen lock.
     */
    fun acquireRecentsFocusLock(): FocusLockHold = synchronized(focusLockGuard) {
        val liveMode = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, FOCUS_LOCK_AUTO)
        val liveKey = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 0)
        val before = effectiveFocusLock(liveMode, liveKey)
        if (before.mode != FOCUS_LOCK_BOTTOM || _state.value.displayMode != DISPLAY_MODE_DUAL) {
            return FocusLockHold(before = before, during = before, overridden = false)
        }
        val temp = FocusLock(FOCUS_LOCK_TOP, before.keyFlag)
        prefs.saveRecentsFocusLockOverride(before.mode, before.keyFlag)
        recentsFocusLock = TempFocusLock(before, temp)
        backend.setSystemProperty(WatchdogPolicy.RECENTS_FOCUS_LOCK_PROP, "${before.mode},${before.keyFlag}")
        val ok = writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, temp.mode)
        if (!ok) {
            writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, before.mode)
            recentsFocusLock = null
            prefs.clearRecentsFocusLockOverride()
            backend.setSystemProperty(WatchdogPolicy.RECENTS_FOCUS_LOCK_PROP, "0")
            return FocusLockHold(before = before, during = before, overridden = false)
        }
        FocusLockHold(before = before, during = temp, overridden = true)
    }

    /**
     * Ends a recent-apps focus-lock hold, restoring [hold.before].
     * If the player changed the lock meanwhile, their change stays.
     */
    fun releaseRecentsFocusLock(hold: FocusLockHold): FocusLockOutcome = synchronized(focusLockGuard) {
        val liveMode = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, FOCUS_LOCK_AUTO)
        val liveKey = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 0)
        val live = FocusLock(liveMode, liveKey)
        val changedByPlayer = if (hold.overridden) {
            recentsFocusLock == null || live != hold.during
        } else {
            live != hold.before
        }
        recentsFocusLock = null
        prefs.clearRecentsFocusLockOverride()
        if (hold.overridden) backend.setSystemProperty(WatchdogPolicy.RECENTS_FOCUS_LOCK_PROP, "0")
        if (changedByPlayer) {
            return FocusLockOutcome(live, "player changed it")
        }
        val target = hold.before
        if (target == live) {
            return FocusLockOutcome(target, "unchanged")
        }
        val ok = writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, target.mode) &&
            (target.keyFlag == live.keyFlag || writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, target.keyFlag))
        if (ok) {
            _state.update { it.copy(focusLock = target.mode, systemKeyFocusLock = target.keyFlag) }
            FocusLockOutcome(target, "restored")
        } else {
            FocusLockOutcome(live, "couldn't restore")
        }
    }

    /** Restores a focus lock left behind if Voimathor died or the Thor restarted while recent apps was open. */
    fun restorePendingRecentsFocusLock() {
        synchronized(focusLockGuard) {
            if (!prefs.recentsFocusLockOverrideActive || recentsFocusLock != null) return
            val mode = readDisplayMode()
            val liveMode = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, FOCUS_LOCK_AUTO)
            val liveKey = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 0)
            val savedMode = prefs.savedRecentsFocusLock
            val savedKey = prefs.savedRecentsEnableSystemKeyFocusLock
            if (mode == DISPLAY_MODE_DUAL && liveMode == FOCUS_LOCK_TOP && (liveKey == savedKey || liveKey == 1)) {
                val ok = writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, savedMode) &&
                    (liveKey == savedKey || writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, savedKey))
                if (ok) {
                    _state.update { it.copy(focusLock = savedMode, systemKeyFocusLock = savedKey) }
                }
            }
            prefs.clearRecentsFocusLockOverride()
            backend.setSystemProperty(WatchdogPolicy.RECENTS_FOCUS_LOCK_PROP, "0")
        }
    }

    private fun effectiveFocusLock(liveMode: Int, liveKey: Int): FocusLock = synchronized(focusLockGuard) {
        val temp = recentsFocusLock ?: return FocusLock(liveMode, liveKey)
        if (liveMode == temp.temporary.mode && liveKey == temp.temporary.keyFlag) {
            temp.before
        } else {
            // The player or another app changed the lock while recent apps was open: their change wins.
            recentsFocusLock = null
            prefs.clearRecentsFocusLockOverride()
            FocusLock(liveMode, liveKey)
        }
    }

    private fun seedDisplayAndTouch(touchProp: String?) {
        val mode = readDisplayMode()
        val rawFocus = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, FOCUS_LOCK_AUTO)
        val rawKeyFocus = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 0)
        val effective = effectiveFocusLock(rawFocus, rawKeyFocus)
        val touchLock = if (touchLockBypassActive) {
            mode == DISPLAY_MODE_DUAL && _state.value.touchLock
        } else {
            mode == DISPLAY_MODE_DUAL && touchProp == TOUCH_DISABLE_BOTTOM
        }
        val unused = prefs.savedUnusedTouchLock >= 0
        _state.update {
            it.copy(
                displayMode = mode,
                focusLock = effective.mode,
                systemKeyFocusLock = effective.keyFlag,
                touchLock = touchLock,
                bottomUnused = unused && mode == DISPLAY_MODE_TOP_ONLY,
            )
        }
        if (unused && mode != DISPLAY_MODE_TOP_ONLY) prefs.savedUnusedTouchLock = -1
    }

    /** Refreshes only display mode, focus lock, and bottom touch lock after an external display-mode change. */
    fun onExternalDisplayModeChanged(): Int {
        seedDisplayAndTouch(readSystemProperty(PROP_TEMP_DISABLED_TOUCH))
        return _state.value.displayMode
    }

    /** Refreshes only Wi-Fi, Bluetooth, DND, and Airplane mode after a connectivity broadcast. */
    fun onExternalConnectivityChanged() {
        val wifi = platform.isWifiEnabledDirect()
            ?: (platform.getIntSetting(SettingsNamespace.GLOBAL, Settings.Global.WIFI_ON, 0) != 0)
        val bt = platform.isBluetoothEnabledDirect()
            ?: (platform.getIntSetting(SettingsNamespace.GLOBAL, Settings.Global.BLUETOOTH_ON, 0) != 0)
        val dnd = platform.isDndEnabledDirect()
            ?: (platform.getIntSetting(SettingsNamespace.GLOBAL, KEY_ZEN_MODE, 0) != 0)
        val airplane = platform.getIntSetting(SettingsNamespace.GLOBAL, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        _state.update {
            it.copy(
                wifiEnabled = wifi,
                bluetoothEnabled = bt,
                dndEnabled = dnd,
                airplaneModeEnabled = airplane,
            )
        }
    }

    /**
     * Refreshes display mode, dual brightness link, and the brightness of the active display(s)
     * needed to step brightness without reading unrelated controls. [bottomToo]: the bottom one also when it goes its own way.
     */
    fun refreshDisplayAndBrightness(bottomToo: Boolean = false) {
        val before = _state.value
        val mode = readDisplayMode()
        val dualBright = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL, DEFAULT_DUAL_BRIGHTNESS).coerceIn(0, 100)
        val dualPref = prefs.dualBrightnessActive
        val prevTopBright = before.topBrightness
        val prevBottomBright = before.bottomBrightness
        val topWasInit = topBrightnessInitialized
        val bottomWasInit = bottomBrightnessInitialized

        var topBright = prevTopBright
        var bottomBright = prevBottomBright

        if (mode == DISPLAY_MODE_BOTTOM_ONLY) {
            bottomBright = readDisplayBrightnessPercent(Thor.BOTTOM_DISPLAY)
            if (bottomWasInit && bottomBright != prevBottomBright && !isSelfBrightnessWriteRecent(Thor.BOTTOM_DISPLAY)) {
                PanelEvents.record("Bottom brightness", "$bottomBright %, changed outside the panel", merge = true)
            }
        } else {
            topBright = readDisplayBrightnessPercent(Thor.TOP_DISPLAY)
            if (topWasInit && topBright != prevTopBright && !isSelfBrightnessWriteRecent(Thor.TOP_DISPLAY)) {
                PanelEvents.record("Top brightness", "$topBright %, changed outside the panel", merge = true)
            }
            if (bottomToo || dualPref && topBright == dualBright) {
                bottomBright = readDisplayBrightnessPercent(Thor.BOTTOM_DISPLAY)
                if (bottomWasInit && bottomBright != prevBottomBright && !isSelfBrightnessWriteRecent(Thor.BOTTOM_DISPLAY)) {
                    PanelEvents.record("Bottom brightness", "$bottomBright %, changed outside the panel", merge = true)
                }
            }
        }

        val dualBrightActive = dualPref && topBright == bottomBright && topBright == dualBright

        _state.update { now ->
            val brightnessChanged = now.topBrightness != before.topBrightness ||
                now.bottomBrightness != before.bottomBrightness ||
                now.dualBrightness != before.dualBrightness ||
                now.isDualBrightnessActive != before.isDualBrightnessActive
            if (brightnessChanged) {
                now.copy(displayMode = mode)
            } else {
                now.copy(
                    displayMode = mode,
                    topBrightness = topBright,
                    bottomBrightness = bottomBright,
                    dualBrightness = dualBright,
                    isDualBrightnessActive = dualBrightActive,
                ).endingExtraDim()
            }
        }
    }

    /**
     * True while the overlay host temporarily enables bottom touch so the player can interact
     * with the panel while Touch Lock is active. [refreshAll] preserves the logical lock state
     * rather than letting the temporary `"0,0"` property clear it.
     */
    @Volatile var touchLockBypassActive: Boolean = false

    /**
     * Refreshes all control states from the OS/hardware. The reads take a while, so what the player moved
     * meanwhile (sliders, Touch Lock) keeps its new value instead of the one read before it.
     *
     * Only a root process of its own can read the brightness. Without [mayStartHelper] it is read when that is up, and
     * else keeps the last known value: for a page that doesn't show it. Opening the panel reads it in any case.
     */
    fun refreshAll(
        includePrivilegedCast: Boolean = true,
        includePrivilegedMic: Boolean = includePrivilegedCast,
        mayStartHelper: Boolean = true,
    ) {
        restorePendingRecentsFocusLock()
        val before = _state.value
        val mode = readDisplayMode()
        val touchProp = readSystemProperty(PROP_TEMP_DISABLED_TOUCH)
        val touchLock = if (touchLockBypassActive) {
            mode == DISPLAY_MODE_DUAL && _state.value.touchLock
        } else {
            mode == DISPLAY_MODE_DUAL && touchProp == TOUCH_DISABLE_BOTTOM
        }

        val dualBright = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL, DEFAULT_DUAL_BRIGHTNESS).coerceIn(0, 100)
        val prevTopBright = _state.value.topBrightness
        val prevBottomBright = _state.value.bottomBrightness
        val topWasInit = topBrightnessInitialized
        val bottomWasInit = bottomBrightnessInitialized
        val readBrightness = mayStartHelper || backend.brightnessReady
        val topBright = if (readBrightness) readDisplayBrightnessPercent(Thor.TOP_DISPLAY) else prevTopBright
        val bottomBright = if (readBrightness) readDisplayBrightnessPercent(Thor.BOTTOM_DISPLAY) else prevBottomBright
        if (topWasInit && topBright != prevTopBright && !isSelfBrightnessWriteRecent(Thor.TOP_DISPLAY)) {
            PanelEvents.record("Top brightness", "$topBright %, changed outside the panel", merge = true)
        }
        if (bottomWasInit && bottomBright != prevBottomBright && !isSelfBrightnessWriteRecent(Thor.BOTTOM_DISPLAY)) {
            PanelEvents.record("Bottom brightness", "$bottomBright %, changed outside the panel", merge = true)
        }
        val dualBrightActive = prefs.dualBrightnessActive && topBright == bottomBright && topBright == dualBright

        // While a write waits, the old volume is read, and that is no reason to forget a mute.
        val volumeSettled = !isDraggingVolume && volumePending.isEmpty()
        val primaryVol = readPrimaryVolumePercent(_state.value.primaryVolume)
        val secondaryVol = readSecondaryVolumePercent(_state.value.secondaryVolume)
        if (volumeSettled) {
            // Volume changes aren't heard with the panel closed.
            if (primaryVol > 0 && _state.value.primaryVolume == before.primaryVolume) forgetMute(VolumeStep.TOP)
            if (secondaryVol > 0 && _state.value.secondaryVolume == before.secondaryVolume) forgetMute(VolumeStep.BOTTOM)
        }
        val dualVol = prefs.dualVolumePercent.coerceIn(0, 100)
        val dualVolActive = prefs.dualVolumeActive

        val stockLightsOn = readStockLightsEnabled()
        val stockLightsBright = readStockLightsBrightness(_state.value.stockLightsBrightness)

        val wifi = platform.isWifiEnabledDirect()
            ?: (platform.getIntSetting(SettingsNamespace.GLOBAL, Settings.Global.WIFI_ON, 0) != 0)
        val bt = platform.isBluetoothEnabledDirect()
            ?: (platform.getIntSetting(SettingsNamespace.GLOBAL, Settings.Global.BLUETOOTH_ON, 0) != 0)
        val dnd = platform.isDndEnabledDirect()
            ?: (platform.getIntSetting(SettingsNamespace.GLOBAL, KEY_ZEN_MODE, 0) != 0)
        val airplane = platform.getIntSetting(SettingsNamespace.GLOBAL, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val cast = if (includePrivilegedCast) readScreenCastInfo() else _state.value.screenCast

        val micState = if (includePrivilegedMic) {
            readMicrophoneMuteState()
        } else {
            // The cheap read misses Android's own microphone switch, so only "muted" says something new.
            if (platform.isMicrophoneMutedDirect() == true) MicMuteState.MUTED else _state.value.micMuteState
        }
        val micMuted = micState == MicMuteState.MUTED

        val read = ThorControlState(
            displayMode = mode,
            touchLock = touchLock,
            topBrightness = topBright,
            bottomBrightness = bottomBright,
            dualBrightness = dualBright,
            isDualBrightnessActive = dualBrightActive,
            primaryVolume = primaryVol,
            secondaryVolume = secondaryVol,
            dualVolume = dualVol,
            isDualVolumeActive = dualVolActive,
            stockLightsOn = stockLightsOn,
            stockLightsBrightness = stockLightsBright,
            wifiEnabled = wifi,
            bluetoothEnabled = bt,
            dndEnabled = dnd,
            airplaneModeEnabled = airplane,
            screenCast = cast,
            ultraBlack = platform.isUltraBlackDirect() ?: false,
            micMuted = micMuted,
            micMuteState = micState,
        ).withThorSettings()
        _state.update { now -> read.keepingChanges(before, now).endingExtraDim() }
    }

    /** This state with every tile value that lives in a `Settings.System` key ([WATCHED_KEYS]) as it is now. */
    private fun ThorControlState.withThorSettings(): ThorControlState {
        fun int(key: String, default: Int) = platform.getIntSetting(SettingsNamespace.SYSTEM, key, default)
        val effective = effectiveFocusLock(int(KEY_SCREEN_FOCUS_LOCK, FOCUS_LOCK_AUTO), int(KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 0))
        return copy(
            focusLock = effective.mode,
            systemKeyFocusLock = effective.keyFlag,
            controllerStyle = readControllerStyle(),
            chargingSeparation = int(KEY_IS_CHARGING_SEPARATION, 0) == 1 || prefs.chargingSeparationInterrupted,
            vibrationEnabled = int(KEY_VIBRATE_ON, 1) == 1,
            forceLandscape = int(KEY_FORCE_LANDSCAPE, 1) == 1,
            triggerMode = TriggerMode.fromValue(int(KEY_TRIGGER_INPUT_MODE, TriggerMode.BOTH.value)),
            chargeLimit80 = int(KEY_PERCENT_80_CHARGE_LIMIT, 0) == 1,
            gamepadMouseMode = int(KEY_GLOBAL_GAMEPAD_TO_MOUSE_MODE, 0) == 1,
            keyMapperEnabled = int(KEY_KEY_ADAPTER_ENABLE, 1) == 1,
            keepScreenOn = int(KEY_KEEP_SCREEN_ON, 0) == 1,
            preventAccidentalHome = int(KEY_PREVENT_PRESS_HOME_ACCIDENTALLY, 1) == 1,
        )
    }

    /** One of [WATCHED_KEYS] changed, or a write to one failed halfway. */
    fun refreshThorSettings() = _state.update { it.withThorSettings() }

    /** One of [STOCK_LIGHTS_KEYS] changed. */
    fun refreshStockLights() {
        val on = readStockLightsEnabled()
        // While the slider moves, its own value is newer than the setting.
        val brightness = if (stockLightsPending.isEmpty()) readStockLightsBrightness() else null
        _state.update { it.copy(stockLightsOn = on, stockLightsBrightness = brightness ?: it.stockLightsBrightness) }
    }

    /** For a write that failed: the tile shows what the Thor really does. */
    private fun failed(): Boolean {
        refreshThorSettings()
        return false
    }

    /** This reading with what changed from [before] to [now] on the panel or in the charge limiter. */
    private fun ThorControlState.keepingChanges(before: ThorControlState, now: ThorControlState): ThorControlState {
        var next = copy(
            chargeCap = now.chargeCap, extraDim = now.extraDim, dimUpTo = now.dimUpTo,
            bottomUnused = now.bottomUnused && displayMode == ThorSystemControls.DISPLAY_MODE_TOP_ONLY,
        )
        if (now.touchLock != before.touchLock) next = next.copy(touchLock = now.touchLock)
        if (now.topBrightness != before.topBrightness || now.bottomBrightness != before.bottomBrightness ||
            now.dualBrightness != before.dualBrightness || now.isDualBrightnessActive != before.isDualBrightnessActive
        ) {
            next = next.copy(
                topBrightness = now.topBrightness,
                bottomBrightness = now.bottomBrightness,
                dualBrightness = now.dualBrightness,
                isDualBrightnessActive = now.isDualBrightnessActive,
            )
        }
        if (now.primaryVolume != before.primaryVolume || now.secondaryVolume != before.secondaryVolume ||
            now.dualVolume != before.dualVolume || now.isDualVolumeActive != before.isDualVolumeActive
        ) {
            next = next.copy(
                primaryVolume = now.primaryVolume,
                secondaryVolume = now.secondaryVolume,
                dualVolume = now.dualVolume,
                isDualVolumeActive = now.isDualVolumeActive,
            )
        }
        if (now.stockLightsBrightness != before.stockLightsBrightness) {
            next = next.copy(stockLightsBrightness = now.stockLightsBrightness)
        }
        return next
    }

    // -------------------------------------------------------------------------
    // Display Mode, Focus Lock, Touch Lock, IME Pin Mode, Swap Screens
    // -------------------------------------------------------------------------

    private fun readDisplayMode(): Int {
        if (!Thor.isLineageThor) return platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_DISPLAY_MODE, DISPLAY_MODE_DUAL)
        return when (platform.getIntSetting(SettingsNamespace.SECURE, KEY_LINEAGE_SCREEN_MODE, 0)) {
            1 -> DISPLAY_MODE_BOTTOM_ONLY
            2 -> DISPLAY_MODE_TOP_ONLY
            else -> DISPLAY_MODE_DUAL
        }
    }

    /** The player didn't end the touch lock when the bottom screen went off by itself, so it comes back. */
    val touchLockComesBack: Boolean get() = _state.value.bottomUnused && prefs.savedUnusedTouchLock == 1

    /** [unused]: the bottom screen goes off by itself, so it still feels a touch, unless the touch lock is on. */
    fun setDisplayMode(targetMode: Int, unused: Boolean = false): Boolean {
        val clamped = targetMode.coerceIn(DISPLAY_MODE_DUAL, DISPLAY_MODE_BOTTOM_ONLY)
        val prevMode = _state.value.displayMode
        if (prevMode == clamped) return true
        if (Thor.isLineageThor) {
            val romMode = when (clamped) {
                DISPLAY_MODE_TOP_ONLY -> 2
                DISPLAY_MODE_BOTTOM_ONLY -> 1
                else -> 0
            }
            if (!writeIntSetting(SettingsNamespace.SECURE, KEY_LINEAGE_SCREEN_MODE, romMode)) return false
            _state.update { it.copy(displayMode = clamped) }
            return true
        }

        if (prevMode == DISPLAY_MODE_DUAL && clamped != DISPLAY_MODE_DUAL) {
            // Leaving Dual mode -> save focus lock, key-focus flag, and vendor IME pin mode.
            val rawFocus = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, _state.value.focusLock)
            val rawKeyFocus = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, _state.value.systemKeyFocusLock)
            val effective = effectiveFocusLock(rawFocus, rawKeyFocus)
            val curFocus = effective.mode
            val curKeyFocus = effective.keyFlag
            synchronized(focusLockGuard) {
                recentsFocusLock = null
                prefs.clearRecentsFocusLockOverride()
            }
            prefs.savedDualScreenFocusLock = curFocus
            prefs.savedEnableSystemKeyFocusLock = curKeyFocus
            prefs.singleScreenFocusOverrideActive = true

            val curImePin = backend.getImePinMode()
            if (curImePin >= 0) {
                prefs.savedDualScreenImePinMode = curImePin
                if (curImePin > 0) {
                    backend.setImePinMode(0)
                }
            }

            val touchLockStays = unused && _state.value.touchLock
            prefs.savedUnusedTouchLock = if (!unused) -1 else if (touchLockStays) 1 else 0
            // Lock focus to active screen, clear touch lock, disable touch on blanked screen.
            val focusOk = writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, clamped) &&
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 1)
            val touchProp = when {
                clamped == DISPLAY_MODE_BOTTOM_ONLY -> TOUCH_DISABLE_TOP
                unused && !touchLockStays -> TOUCH_ENABLE_BOTH
                else -> TOUCH_DISABLE_BOTTOM
            }
            val touchOk = backend.setSystemProperty(PROP_TEMP_DISABLED_TOUCH, touchProp)
            val modeOk = writeIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_DISPLAY_MODE, clamped)

            if (!focusOk || !touchOk || !modeOk) {
                // Roll back partial single-screen transition so neither screen is left unusable.
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, curFocus)
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, curKeyFocus)
                prefs.singleScreenFocusOverrideActive = false
                prefs.savedUnusedTouchLock = -1
                if (curImePin > 0) {
                    if (backend.setImePinMode(curImePin)) {
                        prefs.savedDualScreenImePinMode = -1
                    }
                } else if (curImePin == 0) {
                    prefs.savedDualScreenImePinMode = -1
                }
                backend.setSystemProperty(
                    PROP_TEMP_DISABLED_TOUCH,
                    if (_state.value.touchLock) TOUCH_DISABLE_BOTTOM else TOUCH_ENABLE_BOTH,
                )
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_DISPLAY_MODE, DISPLAY_MODE_DUAL)
                return false
            }

            _state.update {
                it.copy(
                    displayMode = clamped,
                    focusLock = clamped,
                    systemKeyFocusLock = 1,
                    touchLock = false,
                    bottomUnused = unused,
                )
            }
            return true
        } else if (prevMode != DISPLAY_MODE_DUAL && clamped == DISPLAY_MODE_DUAL) {
            // Returning to Dual mode -> restore saved focus lock, key-focus flag, and IME pin mode.
            val restoredFocus = prefs.savedDualScreenFocusLock
            val restoredKeyFocus = prefs.savedEnableSystemKeyFocusLock

            val focusOk = writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, restoredFocus) &&
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, restoredKeyFocus)

            val touchLockActive = _state.value.touchLock || touchLockComesBack
            val touchOk = backend.setSystemProperty(
                PROP_TEMP_DISABLED_TOUCH,
                if (touchLockActive && !touchLockBypassActive) TOUCH_DISABLE_BOTTOM else TOUCH_ENABLE_BOTH,
            )
            val modeOk = writeIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_DISPLAY_MODE, DISPLAY_MODE_DUAL)

            // After the display mode: with one screen on, firmware 492 keeps the choice but doesn't pin the keyboard.
            val savedImePin = prefs.savedDualScreenImePinMode
            if (modeOk && savedImePin >= 0 && !platform.isKeyguardLocked()) {
                if (backend.setImePinMode(savedImePin)) {
                    prefs.savedDualScreenImePinMode = -1
                }
            }

            if (!focusOk || !touchOk || !modeOk) {
                // Keep saved override active so a retry can complete restoration.
                return false
            }

            prefs.singleScreenFocusOverrideActive = false
            _state.update {
                it.copy(
                    displayMode = DISPLAY_MODE_DUAL,
                    focusLock = restoredFocus,
                    systemKeyFocusLock = restoredKeyFocus,
                    touchLock = touchLockActive,
                    bottomUnused = false,
                )
            }
            // After the state: the panel can ask for the lock in between.
            prefs.savedUnusedTouchLock = -1
            return true
        } else {
            // Switching between Top Only (1) and Bottom Only (2).
            val focusOk = writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, clamped) &&
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 1)
            val touchProp = if (clamped == DISPLAY_MODE_TOP_ONLY) TOUCH_DISABLE_BOTTOM else TOUCH_DISABLE_TOP
            val touchOk = backend.setSystemProperty(PROP_TEMP_DISABLED_TOUCH, touchProp)
            val modeOk = writeIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_DISPLAY_MODE, clamped)

            if (!focusOk || !touchOk || !modeOk) {
                val prevTouchProp = if (prevMode == DISPLAY_MODE_TOP_ONLY) TOUCH_DISABLE_BOTTOM else TOUCH_DISABLE_TOP
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, prevMode)
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 1)
                backend.setSystemProperty(PROP_TEMP_DISABLED_TOUCH, prevTouchProp)
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_DISPLAY_MODE, prevMode)
                return false
            }

            _state.update {
                it.copy(
                    displayMode = clamped,
                    focusLock = clamped,
                    systemKeyFocusLock = 1,
                    touchLock = false,
                    bottomUnused = false,
                )
            }
            prefs.savedUnusedTouchLock = -1
            return true
        }
    }

    fun setFocusLock(lockMode: Int, systemKeyFocusLock: Int? = null): Boolean {
        if (_state.value.displayMode != DISPLAY_MODE_DUAL) return false
        synchronized(focusLockGuard) {
            recentsFocusLock = null
            prefs.clearRecentsFocusLockOverride()
        }
        val clamped = lockMode.coerceIn(FOCUS_LOCK_AUTO, FOCUS_LOCK_BOTTOM)
        val prevFocus = _state.value.focusLock
        val prevKeyFlag = _state.value.systemKeyFocusLock
        val focusOk = writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, clamped)
        if (systemKeyFocusLock != null) {
            val keyFlag = if (systemKeyFocusLock != 0) 1 else 0
            val keyOk = if (focusOk) writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, keyFlag) else false
            if (!focusOk || !keyOk) {
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, prevFocus)
                writeIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, prevKeyFlag)
                return false
            }
            prefs.savedDualScreenFocusLock = clamped
            prefs.savedEnableSystemKeyFocusLock = keyFlag
            _state.update { it.copy(focusLock = clamped, systemKeyFocusLock = keyFlag) }
            return true
        }
        if (!focusOk) return false
        // Leave the player's Home/Back focus lock setting untouched; only refresh our cached copy.
        val liveKey = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, prevKeyFlag)
        prefs.savedDualScreenFocusLock = clamped
        _state.update { it.copy(focusLock = clamped, systemKeyFocusLock = liveKey) }
        return true
    }

    /**
     * The buttons and sticks go to the other screen. On Auto that is the one that isn't [inUse]. The new lock, or null when it
     * couldn't be written.
     */
    fun switchFocus(inUse: () -> Int): Int? {
        // Read, because AYN's own panel or another app can have changed it with ours closed.
        val rawMode = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_SCREEN_FOCUS_LOCK, FOCUS_LOCK_AUTO)
        val rawKey = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 0)
        val before = effectiveFocusLock(rawMode, rawKey).mode
        val onBottom = if (before == FOCUS_LOCK_AUTO) inUse() == Thor.BOTTOM_DISPLAY else before == FOCUS_LOCK_BOTTOM
        val next = if (onBottom) FOCUS_LOCK_TOP else FOCUS_LOCK_BOTTOM
        return next.takeIf { setFocusLock(it) }
    }

    fun setTouchLock(locked: Boolean): Boolean {
        if (_state.value.displayMode != DISPLAY_MODE_DUAL) {
            _state.update { it.copy(touchLock = false) }
            return !locked
        }
        val value = if (locked) TOUCH_DISABLE_BOTTOM else TOUCH_ENABLE_BOTH
        val ok = backend.setSystemProperty(PROP_TEMP_DISABLED_TOUCH, value)
        if (ok) {
            _state.update { it.copy(touchLock = locked) }
        }
        return ok
    }

    /**
     * Whether the lock screen is on, with or without a PIN. Android says so until its unlock animation has ended, about
     * 0.3 s after the player unlocks, and tells only its own apps when it changes.
     */
    fun isLockScreenOn(): Boolean = platform.isKeyguardLocked()

    /**
     * Called on `ACTION_SCREEN_OFF`. Without a screen lock nobody types on the lock screen, so the pin mode stays. It is
     * still remembered for after a restart, but only when a helper is up anyway: reading it takes a root process of its
     * own, and that would start at every screen off.
     */
    fun saveImePinForSleep(bootCount: Int = readBootCount()) {
        if (platform.isDeviceSecure()) return saveAndClearImePinForLockOrShutdown(bootCount)
        val live = backend.getImePinModeIfReady()
        if (live < 0) return
        prefs.lastUnlockedImePinMode = live
        prefs.lastImePinBootCount = bootCount
    }

    /**
     * Called on `ACTION_SCREEN_OFF` with a screen lock, `ACTION_SHUTDOWN` and `REBOOT`.
     * Saves the live unlocked vendor IME pin mode and temporarily sets it to `0` so lockscreen
     * PIN entry works on the top screen.
     */
    fun saveAndClearImePinForLockOrShutdown(bootCount: Int = readBootCount()) {
        val live = backend.getImePinMode()
        if (live > 0) {
            prefs.lastUnlockedImePinMode = live
            prefs.lastImePinBootCount = bootCount
            prefs.keyguardSavedImePinMode = live
            backend.setImePinMode(0)
        } else if (live == 0 && !platform.isKeyguardLocked()) {
            prefs.lastUnlockedImePinMode = 0
            prefs.lastImePinBootCount = bootCount
        }
    }

    /**
     * Called on `ACTION_USER_PRESENT`, non-Keyguard `ACTION_SCREEN_ON`, or fresh boot.
     * Restores any deferred Dual-screen, Keyguard, or reboot-saved IME pin mode.
     */
    fun restoreImePinOnUnlock(bootCount: Int = readBootCount()) {
        if (platform.isKeyguardLocked()) return

        // 1. Deferred Dual-mode restore takes precedence if returning to Dual mode while locked.
        val deferredDual = prefs.savedDualScreenImePinMode
        if (_state.value.displayMode == DISPLAY_MODE_DUAL && deferredDual >= 0) {
            if (backend.setImePinMode(deferredDual)) {
                prefs.savedDualScreenImePinMode = -1
                prefs.keyguardSavedImePinMode = -1
                prefs.lastUnlockedImePinMode = deferredDual
                prefs.lastImePinBootCount = bootCount
            }
            return
        }

        // 2. Keyguard lock restore.
        val keyguardSaved = prefs.keyguardSavedImePinMode
        if (keyguardSaved > 0) {
            if (backend.setImePinMode(keyguardSaved)) {
                prefs.keyguardSavedImePinMode = -1
                prefs.lastImePinBootCount = bootCount
            }
            return
        }

        // 3. Fresh boot restore (`BOOT_COUNT` changed since last unlocked save).
        val lastBoot = prefs.lastImePinBootCount
        val lastUnlocked = prefs.lastUnlockedImePinMode
        if (lastBoot >= 0 && bootCount != lastBoot && lastUnlocked > 0) {
            if (backend.setImePinMode(lastUnlocked)) {
                prefs.lastImePinBootCount = bootCount
            }
        }
    }

    /** Swaps the apps on both screens; apps in [stay] don't move. */
    fun swapScreens(stay: Set<String> = emptySet()): Int = backend.swapDisplayTasks(stay)

    // -------------------------------------------------------------------------
    // Brightness (Top, Bottom, Dual)
    // -------------------------------------------------------------------------

    fun setTopBrightness(percent: Int, temporary: Boolean = false) {
        val clamped = percent.coerceIn(0, 100)
        isDraggingBrightness = temporary
        markSelfBrightnessWrite()
        topBrightnessInitialized = true

        _state.update { prev ->
            val diverged = clamped != prev.bottomBrightness || clamped != prev.dualBrightness
            val dualActive = if (diverged) false else prev.isDualBrightnessActive
            if (dualActive != prev.isDualBrightnessActive) {
                prefs.dualBrightnessActive = dualActive
            }
            prev.copy(topBrightness = clamped, isDualBrightnessActive = dualActive).endingExtraDim(top = percent)
        }

        brightnessWriter.submit(Thor.TOP_DISPLAY, BrightnessWrite(clamped, temporary))
    }

    fun setBottomBrightness(percent: Int, temporary: Boolean = false) {
        val clamped = percent.coerceIn(0, 100)
        isDraggingBrightness = temporary
        markSelfBrightnessWrite()
        bottomBrightnessInitialized = true

        _state.update { prev ->
            val diverged = clamped != prev.topBrightness || clamped != prev.dualBrightness
            val dualActive = if (diverged) false else prev.isDualBrightnessActive
            if (dualActive != prev.isDualBrightnessActive) {
                prefs.dualBrightnessActive = dualActive
            }
            prev.copy(bottomBrightness = clamped, isDualBrightnessActive = dualActive).endingExtraDim(bottom = percent)
        }

        brightnessWriter.submit(Thor.BOTTOM_DISPLAY, BrightnessWrite(clamped, temporary))
    }

    fun setDualBrightness(percent: Int, temporary: Boolean = false) {
        val clamped = percent.coerceIn(0, 100)
        isDraggingBrightness = temporary
        markSelfBrightnessWrite()
        topBrightnessInitialized = true
        bottomBrightnessInitialized = true

        _state.update {
            it.copy(
                topBrightness = clamped,
                bottomBrightness = clamped,
                dualBrightness = clamped,
                isDualBrightnessActive = true,
            ).endingExtraDim(top = percent, bottom = percent)
        }

        val request = BrightnessWrite(clamped, temporary)
        if (!temporary) {
            // Submit both displays and persist dual link only if both final writes succeed.
            brightnessWriter.submit(Thor.TOP_DISPLAY, request)
            brightnessWriter.submit(Thor.BOTTOM_DISPLAY, request)
            brightnessExecutor.execute {
                if (_state.value.isDualBrightnessActive &&
                    !brightnessWriter.hasPending(Thor.TOP_DISPLAY) &&
                    !brightnessWriter.hasPending(Thor.BOTTOM_DISPLAY)
                ) {
                    writeIntSetting(SettingsNamespace.SYSTEM, KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL, clamped)
                    prefs.dualBrightnessActive = true
                }
            }
        } else {
            brightnessWriter.submit(Thor.TOP_DISPLAY, request)
            brightnessWriter.submit(Thor.BOTTOM_DISPLAY, request)
        }
    }

    /** The brightness known here can be from before the panel opened, so the caller lets the reads under way finish and then calls [limitExtraDim]. */
    fun setExtraDim(on: Boolean) = _state.update { it.copy(extraDim = on, dimUpTo = null) }

    /** From now on a screen that gets brighter than it is ends Extra Dim. Android may still be bringing a dimmed top screen back, so it is read again. */
    fun limitExtraDim() {
        refreshDisplayAndBrightness()
        _state.update { if (it.extraDim) it.copy(dimUpTo = it.topBrightness to it.bottomBrightness) else it }
    }

    /**
     * A screen that got brighter ends Extra Dim: the way back for a player who can't read the tile. [top] and [bottom] are what was
     * asked for, so Brighter ends it at 100 % too. After a darker one it counts from there, but not while the finger is still on the slider.
     */
    private fun ThorControlState.endingExtraDim(top: Int = topBrightness, bottom: Int = bottomBrightness): ThorControlState {
        val (topLimit, bottomLimit) = dimUpTo ?: return this
        return when {
            top > topLimit || bottom > bottomLimit -> copy(extraDim = false, dimUpTo = null)
            isDraggingBrightness -> this
            else -> copy(dimUpTo = topBrightness to bottomBrightness)
        }
    }

    /** The layer couldn't be shown on one of the screens. */
    fun extraDimFailed() {
        if (!_state.value.extraDim) return
        setExtraDim(false)
        onNotice?.invoke(str(R.string.couldnt_change_extra_dim))
    }

    /**
     * Handles a brightness change on [displayId] reported by the panel worker's display listener.
     * Suppresses self-echoes during dragging and within [SELF_ECHO_GRACE_MS] (250 ms) of the last
     * self write (requested or applied), and tracks Android Quick Settings' live `adjustedBrightness`
     * on Display 0. With Extra Dim on only a higher one counts: Android dims the top screen for a while before the timeout
     * or for an app, and coming back from that isn't turning it up.
     */
    fun onExternalDisplayBrightnessChanged(displayId: Int) {
        if (isSelfBrightnessWriteRecent(displayId)) return
        if (!platform.isInteractive()) return

        val info = queryBrightnessInfo(displayId)
        val adjustment = info.adjustedBrightness - info.brightness
        val counts = if (_state.value.extraDim) adjustment > ADJUSTED_BRIGHTNESS_DELTA else abs(adjustment) > ADJUSTED_BRIGHTNESS_DELTA
        val useValue = if (displayId == Thor.TOP_DISPLAY && counts) {
            info.adjustedBrightness
        } else {
            info.brightness
        }
        val pct = linearToPercent(useValue, info.min, info.max)
        val before = if (displayId == Thor.TOP_DISPLAY) _state.value.topBrightness else _state.value.bottomBrightness
        if (pct != before && (displayId == Thor.TOP_DISPLAY || displayId == Thor.BOTTOM_DISPLAY)) {
            val screen = if (displayId == Thor.TOP_DISPLAY) "Top" else "Bottom"
            PanelEvents.record("$screen brightness", "$pct %, changed outside the panel", merge = true)
        }

        _state.update { prev ->
            when (displayId) {
                Thor.TOP_DISPLAY -> {
                    topBrightnessInitialized = true
                    val diverged = pct != prev.bottomBrightness || pct != prev.dualBrightness
                    val dualActive = if (diverged) false else prev.isDualBrightnessActive
                    if (dualActive != prev.isDualBrightnessActive) prefs.dualBrightnessActive = dualActive
                    prev.copy(topBrightness = pct, isDualBrightnessActive = dualActive).endingExtraDim()
                }
                Thor.BOTTOM_DISPLAY -> {
                    bottomBrightnessInitialized = true
                    val diverged = pct != prev.topBrightness || pct != prev.dualBrightness
                    val dualActive = if (diverged) false else prev.isDualBrightnessActive
                    if (dualActive != prev.isDualBrightnessActive) prefs.dualBrightnessActive = dualActive
                    prev.copy(bottomBrightness = pct, isDualBrightnessActive = dualActive).endingExtraDim()
                }
                else -> prev
            }
        }
    }

    private fun markSelfBrightnessWrite() {
        lastSelfBrightnessWriteMs.accumulateAndGet(clockMs(), ::maxOf)
    }

    /** True while our own write for [displayId] is queued, a drag is on, or a write landed within the echo grace. */
    private fun isSelfBrightnessWriteRecent(displayId: Int): Boolean =
        isDraggingBrightness ||
            brightnessWriter.hasPending(displayId) ||
            clockMs() - lastSelfBrightnessWriteMs.get() < SELF_ECHO_GRACE_MS

    private fun applyDisplayBrightness(displayId: Int, percent: Int, temporary: Boolean): Boolean {
        val range = brightnessRange(displayId)
        val linear = percentToLinear(percent, range.start, range.endInclusive)

        // Android animates a committed brightness change (about 1.2 s from bottom to top on the Thor) but applies a
        // temporary one at once. So a commit goes out as a temporary value first: the screen jumps there, and the
        // commit that follows, at the same value, has nothing left to animate. A tap or D-pad step is then as
        // instant as a drag.
        val helperOk = if (temporary) {
            backend.setTemporaryDisplayBrightness(displayId, linear)
        } else {
            backend.setTemporaryDisplayBrightness(displayId, linear)
            backend.setDisplayBrightness(displayId, linear)
        }
        if (helperOk) return true

        if (!temporary) platform.setDisplayBrightnessReflection(displayId, linear, true)
        val reflectionOk = platform.setDisplayBrightnessReflection(displayId, linear, temporary)
        if (reflectionOk) return true

        if (!temporary && displayId == Thor.TOP_DISPLAY) {
            val formatted = String.format(Locale.US, "%.6f", linear)
            return backend.runShellCommand("cmd display set-brightness $formatted").isSuccess
        }
        return false
    }

    private fun readDisplayBrightnessPercentForce(displayId: Int): Int {
        val info = queryBrightnessInfo(displayId)
        return linearToPercent(info.brightness, info.min, info.max)
    }

    /** The display's brightness range, read once and cached; `0..1` until a read succeeds. */
    private fun brightnessRange(displayId: Int): ClosedFloatingPointRange<Float> {
        brightnessRanges[displayId]?.let { return it }
        readLiveBrightnessInfo(displayId)
        return brightnessRanges[displayId] ?: 0f..1f
    }

    private fun readDisplayBrightnessPercent(displayId: Int): Int {
        val cached = if (displayId == Thor.TOP_DISPLAY) _state.value.topBrightness else _state.value.bottomBrightness
        val initialized = if (displayId == Thor.TOP_DISPLAY) topBrightnessInitialized else bottomBrightnessInitialized

        if (!platform.isInteractive()) {
            return if (initialized) cached else 50
        }
        // The slider leads while our own write is in flight; Android would report the older level.
        if (initialized && isSelfBrightnessWriteRecent(displayId)) return cached

        val info = queryBrightnessInfo(displayId)
        val pct = linearToPercent(info.brightness, info.min, info.max)
        if (displayId == Thor.TOP_DISPLAY) topBrightnessInitialized = true
        if (displayId == Thor.BOTTOM_DISPLAY) bottomBrightnessInitialized = true
        return pct
    }

    private fun readLiveBrightnessInfo(displayId: Int): DisplayBrightnessInfo? {
        val info = backend.getDisplayBrightnessInfo(displayId)?.takeIf { it.known }
            ?: platform.getDisplayBrightnessInfoReflection(displayId)?.takeIf { it.known }
            ?: return null
        if (info.max > info.min) brightnessRanges[displayId] = info.min..info.max
        return info
    }

    private fun queryBrightnessInfo(displayId: Int): DisplayBrightnessInfo {
        readLiveBrightnessInfo(displayId)?.let { return it }
        if (displayId == Thor.TOP_DISPLAY) {
            val raw = platform.getIntSetting(SettingsNamespace.SYSTEM, Settings.System.SCREEN_BRIGHTNESS, 128)
            val linear = (raw / 255f).coerceIn(0f, 1f)
            return DisplayBrightnessInfo(brightness = linear, min = 0f, max = 1f, adjustedBrightness = linear)
        }
        return DisplayBrightnessInfo(brightness = 0.5f, min = 0f, max = 1f, adjustedBrightness = 0.5f)
    }

    // -------------------------------------------------------------------------
    // Volume (Primary, Secondary, Dual) — conflated latest-value-wins writer
    // -------------------------------------------------------------------------

    /** Compared by identity: an equal but newer write has to run too. */
    private class VolumeWrite(
        val percent: Int,
        val temporary: Boolean,
        val fromDual: Boolean,
    )

    private fun submitVolumeWrite(output: Int, write: VolumeWrite) {
        if (volumePending.put(output, write) == null) runVolumeWrite(output)
    }

    /**
     * A write stays pending until it is done. A volume read before that is the old one, and [onExternalVolumeChanged] would
     * take it for a change from outside.
     */
    private fun runVolumeWrite(output: Int): Unit = brightnessExecutor.execute {
        val req = volumePending[output] ?: return@execute
        try {
            applyVolumeWrite(output, req)
        } finally {
            if (!volumePending.remove(output, req)) runVolumeWrite(output)
            else if (volumePending.isEmpty() && heardWhileWriting) onExternalVolumeChanged()
        }
    }

    private fun applyVolumeWrite(output: Int, req: VolumeWrite) {
        if (output == VOLUME_OUTPUT_PRIMARY) {
            val (min, max) = platform.getMusicVolumeRange()
            val step = percentToStep(req.percent, min, max)
            if (!req.temporary || step != lastPrimaryVolumeStep) {
                platform.setMusicVolume(step)
                lastPrimaryVolumeStep = step
            }
            if (!req.temporary && !req.fromDual) {
                prefs.dualVolumeActive = false
            }
        } else {
            val step = percentToStep(req.percent, 0, SECONDARY_VOLUME_MAX)
            if (!req.temporary || step != lastSecondaryVolumeStep) {
                val ok = writeIntSetting(SettingsNamespace.SYSTEM, KEY_SECONDARY_SCREEN_VOLUME_LEVEL, step)
                if (ok) {
                    lastSecondaryVolumeStep = step
                    if (!req.temporary) {
                        if (req.fromDual) {
                            if (_state.value.isDualVolumeActive) {
                                prefs.dualVolumePercent = req.percent
                                prefs.dualVolumeActive = true
                            }
                        } else {
                            prefs.dualVolumeActive = false
                        }
                    }
                } else if (!req.temporary && volumePending[VOLUME_OUTPUT_SECONDARY] === req) {
                    val actual = readSecondaryVolumePercent(_state.value.secondaryVolume)
                    prefs.dualVolumeActive = false
                    _state.update { it.copy(secondaryVolume = actual, isDualVolumeActive = false) }
                    onNotice?.invoke(str(R.string.couldnt_set_bottom_volume))
                }
            } else if (!req.temporary) {
                if (req.fromDual) {
                    if (_state.value.isDualVolumeActive) {
                        prefs.dualVolumePercent = req.percent
                        prefs.dualVolumeActive = true
                    }
                } else {
                    prefs.dualVolumeActive = false
                }
            }
        }
    }

    /** Whether the volume buttons, shortcuts and Android's own slider change both screens. Each slider here still has its own screen. */
    val volumesLinked: Boolean get() = prefs.volumesLinked

    /** Linking gives both screens the volume of the one in use. */
    fun linkVolumes(link: Boolean) {
        prefs.volumesLinked = link
        if (link) matchVolumes()
    }

    private fun matchVolumes() = brightnessExecutor.execute {
        val bottom = readSecondaryVolumePercent(_state.value.secondaryVolume)
        if (_state.value.displayMode == DISPLAY_MODE_BOTTOM_ONLY) setDualVolume(bottom)
        else bottomFollows(readPrimaryVolumePercent(_state.value.primaryVolume), bottom)
    }

    /** For a new process: what the screens have now is no change, so two sliders the player set apart stay apart. */
    fun learnVolumes() = brightnessExecutor.execute {
        if (volumePending.isEmpty()) _state.update {
            it.copy(primaryVolume = readPrimaryVolumePercent(it.primaryVolume), secondaryVolume = readSecondaryVolumePercent(it.secondaryVolume))
        }
    }

    /** The top screen's slider. */
    fun setPrimaryVolume(percent: Int, temporary: Boolean = false) = setTopVolume(percent, temporary)

    /** The bottom screen's slider. */
    fun setSecondaryVolume(percent: Int, temporary: Boolean = false) = setBottomVolume(percent, temporary)

    /** When the top screen last got a volume of its own. AYN's settings app sets a volume it heard again shortly after. */
    @Volatile private var topAloneAt = Long.MIN_VALUE / 2

    private fun setTopVolume(percent: Int, temporary: Boolean = false) {
        topAloneAt = clockMs()
        val clamped = percent.coerceIn(0, 100)
        held = null
        isDraggingVolume = temporary
        if (clamped > 0) forgetMute(VolumeStep.TOP)
        _state.update { it.copy(primaryVolume = clamped, isDualVolumeActive = false) }
        submitVolumeWrite(VOLUME_OUTPUT_PRIMARY, VolumeWrite(clamped, temporary, fromDual = false))
    }

    private fun setBottomVolume(percent: Int, temporary: Boolean = false) {
        val clamped = percent.coerceIn(0, 100)
        isDraggingVolume = temporary
        if (clamped > 0) forgetMute(VolumeStep.BOTTOM)
        _state.update { it.copy(secondaryVolume = clamped, isDualVolumeActive = false) }
        submitVolumeWrite(VOLUME_OUTPUT_SECONDARY, VolumeWrite(clamped, temporary, fromDual = false))
    }

    fun setDualVolume(percent: Int, temporary: Boolean = false) {
        val clamped = percent.coerceIn(0, 100)
        held = null
        isDraggingVolume = temporary
        if (clamped > 0) {
            forgetMute(VolumeStep.TOP)
            forgetMute(VolumeStep.BOTTOM)
        }
        _state.update {
            it.copy(
                primaryVolume = clamped,
                secondaryVolume = clamped,
                dualVolume = clamped,
                isDualVolumeActive = true,
            )
        }
        val req = VolumeWrite(clamped, temporary, fromDual = true)
        submitVolumeWrite(VOLUME_OUTPUT_PRIMARY, req)
        submitVolumeWrite(VOLUME_OUTPUT_SECONDARY, req)
    }

    /** [top] is the volume of [outputs], and could be far too loud on another one. */
    private class Volumes(val top: Int, val bottom: Int, val both: Int, val together: Boolean, val outputs: Set<Int>)

    /** What a tap on a muted slider's speaker brings back. Only for as long as the app runs. */
    private val beforeMute = ConcurrentHashMap<VolumeStep, Volumes>()

    /** This screen makes sound again, so the next mute remembers anew. */
    private fun forgetMute(screen: VolumeStep) {
        beforeMute.remove(screen)
        beforeMute.remove(VolumeStep.BOTH)
        if (screen == VolumeStep.TOP) topSounds()
        if (screen == VolumeStep.BOTTOM && prefs.mutedBottomVolume >= 0) prefs.mutedBottomVolume = -1
    }

    /** The top screen makes sound, so a mute of it is over. */
    fun topSounds() {
        if (prefs.mutedTopStep >= 0) prefs.mutedTopStep = -1
    }

    /**
     * Android's own mute, for the top screen. AYN's settings app answers it by setting the volume to 0, and then Android has
     * nothing left to give back. So [PanelPrefs.mutedTopStep] keeps it.
     */
    fun muteTop() {
        held = null
        // 0 when it is muted already, and then the volume kept is still the right one.
        val step = platform.getMusicVolume()
        platform.muteMusic()
        if (step > 0) prefs.mutedTopStep = step
    }

    /** Ends a mute of the top screen, also one from elsewhere. False when that leaves it silent. */
    fun unmuteTop(): Boolean {
        val step = prefs.mutedTopStep
        // Setting a volume ends Android's mute too, without a moment at 0 for AYN's app to answer.
        if (step > 0) platform.setMusicVolume(step) else platform.unmuteMusic()
        val top = readPrimaryVolumePercent(0)
        if (top == 0) return false
        topSounds()
        _state.update { it.copy(primaryVolume = top) }
        holdTop()
        return true
    }

    /** What the top screen was given back a moment ago. */
    private class Held(val percent: Int, val together: Boolean)

    @Volatile private var held: Held? = null
    private val main = Handler(Looper.getMainLooper())
    private val checkHeld = Runnable {
        brightnessExecutor.execute {
            val given = held ?: return@execute
            held = null
            if (platform.getMusicVolume() > 0) return@execute
            if (given.together) setDualVolume(given.percent) else setTopVolume(given.percent)
        }
    }

    /** AYN's answer to a mute can come after the mute has ended. It would win, so this looks once more. */
    private fun holdTop() {
        val now = _state.value
        if (now.primaryVolume == 0) return
        held = Held(now.primaryVolume, now.isDualVolumeActive)
        main.removeCallbacks(checkHeld)
        main.postDelayed(checkHeld, HOLD_MS)
    }

    /**
     * For a shortcut, with the panel closed: silences both screens, or gives both their own volume back when neither makes
     * sound. [PanelPrefs.mutedTopStep] and [PanelPrefs.mutedBottomVolume] keep them. A screen that was at 0 stays there. True
     * when it muted. Not on the main thread.
     */
    @Synchronized fun toggleMuteAll(): Boolean {
        readVolumes()
        if (isSilent()) {
            changeBoth(::unmuteAll)
            return false
        }
        changeBoth(::muteAll)
        return true
    }

    private fun muteAll() {
        val now = _state.value
        if (percentToStep(now.secondaryVolume, 0, SECONDARY_VOLUME_MAX) > 0) {
            // First, because a volume that is heard while this write waits is no change from outside.
            setBottomVolume(0)
            beforeMute[VolumeStep.BOTTOM] = Volumes(now.primaryVolume, now.secondaryVolume, now.dualVolume, now.isDualVolumeActive, platform.getMusicOutputs())
            prefs.mutedBottomVolume = now.secondaryVolume
            prefs.mutedTogether = now.isDualVolumeActive
        } else if (prefs.mutedBottomVolume < 0) {
            prefs.mutedBottomVolume = 0
            prefs.mutedTogether = false
        }
        muteTop()
        _state.update { it.copy(primaryVolume = 0, isDualVolumeActive = false) }
    }

    /** Gives both screens their volume back when [toggleMuteAll] silenced them, else does nothing and is false. */
    @Synchronized fun endMuteAll(): Boolean {
        readVolumes()
        if (prefs.mutedBottomVolume < 0 || !isSilent()) return false
        changeBoth(::unmuteAll)
        return true
    }

    /** One screen is done and the other isn't yet, which linked volumes would take for a change of one of them. */
    @Volatile private var changingBoth = false

    private fun changeBoth(change: () -> Unit) {
        changingBoth = true
        try {
            change()
        } finally {
            changingBoth = false
        }
        if (volumesLinked) onExternalVolumeChanged()
    }

    private fun isSilent(): Boolean {
        val (min, max) = platform.getMusicVolumeRange()
        val now = _state.value
        return percentToStep(now.primaryVolume, min, max) == 0 && percentToStep(now.secondaryVolume, 0, SECONDARY_VOLUME_MAX) == 0
    }

    private fun unmuteAll() {
        val bottom = prefs.mutedBottomVolume.takeIf { it >= 0 } ?: beforeMute[VolumeStep.BOTTOM]?.bottom
        val together = prefs.mutedBottomVolume > 0 && prefs.mutedTogether
        // A slider's own mute left the top one at 0, and only the sliders know what it was.
        val topBySlider = beforeMute[VolumeStep.TOP]?.top
        val top = topBySlider ?: if (unmuteTop()) _state.value.primaryVolume else 0
        if (top == 0 && (bottom ?: 0) == 0) return toggleMute(VolumeStep.BOTH)
        val both = prefs.dualVolumePercent.coerceIn(0, 100)
        val (min, max) = platform.getMusicVolumeRange()
        if (together && percentToStep(both, min, max) == percentToStep(top, min, max)) {
            setDualVolume(both)
            return holdTop()
        }
        if (topBySlider != null) setTopVolume(top) else _state.update { it.copy(primaryVolume = top) }
        setBottomVolume(bottom ?: 0)
        forgetMute(VolumeStep.TOP)
        forgetMute(VolumeStep.BOTTOM)
        holdTop()
    }

    /**
     * A tap on a volume slider's speaker: silent, and with the next tap as loud as before. A slider that was pulled down
     * to 0 has nothing to go back to and gets the quietest step.
     */
    fun toggleMute(slider: VolumeStep) {
        // What the slider shows can be the volume of the output before.
        onExternalVolumeChanged()
        val now = _state.value
        val silent = when (slider) {
            VolumeStep.TOP -> now.primaryVolume == 0
            VolumeStep.BOTTOM -> now.secondaryVolume == 0
            VolumeStep.BOTH -> now.primaryVolume == 0 && now.secondaryVolume == 0
        }
        if (silent && slider == VolumeStep.BOTH && prefs.mutedBottomVolume > 0) brightnessExecutor.execute { endMuteAll() }
        else if (silent) unmute(slider, now) else mute(slider, Volumes(now.primaryVolume, now.secondaryVolume, now.dualVolume, now.isDualVolumeActive, platform.getMusicOutputs()))
    }

    private fun mute(slider: VolumeStep, before: Volumes) {
        beforeMute[slider] = before
        when (slider) {
            VolumeStep.TOP -> setTopVolume(0)
            VolumeStep.BOTTOM -> setBottomVolume(0)
            VolumeStep.BOTH -> {
                // Each screen's own speaker can bring its half back.
                if (before.top > 0) beforeMute[VolumeStep.TOP] = before
                if (before.bottom > 0) beforeMute[VolumeStep.BOTTOM] = before
                setDualVolume(0)
            }
        }
    }

    private fun unmute(slider: VolumeStep, now: ThorControlState) {
        val before = beforeMute[slider]
        val top = beforeMute[VolumeStep.TOP]?.top
        val bottom = beforeMute[VolumeStep.BOTTOM]?.bottom
        val otherOutput = (before ?: beforeMute[VolumeStep.TOP])?.let { it.outputs != platform.getMusicOutputs() } == true
        when (slider) {
            VolumeStep.TOP -> when {
                before == null -> brightnessExecutor.execute {
                    if (unmuteTop()) onExternalVolumeChanged() else setTopVolume(QUIETEST_VOLUME)
                }
                otherOutput -> endAndroidMute(atMost = before.top)
                before.together && now.secondaryVolume == before.bottom -> setDualVolume(before.both)
                else -> setTopVolume(before.top)
            }
            VolumeStep.BOTTOM -> when {
                before == null -> setBottomVolume(QUIETEST_VOLUME)
                before.together && !otherOutput && now.primaryVolume == before.top -> setDualVolume(before.both)
                else -> setBottomVolume(before.bottom)
            }
            VolumeStep.BOTH -> when {
                before?.together == true && !otherOutput -> setDualVolume(before.both)
                before == null && top == null && bottom == null -> setDualVolume(QUIETEST_VOLUME)
                else -> {
                    setBottomVolume(before?.bottom ?: bottom ?: 0)
                    val topBefore = before?.top ?: top ?: 0
                    if (otherOutput && topBefore > 0) endAndroidMute(atMost = topBefore) else setTopVolume(topBefore)
                    if (before != null) {
                        prefs.dualVolumePercent = before.both
                        _state.update { it.copy(dualVolume = before.both) }
                    }
                }
            }
        }
        if (slider != VolumeStep.BOTTOM) holdTop()
    }

    /** Gives the top screen the volume Android kept for the output in use, or the quietest step when there is none. */
    private fun endAndroidMute(atMost: Int = 100) = brightnessExecutor.execute {
        // Android also counts a volume of 0 as muted, and then ending the mute leaves it at 0.
        val kept = if (platform.unmuteMusic()) readPrimaryVolumePercent(0) else 0
        when {
            kept == 0 -> setTopVolume(QUIETEST_VOLUME)
            kept > atMost -> setTopVolume(atMost)
            else -> onExternalVolumeChanged()
        }
    }

    /**
     * One of the bottom screen's 15 volume steps up or down, for a change made with the panel closed: on both screens while
     * they are linked, else on the bottom one while it is the only one on. [done] hears which, with the new percentage.
     * [VolumeStep.TOP] changes nothing: that volume is Android's own.
     */
    fun stepVolume(by: Int, done: (VolumeStep, Int) -> Unit) = brightnessExecutor.execute {
        readVolumes()
        val now = _state.value
        when {
            volumesLinked -> stepped(now.primaryVolume, by).let { setDualVolume(it); done(VolumeStep.BOTH, it) }
            now.displayMode == DISPLAY_MODE_BOTTOM_ONLY -> stepped(now.secondaryVolume, by).let { setBottomVolume(it); done(VolumeStep.BOTTOM, it) }
            else -> done(VolumeStep.TOP, now.primaryVolume)
        }
    }

    /** A step like [stepVolume] for the bottom screen alone. Up ends a mute of it, and the top one stays muted. */
    fun stepBottomVolume(by: Int, done: (Int) -> Unit) = brightnessExecutor.execute {
        readVolumes()
        val now = _state.value.secondaryVolume
        val from = if (by > 0 && now == 0 && prefs.mutedBottomVolume > 0) prefs.mutedBottomVolume else now
        stepped(from, by).let { setBottomVolume(it); done(it) }
    }

    private fun stepped(percent: Int, by: Int) = stepToPercent(percentToStep(percent, 0, SECONDARY_VOLUME_MAX) + by, 0, SECONDARY_VOLUME_MAX)

    /** While a write waits, the state is ahead of what can be read, and quick steps add up in it. */
    private fun readVolumes() {
        if (volumePending.isNotEmpty()) return
        // The setting can be older than this process, and a volume key can have moved one screen away since.
        _state.update { it.copy(dualVolume = prefs.dualVolumePercent.coerceIn(0, 100), isDualVolumeActive = prefs.dualVolumeActive) }
        onExternalVolumeChanged()
    }

    /** A change came while a write waited. It may be the player's, so the volumes are read once the writes are done. */
    @Volatile private var heardWhileWriting = false

    /**
     * A volume change from outside the panel (volume keys, another app) or the echo of the panel's own write.
     * Dual stays active while both screens still sit on the dual level, so the Both slider's own echo
     * doesn't switch it off. While the volumes are linked, the other screen follows a real change.
     */
    fun onExternalVolumeChanged() {
        if (volumePending.isNotEmpty()) {
            heardWhileWriting = true
            // The last write can have ended just before that was said.
            if (volumePending.isNotEmpty()) return
        }
        heardWhileWriting = false
        if (isDraggingVolume || changingBoth) return
        val primary = readPrimaryVolumePercent(_state.value.primaryVolume)
        val secondary = readSecondaryVolumePercent(_state.value.secondaryVolume)
        if (primary > 0) forgetMute(VolumeStep.TOP)
        if (secondary > 0) forgetMute(VolumeStep.BOTTOM)
        if (primary != _state.value.primaryVolume) PanelEvents.record("Top volume", "$primary %, changed outside the panel", merge = true)
        if (secondary != _state.value.secondaryVolume) PanelEvents.record("Bottom volume", "$secondary %, changed outside the panel", merge = true)
        val changed = primary != _state.value.primaryVolume || secondary != _state.value.secondaryVolume
        if (volumesLinked && changed && clockMs() - topAloneAt > ANSWER_MS) return followLinked(primary, secondary)
        val (min, max) = platform.getMusicVolumeRange()
        val dual = _state.value.dualVolume
        val stillDual = _state.value.isDualVolumeActive &&
            percentToStep(primary, min, max) == percentToStep(dual, min, max) &&
            percentToStep(secondary, 0, SECONDARY_VOLUME_MAX) == percentToStep(dual, 0, SECONDARY_VOLUME_MAX)
        if (_state.value.isDualVolumeActive && !stillDual) prefs.dualVolumeActive = false
        _state.update {
            it.copy(
                primaryVolume = primary,
                secondaryVolume = secondary,
                isDualVolumeActive = stillDual,
            )
        }
    }

    /** Gives the other screen the volume of the one that changed: the top one's, unless only the bottom one did. */
    private fun followLinked(top: Int, bottom: Int) {
        val before = _state.value
        if (!sameStep(top, bottom) && top == before.primaryVolume && bottom != before.secondaryVolume) setDualVolume(bottom)
        else bottomFollows(top, bottom)
    }

    /** Writes only the bottom one: writing the top one too would undo the next press of a volume key. */
    private fun bottomFollows(top: Int, bottom: Int) {
        val same = sameStep(top, bottom)
        _state.update { it.copy(primaryVolume = top, secondaryVolume = if (same) bottom else top, dualVolume = top, isDualVolumeActive = true) }
        if (!same) submitVolumeWrite(VOLUME_OUTPUT_SECONDARY, VolumeWrite(top, temporary = false, fromDual = true))
    }

    private fun sameStep(a: Int, b: Int) = percentToStep(a, 0, SECONDARY_VOLUME_MAX) == percentToStep(b, 0, SECONDARY_VOLUME_MAX)

    private fun readPrimaryVolumePercent(cachedPercent: Int): Int {
        val (min, max) = platform.getMusicVolumeRange()
        val hwStep = platform.getMusicVolume().coerceIn(min, max)
        if (percentToStep(cachedPercent, min, max) == hwStep) return cachedPercent
        return stepToPercent(hwStep, min, max)
    }

    private fun readSecondaryVolumePercent(cachedPercent: Int): Int {
        val hwStep = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_SECONDARY_SCREEN_VOLUME_LEVEL, DEFAULT_SECONDARY_VOLUME)
            .coerceIn(0, SECONDARY_VOLUME_MAX)
        if (percentToStep(cachedPercent, 0, SECONDARY_VOLUME_MAX) == hwStep) return cachedPercent
        return stepToPercent(hwStep, 0, SECONDARY_VOLUME_MAX)
    }

    // -------------------------------------------------------------------------
    // Stick / Ambient Lights (stock fallback path)
    // -------------------------------------------------------------------------

    fun readStockLightsEnabled(): Boolean {
        val liveProp = readSystemProperty(PROP_LIGHT_CURR_IS_SHOW)?.trim()?.lowercase(Locale.US)
        return when (liveProp) {
            "true", "1" -> true
            "false", "0" -> false
            else -> {
                val setting = platform.getStringSetting(SettingsNamespace.SYSTEM, KEY_JOYSTICK_LIGHT_ENABLED) ?: "1,1"
                setting.split(',').any { it.trim() == "1" }
            }
        }
    }

    private val stockLightsPending = ConcurrentHashMap<Int, Pair<Int, Boolean>>()

    fun setStockLightsEnabled(enabled: Boolean): Boolean {
        platform.sendTargetedBroadcast(
            action = ACTION_LIGHT_ADJ,
            targetPackage = PACKAGE_SYSTEMUI,
            extraKey = EXTRA_IS_SHOW,
            extraValue = enabled,
        )
        val ok = writeStringSetting(SettingsNamespace.SYSTEM, KEY_JOYSTICK_LIGHT_ENABLED, if (enabled) "1,1" else "0,0")
        if (ok) {
            _state.update { it.copy(stockLightsOn = enabled) }
        }
        return ok
    }

    fun readStockLightsBrightness(cachedPercent: Int = _state.value.stockLightsBrightness): Int {
        val ratio = platform.getFloatSetting(SettingsNamespace.SYSTEM, KEY_LED_LIGHT_BRIGHTNESS_PERCENT, 0.5f)
            .coerceIn(0f, 1f)
        val rawPercent = (ratio * 100f).roundToInt().coerceIn(0, 100)
        // 1% hysteresis on read to prevent rounding jitter.
        return if (abs(rawPercent - cachedPercent) <= 1) cachedPercent else rawPercent
    }

    fun setStockLightsBrightness(percent: Int, temporary: Boolean = false) {
        val clamped = percent.coerceIn(0, 100)
        val idle = stockLightsPending.put(0, clamped to temporary) == null
        _state.update { it.copy(stockLightsBrightness = clamped) }
        if (idle) {
            brightnessExecutor.execute {
                val (pct, temp) = stockLightsPending.remove(0) ?: return@execute
                val ok = writeFloatSetting(SettingsNamespace.SYSTEM, KEY_LED_LIGHT_BRIGHTNESS_PERCENT, pct / 100f)
                if (!ok && !temp && !stockLightsPending.containsKey(0)) {
                    val actual = readStockLightsBrightness()
                    _state.update { it.copy(stockLightsBrightness = actual) }
                    onNotice?.invoke(str(R.string.couldnt_set_stick_lights_brightness))
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Connectivity & Android System Toggles
    // -------------------------------------------------------------------------

    fun setWifiEnabled(enabled: Boolean): Boolean {
        val ok = platform.setWifiEnabledDirect(enabled) || backend.setWifiEnabled(enabled)
        if (ok) {
            _state.update { it.copy(wifiEnabled = enabled) }
        }
        return ok
    }

    fun setBluetoothEnabled(enabled: Boolean): Boolean {
        // Root first: the app's own enable() says yes and does nothing while Bluetooth is still going off.
        val ok = backend.setBluetoothEnabled(enabled) || platform.setBluetoothEnabledDirect(enabled)
        if (ok) {
            _state.update { it.copy(bluetoothEnabled = enabled) }
        }
        return ok
    }

    fun setDoNotDisturb(enabled: Boolean): Boolean {
        val settingOk = writeIntSetting(SettingsNamespace.GLOBAL, KEY_ZEN_MODE, if (enabled) 1 else 0)
        val cmdOk = backend.setDoNotDisturb(enabled)
        val actual = platform.isDndEnabledDirect()
            ?: (platform.getIntSetting(SettingsNamespace.GLOBAL, KEY_ZEN_MODE, 0) != 0)
        _state.update { it.copy(dndEnabled = actual) }
        return (settingOk || cmdOk) && actual == enabled
    }

    fun setAirplaneMode(enabled: Boolean): Boolean {
        val settingOk = writeIntSetting(SettingsNamespace.GLOBAL, Settings.Global.AIRPLANE_MODE_ON, if (enabled) 1 else 0)
        val cmdOk = backend.setAirplaneMode(enabled)
        if (!settingOk || !cmdOk) {
            if (settingOk && !cmdOk) {
                writeIntSetting(SettingsNamespace.GLOBAL, Settings.Global.AIRPLANE_MODE_ON, if (enabled) 0 else 1)
            }
            val actual = platform.getIntSetting(SettingsNamespace.GLOBAL, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            _state.update { it.copy(airplaneModeEnabled = actual) }
            return false
        }
        _state.update { it.copy(airplaneModeEnabled = enabled) }
        return true
    }

    fun readMicrophoneMuteState(): MicMuteState {
        val sensorMuted = backend.isMicrophoneMuted()
        val audioMuted = platform.isMicrophoneMutedDirect()
        return when {
            sensorMuted == true || audioMuted == true -> MicMuteState.MUTED
            sensorMuted == false && audioMuted == false -> MicMuteState.UNMUTED
            else -> MicMuteState.UNKNOWN
        }
    }

    fun readMicrophoneMuted(): Boolean = readMicrophoneMuteState() == MicMuteState.MUTED

    fun setMicrophoneMuted(muted: Boolean): Boolean {
        val sensorOk = backend.setMicrophoneMuted(muted)
        val audioOk = if (muted) {
            if (!sensorOk) platform.setMicrophoneMutedDirect(true) else true
        } else {
            if (!sensorOk || platform.isMicrophoneMutedDirect() == true) {
                platform.setMicrophoneMutedDirect(false)
            } else {
                true
            }
        }
        val readback = readMicrophoneMuteState()
        _state.update { it.copy(micMuted = readback == MicMuteState.MUTED, micMuteState = readback) }
        val expected = if (muted) MicMuteState.MUTED else MicMuteState.UNMUTED
        return (sensorOk || audioOk) && (readback == expected || (muted && readback == MicMuteState.MUTED))
    }

    fun onExternalMicrophoneMuteChanged() {
        val micState = readMicrophoneMuteState()
        _state.update { it.copy(micMuted = micState == MicMuteState.MUTED, micMuteState = micState) }
    }

    fun readScreenCastInfo(): ScreenCastInfo {
        if (clockMs() < castDisconnectUntilMs) {
            return ScreenCastInfo(active = false)
        }
        val helper = backend.getScreenCastInfo()
        val router = platform.getMediaRouterCastInfo()
        val active = (helper?.active == true) || (router?.active == true)
        val connecting = (helper?.connecting == true) || (router?.connecting == true)
        val name = helper?.deviceName?.takeIf { it.isNotBlank() } ?: router?.deviceName?.takeIf { it.isNotBlank() }
        return ScreenCastInfo(active = active, connecting = connecting, deviceName = name)
    }

    fun refreshScreenCast() {
        val cast = readScreenCastInfo()
        _state.update { it.copy(screenCast = cast) }
    }

    fun disconnectScreenCast() {
        castDisconnectUntilMs = clockMs() + CAST_SETTLE_WINDOW_MS
        platform.unselectMediaRouterCast()
        backend.disconnectScreenCast()
        _state.update { it.copy(screenCast = ScreenCastInfo(active = false)) }
    }

    // -------------------------------------------------------------------------
    // Clean Memory, Controller Style, Charging Separation, Thor Toggles
    // -------------------------------------------------------------------------

    fun clearMemory(): ClearMemoryResult {
        val closed = backend.closeBackgroundApps()
        val availGb = platform.getAvailableRamBytes().toDouble() / 1_000_000_000.0
        return ClearMemoryResult(killedCount = closed, availableRamGbFormatted = fi.voima.thor.ui.gigabytes(availGb))
    }

    private fun readControllerStyle() = ControllerStyle.fromModeValue(
        platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_TEMP_ABXY_LAYOUT_MODE, ControllerStyle.ODIN.modeValue),
    )

    fun refreshControllerStyle() {
        val style = readControllerStyle()
        _state.update { it.copy(controllerStyle = style) }
    }

    fun setControllerStyle(style: ControllerStyle): Boolean {
        val prev = _state.value.controllerStyle
        val ok1 = writeIntSetting(SettingsNamespace.SYSTEM, KEY_TEMP_ABXY_LAYOUT_MODE, style.modeValue)
        val ok2 = if (ok1) writeIntSetting(SettingsNamespace.SYSTEM, KEY_FLIP_BUTTON_LAYOUT, style.flipButtonLayout) else false
        val ok3 = if (ok2) writeIntSetting(SettingsNamespace.SYSTEM, KEY_NO_CREATE_GAMEPAD_BUTTON_LAYOUT, style.noCreateGamepadLayout) else false
        if (!ok1 || !ok2 || !ok3) {
            writeIntSetting(SettingsNamespace.SYSTEM, KEY_TEMP_ABXY_LAYOUT_MODE, prev.modeValue)
            writeIntSetting(SettingsNamespace.SYSTEM, KEY_FLIP_BUTTON_LAYOUT, prev.flipButtonLayout)
            writeIntSetting(SettingsNamespace.SYSTEM, KEY_NO_CREATE_GAMEPAD_BUTTON_LAYOUT, prev.noCreateGamepadLayout)
            return failed()
        }
        _state.update { it.copy(controllerStyle = style) }
        return true
    }

    fun setChargingSeparation(enabled: Boolean): Boolean {
        // Not the state: with the panel closed nothing tells it that Quick Settings turned it off.
        val wasEnabled = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_IS_CHARGING_SEPARATION, 0) == 1 || prefs.chargingSeparationInterrupted
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_IS_CHARGING_SEPARATION, if (enabled) 1 else 0)) {
            // Still on, but meant to stay off: nothing is to come back, and turning it off in Quick Settings has to count.
            val stillOn = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_IS_CHARGING_SEPARATION, 0) == 1
            if (!enabled && stillOn) prefs.chargingSeparationInterrupted = false
            return failed()
        }
        if (prefs.chargingSeparationInterrupted) prefs.chargingSeparationInterrupted = false

        if (enabled && !wasEnabled) {
            val currentLimit = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_CHARGING_LIMIT_POWER_LIMIT, 0)
            if (currentLimit != 0) {
                if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_CHARGING_LIMIT_POWER_LIMIT, 0)) {
                    writeIntSetting(SettingsNamespace.SYSTEM, KEY_IS_CHARGING_SEPARATION, 0)
                    return failed()
                }
                prefs.oweChargingPowerLimit(currentLimit)
            }
        } else if (!enabled && (wasEnabled || prefs.chargingSeparation9vOverrideActive)) {
            if (prefs.chargingSeparation9vOverrideActive) {
                // Anything but 9V was picked since, maybe while Voimathor wasn't running, and stays.
                val picked = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_CHARGING_LIMIT_POWER_LIMIT, 0) != 0
                if (picked || writeIntSetting(SettingsNamespace.SYSTEM, KEY_CHARGING_LIMIT_POWER_LIMIT, prefs.savedChargingPowerLimit)) {
                    prefs.chargingSeparation9vOverrideActive = false
                } else {
                    // Keep savedChargingPowerLimit intact for retry, but bypass itself is now off.
                    return failed()
                }
            }
        }

        _state.update { it.copy(chargingSeparation = enabled) }
        return true
    }

    /**
     * Turns the setting off until [resumeChargingSeparation]: only a change of it makes AYN's settings app stop the charging
     * again. The power level and what the tile shows stay. The note goes first, and a write that seems to fail may still land.
     */
    fun interruptChargingSeparation() {
        prefs.chargingSeparationInterrupted = true
        writeIntSetting(SettingsNamespace.SYSTEM, KEY_IS_CHARGING_SEPARATION, 0)
    }

    /** Nothing when it was set since. Not [on], the closed lid holds it off by now and gives it back itself. */
    fun resumeChargingSeparation(on: Boolean) {
        if (!prefs.chargingSeparationInterrupted) return
        if (!on || writeIntSetting(SettingsNamespace.SYSTEM, KEY_IS_CHARGING_SEPARATION, 1)) prefs.chargingSeparationInterrupted = false
    }

    /**
     * Called when `Settings.System["charging_limit_power_limit"]` changes externally: a level picked outside
     * cancels any pending 9V power-limit restore. Also with Charging Separation off, as AYN's settings or the lid
     * can turn the switch off while the restore is still owed.
     */
    fun onExternalChargingPowerLimitChanged() {
        if (prefs.chargingSeparation9vOverrideActive) {
            val currentLimit = platform.getIntSetting(SettingsNamespace.SYSTEM, KEY_CHARGING_LIMIT_POWER_LIMIT, 0)
            if (currentLimit != 0) {
                prefs.chargingSeparation9vOverrideActive = false
            }
        }
    }

    fun setVibrationEnabled(enabled: Boolean): Boolean {
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_VIBRATE_ON, if (enabled) 1 else 0)) return failed()
        _state.update { it.copy(vibrationEnabled = enabled) }
        return true
    }

    fun setForceLandscape(enabled: Boolean): Boolean {
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_FORCE_LANDSCAPE, if (enabled) 1 else 0)) return failed()
        _state.update { it.copy(forceLandscape = enabled) }
        return true
    }

    fun setTriggerMode(mode: TriggerMode): Boolean {
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_TRIGGER_INPUT_MODE, mode.value)) return failed()
        _state.update { it.copy(triggerMode = mode) }
        return true
    }

    fun setChargeLimit80(enabled: Boolean): Boolean {
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_PERCENT_80_CHARGE_LIMIT, if (enabled) 1 else 0)) return failed()
        _state.update { it.copy(chargeLimit80 = enabled) }
        return true
    }

    /** Shows Voimathor's charge limit on the charge-limit tile; the limiter owns the value and writes the Thor's own 80% to match. */
    fun showChargeCap(percent: Int?) {
        _state.update { it.copy(chargeCap = percent, chargeLimit80 = percent == 80) }
    }

    fun setGamepadMouseMode(enabled: Boolean): Boolean {
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_GLOBAL_GAMEPAD_TO_MOUSE_MODE, if (enabled) 1 else 0)) return failed()
        _state.update { it.copy(gamepadMouseMode = enabled) }
        return true
    }

    fun setKeyMapperEnabled(enabled: Boolean): Boolean {
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_KEY_ADAPTER_ENABLE, if (enabled) 1 else 0)) return failed()
        _state.update { it.copy(keyMapperEnabled = enabled) }
        return true
    }

    fun setKeepScreenOn(enabled: Boolean): Boolean {
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_KEEP_SCREEN_ON, if (enabled) 1 else 0)) return failed()
        _state.update { it.copy(keepScreenOn = enabled) }
        return true
    }

    /** The kernel holds the value and Android announces no change to it. */
    fun refreshUltraBlack() {
        val on = platform.isUltraBlackDirect() ?: return
        _state.update { it.copy(ultraBlack = on) }
    }

    fun setUltraBlack(enabled: Boolean): Boolean {
        backend.runShellCommand("echo ${if (enabled) "0x1" else "0x0"} > $NODE_ULTRA_BLACK")
        if (platform.isUltraBlackDirect() != enabled) {
            refreshUltraBlack()
            return false
        }
        _state.update { it.copy(ultraBlack = enabled) }
        return true
    }

    fun setPreventAccidentalHome(enabled: Boolean): Boolean {
        if (!writeIntSetting(SettingsNamespace.SYSTEM, KEY_PREVENT_PRESS_HOME_ACCIDENTALLY, if (enabled) 1 else 0)) return failed()
        _state.update { it.copy(preventAccidentalHome = enabled) }
        return true
    }

    fun clearAllTasks(): Int = backend.clearRecentTasks()

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun readBootCount(): Int {
        return platform.getIntSetting(SettingsNamespace.GLOBAL, Settings.Global.BOOT_COUNT, 0)
    }

    private fun readSystemProperty(key: String): String? {
        return platform.getSystemPropertyReflection(key) ?: backend.getSystemProperty(key)
    }

    private fun writeIntSetting(namespace: SettingsNamespace, key: String, value: Int): Boolean {
        if (platform.putIntSettingDirect(namespace, key, value)) return true
        return backend.putSetting(namespace, key, value.toString())
    }

    private fun writeFloatSetting(namespace: SettingsNamespace, key: String, value: Float): Boolean {
        if (platform.putFloatSettingDirect(namespace, key, value)) return true
        return backend.putSetting(namespace, key, value.toString())
    }

    private fun writeStringSetting(namespace: SettingsNamespace, key: String, value: String): Boolean {
        if (platform.putStringSettingDirect(namespace, key, value)) return true
        return backend.putSetting(namespace, key, value)
    }

    companion object {
        const val DISPLAY_MODE_DUAL = 0
        const val DISPLAY_MODE_TOP_ONLY = 1
        const val DISPLAY_MODE_BOTTOM_ONLY = 2

        fun displayModeName(mode: Int): String = when (mode) {
            DISPLAY_MODE_DUAL -> "dual"
            DISPLAY_MODE_TOP_ONLY -> "top only"
            DISPLAY_MODE_BOTTOM_ONLY -> "bottom only"
            else -> "unknown"
        }

        const val FOCUS_LOCK_AUTO = 0
        const val FOCUS_LOCK_TOP = 1
        const val FOCUS_LOCK_BOTTOM = 2

        fun focusLockName(mode: Int): String = when (mode) {
            FOCUS_LOCK_AUTO -> "auto"
            FOCUS_LOCK_TOP -> "top"
            FOCUS_LOCK_BOTTOM -> "bottom"
            else -> "mode $mode"
        }

        const val DEFAULT_DUAL_BRIGHTNESS = 55
        const val DEFAULT_SECONDARY_VOLUME = 7
        const val SECONDARY_VOLUME_MAX = 15

        /** One of the bottom screen's 15 steps. */
        private const val QUIETEST_VOLUME = 7

        /** AYN's settings app answers a change of the volume within 20 to 70 ms. */
        private const val HOLD_MS = 300L
        private const val ANSWER_MS = 300L
        private const val VOLUME_OUTPUT_PRIMARY = 0
        private const val VOLUME_OUTPUT_SECONDARY = 1

        const val SELF_ECHO_GRACE_MS = 250L

        private fun defaultBrightnessExecutor(): Executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "voima-brightness-io").apply { isDaemon = true }
            }
        const val ADJUSTED_BRIGHTNESS_DELTA = 0.005f
        const val CAST_SETTLE_WINDOW_MS = 350L

        const val KEY_DUAL_SCREEN_DISPLAY_MODE = "dual_screen_display_mode"
        /** ThorOS's own, in `Settings.Secure`: 0 both, 1 bottom only, 2 top only. */
        const val KEY_LINEAGE_SCREEN_MODE = "thoros_screen_mode"
        const val KEY_SCREEN_FOCUS_LOCK = "screen_focus_lock"
        const val KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK = "enable_system_key_focus_lock"
        const val KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL = "dual_screen_brightness_level"
        const val KEY_SECONDARY_SCREEN_VOLUME_LEVEL = "secondary_screen_volume_level"
        const val KEY_JOYSTICK_LIGHT_ENABLED = "joystick_light_enabled"
        const val KEY_LED_LIGHT_BRIGHTNESS_PERCENT = "led_light_brightness_percent"
        const val KEY_TEMP_ABXY_LAYOUT_MODE = "temp_abxy_layout_mode"
        const val KEY_FLIP_BUTTON_LAYOUT = "flip_button_layout"
        const val KEY_NO_CREATE_GAMEPAD_BUTTON_LAYOUT = "no_create_gamepad_button_layout"
        const val KEY_IS_CHARGING_SEPARATION = "is_charging_separation"
        const val KEY_CHARGING_LIMIT_POWER_LIMIT = "charging_limit_power_limit"
        const val KEY_VIBRATE_ON = "vibrate_on"
        const val KEY_FORCE_LANDSCAPE = "force_landscape"
        const val KEY_TRIGGER_INPUT_MODE = "trigger_input_mode"
        const val KEY_PERCENT_80_CHARGE_LIMIT = "percent_80_charge_limit"
        const val KEY_GLOBAL_GAMEPAD_TO_MOUSE_MODE = "global_gamepad_to_mouse_mode"
        const val KEY_KEY_ADAPTER_ENABLE = "key_adapter_enable"
        const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        const val KEY_PREVENT_PRESS_HOME_ACCIDENTALLY = "prevent_press_home_accidentally"
        const val KEY_ZEN_MODE = "zen_mode"

        /** Every `Settings.System` key a tile shows and [refreshThorSettings] reads. Android tells about a change to each. */
        val WATCHED_KEYS = listOf(
            KEY_SCREEN_FOCUS_LOCK, KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK, KEY_TEMP_ABXY_LAYOUT_MODE, KEY_IS_CHARGING_SEPARATION,
            KEY_VIBRATE_ON, KEY_FORCE_LANDSCAPE, KEY_TRIGGER_INPUT_MODE, KEY_PERCENT_80_CHARGE_LIMIT,
            KEY_GLOBAL_GAMEPAD_TO_MOUSE_MODE, KEY_KEY_ADAPTER_ENABLE, KEY_KEEP_SCREEN_ON, KEY_PREVENT_PRESS_HOME_ACCIDENTALLY,
        )

        /** The Thor's own stick lights, shown while Voimathor's lights aren't there. */
        val STOCK_LIGHTS_KEYS = listOf(KEY_JOYSTICK_LIGHT_ENABLED, KEY_LED_LIGHT_BRIGHTNESS_PERCENT)

        /** Reads 0 or 1, readable without root. */
        const val NODE_ULTRA_BLACK = "/sys/class/enhance_color_class/enhance_color_device/enhance_color"

        const val PROP_TEMP_DISABLED_TOUCH = "sys.temp.disabled.touch"
        const val PROP_LIGHT_CURR_IS_SHOW = "sys.light.curr.is.show"
        const val TOUCH_ENABLE_BOTH = "0,0"
        const val TOUCH_DISABLE_BOTTOM = "0,1"
        const val TOUCH_DISABLE_TOP = "1,0"

        const val ACTION_LIGHT_ADJ = "com.ro.external.request.light.adj.action"
        const val PACKAGE_SYSTEMUI = "com.android.systemui"
        const val EXTRA_IS_SHOW = "isShow"

        fun linearToPercent(value: Float, min: Float, max: Float): Int {
            val span = max - min
            if (span <= 0f) return 50
            return (((value - min) / span) * 100f).roundToInt().coerceIn(0, 100)
        }

        fun percentToLinear(percent: Int, min: Float, max: Float): Float {
            val p = percent.coerceIn(0, 100)
            return (min + (p / 100f) * (max - min)).coerceIn(0f, 1f)
        }

        fun percentToStep(percent: Int, min: Int, max: Int): Int {
            val span = (max - min).coerceAtLeast(1)
            return (min + (percent.coerceIn(0, 100) / 100f) * span).roundToInt().coerceIn(min, max)
        }

        fun stepToPercent(step: Int, min: Int, max: Int): Int {
            val span = (max - min).coerceAtLeast(1)
            return (((step.coerceIn(min, max) - min).toFloat() / span) * 100f).roundToInt().coerceIn(0, 100)
        }
    }
}
