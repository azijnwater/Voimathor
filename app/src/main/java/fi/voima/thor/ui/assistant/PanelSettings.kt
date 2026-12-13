package fi.voima.thor.ui.assistant

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.panel.model.TileOrderState
import fi.voima.thor.panel.service.PanelRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/** Reactive snapshot of all panel settings read by the Bottom screen UI pages. */
data class PanelSettingsSnapshot(
    val themeId: Int,
    val customAccentArgb: Int,
    val overlayTransparencyPercent: Int,
    val overlayCardTransparencyPercent: Int,
    val overlayBlurPercent: Int,
    val hwShortPressEnabled: Boolean,
    val hwLongPressEnabled: Boolean,
    val rememberLastTab: Boolean,
    val rememberLastQuickTogglePage: Boolean,
    val showCloseBottomScreenTip: Boolean,
    val showLedBrightnessSlider: Boolean,
    val showSwapScreensButton: Boolean,
    val showEditButton: Boolean,
    val showTasksButton: Boolean,
    val accurateGameFps: Boolean,
    val cpuFreqScalingMode: Boolean,
    val tempFahrenheit: Boolean,
    val screenshotTargetMode: Int,
    val screenshotCombineBoth: Boolean,
    val tileOrder: TileOrderState,
    val helperConnected: Boolean,
)

/**
 * Voimathor's handle on its in-process [PanelRuntime] settings store.
 *
 * All mutations run in order on [PanelRuntime.prefs]'s single-threaded IO executor so root and
 * settings writes stay off the UI thread while immediately updating the in-process panel state.
 */
class PanelSettings(context: Context) {
    val runtime: PanelRuntime = PanelRuntime.get(context.applicationContext)

    val snapshot: StateFlow<PanelSettingsSnapshot> = runtime.prefs.revision
        .map { readSnapshot() }
        .stateIn(runtime.scope, SharingStarted.Eagerly, readSnapshot())

    /** Whether root (`RootClient.shared.available()`) is answering, refreshed on resume and by Diagnostics. */
    var rootAvailable by mutableStateOf(false)
        private set

    /** Whether the privileged helper daemon is connected. */
    var helperConnected by mutableStateOf(runtime.bridge.isDaemonConnected)
        private set

    /** True when the stock DualScreenAssistant is suppressed ("Use this panel for the AYN button" on). */
    var stockDisabled by mutableStateOf(runtime.replaceStockPreferred)

    fun readSnapshot(): PanelSettingsSnapshot = PanelSettingsSnapshot(
        themeId = runtime.themeId,
        customAccentArgb = runtime.customAccentArgb,
        overlayTransparencyPercent = runtime.overlayTransparencyPercent,
        overlayCardTransparencyPercent = runtime.overlayCardTransparencyPercent,
        overlayBlurPercent = runtime.overlayBlurPercent,
        hwShortPressEnabled = runtime.hwShortPressEnabled,
        hwLongPressEnabled = runtime.hwLongPressEnabled,
        rememberLastTab = runtime.rememberLastTab,
        rememberLastQuickTogglePage = runtime.rememberLastQuickTogglePage,
        showCloseBottomScreenTip = !runtime.noMoreCloseTip,
        showLedBrightnessSlider = runtime.showLedBrightnessSlider,
        showSwapScreensButton = runtime.showSwapScreensButton,
        showEditButton = runtime.showEditButton,
        showTasksButton = runtime.showTasksButton,
        accurateGameFps = runtime.accurateGameFps,
        cpuFreqScalingMode = runtime.cpuFreqScalingMode,
        tempFahrenheit = runtime.tempFahrenheit,
        screenshotTargetMode = runtime.screenshotTargetMode,
        screenshotCombineBoth = runtime.screenshotCombineBoth,
        tileOrder = runtime.getTileOrderState(),
        helperConnected = runtime.bridge.isDaemonConnected,
    )

    fun write(block: PanelRuntime.() -> Unit) {
        runCatching { runtime.block() }
    }

    /** Refreshes hardware controls, refresh rate, and root/helper status on resume. */
    suspend fun refreshOnResume() {
        withContext(Dispatchers.IO) {
            runtime.controls.refreshAll()
            runtime.refreshRate.refresh()
        }
        refreshStatus()
    }

    suspend fun refreshStatus() {
        val (rootOk, connected, replaceStock) = withContext(Dispatchers.IO) {
            val root = RootClient.shared.available()
            val daemonUp = runtime.bridge.isDaemonConnected
            val replaced = if (daemonUp) !runtime.bridge.isStockAssistantActive() else runtime.replaceStockPreferred
            Triple(root, daemonUp, replaced)
        }
        rootAvailable = rootOk
        helperConnected = connected
        stockDisabled = replaceStock
    }
}
