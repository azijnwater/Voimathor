package fi.voima.thor.panel.controls

import android.content.SharedPreferences
import android.os.Looper
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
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
import fi.voima.thor.waitUntil
import java.time.Duration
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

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
        var availRamBytes = 6_400_000_000L
        var mediaRouterCast: ScreenCastInfo? = null
        var mediaRouterUnselected = false

        val broadcasts = mutableListOf<Triple<String, String, Pair<String, Boolean>>>()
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
            beforeIntWrite(key)
            settings[namespace to key] = value.toString()
            return true
        }
        var beforeIntWrite: (String) -> Unit = {}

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
        /** Like Android's: a volume of 0 counts as muted, with nothing kept. */
        override fun setMusicVolume(step: Int) {
            currentMusicVolume = step
            mutedByAndroid = if (step == 0) 0 else null
        }
        var mutedByAndroid: Int? = null
        override fun unmuteMusic(): Boolean {
            currentMusicVolume = mutedByAndroid ?: return false
            mutedByAndroid = null
            return true
        }
        override fun muteMusic() {
            if (mutedByAndroid != null) return
            mutedByAndroid = currentMusicVolume
            currentMusicVolume = 0
        }
        /** AYN's settings app sets the volume it just heard, a moment later. Android's mute then has nothing left to give back. */
        fun aynAnswers(heard: Int = currentMusicVolume) = setMusicVolume(heard)
        var output = 1
        override fun getMusicOutputs(): Set<Int> = setOf(output)
        /** Each output has its own volume, and a mute stays on when another one comes into use. */
        fun useOutput(id: Int, volume: Int) {
            output = id
            if (mutedByAndroid == null) currentMusicVolume = volume else mutedByAndroid = volume
        }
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
        override fun setBluetoothEnabledDirect(enabled: Boolean): Boolean { btDirectAsked = true; return btDirectSuccess }
        var btDirectAsked = false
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
        override fun getAvailableRamBytes(): Long = availRamBytes
    }

    private class FakeBackend : PrivilegedControlBackend {
        val props = mutableMapOf<String, String>()
        // displayId, linear, temporary
        val brightnessWrites: MutableList<Triple<Int, Float, Boolean>> = Collections.synchronizedList(mutableListOf())
        var brightnessInfoReads = 0
        var backgroundApps = 0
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
        var onPin: (Int) -> Unit = {}
        override fun setImePinMode(mode: Int): Boolean { currentImePinMode = mode; onPin(mode); return true }
        override fun swapDisplayTasks(stay: Set<String>): Int { swapCalled = true; swapStay = stay; return 1 }
        override fun clearRecentTasks(): Int { clearRecentCalled = true; return 3 }
        override fun closeBackgroundApps(): Int = backgroundApps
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
        override fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean, onSaved: (Result<SavedScreenshot>) -> Unit) = Unit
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
    fun `only LineageOS has its own key for the screens`() {
        val key = SettingsNamespace.SECURE to ThorSystemControls.KEY_LINEAGE_SCREEN_MODE
        val aynKey = SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE
        val (stock, stockPlatform) = newFixture()
        assertTrue(stock.setDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY))
        assertFalse(key in stockPlatform.settings)
        assertEquals("1", stockPlatform.settings[aynKey])

        val own = Thor.lineage
        ShadowBuild.setModel("Thor")
        ShadowBuild.setSystemOnChipModel(ThorModel.THOR.soc)
        Thor.lineage = lazyOf(true)
        try {
            val (controls, platform) = newFixture()
            for ((mode, value) in listOf(ThorSystemControls.DISPLAY_MODE_TOP_ONLY to "2", ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY to "1", ThorSystemControls.DISPLAY_MODE_DUAL to "0")) {
                assertTrue(controls.setDisplayMode(mode))
                assertEquals(value, platform.settings[key])
                assertEquals(mode, controls.state.value.displayMode)
            }
            assertFalse(aynKey in platform.settings)
        } finally {
            Thor.lineage = own
        }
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
    fun `the controls go to the other screen, from Auto to the one not in use`() {
        val (controls, platform, _) = newFixture()
        fun lock() = platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK]
        assertEquals(ThorSystemControls.FOCUS_LOCK_BOTTOM, controls.switchFocus { Thor.TOP_DISPLAY })
        assertEquals("2", lock())
        assertEquals(ThorSystemControls.FOCUS_LOCK_TOP, controls.switchFocus { error("not on Auto") })
        assertEquals("1", lock())

        // AYN's own panel put it back on Auto with ours closed.
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = "0"
        assertEquals(ThorSystemControls.FOCUS_LOCK_TOP, controls.switchFocus { Thor.BOTTOM_DISPLAY })

        controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY)
        assertNull("one screen has no other", controls.switchFocus { Thor.TOP_DISPLAY })
    }

    @Test
    fun `back on both screens the keyboard is pinned once the display mode says so`() {
        // Firmware 492 pins it only while both screens are on.
        val mode = ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE
        val order = mutableListOf<String>()
        val backend = FakeBackend().apply { currentImePinMode = 2 }
        val platform = FakePlatform()
        val controls = ThorSystemControls(platform, backend, newPrefs(), clockMs = { 1000L })
        controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY)
        platform.beforeIntWrite = { if (it == mode) order += "mode" }
        backend.onPin = { order += "pin $it" }

        platform.refused = setOf(mode)
        backend.refused = setOf(mode)
        assertFalse(controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_DUAL))
        assertEquals("Nothing to pin while one screen is still off", emptyList<String>(), order)

        platform.refused = emptySet()
        backend.refused = emptySet()
        assertTrue(controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_DUAL))
        assertEquals(listOf("mode", "pin 2"), order)
    }

    @Test
    fun `a bottom screen that went off unused feels a touch and gives back everything`() {
        val (controls, _, backend) = newFixture()
        fun touch() = backend.props[ThorSystemControls.PROP_TEMP_DISABLED_TOUCH]
        controls.setFocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM)

        assertTrue(controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY, unused = true))
        assertTrue(controls.state.value.bottomUnused)
        assertEquals(ThorSystemControls.TOUCH_ENABLE_BOTH, touch())

        assertTrue(controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_DUAL))
        assertFalse(controls.state.value.bottomUnused)
        assertEquals(ThorSystemControls.FOCUS_LOCK_BOTTOM, controls.state.value.focusLock)

        assertTrue(controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY))
        assertFalse("the player turned it off", controls.state.value.bottomUnused)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, touch())
    }

    @Test
    fun `the touch lock outlives a bottom screen that went off unused`() {
        val (controls, _, backend) = newFixture()
        fun touch() = backend.props[ThorSystemControls.PROP_TEMP_DISABLED_TOUCH]
        controls.setTouchLock(true)
        // The open panel lifts it.
        controls.touchLockBypassActive = true
        backend.props[ThorSystemControls.PROP_TEMP_DISABLED_TOUCH] = ThorSystemControls.TOUCH_ENABLE_BOTH

        assertTrue(controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY, unused = true))
        controls.touchLockBypassActive = false
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, touch())
        // Voimathor hears of its own change too.
        controls.onExternalDisplayModeChanged()
        controls.refreshAll()
        assertTrue(controls.state.value.bottomUnused)

        assertTrue(controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_DUAL))
        assertTrue(controls.state.value.touchLock)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, touch())
    }

    @Test
    fun `both screens turned on elsewhere end the unused bottom screen`() {
        val (controls, platform, _) = newFixture()
        controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_TOP_ONLY, unused = true)
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE] = "0"
        controls.onExternalDisplayModeChanged()
        assertFalse(controls.state.value.bottomUnused)
    }

    @Test
    fun `a wipe with one screen on still gives back focus lock, key focus and IME pin mode`() {
        val backend = FakeBackend().apply { currentImePinMode = 2 }
        val prefs = newPrefs()
        val controls = ThorSystemControls(FakePlatform(), backend, prefs, clockMs = { 1000L })
        controls.setFocusLock(ThorSystemControls.FOCUS_LOCK_TOP, systemKeyFocusLock = 1)
        controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
        assertEquals(0, backend.currentImePinMode)

        prefs.clearAll()

        assertTrue(controls.setDisplayMode(ThorSystemControls.DISPLAY_MODE_DUAL))
        assertEquals(ThorSystemControls.FOCUS_LOCK_TOP, controls.state.value.focusLock)
        assertEquals(1, controls.state.value.systemKeyFocusLock)
        assertEquals(2, backend.currentImePinMode)
    }

    @Test
    fun `a wipe before the keyboard pin came back after unlock still gives it back`() {
        val backend = FakeBackend().apply { currentImePinMode = 1 }
        val prefs = newPrefs()
        val controls = ThorSystemControls(FakePlatform(), backend, prefs, clockMs = { 1000L })
        controls.saveAndClearImePinForLockOrShutdown(bootCount = 5)
        assertEquals(0, backend.currentImePinMode)

        prefs.clearAll()

        controls.restoreImePinOnUnlock(bootCount = 5)
        assertEquals(1, backend.currentImePinMode)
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

            waitUntil("both writes", seconds = 5) { backend.brightnessWrites.size >= 2 }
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

    private fun FakePlatform.steps() = currentMusicVolume to bottomVolume()

    @Test
    fun `a volume step moves both linked screens, also in a new process`() {
        val platform = FakePlatform()
        val prefs = newPrefs()
        fun controls() = ThorSystemControls(platform, FakeBackend(), prefs, clockMs = { 1_000L }, brightnessExecutor = Executor { it.run() })
        controls().run { setPrimaryVolume(60); linkVolumes(true) }
        assertEquals("linking gives the bottom screen the top one's volume", 9 to 9, platform.steps())

        val controls = controls()
        val steps = mutableListOf<Pair<VolumeStep, Int>>()
        controls.stepVolume(1) { screen, level -> steps += screen to level }
        assertEquals(10 to 10, platform.steps())
        repeat(2) { controls.stepVolume(-1) { screen, level -> steps += screen to level } }
        assertEquals(8 to 8, platform.steps())
        assertEquals(listOf(VolumeStep.BOTH to 67, VolumeStep.BOTH to 60, VolumeStep.BOTH to 53), steps)
    }

    @Test
    fun `without the link a volume step is Android's, also after the slider for both`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(60)
        val steps = mutableListOf<VolumeStep>()
        controls.stepVolume(1) { screen, _ -> steps += screen }
        assertEquals(listOf(VolumeStep.TOP), steps)
        assertEquals(9 to 9, platform.steps())
    }

    @Test
    fun `linked screens follow each other whatever changes one of them`() {
        val (controls, platform, _) = newFixture()
        controls.linkVolumes(true)
        for (step in listOf(3, 4, 5, 0, 7)) {
            platform.currentMusicVolume = step
            controls.onExternalVolumeChanged()
            assertEquals("a volume key", step to step, platform.steps())
        }
        platform.putIntSettingDirect(SettingsNamespace.SYSTEM, ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL, 12)
        controls.onExternalVolumeChanged()
        assertEquals("the bottom screen, by another app", 12 to 12, platform.steps())

        controls.linkVolumes(false)
        platform.currentMusicVolume = 10
        controls.onExternalVolumeChanged()
        assertEquals(10 to 12, platform.steps())
    }

    @Test
    fun `a slider moves only its own linked screen, and the next volume key lines them up`() {
        val platform = FakePlatform()
        val prefs = newPrefs()
        var now = 1_000L
        fun controls() = ThorSystemControls(platform, FakeBackend(), prefs, clockMs = { now }, brightnessExecutor = Executor { it.run() })
        var controls = controls()
        platform.currentMusicVolume = 9
        controls.linkVolumes(true)
        assertEquals(9 to 9, platform.steps())
        controls.setSecondaryVolume(20)
        controls.onExternalVolumeChanged()
        assertEquals("the bottom slider", 9 to 3, platform.steps())
        controls.setPrimaryVolume(40)
        controls.onExternalVolumeChanged()
        assertEquals("the top slider", 6 to 3, platform.steps())
        platform.currentMusicVolume = 7
        controls.onExternalVolumeChanged()
        assertEquals("AYN's answer to the slider", 7 to 3, platform.steps())

        now += 1_000
        controls = controls()
        controls.learnVolumes()
        controls.onExternalVolumeChanged()
        assertEquals("a new process leaves them apart", 7 to 3, platform.steps())
        platform.currentMusicVolume = 8
        controls.onExternalVolumeChanged()
        assertEquals("a volume key", 8 to 8, platform.steps())

        controls.setSecondaryVolume(20)
        controls.stepVolume(1) { _, _ -> }
        assertEquals("a shortcut", 9 to 9, platform.steps())
    }

    @Test
    fun `a volume key pressed while a linked write waits is not lost`() {
        val queued = ArrayDeque<Runnable>()
        val platform = FakePlatform()
        val controls = ThorSystemControls(platform, FakeBackend(), newPrefs(), clockMs = { 1_000L }, brightnessExecutor = Executor { queued.add(it) })
        fun settle() { while (queued.isNotEmpty()) queued.removeFirst().run() }
        platform.currentMusicVolume = 5
        controls.linkVolumes(true)
        settle()
        platform.currentMusicVolume = 6
        controls.onExternalVolumeChanged()
        platform.currentMusicVolume = 7
        controls.onExternalVolumeChanged()
        settle()
        assertEquals(7 to 7, platform.steps())
    }

    @Test
    fun `mute and its end keep linked screens together`() {
        val (controls, platform, _) = newFixture()
        platform.currentMusicVolume = 9
        controls.linkVolumes(true)
        controls.toggleMuteAll()
        controls.onExternalVolumeChanged()
        assertEquals(0 to 0, platform.steps())
        controls.toggleMuteAll()
        controls.onExternalVolumeChanged()
        assertEquals(9 to 9, platform.steps())
        for ((speaker, silent) in listOf(VolumeStep.TOP to (0 to 9), VolumeStep.BOTTOM to (9 to 0), VolumeStep.BOTH to (0 to 0))) {
            controls.toggleMute(speaker)
            controls.onExternalVolumeChanged()
            assertEquals("$speaker", silent, platform.steps())
            controls.toggleMute(speaker)
            controls.onExternalVolumeChanged()
            assertEquals("$speaker", 9 to 9, platform.steps())
        }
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
        controls.linkVolumes(true)
        controls.setDualVolume(20)
        while (queued.isNotEmpty()) queued.removeFirst().run()
        repeat(3) { controls.stepVolume(1) { _, _ -> } }
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals(6 to 6, platform.currentMusicVolume to platform.bottomVolume())
    }

    @Test
    fun `the slider for both sets both, until one of them changes`() {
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

    private val directPowerKey = SettingsNamespace.SYSTEM to ThorSystemControls.KEY_IS_CHARGING_SEPARATION
    private val powerLevelKey = SettingsNamespace.SYSTEM to ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT

    @Test
    fun `9V picked after the switch went off outside is kept`() {
        val (controls, platform, _) = newFixture()
        platform.settings[powerLevelKey] = "1"
        controls.setChargingSeparation(true)

        // In AYN's settings: off, another level, then 9V.
        platform.settings[directPowerKey] = "0"
        controls.refreshThorSettings()
        for (level in listOf("2", "0")) {
            platform.settings[powerLevelKey] = level
            controls.onExternalChargingPowerLimitChanged()
        }

        controls.setChargingSeparation(true)
        controls.setChargingSeparation(false)
        assertEquals("0", platform.settings[powerLevelKey])
    }

    @Test
    fun `turning it on raises the power level also after it went off outside with the panel closed`() {
        val (controls, platform, _) = newFixture()
        platform.settings[powerLevelKey] = "1"
        controls.setChargingSeparation(true)
        platform.settings[directPowerKey] = "0"
        platform.settings[powerLevelKey] = "1"
        controls.onExternalChargingPowerLimitChanged()

        controls.setChargingSeparation(true)
        assertEquals("0", platform.settings[powerLevelKey])
        controls.setChargingSeparation(false)
        assertEquals("1", platform.settings[powerLevelKey])
    }

    @Test
    fun `a power level picked while nothing listened is kept`() {
        val (controls, platform, _) = newFixture()
        platform.settings[powerLevelKey] = "1"
        controls.setChargingSeparation(true)
        platform.settings[powerLevelKey] = "2"

        controls.setChargingSeparation(false)
        assertEquals("2", platform.settings[powerLevelKey])
    }

    @Test
    fun `the power level comes back when the lid had the switch off in between`() {
        val (controls, platform, _) = newFixture()
        platform.settings[powerLevelKey] = "1"
        controls.setChargingSeparation(true)
        platform.settings[directPowerKey] = "0"
        controls.refreshThorSettings()

        controls.setChargingSeparation(true)
        controls.setChargingSeparation(false)
        assertEquals("1", platform.settings[powerLevelKey])
    }

    @Test
    fun `the saved power level and its flag are stored in one edit`() {
        val platform = FakePlatform()
        val prefs = newPrefs()
        val controls = ThorSystemControls(platform, FakeBackend(), prefs, clockMs = { 1000L })
        platform.settings[powerLevelKey] = "1"
        val before = prefs.revision.value

        controls.setChargingSeparation(true)
        assertEquals(1, prefs.savedChargingPowerLimit)
        assertTrue(prefs.chargingSeparation9vOverrideActive)
        assertEquals(before + 1, prefs.revision.value)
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
    fun `clearMemory reports the closed apps, and a failure as one`() {
        val (controls, _, backend) = newFixture()
        backend.backgroundApps = 2
        assertEquals(ClearMemoryResult(killedCount = 2, availableRamGbFormatted = "6.4 GB"), controls.clearMemory())
        backend.backgroundApps = -1
        assertEquals(-1, controls.clearMemory().killedCount)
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
            controls.setTouchLock(true)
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

    private fun ThorSystemControls.volumes() = state.value.let { Triple(it.primaryVolume, it.secondaryVolume, it.isDualVolumeActive) }

    @Test
    fun `a tap on a speaker mutes that slider and the next one gives its volume back`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(40)
        controls.setSecondaryVolume(80)

        controls.toggleMute(VolumeStep.TOP)
        assertEquals(0 to 12, platform.currentMusicVolume to platform.bottomVolume())
        controls.toggleMute(VolumeStep.BOTTOM)
        assertEquals(0 to 0, platform.currentMusicVolume to platform.bottomVolume())
        controls.toggleMute(VolumeStep.TOP)
        assertEquals(6 to 0, platform.currentMusicVolume to platform.bottomVolume())
        controls.toggleMute(VolumeStep.BOTTOM)
        assertEquals(Triple(40, 80, false), controls.volumes())
    }

    @Test
    fun `the speaker of both screens gives each its own volume back`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(60)
        controls.toggleMute(VolumeStep.BOTH)
        controls.onExternalVolumeChanged()
        assertEquals(0 to 0, platform.currentMusicVolume to platform.bottomVolume())
        controls.toggleMute(VolumeStep.BOTH)
        assertEquals("still together", Triple(60, 60, true), controls.volumes())

        controls.setPrimaryVolume(40)
        controls.setSecondaryVolume(80)
        controls.toggleMute(VolumeStep.BOTH)
        controls.toggleMute(VolumeStep.BOTH)
        assertEquals(Triple(40, 80, false), controls.volumes())
        assertEquals(60, controls.state.value.dualVolume)

        controls.toggleMute(VolumeStep.BOTH)
        controls.toggleMute(VolumeStep.BOTTOM)
        assertEquals("one half by its own speaker", Triple(0, 80, false), controls.volumes())
    }

    @Test
    fun `hearing the top screen's volume before the bottom one is written keeps both`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(60)
        platform.beforeIntWrite = { controls.onExternalVolumeChanged() }
        controls.toggleMute(VolumeStep.BOTH)
        controls.toggleMute(VolumeStep.BOTH)
        assertEquals(Triple(60, 60, true), controls.volumes())
    }

    @Test
    fun `screens that went together do so again after one was muted`() {
        val (controls, _, _) = newFixture()
        controls.setDualVolume(60)
        controls.toggleMute(VolumeStep.BOTTOM)
        assertEquals(Triple(60, 0, false), controls.volumes())
        controls.toggleMute(VolumeStep.BOTTOM)
        assertEquals(Triple(60, 60, true), controls.volumes())
    }

    @Test
    fun `an old volume never comes back after the slider was used`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(100)
        controls.toggleMute(VolumeStep.TOP)
        controls.setPrimaryVolume(30)
        controls.setPrimaryVolume(0)
        controls.toggleMute(VolumeStep.TOP)
        assertEquals("the quietest step", 1, platform.currentMusicVolume)

        controls.setPrimaryVolume(100)
        controls.toggleMute(VolumeStep.TOP)
        platform.currentMusicVolume = 3
        controls.onExternalVolumeChanged()
        controls.setPrimaryVolume(0)
        controls.toggleMute(VolumeStep.TOP)
        assertEquals("a volume key counts too", 1, platform.currentMusicVolume)
    }

    @Test
    fun `an old volume never comes back after a change with the panel closed`() {
        val (controls, platform, _) = newFixture()
        val bottom = SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL
        controls.setDualVolume(100)
        controls.toggleMute(VolumeStep.BOTH)
        platform.currentMusicVolume = 8
        platform.settings[bottom] = "8"
        controls.refreshAll()
        platform.currentMusicVolume = 0
        platform.settings[bottom] = "0"
        controls.refreshAll()
        controls.toggleMute(VolumeStep.TOP)
        controls.toggleMute(VolumeStep.BOTTOM)
        assertEquals(1 to 1, platform.currentMusicVolume to platform.bottomVolume())
    }

    @Test
    fun `opening the panel while a mute is written keeps the volume to go back to`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(60)
        platform.beforeIntWrite = { controls.refreshAll() }
        controls.toggleMute(VolumeStep.BOTH)
        platform.beforeIntWrite = {}
        controls.onExternalVolumeChanged()
        controls.toggleMute(VolumeStep.BOTH)
        assertEquals(Triple(60, 60, true), controls.volumes())
    }

    @Test
    fun `a mute on the speakers doesn't bring their volume to headphones`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(80)
        controls.toggleMute(VolumeStep.TOP)
        platform.useOutput(2, volume = 4)
        controls.refreshAll()
        controls.toggleMute(VolumeStep.TOP)
        assertEquals("the headphones' own volume", 4, platform.currentMusicVolume)
        assertEquals(27, controls.state.value.primaryVolume)
    }

    @Test
    fun `the speaker of both screens doesn't bring the speakers' volume to headphones`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(80)
        controls.toggleMute(VolumeStep.BOTH)
        platform.useOutput(2, volume = 4)
        controls.toggleMute(VolumeStep.BOTH)
        assertEquals(4 to 12, platform.currentMusicVolume to platform.bottomVolume())
        assertEquals(Triple(27, 80, false), controls.volumes())

        controls.setPrimaryVolume(20)
        controls.setSecondaryVolume(80)
        controls.toggleMute(VolumeStep.BOTH)
        platform.useOutput(1, volume = 12)
        controls.toggleMute(VolumeStep.BOTH)
        assertEquals("never louder than what was muted", Triple(20, 80, false), controls.volumes())
        assertEquals(3, platform.currentMusicVolume)
    }

    @Test
    fun `the bottom speaker leaves headphones alone`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(80)
        controls.toggleMute(VolumeStep.BOTTOM)
        platform.useOutput(2, volume = 4)
        // Nothing told the panel yet.
        controls.toggleMute(VolumeStep.BOTTOM)
        assertEquals(4 to 12, platform.currentMusicVolume to platform.bottomVolume())
    }

    @Test
    fun `a mute remembers the volume of the output in use, also when the panel didn't hear it change`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(80)
        platform.useOutput(2, volume = 4)
        controls.toggleMute(VolumeStep.TOP)
        controls.toggleMute(VolumeStep.TOP)
        assertEquals(4, platform.currentMusicVolume)
    }

    @Test
    fun `the speakers get their volume back when headphones came and went`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(80)
        controls.toggleMute(VolumeStep.TOP)
        platform.useOutput(2, volume = 4)
        platform.useOutput(1, volume = 0)
        controls.toggleMute(VolumeStep.TOP)
        assertEquals(12, platform.currentMusicVolume)
    }

    @Test
    fun `headphones that were at 0 get the quietest step`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(80)
        controls.toggleMute(VolumeStep.TOP)
        platform.useOutput(2, volume = 0)
        controls.toggleMute(VolumeStep.TOP)
        assertEquals(1, platform.currentMusicVolume)
    }

    @Test
    fun `the speaker ends the mute of the Media Mute tile`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(40)
        platform.mutedByAndroid = 6
        platform.currentMusicVolume = 0
        controls.onExternalVolumeChanged()
        controls.toggleMute(VolumeStep.TOP)
        assertEquals(6, platform.currentMusicVolume)
        assertEquals(40, controls.state.value.primaryVolume)
    }

    @Test
    fun `the Mute shortcut silences both screens and gives each its own volume back`() {
        val (controls, platform, _) = newFixture()
        val volumes = { platform.currentMusicVolume to platform.bottomVolume() }
        for ((top, bottom) in listOf(6 to 12, 0 to 12, 6 to 0)) {
            controls.setPrimaryVolume(ThorSystemControls.stepToPercent(top, 0, 15))
            controls.setSecondaryVolume(ThorSystemControls.stepToPercent(bottom, 0, 15))
            repeat(2) {
                assertTrue(controls.toggleMuteAll())
                controls.onExternalVolumeChanged()
                assertEquals(0 to 0, volumes())
                assertFalse(controls.toggleMuteAll())
                controls.onExternalVolumeChanged()
                assertEquals(top to bottom, volumes())
            }
        }
        controls.setDualVolume(60)
        controls.toggleMuteAll()
        controls.onExternalVolumeChanged()
        controls.toggleMuteAll()
        assertEquals("still together", Triple(60, 60, true), controls.volumes())
    }

    @Test
    fun `the Mute shortcut gives the volumes back after a restart of the app`() {
        val platform = FakePlatform()
        val prefs = newPrefs()
        fun controls() = ThorSystemControls(platform, FakeBackend(), prefs, clockMs = { 1_000L }, brightnessExecutor = Executor { it.run() })
        controls().run { setPrimaryVolume(40); setSecondaryVolume(80); toggleMuteAll() }
        platform.aynAnswers()
        assertFalse(controls().toggleMuteAll())
        assertEquals(6 to 12, platform.currentMusicVolume to platform.bottomVolume())
    }

    /** The top screen's and the bottom one's, once nothing is on its way any more. */
    private fun FakePlatform.volumesLater(): Pair<Int, Int> {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return currentMusicVolume to bottomVolume()
    }

    @Test
    fun `every way out of a mute gives the top volume back when AYN's app wiped Android's`() {
        val (controls, platform, _) = newFixture()
        val both = { controls.toggleMuteAll(); Unit }
        val top = { controls.muteTop() }
        val ways = listOf<Triple<String, () -> Unit, () -> Unit>>(
            Triple("the shortcut twice", both, both),
            Triple("the shortcut and volume up", both) { controls.endMuteAll() },
            Triple("the shortcut and the slider for both", both) { controls.toggleMute(VolumeStep.BOTH) },
            Triple("the shortcut and each slider", both) { controls.toggleMute(VolumeStep.TOP); controls.toggleMute(VolumeStep.BOTTOM) },
            Triple("the tile twice, or volume up", top) { controls.unmuteTop() },
            Triple("the tile and the top slider", top) { controls.toggleMute(VolumeStep.TOP) },
            Triple("the top slider twice", { controls.toggleMute(VolumeStep.TOP) }) { controls.toggleMute(VolumeStep.TOP) },
        )
        for ((name, mute, unmute) in ways) {
            controls.setPrimaryVolume(40)
            controls.setSecondaryVolume(80)
            repeat(2) {
                mute()
                platform.aynAnswers()
                controls.onExternalVolumeChanged()
                assertEquals(name, 0, platform.currentMusicVolume)
                unmute()
                platform.aynAnswers()
                controls.onExternalVolumeChanged()
                assertEquals(name, 6 to 12, platform.volumesLater())
            }
        }
    }

    @Test
    fun `AYN's answer to a mute that has already ended doesn't win`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(60)
        controls.toggleMuteAll()
        controls.toggleMuteAll()
        platform.aynAnswers(heard = 0)
        controls.onExternalVolumeChanged()
        assertEquals(9 to 9, platform.volumesLater())
        assertEquals("still together", Triple(60, 60, true), controls.volumes())
        controls.toggleMute(VolumeStep.TOP)
        controls.toggleMute(VolumeStep.TOP)
        platform.aynAnswers(heard = 0)
        assertEquals("the slider", 9 to 9, platform.volumesLater())
        platform.aynAnswers(heard = 0)
        assertEquals("it looks only once", 0 to 9, platform.volumesLater())
    }

    @Test
    fun `a new mute right after the last one ended stays`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(40)
        controls.setSecondaryVolume(80)
        repeat(3) { controls.toggleMuteAll(); platform.aynAnswers() }
        assertEquals(0 to 0, platform.volumesLater())
        controls.toggleMuteAll()
        controls.setPrimaryVolume(0)
        assertEquals("pulled down by hand", 0 to 12, platform.volumesLater())
    }

    @Test
    fun `a volume the player picked while it was muted is the one that comes back`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(40)
        controls.muteTop()
        platform.aynAnswers()
        platform.setMusicVolume(3)
        controls.onExternalVolumeChanged()
        controls.muteTop()
        platform.aynAnswers()
        controls.unmuteTop()
        assertEquals(3, platform.currentMusicVolume)
        controls.setPrimaryVolume(0)
        controls.setSecondaryVolume(80)
        controls.toggleMuteAll()
        platform.aynAnswers()
        controls.toggleMuteAll()
        assertEquals("the top one was at 0", 0 to 12, platform.volumesLater())
    }

    @Test
    fun `one screen that was turned up after the Mute shortcut is muted again without losing the other`() {
        val (controls, platform, _) = newFixture()
        controls.setPrimaryVolume(40)
        controls.setSecondaryVolume(80)
        controls.toggleMuteAll()
        platform.setMusicVolume(3)
        controls.onExternalVolumeChanged()
        assertTrue("the top one makes sound", controls.toggleMuteAll())
        controls.toggleMuteAll()
        assertEquals(3 to 12, platform.currentMusicVolume to platform.bottomVolume())
    }

    @Test
    fun `the Mute shortcut and the panel's speakers undo each other`() {
        val (controls, platform, _) = newFixture()
        val volumes = { platform.currentMusicVolume to platform.bottomVolume() }
        fun start() { controls.setPrimaryVolume(40); controls.setSecondaryVolume(80) }
        start()
        controls.toggleMuteAll()
        controls.toggleMute(VolumeStep.BOTH)
        assertEquals("shortcut, then the slider for both", 6 to 12, volumes())
        controls.toggleMuteAll()
        controls.toggleMute(VolumeStep.TOP)
        controls.toggleMute(VolumeStep.BOTTOM)
        assertEquals("shortcut, then each slider", 6 to 12, volumes())
        controls.toggleMute(VolumeStep.BOTH)
        assertFalse(controls.toggleMuteAll())
        assertEquals("slider, then the shortcut", 6 to 12, volumes())
        controls.toggleMute(VolumeStep.TOP)
        assertTrue(controls.toggleMuteAll())
        controls.toggleMuteAll()
        assertEquals("the top one was muted by its slider", 12, volumes().second)
        start()
        platform.muteMusic()
        controls.toggleMute(VolumeStep.BOTTOM)
        assertFalse("the Media Mute tile and a slider", controls.toggleMuteAll())
        assertEquals(6 to 12, volumes())
    }

    @Test
    fun `volume up ends the mute of both, and nothing else`() {
        val (controls, platform, _) = newFixture()
        controls.setDualVolume(60)
        assertFalse(controls.endMuteAll())
        controls.toggleMuteAll()
        assertTrue(controls.endMuteAll())
        assertEquals(9 to 9, platform.currentMusicVolume to platform.bottomVolume())
        controls.setDualVolume(0)
        assertFalse("turned down by hand", controls.endMuteAll())
    }

    private fun FakePlatform.brightness(display: Int, linear: Float) {
        brightnessInfo[display] = DisplayBrightnessInfo(linear, 0f, 1f, linear)
    }

    private fun ThorSystemControls.dim() {
        setExtraDim(true)
        limitExtraDim()
    }

    @Test
    fun `extra dim stays while the screens go down and ends when one is turned up`() {
        val (controls, _, _) = newFixture()
        val on = { controls.state.value.extraDim }
        controls.setTopBrightness(60)
        controls.setBottomBrightness(30)
        controls.dim()

        controls.setTopBrightness(50, temporary = true)
        controls.setTopBrightness(40, temporary = true)
        controls.setTopBrightness(45, temporary = true)
        assertTrue("a finger that shakes on the way down", on())
        controls.setTopBrightness(40)
        controls.setTopBrightness(0)
        assertTrue(on())
        controls.setTopBrightness(1)
        assertFalse("up from where it was left", on())

        controls.dim()
        controls.setBottomBrightness(31, temporary = true)
        assertFalse("at once, not when the finger lets go", on())

        controls.dim()
        controls.setDualBrightness(10)
        assertFalse("the top one went up", on())

        controls.setTopBrightness(100)
        controls.dim()
        controls.setTopBrightness(110)
        assertFalse("the brightness shortcut at the top of the range", on())
        controls.dim()
        controls.setBottomBrightness(0)
        controls.setBottomBrightness(-10)
        assertTrue("and at the bottom", on())
    }

    @Test
    fun `extra dim ends when something else turns a screen up`() {
        val platform = FakePlatform()
        var now = 1_000L
        val controls = ThorSystemControls(platform, FakeBackend(), newPrefs(), clockMs = { now }, brightnessExecutor = Executor { it.run() })
        val on = { controls.state.value.extraDim }
        fun screens(top: Float, bottom: Float) {
            platform.brightness(Thor.TOP_DISPLAY, top)
            platform.brightness(Thor.BOTTOM_DISPLAY, bottom)
            now += 5_000L
        }
        screens(0.6f, 0.5f)
        controls.setExtraDim(true)
        controls.refreshAll()
        assertTrue("what the panel first reads is no change", on())
        controls.limitExtraDim()

        controls.refreshAll()
        controls.refreshDisplayAndBrightness()
        assertTrue("reading the same again keeps it", on())
        screens(0.2f, 0.5f)
        controls.onExternalDisplayBrightnessChanged(Thor.TOP_DISPLAY)
        assertTrue("down", on())
        screens(0.3f, 0.5f)
        controls.onExternalDisplayBrightnessChanged(Thor.TOP_DISPLAY)
        assertFalse("up, with Android's own slider", on())

        controls.dim()
        screens(0.3f, 0.6f)
        controls.onExternalDisplayBrightnessChanged(Thor.BOTTOM_DISPLAY)
        assertFalse("the bottom screen", on())

        controls.dim()
        screens(0.3f, 0.7f)
        controls.refreshAll()
        assertFalse("read when the panel opens", on())

        controls.dim()
        screens(0.4f, 0.7f)
        controls.refreshDisplayAndBrightness()
        assertFalse("read for a shortcut", on())
    }

    @Test
    fun `extra dim stays when Android dims the top screen before the timeout and brings it back`() {
        val platform = FakePlatform()
        var now = 1_000L
        val controls = ThorSystemControls(platform, FakeBackend(), newPrefs(), clockMs = { now }, brightnessExecutor = Executor { it.run() })
        val on = { controls.state.value.extraDim }
        fun top(adjusted: Float) {
            platform.brightnessInfo[Thor.TOP_DISPLAY] = DisplayBrightnessInfo(0.6f, 0f, 1f, adjusted)
            now += 5_000L
            controls.onExternalDisplayBrightnessChanged(Thor.TOP_DISPLAY)
        }
        platform.brightness(Thor.BOTTOM_DISPLAY, 0.6f)
        controls.setDualBrightness(60)
        top(0.6f)
        controls.dim()

        top(0.05f)
        assertTrue("dimmed by Android", on())
        top(0.6f)
        assertTrue("back to what was set", on())
        assertTrue("the slider for both still moves both", controls.state.value.isDualBrightnessActive)

        top(0.05f)
        platform.interactive = false
        top(0f)
        platform.interactive = true
        top(0.6f)
        assertTrue("asleep by the timeout and awake again", on())

        top(0.7f)
        assertFalse("up, with the finger still on Android's slider", on())

        top(0.05f)
        controls.dim()
        top(0.6f)
        assertTrue("pressed before the screen was back", on())
    }

    /** Android's enable() says yes and does nothing while Bluetooth is still going off. */
    @Test
    fun `bluetooth is switched through root and not through the app's own call`() {
        val platform = FakePlatform().apply { btDirectSuccess = true }
        val backend = FakeBackend()
        val controls = ThorSystemControls(platform, backend, newPrefs(), clockMs = { 1000L })
        assertTrue(controls.setBluetoothEnabled(true))
        assertEquals(true, backend.btBackendValue)
        assertFalse(platform.btDirectAsked)
    }

    @Test
    fun `recent apps focus lock leaves auto and top untouched`() {
        for (mode in listOf(ThorSystemControls.FOCUS_LOCK_AUTO, ThorSystemControls.FOCUS_LOCK_TOP)) {
            val keyFlag = if (mode == ThorSystemControls.FOCUS_LOCK_AUTO) 0 else 1
            val writes = mutableListOf<String>()
            val platform = FakePlatform().apply {
                settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = mode.toString()
                settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = keyFlag.toString()
                beforeIntWrite = { writes += it }
            }
            val backend = FakeBackend()
            val prefs = newPrefs()
            val controls = ThorSystemControls(platform, backend, prefs, clockMs = { 1000L })

            val hold = controls.acquireRecentsFocusLock()
            assertFalse(hold.overridden)
            assertEquals(FocusLock(mode, keyFlag), hold.before)
            assertEquals(FocusLock(mode, keyFlag), hold.during)
            assertFalse(prefs.recentsFocusLockOverrideActive)
            assertTrue(writes.isEmpty())

            val outcome = controls.releaseRecentsFocusLock(hold)
            assertEquals(FocusLock(mode, keyFlag), outcome.after)
            assertEquals("unchanged", outcome.reason)
            assertTrue(writes.isEmpty())
        }
    }

    @Test
    fun `recent apps temporarily overrides bottom focus lock and hides it from the panel`() {
        val platform = FakePlatform().apply {
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = ThorSystemControls.FOCUS_LOCK_BOTTOM.toString()
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = "1"
        }
        val backend = FakeBackend()
        val prefs = newPrefs()
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { 1000L })

        val hold = controls.acquireRecentsFocusLock()
        assertTrue(hold.overridden)
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1), hold.before)
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1), hold.during)
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK])
        assertTrue(prefs.recentsFocusLockOverrideActive)
        assertEquals(ThorSystemControls.FOCUS_LOCK_BOTTOM, prefs.savedRecentsFocusLock)
        assertEquals("2,1", backend.props[fi.voima.thor.panel.root.WatchdogPolicy.RECENTS_FOCUS_LOCK_PROP])

        // Panel Focus tile and refreshes still show Bottom, not the temporary Top.
        controls.refreshThorSettings()
        assertEquals(ThorSystemControls.FOCUS_LOCK_BOTTOM, controls.state.value.focusLock)

        val outcome = controls.releaseRecentsFocusLock(hold)
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1), outcome.after)
        assertEquals("restored", outcome.reason)
        assertEquals("2", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK])
        assertFalse(prefs.recentsFocusLockOverrideActive)
        assertEquals("0", backend.props[fi.voima.thor.panel.root.WatchdogPolicy.RECENTS_FOCUS_LOCK_PROP])
    }

    @Test
    fun `player changing focus lock while recent apps is open wins`() {
        val platform = FakePlatform().apply {
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = ThorSystemControls.FOCUS_LOCK_BOTTOM.toString()
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = "1"
        }
        val backend = FakeBackend()
        val prefs = newPrefs()
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { 1000L })

        // External change to Auto while open.
        val hold1 = controls.acquireRecentsFocusLock()
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = ThorSystemControls.FOCUS_LOCK_AUTO.toString()
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = "0"
        val out1 = controls.releaseRecentsFocusLock(hold1)
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_AUTO, 0), out1.after)
        assertEquals("player changed it", out1.reason)
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])

        // Panel Focus tile change to Top while open.
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = ThorSystemControls.FOCUS_LOCK_BOTTOM.toString()
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = "1"
        val hold2 = controls.acquireRecentsFocusLock()
        assertTrue(controls.setFocusLock(ThorSystemControls.FOCUS_LOCK_TOP))
        val out2 = controls.releaseRecentsFocusLock(hold2)
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1), out2.after)
        assertEquals("player changed it", out2.reason)
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])
    }

    @Test
    fun `pending recents focus lock is restored on next start after crash or restart`() {
        val platform = FakePlatform().apply {
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = ThorSystemControls.FOCUS_LOCK_BOTTOM.toString()
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = "1"
        }
        val backend = FakeBackend()
        val prefs = newPrefs()
        val first = ThorSystemControls(platform, backend, prefs, clockMs = { 1000L })
        val hold = first.acquireRecentsFocusLock()
        assertTrue(hold.overridden)

        // Simulate process death: a fresh ThorSystemControls starts with the same prefs and live system settings.
        val next = ThorSystemControls(platform, backend, prefs, clockMs = { 2000L })
        next.restorePendingRecentsFocusLock()
        assertEquals("2", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK])
        assertEquals(ThorSystemControls.FOCUS_LOCK_BOTTOM, next.state.value.focusLock)
        assertFalse(prefs.recentsFocusLockOverrideActive)
    }

    @Test
    fun `recent apps focus lock never changes top lock on release`() {
        val platform = FakePlatform().apply {
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = ThorSystemControls.FOCUS_LOCK_TOP.toString()
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = "1"
        }
        val backend = FakeBackend()
        val prefs = newPrefs()
        val controls = ThorSystemControls(platform, backend, prefs, clockMs = { 1000L })

        val hold = controls.acquireRecentsFocusLock()
        val outcome = controls.releaseRecentsFocusLock(hold)
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1), outcome.after)
        assertEquals("unchanged", outcome.reason)
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])
        assertEquals(ThorSystemControls.FOCUS_LOCK_TOP, controls.state.value.focusLock)
    }

    @Test
    fun `focus mode and switchFocus leave Home and Back focus lock as the player set it`() {
        for (initialKey in listOf(0, 1)) {
            val platform = FakePlatform().apply {
                settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = ThorSystemControls.FOCUS_LOCK_AUTO.toString()
                settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = initialKey.toString()
            }
            val writtenKeys = mutableListOf<String>()
            platform.beforeIntWrite = { writtenKeys += it }
            val controls = ThorSystemControls(platform, FakeBackend(), newPrefs(), clockMs = { 1000L })

            for (mode in listOf(ThorSystemControls.FOCUS_LOCK_TOP, ThorSystemControls.FOCUS_LOCK_BOTTOM, ThorSystemControls.FOCUS_LOCK_AUTO)) {
                assertTrue(controls.setFocusLock(mode))
                assertEquals(initialKey.toString(), platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK])
                assertEquals(initialKey, controls.state.value.systemKeyFocusLock)
            }
            assertEquals(ThorSystemControls.FOCUS_LOCK_BOTTOM, controls.switchFocus { Thor.TOP_DISPLAY })
            assertEquals(ThorSystemControls.FOCUS_LOCK_TOP, controls.switchFocus { Thor.TOP_DISPLAY })
            assertEquals(initialKey.toString(), platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK])
            assertFalse(
                "enable_system_key_focus_lock must not be written by Focus Mode (initial=$initialKey)",
                ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK in writtenKeys,
            )
        }
    }

    @Test
    fun `recent apps focus lock hold, follow and crash restore leave Home and Back focus lock off`() {
        val platform = FakePlatform().apply {
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK] = ThorSystemControls.FOCUS_LOCK_BOTTOM.toString()
            settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK] = "0"
        }
        val writtenKeys = mutableListOf<String>()
        platform.beforeIntWrite = { writtenKeys += it }
        val prefs = newPrefs()
        val controls = ThorSystemControls(platform, FakeBackend(), prefs, clockMs = { 1000L })

        val hold = controls.acquireRecentsFocusLock()
        assertTrue(hold.overridden)
        assertEquals("1", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK])

        // Crash restore while Home/Back focus lock is 0 still puts screen_focus_lock back to Bottom.
        val afterCrash = ThorSystemControls(platform, FakeBackend(), prefs, clockMs = { 2000L })
        afterCrash.restorePendingRecentsFocusLock()
        assertEquals("2", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK])

        // Releasing a second hold on Bottom restores Bottom and leaves enable_system_key_focus_lock at 0.
        val hold2 = afterCrash.acquireRecentsFocusLock()
        val outcome = afterCrash.releaseRecentsFocusLock(hold2)
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 0), outcome.after)
        assertEquals("2", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_SCREEN_FOCUS_LOCK])
        assertEquals("0", platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK])
        assertFalse(
            "recent apps focus lock must not write enable_system_key_focus_lock",
            ThorSystemControls.KEY_ENABLE_SYSTEM_KEY_FOCUS_LOCK in writtenKeys,
        )
    }
}
