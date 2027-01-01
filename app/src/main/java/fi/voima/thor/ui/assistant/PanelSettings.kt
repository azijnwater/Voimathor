package fi.voima.thor.ui.assistant

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.panel.keyboard.KeyboardColours
import fi.voima.thor.panel.keyboard.TypeLayout
import fi.voima.thor.panel.root.StockReturns
import fi.voima.thor.panel.model.TileOrderState
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Reactive snapshot of all panel settings read by the Bottom screen UI pages. */
data class PanelSettingsSnapshot(
    val themeId: Int,
    val panelStyle: PanelStyle,
    val customAccentArgb: Int,
    val customThemeColors: CustomThemeColors = CustomThemeColors.DEFAULT,
    val panelFont: PanelFont = PanelFont.DEFAULT,
    val overlayTransparencyPercent: Int,
    val overlayCardTransparencyPercent: Int,
    val overlayBlurPercent: Int,
    val oledPixelShift: Boolean,
    val oledIdleAutoDim: Boolean,
    val bottomOffWhenIdle: Boolean = false,
    /** What the AYN button does on a press, a hold and two presses; null for nothing. */
    val hwPressAction: ShortcutPick?,
    val hwHoldAction: ShortcutPick?,
    val hwDoublePressAction: ShortcutPick? = null,
    val rememberLastTab: Boolean,
    val rememberLastQuickTogglePage: Boolean,
    val showCloseBottomScreenTip: Boolean,
    val showLedBrightnessSlider: Boolean,
    val showSwapScreensButton: Boolean,
    val swapStayApps: Set<String> = emptySet(),
    /** Null for Android's own. */
    val homeAppTop: String? = null,
    val homeAppBottom: String? = null,
    val replaceAndroidsRecents: Boolean = true,
    val keyboardForTextFields: Boolean,
    val keyboardLayout: TypeLayout = TypeLayout.AUTO,
    val keyboardModes: List<fi.voima.thor.panel.keyboard.KeyboardMode> = fi.voima.thor.panel.keyboard.KeyboardMode.entries,
    val keyboardVibrate: Boolean = false,
    val keyboardController: Boolean = false,
    val keyboardSwipe: Boolean = true,
    val keyboardPlace: fi.voima.thor.panel.keyboard.KeyPlace = fi.voima.thor.panel.keyboard.KeyPlace.MIDDLE,
    val keyboardColours: KeyboardColours = KeyboardColours(),
    val touchpadTouches: Boolean = false,
    val twoTouchpads: Boolean = false,
    val showEditButton: Boolean,
    val showTasksButton: Boolean,
    val showNetworkSpeed: Boolean = true,
    val showBatteryTimeLeft: Boolean = true,
    val showFrameTimeGraph: Boolean = true,
    val showConnectionIcons: Boolean = true,
    val accurateGameFps: Boolean,
    val cpuFreqScalingMode: Boolean,
    val tempFahrenheit: Boolean,
    val screenshotTargetMode: Int,
    val screenshotCombineBoth: Boolean,
    val tileOrder: TileOrderState,
    val availableTileKeys: Set<String>,
    val replaceStock: Boolean,
    val revision: Long = 0,
)

class PanelSettings(context: Context) {
    val runtime: PanelRuntime = PanelRuntime.get(context.applicationContext)

    private val snapshots = combine(
        runtime.prefs.revision,
        runtime.uiState.map { it.availableTileKeys }.distinctUntilChanged(),
    ) { _, _ -> readSnapshot() }

    /** The screen owns the collection. A sharing job on the panel service would outlive every visit. */
    @Composable
    fun snapshot(): PanelSettingsSnapshot {
        val initial = remember(this) { readSnapshot() }
        return snapshots.collectAsStateWithLifecycle(initial).value
    }

    /** Whether root (`RootClient.shared.available()`) is answering, refreshed on resume and by Diagnostics. */
    var rootAvailable by mutableStateOf(false)
        private set

    /** Whether the privileged helper daemon is connected. */
    val connection = runtime.bridge.daemon.connection

    /** True when the stock DualScreenAssistant is suppressed ("Use this panel for the AYN button" on). */
    var stockDisabled by mutableStateOf(runtime.takesOverStock)
        private set

    fun readSnapshot(): PanelSettingsSnapshot = PanelSettingsSnapshot(
        revision = runtime.prefs.revision.value,
        themeId = runtime.themeId,
        panelStyle = runtime.panelStyle,
        customAccentArgb = runtime.customAccentArgb,
        customThemeColors = runtime.customThemeColors,
        panelFont = runtime.panelFont,
        overlayTransparencyPercent = runtime.overlayTransparencyPercent,
        overlayCardTransparencyPercent = runtime.overlayCardTransparencyPercent,
        overlayBlurPercent = runtime.overlayBlurPercent,
        oledPixelShift = runtime.oledPixelShift,
        oledIdleAutoDim = runtime.oledIdleAutoDim,
        bottomOffWhenIdle = runtime.bottomOffWhenIdle,
        hwPressAction = runtime.hwPressAction,
        hwHoldAction = runtime.hwHoldAction,
        hwDoublePressAction = runtime.hwDoublePressAction,
        rememberLastTab = runtime.rememberLastTab,
        rememberLastQuickTogglePage = runtime.rememberLastQuickTogglePage,
        showCloseBottomScreenTip = !runtime.noMoreCloseTip,
        showLedBrightnessSlider = runtime.showLedBrightnessSlider,
        showSwapScreensButton = runtime.showSwapScreensButton,
        swapStayApps = runtime.swapStayApps,
        homeAppTop = runtime.homeAppTop,
        homeAppBottom = runtime.homeAppBottom,
        replaceAndroidsRecents = runtime.replaceAndroidsRecents,
        keyboardForTextFields = runtime.keyboardForTextFields,
        keyboardLayout = runtime.keyboardLayout,
        keyboardModes = runtime.keyboardModes,
        keyboardVibrate = runtime.keyboardVibrate,
        keyboardController = runtime.keyboardController,
        keyboardSwipe = runtime.keyboardSwipe,
        keyboardPlace = runtime.keyboardPlace,
        keyboardColours = runtime.keyboardColours,
        touchpadTouches = runtime.touchpadTouches,
        twoTouchpads = runtime.twoTouchpads,
        showEditButton = runtime.showEditButton,
        showTasksButton = runtime.showTasksButton,
        showNetworkSpeed = runtime.showNetworkSpeed,
        showBatteryTimeLeft = runtime.showBatteryTimeLeft,
        showFrameTimeGraph = runtime.showFrameTimeGraph,
        showConnectionIcons = runtime.showConnectionIcons,
        accurateGameFps = runtime.accurateGameFps,
        cpuFreqScalingMode = runtime.cpuFreqScalingMode,
        tempFahrenheit = runtime.tempFahrenheit,
        screenshotTargetMode = runtime.screenshotTargetMode,
        screenshotCombineBoth = runtime.screenshotCombineBoth,
        tileOrder = runtime.getTileOrderState(),
        availableTileKeys = runtime.uiState.value.availableTileKeys,
        replaceStock = runtime.replaceStockPreferred,
    )

    fun write(block: PanelRuntime.() -> Unit) {
        runtime.block()
    }

    /** Refreshes hardware controls and refresh rate on resume. */
    suspend fun refreshOnResume() {
        withContext(Dispatchers.IO) {
            runtime.controls.refreshAll(includePrivilegedCast = false, mayStartHelper = false)
            runtime.refreshRate.refresh()
        }
    }

    /** Restarts the panel helper and, when Voimathor owns the AYN button, takes it back from the stock panel. */
    suspend fun reconnect() {
        withContext(Dispatchers.IO) {
            // Setup's tile editor gets here too, and until setup is finished the stock panel keeps the button.
            val replace = runtime.takesOverStock
            runtime.bridge.initialize(replace)
            if (replace) {
                runtime.bridge.setStockSuppressionActive(true)
                runtime.bridge.suppressStockAssistant()
            }
            runtime.controls.refreshAll(includePrivilegedCast = false)
            runtime.refreshRate.refresh()
        }
        refreshStatus()
    }

    suspend fun refreshStatus() {
        val s = withContext(Dispatchers.IO) { PanelStatus.read(runtime) }
        rootAvailable = s.rootAvailable
        if (s.helperConnected == connection.value) stockDisabled = s.stockDisabled
    }
}

/** What the panel connection rows (System > Diagnostics) show. */
data class PanelStatus(
    val helperConnected: Boolean,
    val rootAvailable: Boolean,
    val stockDisabled: Boolean,
    val stockReturns: StockReturns? = null,
) {
    companion object {
        /** Asks root and the helper; off the main thread. */
        fun read(runtime: PanelRuntime): PanelStatus {
            val daemonUp = runtime.bridge.isDaemonConnected
            return PanelStatus(
                helperConnected = daemonUp,
                rootAvailable = RootClient.shared.available(),
                stockDisabled = if (daemonUp) !runtime.bridge.isStockAssistantActive() else runtime.takesOverStock,
                stockReturns = if (daemonUp) runtime.bridge.getDiagnostics()?.stockReturns else null,
            )
        }
    }
}
