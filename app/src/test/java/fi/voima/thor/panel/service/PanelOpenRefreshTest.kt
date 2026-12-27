package fi.voima.thor.panel.service

import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.controls.AndroidRefreshRateSettingsIo
import fi.voima.thor.panel.controls.AndroidThorPlatformGateway
import fi.voima.thor.panel.controls.RefreshRateSettingsIo
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.ThorPlatformGateway
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.PowerPanelDelegate
import fi.voima.thor.panel.overlay.PanelOverlayHost
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelOpenRefreshTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    private class CountingPlatformGateway(
        private val delegate: ThorPlatformGateway,
    ) : ThorPlatformGateway by delegate {
        val thorSettingsReads = AtomicInteger()
        val stockPowerFanReads = AtomicInteger()
        val connectivityReads = AtomicInteger()
        val otherSettingReads = AtomicInteger()

        private val stockKeys = setOf(
            PanelRuntime.KEY_PERFORMANCE_MODE,
            PanelRuntime.KEY_FAN_MODE,
            PanelRuntime.KEY_FAN_SPEED,
        )
        private val watchedKeys = ThorSystemControls.WATCHED_KEYS.toSet()

        fun reset() {
            thorSettingsReads.set(0)
            stockPowerFanReads.set(0)
            connectivityReads.set(0)
            otherSettingReads.set(0)
        }

        override fun getIntSetting(namespace: SettingsNamespace, key: String, defaultValue: Int): Int {
            when {
                namespace == SettingsNamespace.SYSTEM && key in watchedKeys -> thorSettingsReads.incrementAndGet()
                namespace == SettingsNamespace.SYSTEM && key in stockKeys -> stockPowerFanReads.incrementAndGet()
                namespace == SettingsNamespace.GLOBAL && key in setOf(
                    Settings.Global.WIFI_ON,
                    Settings.Global.BLUETOOTH_ON,
                    ThorSystemControls.KEY_ZEN_MODE,
                    Settings.Global.AIRPLANE_MODE_ON,
                ) -> connectivityReads.incrementAndGet()
                else -> otherSettingReads.incrementAndGet()
            }
            return delegate.getIntSetting(namespace, key, defaultValue)
        }

        override fun getFloatSetting(namespace: SettingsNamespace, key: String, defaultValue: Float): Float {
            otherSettingReads.incrementAndGet()
            return delegate.getFloatSetting(namespace, key, defaultValue)
        }

        override fun getStringSetting(namespace: SettingsNamespace, key: String): String? {
            otherSettingReads.incrementAndGet()
            return delegate.getStringSetting(namespace, key)
        }

        override fun isWifiEnabledDirect(): Boolean? {
            connectivityReads.incrementAndGet()
            return delegate.isWifiEnabledDirect()
        }

        override fun isBluetoothEnabledDirect(): Boolean? {
            connectivityReads.incrementAndGet()
            return delegate.isBluetoothEnabledDirect()
        }

        override fun isDndEnabledDirect(): Boolean? {
            connectivityReads.incrementAndGet()
            return delegate.isDndEnabledDirect()
        }
    }

    private class CountingRefreshRateIo(
        private val delegate: RefreshRateSettingsIo,
    ) : RefreshRateSettingsIo by delegate {
        val peakReads = AtomicInteger()
        val minReads = AtomicInteger()
        val activeDisplayReads = AtomicInteger()
        val maxSupportedReads = AtomicInteger()

        fun reset() {
            peakReads.set(0)
            minReads.set(0)
            activeDisplayReads.set(0)
            maxSupportedReads.set(0)
        }

        override fun readPeakRefreshRate(): Float? {
            peakReads.incrementAndGet()
            return delegate.readPeakRefreshRate()
        }

        override fun readMinRefreshRate(): Float? {
            minReads.incrementAndGet()
            return delegate.readMinRefreshRate()
        }

        override fun readActiveDisplayRefreshRate(): Float {
            activeDisplayReads.incrementAndGet()
            return delegate.readActiveDisplayRefreshRate()
        }

        override fun readMaxSupportedRefreshRate(): Float {
            maxSupportedReads.incrementAndGet()
            return delegate.readMaxSupportedRefreshRate()
        }

        fun totalReads(): Int = peakReads.get() + minReads.get() + activeDisplayReads.get() + maxSupportedReads.get()
    }

    private val fakePowerDelegate = object : PowerPanelDelegate {
        override val performanceOptions: List<PerformanceOption> = PowerPanelContract.STOCK_PERFORMANCE_OPTIONS
        override val performanceMode = MutableStateFlow(1)
        override val fanMode = MutableStateFlow(4)
        override val fanSpeed = MutableStateFlow(50)
        override fun setPerformanceMode(mode: Int) = Unit
        override fun setFanMode(mode: Int) = Unit
        override fun setCustomFanSpeed(speed: Int, temporary: Boolean) = Unit
    }

    private fun newRuntime(): Triple<PanelRuntime, CountingPlatformGateway, CountingRefreshRateIo> {
        val platform = CountingPlatformGateway(AndroidThorPlatformGateway(app))
        lateinit var refreshIo: CountingRefreshRateIo
        val runtime = PanelRuntime(
            appContext = app,
            platform = platform,
            refreshRateIo = { bridge ->
                CountingRefreshRateIo(AndroidRefreshRateSettingsIo(app, bridge)).also { refreshIo = it }
            },
        )
        return Triple(runtime, platform, refreshIo)
    }

    @Before fun setUp() {
        RootClient.shared.transport = RootTransport { command ->
            if ("launch_panel_worker" in command) throw IllegalStateException("no worker in this test")
            null
        }
        Settings.System.putFloat(app.contentResolver, AndroidRefreshRateSettingsIo.KEY_PEAK_REFRESH_RATE, 120f)
    }

    @After fun tearDown() {
        PowerPanelContract.delegate = null
        RootClient.shared.transport = BinderTransport
    }

    private fun drain(runtime: PanelRuntime) {
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idle()
            val latch = CountDownLatch(1)
            runtime.prefs.writeAsync { latch.countDown() }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun keepScreenOnObserverCount(): Int =
        shadowOf(app.contentResolver).getContentObservers(
            Settings.System.getUriFor(ThorSystemControls.KEY_KEEP_SCREEN_ON),
        ).size

    @Test fun openingPanelReadsSettingsConnectivityAndRefreshRateOnce() {
        val (runtime, platform, refreshIo) = newRuntime()
        try {
            // With Voimathor's Power delegate installed, stock power/fan settings are skipped too.
            PowerPanelContract.delegate = fakePowerDelegate
            platform.reset()
            refreshIo.reset()

            runtime.prepareForOverlayOpen(forcedTab = 1)
            runtime.onOverlayVisibilityChanged(true)
            drain(runtime)

            assertEquals("thor settings read once", 12, platform.thorSettingsReads.get())
            assertEquals("connectivity read once", 4, platform.connectivityReads.get())
            assertEquals("stock power/fan skipped when Power delegate owns them", 0, platform.stockPowerFanReads.get())
            assertEquals("other control settings read once", 6, platform.otherSettingReads.get())
            assertEquals("refresh rate read once", 2, refreshIo.totalReads())
            assertEquals(1, refreshIo.maxSupportedReads.get())
            assertEquals(1, refreshIo.peakReads.get())

            // Changing fan_speed from outside does not read stock fan_speed while Power delegate is active.
            Settings.System.putInt(app.contentResolver, PanelRuntime.KEY_FAN_SPEED, 80)
            drain(runtime)
            assertEquals(0, platform.stockPowerFanReads.get())

            runtime.onOverlayVisibilityChanged(false)
            drain(runtime)

            // Without Power delegate, stock power/fan are read once on open and heard on change.
            PowerPanelContract.delegate = null
            platform.reset()
            refreshIo.reset()

            runtime.prepareForOverlayOpen(forcedTab = 1)
            runtime.onOverlayVisibilityChanged(true)
            drain(runtime)

            assertEquals("thor settings read once", 12, platform.thorSettingsReads.get())
            assertEquals("connectivity read once", 4, platform.connectivityReads.get())
            assertEquals("stock power/fan read once without delegate", 3, platform.stockPowerFanReads.get())
            assertEquals("other control settings read once", 6, platform.otherSettingReads.get())
            assertEquals("refresh rate read once", 2, refreshIo.totalReads())

            platform.reset()
            Settings.System.putInt(app.contentResolver, PanelRuntime.KEY_FAN_SPEED, 65)
            drain(runtime)
            assertEquals(1, platform.stockPowerFanReads.get())
            assertEquals(65, runtime.uiState.value.customFanSpeed)
        } finally {
            runtime.onOverlayVisibilityChanged(false)
            drain(runtime)
        }
    }

    @Test fun outsideChangeDuringOpenIsStillHeard() {
        val (runtime, _, _) = newRuntime()
        try {
            Settings.System.putInt(app.contentResolver, ThorSystemControls.KEY_KEEP_SCREEN_ON, 0)
            runtime.prepareForOverlayOpen(forcedTab = 1)
            // Change arrives between prepareForOverlayOpen and onOverlayVisibilityChanged(true).
            Settings.System.putInt(app.contentResolver, ThorSystemControls.KEY_KEEP_SCREEN_ON, 1)
            runtime.onOverlayVisibilityChanged(true)
            drain(runtime)

            assertTrue(runtime.controls.state.value.keepScreenOn)
            assertEquals(1, keepScreenOnObserverCount())
        } finally {
            runtime.onOverlayVisibilityChanged(false)
            drain(runtime)
        }
    }

    @Test fun directVisibilityOpenWithoutPrepareStillCatchesUp() {
        val (runtime, platform, refreshIo) = newRuntime()
        try {
            Settings.System.putInt(app.contentResolver, ThorSystemControls.KEY_KEEP_SCREEN_ON, 1)
            platform.reset()
            refreshIo.reset()

            runtime.onOverlayVisibilityChanged(true)
            drain(runtime)

            assertEquals(12, platform.thorSettingsReads.get())
            assertEquals(4, platform.connectivityReads.get())
            assertEquals(2, refreshIo.totalReads())
            assertTrue(runtime.controls.state.value.keepScreenOn)
            assertEquals(1, keepScreenOnObserverCount())
        } finally {
            runtime.onOverlayVisibilityChanged(false)
            drain(runtime)
        }
    }

    @Test fun failedOverlayShowStopsPreparedObservers() {
        val (runtime, _, _) = newRuntime()
        val host = PanelOverlayHost(
            context = app,
            bridge = runtime.bridge,
            uiState = runtime.uiState,
            callbacks = runtime.callbacks,
            onVisibilityChanged = runtime::onOverlayVisibilityChanged,
        )
        try {
            assertEquals(0, keepScreenOnObserverCount())
            runtime.prepareForOverlayOpen(forcedTab = 1)
            assertEquals(1, keepScreenOnObserverCount())

            // Bottom display (Display 4) is absent in this Robolectric environment, so show() fails cleanly.
            host.show(
                blurPercent = 0,
                backgroundTransparencyPercent = 0,
                dualModeTouchLocked = false,
                immediate = true,
                onFailed = runtime::cancelPreparedOverlayOpen,
            )
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse(host.isShowing)
            assertEquals("observers stopped after failed attach", 0, keepScreenOnObserverCount())
        } finally {
            runtime.onOverlayVisibilityChanged(false)
            drain(runtime)
        }
    }

    @Test fun cancelPreparedOverlayOpenDoesNotStopAlreadyVisiblePanel() {
        val (runtime, _, _) = newRuntime()
        try {
            runtime.prepareForOverlayOpen(forcedTab = 1)
            runtime.onOverlayVisibilityChanged(true)
            drain(runtime)
            assertEquals(1, keepScreenOnObserverCount())

            runtime.cancelPreparedOverlayOpen()
            assertEquals(1, keepScreenOnObserverCount())
        } finally {
            runtime.onOverlayVisibilityChanged(false)
            drain(runtime)
        }
    }
}
