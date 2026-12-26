package fi.voima.thor.panel.controls

import android.app.ActivityManager
import android.content.SharedPreferences
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.HostTilesDelegate
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelDelegate
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.PowerPanelDelegate
import fi.voima.thor.panel.host.ReplayPanelContract
import fi.voima.thor.panel.host.ReplayPanelDelegate
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.host.ReplayTileState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThorSystemControlsTest {

    private class FakeSharedPrefs : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                removals.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private class FakePlatform : ThorPlatformGateway {
        val settings = mutableMapOf<Pair<SettingsNamespace, String>, String>()
        val props = mutableMapOf<String, String>()
        val brightnessInfo = mutableMapOf<Int, DisplayBrightnessInfo>()
        var interactive = true
        var keyguardLocked = false
        var musicMin = 0
        var musicMax = 15
        var currentMusicVolume = 7
        var wifiDirectSuccess = false
        var btDirectSuccess = false
        var micMutedDirect: Boolean? = false
        var micMutedDirectWrites = mutableListOf<Boolean>()
        var processes = listOf<RunningAppProcess>()
        var currentHomePackage: String? = "com.custom.launcher"
        var availRamBytes = 6_400_000_000L
        var mediaRouterCast: ScreenCastInfo? = null
        var mediaRouterUnselected = false

        val broadcasts = mutableListOf<Triple<String, String, Pair<String, Boolean>>>()
        val killedBgPackages = mutableListOf<String>()
        val reflectionBrightnessWrites = mutableListOf<Triple<Int, Float, Boolean>>()

        override fun getIntSetting(namespace: SettingsNamespace, key: String, defaultValue: Int): Int =
            settings[namespace to key]?.toIntOrNull() ?: defaultValue

        override fun getFloatSetting(namespace: SettingsNamespace, key: String, defaultValue: Float): Float =
            settings[namespace to key]?.toFloatOrNull() ?: defaultValue

        override fun getStringSetting(namespace: SettingsNamespace, key: String): String? =
            settings[namespace to key]

        var refused = emptySet<String>()
        override fun putIntSettingDirect(namespace: SettingsNamespace, key: String, value: Int): Boolean {
            if (key in refused) return false
            settings[namespace to key] = value.toString()
            return true
        }

        override fun putFloatSettingDirect(namespace: SettingsNamespace, key: String, value: Float): Boolean {
            settings[namespace to key] = value.toString()
            return true
        }

        override fun putStringSettingDirect(namespace: SettingsNamespace, key: String, value: String): Boolean {
            settings[namespace to key] = value
            return true
        }

        override fun getSystemPropertyReflection(key: String): String? = props[key]
        override fun isInteractive(): Boolean = interactive
        override fun isKeyguardLocked(): Boolean = keyguardLocked
        var deviceSecure = true
        override fun isDeviceSecure(): Boolean = deviceSecure
        override fun getDisplayBrightnessInfoReflection(displayId: Int): DisplayBrightnessInfo? = brightnessInfo[displayId]
        var reflectionBrightnessSucceeds = true
        override fun setDisplayBrightnessReflection(displayId: Int, linear: Float, temporary: Boolean): Boolean {
            reflectionBrightnessWrites += Triple(displayId, linear, temporary)
            return reflectionBrightnessSucceeds
        }
        override fun getMusicVolumeRange(): Pair<Int, Int> = musicMin to musicMax
        override fun getMusicVolume(): Int = currentMusicVolume
        override fun setMusicVolume(step: Int) { currentMusicVolume = step }
        override fun sendTargetedBroadcast(action: String, targetPackage: String, extraKey: String, extraValue: Boolean) {
            broadcasts += Triple(action, targetPackage, extraKey to extraValue)
        }
        var onWifiQuery: () -> Unit = {}
        override fun isWifiEnabledDirect(): Boolean? {
            onWifiQuery()
            return null
        }
        override fun setWifiEnabledDirect(enabled: Boolean): Boolean = wifiDirectSuccess
        override fun isBluetoothEnabledDirect(): Boolean? = null
        override fun setBluetoothEnabledDirect(enabled: Boolean): Boolean = btDirectSuccess
        override fun isDndEnabledDirect(): Boolean? = null
        var ultraBlack: Boolean? = false
        override fun isUltraBlackDirect(): Boolean? = ultraBlack
        override fun isMicrophoneMutedDirect(): Boolean? = micMutedDirect
        override fun setMicrophoneMutedDirect(muted: Boolean): Boolean {
            micMutedDirect = muted
            micMutedDirectWrites += muted
            return true
        }
        override fun getMediaRouterCastInfo(): ScreenCastInfo? = mediaRouterCast
        override fun unselectMediaRouterCast() { mediaRouterUnselected = true }
        override fun getRunningProcesses(): List<RunningAppProcess> = processes
        override fun getHomePackage(): String? = currentHomePackage
        override fun killBackgroundProcesses(packageName: String) { killedBgPackages += packageName }
        override fun getAvailableRamBytes(): Long = availRamBytes
    }

    private class FakeBackend : PrivilegedControlBackend {
        val props = mutableMapOf<String, String>()
        // displayId, linear, temporary
        val brightnessWrites: MutableList<Triple<Int, Float, Boolean>> = Collections.synchronizedList(mutableListOf())
        var brightnessInfoReads = 0
        val forceStopped = mutableListOf<String>()
        var currentImePinMode = 0
        var swapCalled = false
        var swapStay = emptySet<String>()
        var clearRecentCalled = false
        var wifiBackendValue: Boolean? = null
        var btBackendValue: Boolean? = null
        var dndBackendValue: Boolean? = null
        var airplaneBackendValue: Boolean? = null
        var micBackendAvailable = true
        var micBackendMuted: Boolean? = false
        val micBackendWrites = mutableListOf<Boolean>()
        var castInfo: ScreenCastInfo? = null
        var castDisconnected = false

        var refused = emptySet<String>()
        override fun putSetting(namespace: SettingsNamespace, key: String, value: String): Boolean = key !in refused
        override fun getSetting(namespace: SettingsNamespace, key: String): String? = null
        override fun getSystemProperty(key: String): String? = props[key]
        override fun setSystemProperty(key: String, value: String): Boolean { props[key] = value; return true }
        override fun readSysfsOrProc(path: String): String? = null
        override fun getDisplayBrightnessInfo(displayId: Int): DisplayBrightnessInfo? {
            brightnessInfoReads++
            return null
        }
        var brightnessWritesSucceed = true
        override fun setTemporaryDisplayBrightness(displayId: Int, linear: Float): Boolean {
            brightnessWrites += Triple(displayId, linear, true)
            return brightnessWritesSucceed
        }
        override fun setDisplayBrightness(displayId: Int, linear: Float): Boolean {
            brightnessWrites += Triple(displayId, linear, false)
            return brightnessWritesSucceed
        }
        override fun getImePinMode(): Int = currentImePinMode
        var pinModeReady = true
        override fun getImePinModeIfReady(): Int = if (pinModeReady) currentImePinMode else -1
        override fun setImePinMode(mode: Int): Boolean { currentImePinMode = mode; return true }
        override fun swapDisplayTasks(stay: Set<String>): Int { swapCalled = true; swapStay = stay; return 1 }
        override fun clearRecentTasks(): Int { clearRecentCalled = true; return 3 }
        override fun forceStopPackage(packageName: String): Boolean { forceStopped += packageName; return true }
        override fun lockScreen(): Boolean = true
        override fun setWifiEnabled(enabled: Boolean): Boolean { wifiBackendValue = enabled; return true }
        override fun setBluetoothEnabled(enabled: Boolean): Boolean { btBackendValue = enabled; return true }
        override fun setDoNotDisturb(enabled: Boolean): Boolean { dndBackendValue = enabled; return true }
        override fun setAirplaneMode(enabled: Boolean): Boolean { airplaneBackendValue = enabled; return true }
        var castInfoReads = 0
        var micMuteReads = 0
        override fun isMicrophoneMuted(): Boolean? {
            micMuteReads++
            return if (micBackendAvailable) micBackendMuted else null
        }
        override fun setMicrophoneMuted(muted: Boolean): Boolean {
            if (!micBackendAvailable) return false
            micBackendMuted = muted
            micBackendWrites += muted
            return true
        }
        override fun getSurfaceFlingerFlips(): Long? = null
        override fun getPerGameFps(): Float? = null
        override fun getScreenCastInfo(): ScreenCastInfo? {
            castInfoReads++
            return castInfo
        }
        override fun disconnectScreenCast(): Boolean { castDisconnected = true; return true }
        override fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean): Result<String> = Result.success("/tmp/shot.png")
        override fun sendInputKeyEvent(displayId: Int, keyCode: Int): Boolean = true
        var onShell: (String) -> Unit = {}
        override fun runShellCommand(command: String): Result<String?> { onShell(command); return Result.success(null) }
    }

    private fun newPrefs(): PanelPrefs {
        val ce = FakeSharedPrefs()
        val de = FakeSharedPrefs()
        return PanelPrefs(ceProvider = { ce }, deProvider = { de }, isUserUnlocked = { true })
    }

    private fun newFixture(): Triple<ThorSystemControls, FakePlatform, FakeBackend> {
        val platform = FakePlatform()
        val backend = FakeBackend()
        val prefs = newPrefs()
        var now = 1_000L
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { now }, brightnessExecutor = Executor { it.run() })
        return Triple(controls, platform, backend)
    }

    @Test
    fun `display mode transitions save and restore focus lock, key focus, touch lock, and IME pin mode`() {
        val platform = FakePlatform()
        val backend = FakeBackend().apply { currentImePinMode = 2 }
        val prefs = newPrefs()
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { 1000L })

        // Configure Dual-mode focus lock = Top (1) and touch lock = true.
        controls.setFocusLock(ThorSystemControls.FOCUS_LOCK_TOP, systemKeyFocusLock = 1)
        controls.setTouchLock(true)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, backend.props[ThorSystemControls.PROP_TEMP_DISABLED_TOUCH])

        // Transition Dual (0) -> Bottom Only (2).
        controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
        assertEquals(2, controls.state.value.displayMode)
        assertEquals(2, controls.state.value.focusLock)
        assertEquals(1, controls.state.value.systemKeyFocusLock)
        assertFalse(controls.state.value.touchLock)
        assertEquals(0, backend.currentImePinMode)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_TOP, backend.props[ThorSystemControls.PROP_TEMP_DISABLED_TOUCH])

        // Returning to Dual while Keyguard is locked defers IME pin restore until unlock.
        platform.keyguardLocked = true
        controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_DUAL)
        assertEquals(0, controls.state.value.displayMode)
        assertEquals(ThorSystemControls.FOCUS_LOCK_TOP, controls.state.value.focusLock)
        assertEquals(1, controls.state.value.systemKeyFocusLock)
        assertEquals(0, backend.currentImePinMode)

        // Unlocking restores the deferred IME pin mode.
        platform.keyguardLocked = false
        controls.restoreImePinOnUnlock(bootCount = 1)
        assertEquals(2, backend.currentImePinMode)
    }

    @Test
    fun `stock restore focus lock helper preserves Dual mode and resets single screen modes`() {
        assertFalse(ThorSystemControls.shouldResetFocusLockOnStockRestore(ThorSystemControls.DISPLAY_MODE_DUAL))
        assertTrue(ThorSystemControls.shouldResetFocusLockOnStockRestore(ThorSystemControls.DISPLAY_MODE_TOP_ONLY))
        assertTrue(ThorSystemControls.shouldResetFocusLockOnStockRestore(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY))
    }

    @Test
    fun `IME pin mode saves on lock or shutdown and restores on unlock or fresh boot`() {
        val platform = FakePlatform()
        val backend = FakeBackend().apply { currentImePinMode = 1 }
        val prefs = newPrefs()
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { 1000L })

        controls.saveAndClearImePinForLockOrShutdown(bootCount = 5)
        assertEquals(0, backend.currentImePinMode)

        // While still locked, restore does nothing.
        platform.keyguardLocked = true
        controls.restoreImePinOnUnlock(bootCount = 5)
        assertEquals(0, backend.currentImePinMode)

        // On unlock, restores to 1.
        platform.keyguardLocked = false
        controls.restoreImePinOnUnlock(bootCount = 5)
        assertEquals(1, backend.currentImePinMode)

        // Simulate reboot where OS reset IME pin mode to 0 and BOOT_COUNT incremented to 6.
        backend.currentImePinMode = 0
        controls.restoreImePinOnUnlock(bootCount = 6)
        assertEquals(1, backend.currentImePinMode)
    }

    @Test
    fun `without a screen lock the pinned keyboard stays through sleep and comes back after a restart`() {
        val platform = FakePlatform().apply { deviceSecure = false }
        val backend = FakeBackend().apply { currentImePinMode = 1 }
        val controls = ThorSystemControls(platform, backend, newPrefs(), clockMs = { 1000L })

        controls.saveImePinForSleep(bootCount = 5)
        assertEquals("still pinned", 1, backend.currentImePinMode)
        // The next time no helper is up: what is known stays known.
        backend.pinModeReady = false
        controls.saveImePinForSleep(bootCount = 5)

        backend.currentImePinMode = 0
        controls.restoreImePinOnUnlock(bootCount = 6)
        assertEquals(1, backend.currentImePinMode)
    }

    /** Runs queued brightness writes only when the test says so, like a writer thread that stalled. */
    private class ManualExecutor : Executor {
        private val queue = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { queue.addLast(command) }
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    @Test
    fun `brightness on an OLED-blanked display applies directly`() {
        val backend = FakeBackend()
        val controls = ThorSystemControls(FakePlatform(), backend, newPrefs(), clockMs = { 1000L }, brightnessExecutor = { it.run() })

        // Top Only mode: Display 4 (bottom) is covered, and its brightness still follows the slider.
        controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY)
        controls.setBottomBrightness(80, temporary = false)

        assertEquals(listOf(Triple(Thor.BOTTOM_DISPLAY, 0.8f, true), Triple(Thor.BOTTOM_DISPLAY, 0.8f, false)), backend.brightnessWrites)
    }

    @Test
    fun `a tap commits through a temporary write first, so Android does not animate it`() {
        val backend = FakeBackend()
        val controls = ThorSystemControls(FakePlatform(), backend, newPrefs(), clockMs = { 1000L }, brightnessExecutor = { it.run() })

        controls.setTopBrightness(100, temporary = false)

        assertEquals(listOf(Triple(Thor.TOP_DISPLAY, 1f, true), Triple(Thor.TOP_DISPLAY, 1f, false)), backend.brightnessWrites)
    }

    @Test
    fun `a stalled drag applies only the newest value per display and ends on the commit`() {
        val backend = FakeBackend()
        val writer = ManualExecutor()
        val controls = ThorSystemControls(FakePlatform(), backend, newPrefs(), clockMs = { 1000L }, brightnessExecutor = writer)

        for (pct in 10..49) controls.setTopBrightness(pct, temporary = true)
        writer.runAll()
        assertEquals(listOf(Triple(Thor.TOP_DISPLAY, 0.49f, true)), backend.brightnessWrites)

        backend.brightnessWrites.clear()
        for (pct in 50..69) controls.setTopBrightness(pct, temporary = true)
        controls.setTopBrightness(70, temporary = false)
        writer.runAll()
        assertEquals(listOf(Triple(Thor.TOP_DISPLAY, 0.7f, true), Triple(Thor.TOP_DISPLAY, 0.7f, false)), backend.brightnessWrites)
        assertEquals(70, controls.state.value.topBrightness)
    }

    @Test
    fun `a stalled dual drag commits the newest value on both displays`() {
        val backend = FakeBackend()
        val writer = ManualExecutor()
        val controls = ThorSystemControls(FakePlatform(), backend, newPrefs(), clockMs = { 1000L }, brightnessExecutor = writer)

        for (pct in 20..59) controls.setDualBrightness(pct, temporary = true)
        controls.setDualBrightness(60, temporary = false)
        writer.runAll()

        assertEquals(
            listOf(
                Triple(Thor.TOP_DISPLAY, 0.6f, true),
                Triple(Thor.TOP_DISPLAY, 0.6f, false),
                Triple(Thor.BOTTOM_DISPLAY, 0.6f, true),
                Triple(Thor.BOTTOM_DISPLAY, 0.6f, false),
            ),
            backend.brightnessWrites,
        )
    }

    @Test
    fun `brightness range is read once, not per write`() {
        val platform = FakePlatform()
        val backend = FakeBackend()
        platform.brightnessInfo[Thor.TOP_DISPLAY] =
            DisplayBrightnessInfo(brightness = 0.5f, min = 0f, max = 1f, adjustedBrightness = 0.5f)
        val controls = ThorSystemControls(platform, backend, newPrefs(), clockMs = { 1000L }, brightnessExecutor = { it.run() })
        assertEquals(0, backend.brightnessInfoReads)

        for (pct in 1..20) controls.setTopBrightness(pct, temporary = true)

        // Cached after the first write; 19 subsequent writes do not re-read the range.
        assertEquals(1, backend.brightnessInfoReads)
        assertEquals(20, backend.brightnessWrites.size)
    }

    @Test
    fun `startup init and external broadcasts avoid privileged cast and mic queries`() {
        val platform = FakePlatform()
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE] =
            ThorSystemControls.DISPLAY_MODE_DUAL.toString()
        platform.props[ThorSystemControls.PROP_TEMP_DISABLED_TOUCH] = ThorSystemControls.TOUCH_DISABLE_BOTTOM
        val backend = FakeBackend().apply {
            castInfo = ScreenCastInfo(active = true, deviceName = "TV")
            micBackendMuted = true
        }

        val controls = ThorSystemControls(platform, backend, newPrefs(), clockMs = { 1000L })
        // Display mode and touch lock are seeded synchronously for blanking without privileged IPC.
        assertEquals(ThorSystemControls.DISPLAY_MODE_DUAL, controls.state.value.displayMode)
        assertTrue(controls.state.value.touchLock)
        assertEquals(0, backend.castInfoReads)
        assertEquals(0, backend.micMuteReads)

        // Background bootstrap refresh without privileged cast/mic does not wake the worker.
        controls.refreshAll(includePrivilegedCast = false)
        assertEquals(0, backend.castInfoReads)
        assertEquals(0, backend.micMuteReads)

        // Connectivity and display-mode broadcasts update only their fields without privileged IPC.
        platform.settings[SettingsNamespace.GLOBAL to android.provider.Settings.Global.WIFI_ON] = "1"
        platform.settings[SettingsNamespace.GLOBAL to android.provider.Settings.Global.BLUETOOTH_ON] = "1"
        controls.onExternalConnectivityChanged()
        assertTrue(controls.state.value.wifiEnabled)
        assertTrue(controls.state.value.bluetoothEnabled)
        assertEquals(0, backend.castInfoReads)
        assertEquals(0, backend.micMuteReads)

        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE] =
            ThorSystemControls.DISPLAY_MODE_TOP_ONLY.toString()
        assertEquals(ThorSystemControls.DISPLAY_MODE_TOP_ONLY, controls.onExternalDisplayModeChanged())
        assertFalse(controls.state.value.touchLock)
        assertEquals(0, backend.castInfoReads)
        assertEquals(0, backend.micMuteReads)

        // Full panel-open refresh with privileged cast & mic queries both once.
        controls.refreshAll(includePrivilegedCast = true)
        assertEquals(1, backend.castInfoReads)
        assertEquals(1, backend.micMuteReads)
        assertTrue(controls.state.value.screenCast.active)
        assertTrue(controls.state.value.micMuted)
    }

    @Test
    fun `a slow refreshAll on the panel executor does not delay a brightness write`() {
        val platform = FakePlatform()
        val backend = FakeBackend()
        val prefs = newPrefs()
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { 1000L })

        val refreshBlocked = CountDownLatch(1)
        val releaseRefresh = CountDownLatch(1)
        platform.onWifiQuery = {
            refreshBlocked.countDown()
            releaseRefresh.await(10, TimeUnit.SECONDS)
        }
        prefs.writeAsync { controls.refreshAll() }
        try {
            assertTrue(refreshBlocked.await(5, TimeUnit.SECONDS))

            controls.setTopBrightness(65, temporary = false)

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (backend.brightnessWrites.size < 2 && System.nanoTime() < deadline) Thread.sleep(5)
            assertEquals(1L, releaseRefresh.count)
            assertEquals(listOf(Triple(Thor.TOP_DISPLAY, 0.65f, true), Triple(Thor.TOP_DISPLAY, 0.65f, false)), backend.brightnessWrites.toList())
        } finally {
            platform.onWifiQuery = {}
            releaseRefresh.countDown()
        }
    }

    @Test
    fun `brightness suppresses self-echo within 250 ms and tracks adjustedBrightness live on display 0`() {
        val platform = FakePlatform()
        val backend = FakeBackend()
        val prefs = newPrefs()
        var now = 1000L
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { now }, brightnessExecutor = { it.run() })

        controls.setTopBrightness(40, temporary = false)
        platform.brightnessInfo[Thor.TOP_DISPLAY] = DisplayBrightnessInfo(
            brightness = 0.4f,
            min = 0f,
            max = 1f,
            adjustedBrightness = 0.75f,
        )

        fun outsideChanges() = PanelEvents.all().count { it.kind == "Top brightness" && it.detail.endsWith("changed outside the panel") }
        val outsideBefore = outsideChanges()

        // Within 250 ms grace -> ignored.
        now = 1200L
        controls.onExternalDisplayBrightnessChanged(Thor.TOP_DISPLAY)
        assertEquals(40, controls.state.value.topBrightness)
        assertEquals(outsideBefore, outsideChanges())

        // Past 250 ms grace -> live adjustedBrightness (75%) is reflected and recorded.
        now = 1260L
        controls.onExternalDisplayBrightnessChanged(Thor.TOP_DISPLAY)
        assertEquals(75, controls.state.value.topBrightness)
        assertEquals(outsideBefore + 1, outsideChanges())

        // Brightness changed while panel was closed is detected and logged on refreshAll (panel open).
        now = 2000L
        platform.brightnessInfo[Thor.TOP_DISPLAY] = DisplayBrightnessInfo(
            brightness = 0.25f,
            min = 0f,
            max = 1f,
            adjustedBrightness = 0.25f,
        )
        controls.refreshAll(includePrivilegedCast = false)
        assertEquals(25, controls.state.value.topBrightness)
        assertEquals(
            "25 %, changed outside the panel",
            PanelEvents.all().last { it.kind == "Top brightness" }.detail,
        )
    }

    private fun FakePlatform.bottomVolume() = getIntSetting(SettingsNamespace.SYSTEM, ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL, -1)

    @Test
    fun `a volume step moves both screens while they go together, also in a new process`() {
        val platform = FakePlatform()
        val prefs = newPrefs()
        fun controls() = ThorSystemControls(platform, FakeBackend(), prefs, clockMs = { 1_000L }, brightnessExecutor = Executor { it.run() })
        controls().setDualVolume(60)
        assertEquals(9 to 9, platform.currentMusicVolume to platform.bottomVolume())

        val controls = controls()
        val steps = mutableListOf<Pair<VolumeStep, Int>>()
        controls.stepVolume(1) { screen, level -> steps += screen to level }
        assertEquals(10 to 10, platform.currentMusicVolume to platform.bottomVolume())
        repeat(2) { controls.stepVolume(-1) { screen, level -> steps += screen to level } }
        assertEquals(8 to 8, platform.currentMusicVolume to platform.bottomVolume())
        assertEquals(listOf(VolumeStep.BOTH to 67, VolumeStep.BOTH to 60, VolumeStep.BOTH to 53), steps)
        assertTrue(controls.state.value.isDualVolumeActive)
    }

    @Test
    fun `a volume step is left to Android once a volume key moved the top screen away`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(60)
        platform.currentMusicVolume = 3
        val steps = mutableListOf<VolumeStep>()
        controls.stepVolume(1) { screen, _ -> steps += screen }
        assertEquals(listOf(VolumeStep.TOP), steps)
        assertEquals(3 to 9, platform.currentMusicVolume to platform.bottomVolume())
        assertFalse(controls.state.value.isDualVolumeActive)
    }

    @Test
    fun `a volume step changes the bottom screen while it is the only one on`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(60)
        controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
        val steps = mutableListOf<Pair<VolumeStep, Int>>()
        controls.stepVolume(1) { screen, level -> steps += screen to level }
        assertEquals(listOf(VolumeStep.BOTTOM to 67), steps)
        assertEquals(9 to 10, platform.currentMusicVolume to platform.bottomVolume())
    }

    /** The bottom screen's write goes through root, so presses can come in faster than it lands. */
    @Test
    fun `quick volume steps add up while writes wait`() {
        val queued = ArrayDeque<Runnable>()
        val platform = FakePlatform()
        val controls = ThorSystemControls(platform, FakeBackend(), newPrefs(), clockMs = { 1_000L }, brightnessExecutor = Executor { queued.add(it) })
        controls.setDualVolume(20)
        while (queued.isNotEmpty()) queued.removeFirst().run()
        repeat(3) { controls.stepVolume(1) { _, _ -> } }
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals(6 to 6, platform.currentMusicVolume to platform.bottomVolume())
    }

    @Test
    fun `dual volume links both streams and individual or external change unlinks`() {
        val (controls, platform, _) = newFixture()

        controls.setDualVolume(60)
        assertTrue(controls.state.value.isDualVolumeActive)
        assertEquals(60, controls.state.value.primaryVolume)
        assertEquals(60, controls.state.value.secondaryVolume)
        assertEquals(9, platform.currentMusicVolume)

        // The echo of the Both slider's own write leaves both screens on the dual level: dual stays active.
        controls.onExternalVolumeChanged()
        assertTrue(controls.state.value.isDualVolumeActive)
        assertEquals(60, controls.state.value.primaryVolume)

        // A real outside change (volume keys) moves one screen off the dual level: dual turns off.
        platform.currentMusicVolume = 3
        controls.onExternalVolumeChanged()
        assertFalse(controls.state.value.isDualVolumeActive)
        assertEquals(20, controls.state.value.primaryVolume)
    }

    @Test
    fun `stock lights writes both targeted SystemUI broadcast and joystick_light_enabled`() {
        val (controls, platform, _) = newFixture()

        controls.setStockLightsEnabled(false)
        assertEquals(
            Triple(
                ThorSystemControls.ACTION_LIGHT_ADJ,
                ThorSystemControls.PACKAGE_SYSTEMUI,
                ThorSystemControls.EXTRA_IS_SHOW to false,
            ),
            platform.broadcasts.last(),
        )
        assertEquals("0,0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_JOYSTICK_LIGHT_ENABLED])

        controls.setStockLightsEnabled(true)
        assertEquals("1,1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_JOYSTICK_LIGHT_ENABLED])
        assertTrue(controls.state.value.stockLightsOn)

        // Live system property takes precedence on read.
        platform.props[ThorSystemControls.PROP_LIGHT_CURR_IS_SHOW] = "0"
        assertFalse(controls.readStockLightsEnabled())
    }

    @Test
    fun `charging separation saves and restores 9V power limit unless manually overridden`() {
        val (controls, platform, _) = newFixture()
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT] = "1"

        // Enable -> forces 0 (9V) and saves previous 1 (5V).
        controls.setChargingSeparation(true)
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT])

        // Disable -> restores 1 (5V).
        controls.setChargingSeparation(false)
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT])

        // Enable again, then user manually changes power limit -> pending restore is cancelled.
        controls.setChargingSeparation(true)
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT])
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT] = "2"
        controls.onExternalChargingPowerLimitChanged()

        controls.setChargingSeparation(false)
        assertEquals("2", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT])
    }

    @Test
    fun `controller style writes all three ABXY settings keys`() {
        val (controls, platform, _) = newFixture()

        controls.setControllerStyle(ControllerStyle.XBOX)
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_TEMP_ABXY_LAYOUT_MODE])
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_FLIP_BUTTON_LAYOUT])
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_NO_CREATE_GAMEPAD_BUTTON_LAYOUT])

        controls.setControllerStyle(ControllerStyle.DISABLED)
        assertEquals("2", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_TEMP_ABXY_LAYOUT_MODE])
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_FLIP_BUTTON_LAYOUT])
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_NO_CREATE_GAMEPAD_BUTTON_LAYOUT])
    }

    @Test
    fun `clearMemory skips foreground, system, home, and protected packages`() {
        val (controls, platform, backend) = newFixture()
        platform.processes = listOf(
            RunningAppProcess("com.game.active", ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND, false),
            RunningAppProcess("com.android.systemui", ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED, false),
            RunningAppProcess("fi.voima.thor", ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED, false),
            RunningAppProcess("com.custom.launcher", ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED, false),
            RunningAppProcess("com.odin.mapping", ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED, false),
            RunningAppProcess("com.sys.service", ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED, true),
            RunningAppProcess("com.user.background1", ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED, false),
            RunningAppProcess("com.user.background2", ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE, false),
        )

        val result = controls.clearMemory()
        assertEquals(2, result.killedCount)
        assertEquals("6.4 GB", result.availableRamGbFormatted)
        assertEquals(listOf("com.user.background1", "com.user.background2"), platform.killedBgPackages)
        assertEquals(listOf("com.user.background1", "com.user.background2"), backend.forceStopped)
    }

    @Test
    fun `connectivity, screen cast settle window, and remaining Thor toggles work cleanly`() {
        val platform = FakePlatform()
        val backend = FakeBackend()
        val prefs = newPrefs()
        var now = 2000L
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { now })

        controls.setWifiEnabled(true)
        assertEquals(true, backend.wifiBackendValue)
        controls.setBluetoothEnabled(true)
        assertEquals(true, backend.btBackendValue)
        controls.setDoNotDisturb(true)
        assertEquals(true, backend.dndBackendValue)
        controls.setAirplaneMode(true)
        assertEquals(true, backend.airplaneBackendValue)

        // Screen cast disconnect suppresses active reads for 350 ms.
        backend.castInfo = ScreenCastInfo(active = true, deviceName = "Living Room TV")
        assertTrue(controls.readScreenCastInfo().active)
        controls.disconnectScreenCast()
        assertTrue(platform.mediaRouterUnselected)
        assertTrue(backend.castDisconnected)
        now = 2300L
        assertFalse(controls.readScreenCastInfo().active)
        now = 2400L
        assertTrue(controls.readScreenCastInfo().active)

        // Remaining Thor toggles + actions.
        controls.setVibrationEnabled(false)
        controls.setForceLandscape(false)
        controls.setTriggerMode(TriggerMode.ANALOG)
        controls.setChargeLimit80(true)
        controls.setGamepadMouseMode(true)
        controls.setKeyMapperEnabled(false)
        controls.setKeepScreenOn(true)
        controls.setPreventAccidentalHome(false)
        assertEquals(1, controls.swapScreens(setOf("com.example.frontend")))
        assertEquals(setOf("com.example.frontend"), backend.swapStay)
        assertEquals(3, controls.clearAllTasks())

        assertFalse(controls.state.value.vibrationEnabled)
        assertFalse(controls.state.value.forceLandscape)
        assertEquals(TriggerMode.ANALOG, controls.state.value.triggerMode)
        assertTrue(controls.state.value.chargeLimit80)
        assertTrue(controls.state.value.gamepadMouseMode)
        assertFalse(controls.state.value.keyMapperEnabled)
        assertTrue(controls.state.value.keepScreenOn)
        assertFalse(controls.state.value.preventAccidentalHome)
        assertTrue(backend.swapCalled)
        assertTrue(backend.clearRecentCalled)
    }

    @Test
    fun `a tap that is refused shows what the Thor really does`() {
        val (controls, platform, backend) = newFixture()
        val key = SettingsNamespace.SYSTEM to ThorSystemControls.KEY_KEEP_SCREEN_ON
        assertTrue(controls.setKeepScreenOn(false))
        platform.settings[key] = "1"
        platform.refused = setOf(key.second)
        backend.refused = platform.refused
        assertFalse(controls.setKeepScreenOn(false))
        assertTrue(controls.state.value.keepScreenOn)
    }

    @Test
    fun `ultra black follows the driver and only counts as changed when it reads back`() {
        val (controls, platform, backend) = newFixture()
        backend.onShell = { platform.ultraBlack = it == "echo 0x1 > ${ThorSystemControls.NODE_ULTRA_BLACK}" }
        assertTrue(controls.setUltraBlack(true))
        assertTrue(controls.state.value.ultraBlack)
        assertTrue(controls.setUltraBlack(false))
        assertFalse(controls.state.value.ultraBlack)

        platform.ultraBlack = true
        controls.refreshUltraBlack()
        assertTrue(controls.state.value.ultraBlack)
        platform.ultraBlack = false
        controls.refreshAll()
        assertFalse(controls.state.value.ultraBlack)

        backend.onShell = {}
        assertFalse(controls.setUltraBlack(true))
        assertFalse(controls.state.value.ultraBlack)
    }

    @Test
    fun `host panel contracts install and uninstall cleanly`() {
        val power = object : PowerPanelDelegate {
            override val performanceOptions = listOf(PerformanceOption(1, "Auto"))
            override val performanceMode = MutableStateFlow(1)
            override val fanMode = MutableStateFlow(4)
            override val fanSpeed = MutableStateFlow(50)
            override fun setPerformanceMode(mode: Int) { performanceMode.value = mode }
            override fun setFanMode(mode: Int) { fanMode.value = mode }
            override fun setCustomFanSpeed(speed: Int) { fanSpeed.value = speed }
        }
        PowerPanelContract.install(power)
        assertSame(power, PowerPanelContract.delegate)
        PowerPanelContract.uninstall(power)
        assertNull(PowerPanelContract.delegate)

        val replay = object : ReplayPanelDelegate {
            override val tile = MutableStateFlow(ReplayTileState("Instant Replay", false))
            override val enabled = MutableStateFlow(false)
            override val saveOptions = MutableStateFlow(listOf(ReplaySaveOption(0, "Save last 30 s")))
            override val defaultOption = MutableStateFlow(0)
            override val messages: Flow<String> = emptyFlow()
            override fun press() = Unit
            override fun save(optionId: Int) = Unit
            override fun setEnabled(enabled: Boolean) { this.enabled.value = enabled }
        }
        ReplayPanelContract.install(replay)
        assertSame(replay, ReplayPanelContract.delegate)
        ReplayPanelContract.uninstall(replay)
        assertNull(ReplayPanelContract.delegate)

        val lights = object : LightsPanelDelegate {
            override val state = MutableStateFlow(LightsPanelState("Lights off", false, 50, LightDot(0, 0), emptyList(), null))
            override val messages: Flow<String> = emptyFlow()
            override fun setSticks(on: Boolean) = Unit
            override fun setBrightness(percent: Int) = Unit
            override fun pick(chipId: String) = Unit
            override fun openApp() = false
            override fun refresh() = Unit
        }
        LightsPanelContract.install(lights)
        assertSame(lights, LightsPanelContract.delegate)
        LightsPanelContract.uninstall(lights)
        assertNull(LightsPanelContract.delegate)

        val hostTiles = object : HostTilesDelegate {
            override val tiles = MutableStateFlow(mapOf(HostTileId.SLEEP to HostTileState(false, "Sleep now")))
            override val messages: Flow<String> = emptyFlow()
            override fun press(id: HostTileId) = Unit
            override fun refresh() = Unit
        }
        HostTilesContract.install(hostTiles)
        assertSame(hostTiles, HostTilesContract.delegate)
        HostTilesContract.uninstall(hostTiles)
        assertNull(HostTilesContract.delegate)
    }

    @Test
    fun `system-wide mic mute uses sensor privacy when available and falls back to AudioManager`() {
        val (controls, platform, backend) = newFixture()
        assertFalse(controls.state.value.micMuted)

        // Primary path: SensorPrivacy succeeds; AudioManager is not latched so Quick Settings unmute stays in sync.
        controls.setMicrophoneMuted(true)
        assertTrue(controls.state.value.micMuted)
        assertEquals(listOf(true), backend.micBackendWrites)
        assertEquals(emptyList<Boolean>(), platform.micMutedDirectWrites)

        // A refresh that skips the slow read keeps what is known.
        controls.refreshAll(includePrivilegedCast = false, includePrivilegedMic = false)
        assertTrue(controls.state.value.micMuted)

        // External unmute via Android Quick Settings (SensorPrivacy disabled) is reflected on refresh.
        backend.micBackendMuted = false
        controls.refreshAll()
        assertFalse(controls.state.value.micMuted)

        // External mute via another app (AudioManager) is picked up on ACTION_MICROPHONE_MUTE_CHANGED.
        platform.micMutedDirect = true
        controls.onExternalMicrophoneMuteChanged()
        assertTrue(controls.state.value.micMuted)

        // Unmuting from panel clears both SensorPrivacy and AudioManager mute.
        controls.setMicrophoneMuted(false)
        assertFalse(controls.state.value.micMuted)
        assertEquals(listOf(true, false), backend.micBackendWrites)
        assertEquals(listOf(false), platform.micMutedDirectWrites)
        assertEquals(false, platform.micMutedDirect)

        // Fallback when SensorPrivacy backend is unavailable: writes directly to AudioManager.
        backend.micBackendAvailable = false
        controls.setMicrophoneMuted(true)
        assertTrue(controls.state.value.micMuted)
        assertEquals(true, platform.micMutedDirect)
        assertEquals(listOf(false, true), platform.micMutedDirectWrites)
    }

    @Test
    fun `parseSensorPrivacyMicMuted handles Android 13 state_type and Android 12 is_enabled dumps`() {
        val android13Enabled = """
            users={
              user={
                user_id=0
                toggles={
                  sensor=1
                  scopes={
                    toggle_type=1
                    state_type=1
                    last_change=1700000000000
                  }
                }
              }
            }
        """.trimIndent()
        assertEquals(true, RootShellControlBackend.parseSensorPrivacyMicMuted(android13Enabled))

        val android13Disabled = android13Enabled.replace("state_type=1", "state_type=2")
        assertEquals(false, RootShellControlBackend.parseSensorPrivacyMicMuted(android13Disabled))

        val android12Enabled = """
            users {
              user_id: 0
              toggles {
                sensor: MICROPHONE
                is_enabled: true
              }
            }
        """.trimIndent()
        assertEquals(true, RootShellControlBackend.parseSensorPrivacyMicMuted(android12Enabled))

        val noMicEntryYet = """
            users={
              user={
                user_id=0
              }
            }
        """.trimIndent()
        assertEquals(false, RootShellControlBackend.parseSensorPrivacyMicMuted(noMicEntryYet))

        assertNull(RootShellControlBackend.parseSensorPrivacyMicMuted(""))
        assertNull(RootShellControlBackend.parseSensorPrivacyMicMuted("service not found"))
    }

    @Test
    fun `volume drag coalesces intermediate steps and single output overrides dual`() {
        val queued = ArrayDeque<Runnable>()
        val platform = FakePlatform()
        val backend = FakeBackend()
        val prefs = newPrefs()
        val controls = ThorSystemControls(
            platform = platform,
            backend = backend,
            prefs = prefs,
            clockMs = { 1_000L },
            brightnessExecutor = Executor { queued.add(it) },
        )

        // Rapid dual drag while executor is stalled: intermediate steps must coalesce.
        controls.setDualVolume(20, temporary = true)
        controls.setDualVolume(40, temporary = true)
        controls.setDualVolume(60, temporary = true)
        // Before draining, a single-output gesture on Top overrides the pending Dual write for Top.
        controls.setPrimaryVolume(80, temporary = false)

        while (queued.isNotEmpty()) queued.removeFirst().run()

        // Top received the final 80% step (12/15), Bottom received the coalesced 60% step (9/15).
        assertEquals(ThorSystemControls.percentToStep(80, 0, 15), platform.currentMusicVolume)
        assertEquals(80, controls.state.value.primaryVolume)
        assertFalse(controls.state.value.isDualVolumeActive)
    }

    @Test
    fun `a screen without a known brightness does not stop the panel`() {
        val nan = Float.NaN
        val platform = FakePlatform()
        platform.brightnessInfo[Thor.BOTTOM_DISPLAY] = DisplayBrightnessInfo(nan, nan, nan, nan)
        val controls = ThorSystemControls(
            platform = platform,
            backend = FakeBackend(),
            prefs = newPrefs(),
            clockMs = { 1_000L },
            brightnessExecutor = Executor { it.run() },
        )
        controls.refreshAll()
        controls.onExternalDisplayBrightnessChanged(Thor.BOTTOM_DISPLAY)
        assertEquals(50, controls.state.value.bottomBrightness)
        // Once the screen is there, its own level counts.
        platform.brightnessInfo[Thor.BOTTOM_DISPLAY] = DisplayBrightnessInfo(0.4f, 0f, 1f, 0.4f)
        controls.refreshAll()
        assertEquals(40, controls.state.value.bottomBrightness)
    }

    @Test
    fun `bottom brightness failure restores measured level and emits notice`() {
        val platform = FakePlatform().apply { reflectionBrightnessSucceeds = false }
        val backend = FakeBackend().apply { brightnessWritesSucceed = false }
        platform.brightnessInfo[Thor.BOTTOM_DISPLAY] = DisplayBrightnessInfo(0.4f, 0f, 1f, 0.4f)
        val prefs = newPrefs()
        val notices = mutableListOf<String>()
        val controls = ThorSystemControls(
            platform = platform,
            backend = backend,
            prefs = prefs,
            clockMs = { 1_000L },
            brightnessExecutor = Executor { it.run() },
        ).apply { onNotice = { notices += it } }

        controls.setBottomBrightness(90, temporary = false)

        assertEquals(40, controls.state.value.bottomBrightness)
        assertFalse(controls.state.value.isDualBrightnessActive)
        assertTrue(notices.contains("Couldn't set bottom brightness"))
    }

    @Test
    fun `a change made while refreshAll reads the Thor keeps its value`() {
        val (controls, platform, _) = newFixture()
        controls.refreshAll()
        // Every refresh asks for Wi-Fi after it has read brightness and volume.
        platform.onWifiQuery = {
            platform.onWifiQuery = {}
            controls.setTopBrightness(80)
            controls.setPrimaryVolume(100)
            controls.setTouchLockOptimistic(true)
        }

        controls.refreshAll()

        assertEquals(80, controls.state.value.topBrightness)
        assertEquals(100, controls.state.value.primaryVolume)
        assertTrue(controls.state.value.touchLock)
    }

    @Test
    fun `refreshAll shows what changed outside the panel`() {
        val (controls, platform, _) = newFixture()
        controls.refreshAll()

        platform.currentMusicVolume = 15
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_KEEP_SCREEN_ON] = "1"
        controls.refreshAll()

        assertEquals(100, controls.state.value.primaryVolume)
        assertTrue(controls.state.value.keepScreenOn)
    }
}
