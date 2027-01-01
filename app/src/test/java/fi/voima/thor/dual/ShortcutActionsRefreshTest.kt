package fi.voima.thor.dual

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.SharedPreferences
import android.net.wifi.WifiManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.ShortcutScreen
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.controls.DisplayBrightnessInfo
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.PrivilegedControlBackend
import fi.voima.thor.panel.controls.SavedScreenshot
import fi.voima.thor.panel.controls.ScreenCastInfo
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.ThorPlatformGateway
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.service.PanelRuntime
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ShortcutActionsRefreshTest {

    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val originalTransport = RootClient.shared.transport

    @After
    fun restoreTransport() {
        RootClient.shared.transport = originalTransport
    }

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

    private class CountingPlatform : ThorPlatformGateway {
        val settings = mutableMapOf<Pair<SettingsNamespace, String>, String>()
        val props = mutableMapOf(
            ThorSystemControls.PROP_TEMP_DISABLED_TOUCH to ThorSystemControls.TOUCH_ENABLE_BOTH,
            ThorSystemControls.PROP_LIGHT_CURR_IS_SHOW to "true",
        )
        var interactive = true
        var wifiDirect: Boolean? = false
        var btDirect: Boolean? = false
        var dndDirect: Boolean? = false
        var ultraBlack: Boolean? = false
        var micMutedDirect: Boolean? = false
        var readCount = 0
        var onIntSettingRead: ((String) -> Unit)? = null

        fun resetCounts() {
            readCount = 0
        }

        override fun getIntSetting(namespace: SettingsNamespace, key: String, defaultValue: Int): Int {
            readCount++
            onIntSettingRead?.invoke(key)
            return settings[namespace to key]?.toIntOrNull() ?: defaultValue
        }

        override fun getFloatSetting(namespace: SettingsNamespace, key: String, defaultValue: Float): Float {
            readCount++
            return settings[namespace to key]?.toFloatOrNull() ?: defaultValue
        }

        override fun getStringSetting(namespace: SettingsNamespace, key: String): String? {
            readCount++
            return settings[namespace to key]
        }

        override fun putIntSettingDirect(namespace: SettingsNamespace, key: String, value: Int): Boolean {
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

        override fun getSystemPropertyReflection(key: String): String? {
            readCount++
            return props[key]
        }

        override fun isInteractive(): Boolean {
            readCount++
            return interactive
        }

        override fun isKeyguardLocked(): Boolean = false

        override fun getDisplayBrightnessInfoReflection(displayId: Int): DisplayBrightnessInfo? {
            readCount++
            return null
        }

        override fun setDisplayBrightnessReflection(displayId: Int, linear: Float, temporary: Boolean): Boolean = true

        override fun getMusicVolumeRange(): Pair<Int, Int> {
            readCount++
            return 0 to 15
        }

        override fun getMusicVolume(): Int {
            readCount++
            return 7
        }

        override fun setMusicVolume(step: Int) = Unit

        override fun sendTargetedBroadcast(action: String, targetPackage: String, extraKey: String, extraValue: Boolean) = Unit

        override fun isWifiEnabledDirect(): Boolean? {
            readCount++
            return wifiDirect
        }

        override fun setWifiEnabledDirect(enabled: Boolean): Boolean {
            wifiDirect = enabled
            return true
        }

        override fun isBluetoothEnabledDirect(): Boolean? {
            readCount++
            return btDirect
        }

        override fun setBluetoothEnabledDirect(enabled: Boolean): Boolean {
            btDirect = enabled
            return true
        }

        override fun isDndEnabledDirect(): Boolean? {
            readCount++
            return dndDirect
        }

        override fun isUltraBlackDirect(): Boolean? {
            readCount++
            return ultraBlack
        }

        override fun isMicrophoneMutedDirect(): Boolean? {
            readCount++
            return micMutedDirect
        }

        override fun setMicrophoneMutedDirect(muted: Boolean): Boolean {
            micMutedDirect = muted
            return true
        }

        override fun getMediaRouterCastInfo(): ScreenCastInfo? {
            readCount++
            return ScreenCastInfo(active = false)
        }

        override fun unselectMediaRouterCast() = Unit
        override fun getAvailableRamBytes(): Long = 0L
    }

    private class CountingBackend : PrivilegedControlBackend {
        val brightnessByDisplay = mutableMapOf(
            Thor.TOP_DISPLAY to DisplayBrightnessInfo(brightness = 0.5f, min = 0f, max = 1f, adjustedBrightness = 0.5f),
            Thor.BOTTOM_DISPLAY to DisplayBrightnessInfo(brightness = 0.5f, min = 0f, max = 1f, adjustedBrightness = 0.5f),
        )
        var micMuted: Boolean? = false

        val brightnessReads = mutableListOf<Int>()
        var micReads = 0
        var propReads = 0

        fun resetCounts() {
            brightnessReads.clear()
            micReads = 0
            propReads = 0
        }

        override fun putSetting(namespace: SettingsNamespace, key: String, value: String): Boolean = true
        override fun getSetting(namespace: SettingsNamespace, key: String): String? = null
        override fun getSystemProperty(key: String): String? {
            propReads++
            return null
        }
        override fun setSystemProperty(key: String, value: String): Boolean = true
        override fun readSysfsOrProc(path: String): String? = null
        override fun getDisplayBrightnessInfo(displayId: Int): DisplayBrightnessInfo? {
            brightnessReads += displayId
            return brightnessByDisplay[displayId]
        }
        override fun setTemporaryDisplayBrightness(displayId: Int, linear: Float): Boolean = true
        override fun setDisplayBrightness(displayId: Int, linear: Float): Boolean = true
        override fun getImePinMode(): Int = 0
        override fun setImePinMode(mode: Int): Boolean = true
        override fun swapDisplayTasks(stay: Set<String>): Int = 0
        override fun clearRecentTasks(): Int = 0
        override fun closeBackgroundApps(): Int = 0
        override fun lockScreen(): Boolean = true
        override fun setWifiEnabled(enabled: Boolean): Boolean = true
        override fun setBluetoothEnabled(enabled: Boolean): Boolean = true
        override fun setDoNotDisturb(enabled: Boolean): Boolean = true
        override fun setAirplaneMode(enabled: Boolean): Boolean = true
        override fun isMicrophoneMuted(): Boolean? {
            micReads++
            return micMuted
        }
        override fun setMicrophoneMuted(muted: Boolean): Boolean {
            micMuted = muted
            return true
        }
        override fun getSurfaceFlingerFlips(): Long? = null
        override fun getPerGameFps(): Float? = null
        override fun getScreenCastInfo(): ScreenCastInfo? = null
        override fun disconnectScreenCast(): Boolean = true
        override fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean, onSaved: (Result<SavedScreenshot>) -> Unit) = Unit
        override fun sendInputKeyEvent(displayId: Int, keyCode: Int): Boolean = true
        override fun runShellCommand(command: String): Result<String?> = Result.success(null)
    }

    private data class RefreshCounts(
        val platformReads: Int,
        val brightnessReads: Int,
        val micReads: Int,
        val propReads: Int,
    )

    private fun newFixture(): Triple<ThorSystemControls, CountingPlatform, CountingBackend> {
        val ce = FakeSharedPrefs()
        val de = FakeSharedPrefs()
        val prefs = PanelPrefs(ceProvider = { ce }, deProvider = { de }, isUserUnlocked = { true })
        val platform = CountingPlatform()
        val backend = CountingBackend()
        val controls = ThorSystemControls(
            platform = platform,
            backend = backend,
            prefs = prefs,
            clockMs = { 10_000L },
            brightnessExecutor = Executor { it.run() },
        )
        platform.resetCounts()
        backend.resetCounts()
        return Triple(controls, platform, backend)
    }

    private fun measureBefore(
        controls: ThorSystemControls,
        platform: CountingPlatform,
        backend: CountingBackend,
        includePrivilegedMic: Boolean,
    ): RefreshCounts {
        platform.resetCounts()
        backend.resetCounts()
        controls.refreshAll(includePrivilegedCast = false, includePrivilegedMic = includePrivilegedMic)
        return RefreshCounts(
            platformReads = platform.readCount,
            brightnessReads = backend.brightnessReads.size,
            micReads = backend.micReads,
            propReads = backend.propReads,
        )
    }

    private fun measureAfter(
        controls: ThorSystemControls,
        platform: CountingPlatform,
        backend: CountingBackend,
        action: ShortcutAction,
    ): RefreshCounts {
        platform.resetCounts()
        backend.resetCounts()
        ShortcutActions.refreshControlFor(controls, action)
        return RefreshCounts(
            platformReads = platform.readCount,
            brightnessReads = backend.brightnessReads.size,
            micReads = backend.micReads,
            propReads = backend.propReads,
        )
    }

    @Test
    fun beforeVsAfterRefreshCountsForAllShortcutActions() {
        val (controls, platform, backend) = newFixture()

        for (action in listOf(ShortcutAction.WIFI, ShortcutAction.BLUETOOTH, ShortcutAction.DO_NOT_DISTURB)) {
            val before = measureBefore(controls, platform, backend, includePrivilegedMic = false)
            val after = measureAfter(controls, platform, backend, action)
            assertEquals("before platform reads for $action", 28, before.platformReads)
            assertEquals("before brightness reads for $action", 2, before.brightnessReads)
            assertEquals("after platform reads for $action", 4, after.platformReads)
            assertEquals("after brightness reads for $action", 0, after.brightnessReads)
            assertEquals("after mic backend reads for $action", 0, after.micReads)
        }

        run {
            val before = measureBefore(controls, platform, backend, includePrivilegedMic = false)
            val after = measureAfter(controls, platform, backend, ShortcutAction.ULTRA_BLACK)
            assertEquals(28, before.platformReads)
            assertEquals(2, before.brightnessReads)
            assertEquals(1, after.platformReads)
            assertEquals(0, after.brightnessReads)
            assertEquals(0, after.micReads)
        }

        run {
            val before = measureBefore(controls, platform, backend, includePrivilegedMic = true)
            val after = measureAfter(controls, platform, backend, ShortcutAction.MIC_MUTE)
            assertEquals(28, before.platformReads)
            assertEquals(2, before.brightnessReads)
            assertEquals(1, before.micReads)
            assertEquals(1, after.platformReads)
            assertEquals(0, after.brightnessReads)
            assertEquals(1, after.micReads)
        }

        // Brightness: unlinked single display (top).
        run {
            val before = measureBefore(controls, platform, backend, includePrivilegedMic = false)
            val after = measureAfter(controls, platform, backend, ShortcutAction.BRIGHTER)
            assertEquals(28, before.platformReads)
            assertEquals(2, before.brightnessReads)
            assertEquals(3, after.platformReads)
            assertEquals(1, after.brightnessReads)
            assertEquals(listOf(Thor.TOP_DISPLAY), backend.brightnessReads)
        }

        // Brightness: bottom-only mode reads only the bottom display.
        run {
            platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE] =
                ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY.toString()
            val before = measureBefore(controls, platform, backend, includePrivilegedMic = false)
            val after = measureAfter(controls, platform, backend, ShortcutAction.DIMMER)
            assertEquals(28, before.platformReads)
            assertEquals(2, before.brightnessReads)
            assertEquals(3, after.platformReads)
            assertEquals(1, after.brightnessReads)
            assertEquals(listOf(Thor.BOTTOM_DISPLAY), backend.brightnessReads)
        }

        // Brightness: linked dual brightness reads both displays to verify the link still holds.
        run {
            val ce = FakeSharedPrefs()
            val de = FakeSharedPrefs()
            val prefs = PanelPrefs(ceProvider = { ce }, deProvider = { de }, isUserUnlocked = { true }).apply {
                dualBrightnessActive = true
            }
            val linkedPlatform = CountingPlatform().apply {
                settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL] = "50"
            }
            val linkedBackend = CountingBackend()
            val linkedControls = ThorSystemControls(
                platform = linkedPlatform,
                backend = linkedBackend,
                prefs = prefs,
                clockMs = { 10_000L },
                brightnessExecutor = Executor { it.run() },
            )
            val before = measureBefore(linkedControls, linkedPlatform, linkedBackend, includePrivilegedMic = false)
            val after = measureAfter(linkedControls, linkedPlatform, linkedBackend, ShortcutAction.BRIGHTER)
            assertEquals(28, before.platformReads)
            assertEquals(2, before.brightnessReads)
            assertEquals(4, after.platformReads)
            assertEquals(2, after.brightnessReads)
            assertEquals(listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY), linkedBackend.brightnessReads)
            assertTrue(linkedControls.state.value.isDualBrightnessActive)
        }
    }

    @Test
    fun refreshDisplayAndBrightnessPreservesDualAndSingleBrightnessBehavior() {
        val ce = FakeSharedPrefs()
        val de = FakeSharedPrefs()
        val prefs = PanelPrefs(ceProvider = { ce }, deProvider = { de }, isUserUnlocked = { true })
        val platform = CountingPlatform()
        val backend = CountingBackend()
        var nowMs = 10_000L
        val controls = ThorSystemControls(
            platform = platform,
            backend = backend,
            prefs = prefs,
            clockMs = { nowMs },
            brightnessExecutor = Executor { it.run() },
        )

        // 1. Unlinked dual mode: external top change reflected, bottom not queried.
        prefs.dualBrightnessActive = false
        backend.brightnessByDisplay[Thor.TOP_DISPLAY] = DisplayBrightnessInfo(0.7f, 0f, 1f, 0.7f)
        backend.brightnessByDisplay[Thor.BOTTOM_DISPLAY] = DisplayBrightnessInfo(0.2f, 0f, 1f, 0.2f)
        backend.resetCounts()
        controls.refreshDisplayAndBrightness()
        assertEquals(70, controls.state.value.topBrightness)
        assertFalse(controls.state.value.isDualBrightnessActive)
        assertEquals(listOf(Thor.TOP_DISPLAY), backend.brightnessReads)

        // A shortcut for the bottom screen steps from its real level.
        ShortcutActions.refreshControlFor(controls, ShortcutAction.BRIGHTER, ShortcutScreen.BOTTOM)
        assertEquals(70 to 20, controls.state.value.run { topBrightness to bottomBrightness })

        // 2. External switch to bottom-only mode: reads only bottom display.
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE] =
            ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY.toString()
        backend.brightnessByDisplay[Thor.BOTTOM_DISPLAY] = DisplayBrightnessInfo(0.35f, 0f, 1f, 0.35f)
        backend.resetCounts()
        controls.refreshDisplayAndBrightness()
        assertEquals(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY, controls.state.value.displayMode)
        assertEquals(35, controls.state.value.bottomBrightness)
        assertEquals(listOf(Thor.BOTTOM_DISPLAY), backend.brightnessReads)

        // 3. Linked dual mode where both match dualBrightness: stays linked.
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE] =
            ThorSystemControls.DISPLAY_MODE_DUAL.toString()
        platform.settings[SettingsNamespace.SYSTEM to ThorSystemControls.KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL] = "60"
        prefs.dualBrightnessActive = true
        backend.brightnessByDisplay[Thor.TOP_DISPLAY] = DisplayBrightnessInfo(0.6f, 0f, 1f, 0.6f)
        backend.brightnessByDisplay[Thor.BOTTOM_DISPLAY] = DisplayBrightnessInfo(0.6f, 0f, 1f, 0.6f)
        backend.resetCounts()
        controls.refreshDisplayAndBrightness()
        assertTrue(controls.state.value.isDualBrightnessActive)
        assertEquals(60, controls.state.value.dualBrightness)
        assertEquals(60, controls.state.value.topBrightness)
        assertEquals(60, controls.state.value.bottomBrightness)
        assertEquals(listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY), backend.brightnessReads)

        // 4. Linked dual mode where top changed externally: unlinks without reading bottom.
        backend.brightnessByDisplay[Thor.TOP_DISPLAY] = DisplayBrightnessInfo(0.8f, 0f, 1f, 0.8f)
        backend.resetCounts()
        controls.refreshDisplayAndBrightness()
        assertFalse(controls.state.value.isDualBrightnessActive)
        assertEquals(80, controls.state.value.topBrightness)
        assertEquals(listOf(Thor.TOP_DISPLAY), backend.brightnessReads)

        // 5. Linked dual mode where bottom changed externally while top stayed at dualBrightness: unlinks.
        backend.brightnessByDisplay[Thor.TOP_DISPLAY] = DisplayBrightnessInfo(0.6f, 0f, 1f, 0.6f)
        backend.brightnessByDisplay[Thor.BOTTOM_DISPLAY] = DisplayBrightnessInfo(0.25f, 0f, 1f, 0.25f)
        backend.resetCounts()
        controls.refreshDisplayAndBrightness()
        assertFalse(controls.state.value.isDualBrightnessActive)
        assertEquals(60, controls.state.value.topBrightness)
        assertEquals(25, controls.state.value.bottomBrightness)
        assertEquals(listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY), backend.brightnessReads)

        // 6. Concurrent brightness change while refreshDisplayAndBrightness is reading keeps the new value.
        prefs.dualBrightnessActive = false
        backend.brightnessByDisplay[Thor.TOP_DISPLAY] = DisplayBrightnessInfo(0.4f, 0f, 1f, 0.4f)
        nowMs += 1_000L
        platform.onIntSettingRead = { key ->
            if (key == ThorSystemControls.KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL) {
                platform.onIntSettingRead = null
                controls.setTopBrightness(90)
            }
        }
        controls.refreshDisplayAndBrightness()
        assertEquals(90, controls.state.value.topBrightness)
    }

    @Test
    fun targetedRefreshReflectsExternalChangesForEveryFlippedControl() {
        val (controls, platform, backend) = newFixture()

        platform.wifiDirect = true
        ShortcutActions.refreshControlFor(controls, ShortcutAction.WIFI)
        assertTrue(controls.state.value.wifiEnabled)

        platform.btDirect = true
        ShortcutActions.refreshControlFor(controls, ShortcutAction.BLUETOOTH)
        assertTrue(controls.state.value.bluetoothEnabled)

        platform.dndDirect = true
        ShortcutActions.refreshControlFor(controls, ShortcutAction.DO_NOT_DISTURB)
        assertTrue(controls.state.value.dndEnabled)

        platform.ultraBlack = true
        ShortcutActions.refreshControlFor(controls, ShortcutAction.ULTRA_BLACK)
        assertTrue(controls.state.value.ultraBlack)

        backend.micMuted = true
        ShortcutActions.refreshControlFor(controls, ShortcutAction.MIC_MUTE)
        assertTrue(controls.state.value.micMuted)
    }

    @Test
    fun connectivityAndUltraBlackShortcutsStartNoPanelWorkerAndReflectExternalState() = runBlocking {
        val runtime = PanelRuntime.get(ctx)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        val workerStarts = CopyOnWriteArrayList<String>()
        RootClient.shared.transport = RootTransport { command ->
            if ("launch_panel_worker" in command) {
                workerStarts += command
                throw IllegalStateException("no worker in this test")
            }
            null
        }

        val wifi = ctx.getSystemService(WifiManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)

        fun drainPanelWrites() {
            val done = CountDownLatch(1)
            runtime.prefs.writeAsync { done.countDown() }
            assertTrue("panel write queue did not drain", done.await(5, TimeUnit.SECONDS))
        }

        // External Wi-Fi ON -> shortcut toggles it OFF and announces "Wi-Fi: off", with 0 worker starts.
        @Suppress("DEPRECATION")
        wifi.isWifiEnabled = true
        val wifiOffToast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
        ShortcutActions.run(ctx, ShortcutPick(ShortcutAction.WIFI))
        assertEquals("Wi-Fi: off", wifiOffToast.await())
        drainPanelWrites()

        // External Wi-Fi OFF -> shortcut toggles it ON and announces "Wi-Fi: on".
        @Suppress("DEPRECATION")
        wifi.isWifiEnabled = false
        val wifiOnToast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
        ShortcutActions.run(ctx, ShortcutPick(ShortcutAction.WIFI))
        assertEquals("Wi-Fi: on", wifiOnToast.await())
        drainPanelWrites()

        // External Bluetooth ON -> shortcut toggles it OFF.
        val btAdapter = ctx.getSystemService(BluetoothManager::class.java).adapter
        Shadows.shadowOf(btAdapter).setState(BluetoothAdapter.STATE_ON)
        val btOffToast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
        ShortcutActions.run(ctx, ShortcutPick(ShortcutAction.BLUETOOTH))
        assertEquals("Bluetooth: off", btOffToast.await())
        drainPanelWrites()

        // External DND ON -> shortcut toggles it OFF.
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        val dndOffToast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
        ShortcutActions.run(ctx, ShortcutPick(ShortcutAction.DO_NOT_DISTURB))
        assertEquals("Do Not Disturb: off", dndOffToast.await())
        drainPanelWrites()

        // Ultra Black shortcut starts no worker either.
        val ubToast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
        ShortcutActions.run(ctx, ShortcutPick(ShortcutAction.ULTRA_BLACK))
        ubToast.await()
        drainPanelWrites()

        assertEquals("shortcuts must not start PanelWorkerMain", emptyList<String>(), workerStarts.toList())

        // Baseline proof: the previous refreshAll(includePrivilegedCast = false) call DOES launch PanelWorkerMain.
        runtime.controls.refreshAll(includePrivilegedCast = false)
        assertTrue("refreshAll baseline should attempt to launch PanelWorkerMain", workerStarts.isNotEmpty())
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aTapWhileTheLastOneIsOnItsWayTurnsThatOneAround() {
        val runtime = PanelRuntime.get(ctx)
        val before = runtime.controls.state.value.vibrationEnabled
        val hold = CountDownLatch(1)
        val done = CountDownLatch(1)
        runtime.prefs.writeAsync { hold.await(5, TimeUnit.SECONDS) }
        runtime.pressTile(PanelTile.VIBRATION)
        assertEquals("the first tap asks for the other", !before, runtime.askedFor(PanelTile.VIBRATION))
        runtime.pressTile(PanelTile.VIBRATION)
        assertEquals("the second one goes back", before, runtime.askedFor(PanelTile.VIBRATION))
        runtime.prefs.writeAsync { done.countDown() }
        hold.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(before, runtime.controls.state.value.vibrationEnabled)
        assertEquals("nothing is on its way any more", null, runtime.askedFor(PanelTile.VIBRATION))
    }

    /** On a Thor Android gives the old state for a moment after it took a switch, and the shortcut reads it. */
    @Test
    @Suppress("DEPRECATION")
    fun aSecondPressCountsWhileAndroidStillGivesTheOldState() = runBlocking {
        val runtime = PanelRuntime.get(ctx)
        RootClient.shared.transport = RootTransport { null }
        val adapter = ctx.getSystemService(BluetoothManager::class.java).adapter
        val wifi = ctx.getSystemService(WifiManager::class.java)
        suspend fun press(action: ShortcutAction): String = coroutineScope {
            val toast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
            ShortcutActions.run(ctx, ShortcutPick(action))
            val said = toast.await()
            val written = CountDownLatch(1)
            runtime.prefs.writeAsync { written.countDown() }
            assertTrue(written.await(5, TimeUnit.SECONDS))
            said
        }
        for (said in listOf("Bluetooth: off", "Bluetooth: on")) {
            Shadows.shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            assertEquals(said, press(ShortcutAction.BLUETOOTH))
        }
        for (said in listOf("Wi-Fi: on", "Wi-Fi: off")) {
            wifi.isWifiEnabled = false
            assertEquals(said, press(ShortcutAction.WIFI))
        }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        assertEquals("Android's state counts again", null, runtime.askedFor(PanelTile.BLUETOOTH))
        assertEquals("Android's state counts again", null, runtime.askedFor(PanelTile.WIFI))
    }

    @Test
    fun theControlsShortcutSaysWhichScreenHasThem() = runBlocking {
        val runtime = PanelRuntime.get(ctx)
        RootClient.shared.transport = RootTransport { null }
        for (said in listOf("Controls: Bottom screen", "Controls: Top screen")) {
            val toast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
            ShortcutActions.run(ctx, ShortcutPick(ShortcutAction.SWITCH_CONTROLS))
            assertEquals(said, toast.await())
        }
    }
}
