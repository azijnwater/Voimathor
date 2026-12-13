package fi.voima.thor.panel.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.TelemetryParsers
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.controls.TriggerMode
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.theme.ThorMetrics
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Render-ready item in the Settings quick-toggle grid. */
data class QuickToggleTileUi(
    val tile: PanelTile,
    val label: String = tile.defaultLabel,
    val active: Boolean = false,
    val enabled: Boolean = true,
    val icon: PanelIcon = PanelIcons.forTile(tile),
)

/**
 * Immutable UI state for [ThorPanelScreen].
 *
 * Shared across the live Display 4 overlay, Setup Wizard preview, and Robolectric Compose tests.
 */
data class ThorPanelUiState(
    val palette: PanelPalette = PanelThemes.STOCK_DARK,
    val themeId: Int = PanelThemeId.STOCK_DARK,
    val customAccentArgb: Int = PanelThemes.DEFAULT_CUSTOM_ACCENT.toArgb(),
    val backgroundTransparencyPercent: Int = 0,
    val cardTransparencyPercent: Int = 0,
    val layout: PanelLayout = PanelLayout.STANDARD,
    val activeTab: Int = 0,
    val initialQuickTogglePage: Int = 0,
    val showSwapScreensButton: Boolean = false,
    val showStickLightsSlider: Boolean = false,
    val showTasksButton: Boolean = true,
    val showEditButton: Boolean = true,
    val statusBar: PanelStatusBarState = PanelStatusBarState(),
    val displayMode: Int = DisplayMode.DUAL,
    val focusLock: Int = DisplayMode.FOCUS_AUTO,
    val dualBrightness: Int = 50,
    val topBrightness: Int = 50,
    val bottomBrightness: Int = 50,
    val isDualBrightnessActive: Boolean = true,
    val dualVolume: Int = 50,
    val topVolume: Int = 50,
    val bottomVolume: Int = 50,
    val isDualVolumeActive: Boolean = true,
    val stockLightsOn: Boolean = true,
    val stockLightsBrightness: Int = 50,
    val lightsState: LightsPanelState? = null,
    val refreshRateHz: Int = 120,
    val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
    val tempFahrenheit: Boolean = false,
    val quickTiles: List<QuickToggleTileUi> = emptyList(),
    val performanceOptions: List<PerformanceOption> = emptyList(),
    val performanceMode: Int = 0,
    val fanMode: Int = 4,
    val customFanSpeed: Int = 60,
    val controllerStyle: ControllerStyle = ControllerStyle.ODIN,
    val triggerMode: TriggerMode = TriggerMode.BOTH,
    val screenshotDefaultTarget: Int = 2,
    val screenshotCombineBoth: Boolean = false,
    val recordInternalAudio: Boolean = true,
    val recordMicrophone: Boolean = false,
    val recordFps: Int = 60,
    val replaySaveOptions: List<ReplaySaveOption> = emptyList(),
    val replayDefaultOption: Int = 0,
    val replayEnabled: Boolean = false,
    val activeDialog: PanelDialog? = null,
)

/** Callbacks emitted by [ThorPanelScreen]. */
data class ThorPanelCallbacks(
    val onDismissPanel: () -> Unit = {},
    val onSelectTab: (Int) -> Unit = {},
    val onTasksClick: () -> Unit = {},
    val onEditClick: () -> Unit = {},
    val onClockClick: () -> Unit = {},
    val onStopRecordingClick: () -> Unit = {},
    val onSelectDisplayMode: (Int) -> Unit = {},
    val onSwapScreensClick: () -> Unit = {},
    val onDualBrightnessChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onTopBrightnessChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onBottomBrightnessChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onStickLightsSliderChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onDualVolumeChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onTopVolumeChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onBottomVolumeChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onToggleRefreshRate: () -> Unit = {},
    val onToggleTempUnit: () -> Unit = {},
    val onQuickTileClick: (PanelTile) -> Unit = {},
    val onQuickTileLongClick: (PanelTile) -> Unit = {},
    val onQuickTogglePageChanged: (Int) -> Unit = {},
    val onDismissDialog: () -> Unit = {},
    val onSelectPerformanceMode: (Int) -> Unit = {},
    val onSelectFanMode: (Int) -> Unit = {},
    val onCustomFanSpeedChange: (Int) -> Unit = {},
    val onSelectFocusMode: (Int) -> Unit = {},
    val onSelectControllerStyle: (ControllerStyle) -> Unit = {},
    val onSelectTheme: (Int) -> Unit = {},
    val onSelectCustomAccent: (Int) -> Unit = {},
    val onSelectTriggerMode: (TriggerMode) -> Unit = {},
    val onCaptureScreenshot: (target: Int, combineBoth: Boolean, setAsDefault: Boolean) -> Unit = { _, _, _ -> },
    val onScreenshotCombineChange: (Boolean) -> Unit = {},
    val onStartScreenRecord: (target: Int) -> Unit = {},
    val onRecordInternalAudioChange: (Boolean) -> Unit = {},
    val onRecordMicrophoneChange: (Boolean) -> Unit = {},
    val onRecordFpsChange: (Int) -> Unit = {},
    val onSaveReplay: (Int) -> Unit = {},
    val onReplayEnabledChange: (Boolean) -> Unit = {},
    val onLightsSetSticks: (Boolean) -> Unit = {},
    val onLightsSetBrightness: (Int) -> Unit = {},
    val onLightsPickChip: (String) -> Unit = {},
    val onLightsOpenInApp: () -> Unit = {},
    val onConfirmCloseBottomScreen: (doNotShowAgain: Boolean) -> Unit = {},
)

/**
 * Root Thor bottom-screen panel composable (§3).
 */
@Composable
fun ThorPanelScreen(
    state: ThorPanelUiState,
    callbacks: ThorPanelCallbacks = ThorPanelCallbacks(),
    modifier: Modifier = Modifier,
) {
    val bgAlpha = ThorMetrics.surfaceAlpha(state.backgroundTransparencyPercent)
    val cardAlpha = ThorMetrics.surfaceAlpha(state.cardTransparencyPercent)
    val effectiveTab = if (!state.layout.modePageShown) 1 else state.activeTab.coerceIn(0, 1)
    val dialogOpen = state.activeDialog != null
    val panelCanFocus = !dialogOpen

    val perPage = state.layout.perPage
    val pageCount = TileOrder.pageCount(state.quickTiles.size, perPage)
    val clampedInitialPage = TileOrder.clampPage(state.initialQuickTogglePage, pageCount)
    val pagerState = rememberPagerState(
        initialPage = clampedInitialPage,
        pageCount = { pageCount },
    )
    val scope = rememberCoroutineScope()

    LaunchedEffect(pagerState.currentPage) {
        callbacks.onQuickTogglePageChanged(pagerState.currentPage)
    }

    PanelViewport(
        palette = state.palette,
        modifier = modifier
            .background(state.palette.primaryBackground.copy(alpha = bgAlpha))
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_UP && isBackKey(native.keyCode)) {
                    if (dialogOpen) {
                        callbacks.onDismissDialog()
                    } else {
                        callbacks.onDismissPanel()
                    }
                    return@onPreviewKeyEvent true
                }
                if (!dialogOpen && effectiveTab == 1 && native.action == AndroidKeyEvent.ACTION_DOWN) {
                    if (native.keyCode == AndroidKeyEvent.KEYCODE_BUTTON_L1 && pagerState.currentPage > 0) {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                        return@onPreviewKeyEvent true
                    }
                    if (native.keyCode == AndroidKeyEvent.KEYCODE_BUTTON_R1 &&
                        pagerState.currentPage < pageCount - 1
                    ) {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                        return@onPreviewKeyEvent true
                    }
                }
                false
            },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                PanelStatusBar(
                    state = state.statusBar,
                    onClockClick = callbacks.onClockClick,
                    onRecordingBadgeClick = callbacks.onStopRecordingClick,
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = 15.tdp, end = 15.tdp, bottom = 5.tdp),
                ) {
                    if (effectiveTab == 0 && state.layout.modePageShown) {
                        ModePage(
                            state = state,
                            callbacks = callbacks,
                            cardAlpha = cardAlpha,
                            canFocus = panelCanFocus,
                        )
                    } else {
                        SettingsPage(
                            state = state,
                            callbacks = callbacks,
                            pagerState = pagerState,
                            pageCount = pageCount,
                            cardAlpha = cardAlpha,
                            canFocus = panelCanFocus,
                        )
                    }
                }

                PanelNavBar(
                    modePageShown = state.layout.modePageShown,
                    activeTab = effectiveTab,
                    showTasksButton = state.showTasksButton,
                    showEditButton = state.showEditButton,
                    cardAlpha = cardAlpha,
                    canFocus = panelCanFocus,
                    onSelectTab = callbacks.onSelectTab,
                    onTasksClick = callbacks.onTasksClick,
                    onEditClick = callbacks.onEditClick,
                )
            }

            if (state.activeDialog != null) {
                PanelDialogHost(
                    dialog = state.activeDialog,
                    state = state,
                    callbacks = callbacks,
                )
            }
        }
    }
}

@Composable
private fun ModePage(
    state: ThorPanelUiState,
    callbacks: ThorPanelCallbacks,
    cardAlpha: Float,
    canFocus: Boolean,
) {
    val palette = LocalPanelPalette.current
    val cardColor = palette.panelBackground.copy(alpha = cardAlpha)
    val cardShape = RoundedCornerShape(20.tdp)

    val showDisplayModes = state.layout.displayModes
    val showBrightness = state.layout.brightness
    val showVolume = state.layout.volume
    val showSliders = showBrightness || showVolume

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val contentHeight = maxHeight
        // Exact §3.3 dynamic 4-slider reserved height formula
        val referenceThreeSliderHeight = ((contentHeight * 0.5f) - 10.tdp).coerceAtLeast(120.dp)
        val dynamicSliderHeight = referenceThreeSliderHeight * 0.2933f
        val dynamicCardVerticalPad = referenceThreeSliderHeight * 0.06f
        val reservedLowerRowHeight = (dynamicSliderHeight * 4) + (dynamicCardVerticalPad * 2)

        Column(modifier = Modifier.fillMaxSize()) {
            if (showDisplayModes) {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = 8.tdp)
                        .clip(cardShape)
                        .background(cardColor)
                        .padding(vertical = 8.tdp),
                    contentAlignment = Alignment.Center,
                ) {
                    val count = if (state.showSwapScreensButton) 4 else 3
                    val maxLabelWidth = ((maxWidth / count) - 30.tdp).coerceAtLeast(72.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PanelTileButton(
                            icon = PanelIcons.displayDual,
                            label = "Dual Screen",
                            selected = state.displayMode == DisplayMode.DUAL,
                            variant = PanelTileVariant.MODE,
                            labelMaxWidth = maxLabelWidth,
                            canFocus = canFocus,
                            onClick = { callbacks.onSelectDisplayMode(DisplayMode.DUAL) },
                            modifier = Modifier.padding(horizontal = 15.tdp, vertical = 6.tdp),
                        )
                        PanelTileButton(
                            icon = PanelIcons.displayTopOnly,
                            label = "Top only",
                            selected = state.displayMode == DisplayMode.TOP_ONLY,
                            variant = PanelTileVariant.MODE,
                            labelMaxWidth = maxLabelWidth,
                            canFocus = canFocus,
                            onClick = { callbacks.onSelectDisplayMode(DisplayMode.TOP_ONLY) },
                            modifier = Modifier.padding(horizontal = 15.tdp, vertical = 6.tdp),
                        )
                        PanelTileButton(
                            icon = PanelIcons.displayBottomOnly,
                            label = "Bottom only",
                            selected = state.displayMode == DisplayMode.BOTTOM_ONLY,
                            variant = PanelTileVariant.MODE,
                            labelMaxWidth = maxLabelWidth,
                            canFocus = canFocus,
                            onClick = { callbacks.onSelectDisplayMode(DisplayMode.BOTTOM_ONLY) },
                            modifier = Modifier.padding(horizontal = 15.tdp, vertical = 6.tdp),
                        )
                        if (state.showSwapScreensButton) {
                            PanelTileButton(
                                icon = PanelIcons.swapScreens,
                                label = "Swap Screens",
                                selected = false,
                                variant = PanelTileVariant.MODE,
                                labelMaxWidth = maxLabelWidth,
                                canFocus = canFocus,
                                onClick = callbacks.onSwapScreensClick,
                                modifier = Modifier.padding(horizontal = 15.tdp, vertical = 6.tdp),
                            )
                        }
                    }
                }
            }

            if (showDisplayModes && showSliders) {
                Spacer(modifier = Modifier.height(10.tdp))
            }

            if (showSliders) {
                val lowerRowModifier = if (showDisplayModes) {
                    Modifier
                        .fillMaxWidth()
                        .height(reservedLowerRowHeight)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .weight(0.50f)
                        .padding(top = 8.tdp)
                }

                Row(
                    modifier = lowerRowModifier,
                    horizontalArrangement = Arrangement.spacedBy(10.tdp),
                ) {
                    if (showBrightness) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(cardShape)
                                .background(cardColor)
                                .padding(horizontal = 10.tdp, vertical = dynamicCardVerticalPad),
                            verticalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            PanelHorizontalSlider(
                                value = state.dualBrightness,
                                onValueChange = callbacks.onDualBrightnessChange,
                                label = "Dual Screen",
                                icon = PanelIcons.forBrightness(state.dualBrightness),
                                isFillDimmed = !state.isDualBrightnessActive,
                                canFocus = canFocus,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(dynamicSliderHeight),
                            )
                            PanelHorizontalSlider(
                                value = state.topBrightness,
                                onValueChange = callbacks.onTopBrightnessChange,
                                label = "Top Screen",
                                icon = PanelIcons.forBrightness(state.topBrightness),
                                canFocus = canFocus,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(dynamicSliderHeight),
                            )
                            PanelHorizontalSlider(
                                value = state.bottomBrightness,
                                onValueChange = callbacks.onBottomBrightnessChange,
                                label = "Bottom Screen",
                                icon = PanelIcons.forBrightness(state.bottomBrightness),
                                canFocus = canFocus,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(dynamicSliderHeight),
                            )
                            if (state.showStickLightsSlider) {
                                val lights = state.lightsState
                                val stickValue = lights?.brightness ?: state.stockLightsBrightness
                                val stickDimmed = lights?.let { !it.sticksOn } ?: !state.stockLightsOn
                                val minStick = if (lights != null) LightsPanelContract.MIN_BRIGHTNESS else 0
                                PanelHorizontalSlider(
                                    value = stickValue,
                                    onValueChange = { pct, temp ->
                                        val coerced = if (lights != null) {
                                            pct.coerceAtLeast(LightsPanelContract.MIN_BRIGHTNESS)
                                        } else {
                                            pct
                                        }
                                        callbacks.onStickLightsSliderChange(coerced, temp)
                                    },
                                    label = "Stick lights",
                                    icon = PanelIcons.stickLights,
                                    isFillDimmed = stickDimmed,
                                    minValue = minStick,
                                    canFocus = canFocus,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(dynamicSliderHeight),
                                )
                            }
                        }
                    }

                    if (showVolume) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(cardShape)
                                .background(cardColor)
                                .padding(horizontal = 10.tdp, vertical = dynamicCardVerticalPad),
                            verticalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            PanelHorizontalSlider(
                                value = state.dualVolume,
                                onValueChange = callbacks.onDualVolumeChange,
                                label = "Dual Screen",
                                icon = PanelIcons.forVolume(state.dualVolume),
                                isFillDimmed = !state.isDualVolumeActive,
                                canFocus = canFocus,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(dynamicSliderHeight),
                            )
                            PanelHorizontalSlider(
                                value = state.topVolume,
                                onValueChange = callbacks.onTopVolumeChange,
                                label = "Top Screen",
                                icon = PanelIcons.forVolume(state.topVolume),
                                canFocus = canFocus,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(dynamicSliderHeight),
                            )
                            PanelHorizontalSlider(
                                value = state.bottomVolume,
                                onValueChange = callbacks.onBottomVolumeChange,
                                label = "Bottom Screen",
                                icon = PanelIcons.forVolume(state.bottomVolume),
                                canFocus = canFocus,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(dynamicSliderHeight),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(
    state: ThorPanelUiState,
    callbacks: ThorPanelCallbacks,
    pagerState: androidx.compose.foundation.pager.PagerState,
    pageCount: Int,
    cardAlpha: Float,
    canFocus: Boolean,
) {
    val palette = LocalPanelPalette.current
    val cardColor = palette.panelBackground.copy(alpha = cardAlpha)
    val cardShape = RoundedCornerShape(20.tdp)

    val topWeight = when (state.layout.readouts) {
        Readouts.FULL -> 0.70f
        Readouts.LINE -> 0.86f
        Readouts.OFF -> 1.00f
    }
    val bottomWeight = when (state.layout.readouts) {
        Readouts.FULL -> 0.30f
        Readouts.LINE -> 0.14f
        Readouts.OFF -> 0f
    }
    val topRowBottomPad = if (state.layout.readouts == Readouts.OFF) 0.tdp else 5.tdp

    Column(modifier = Modifier.fillMaxSize()) {
        // Top row: optional FPS card (0.40) + Quick Toggles card (0.60 or 1.00)
        Row(
            modifier = Modifier
                .weight(topWeight)
                .fillMaxWidth()
                .padding(top = 5.tdp, bottom = topRowBottomPad),
            horizontalArrangement = if (state.layout.fpsCard) {
                Arrangement.spacedBy(10.tdp)
            } else {
                Arrangement.Start
            },
        ) {
            if (state.layout.fpsCard) {
                FpsRefreshCard(
                    fps = state.telemetry.fps,
                    refreshRateHz = state.refreshRateHz,
                    cardColor = cardColor,
                    canFocus = canFocus,
                    onClick = callbacks.onToggleRefreshRate,
                    modifier = Modifier
                        .weight(0.40f)
                        .fillMaxHeight(),
                )
            }

            QuickTogglesCard(
                tiles = state.quickTiles,
                columns = state.layout.shownColumns,
                rows = state.layout.shownRows,
                showLabels = state.layout.toggleNames,
                pagerState = pagerState,
                pageCount = pageCount,
                cardColor = cardColor,
                cardShape = cardShape,
                canFocus = canFocus,
                onTileClick = callbacks.onQuickTileClick,
                onTileLongClick = callbacks.onQuickTileLongClick,
                modifier = Modifier
                    .weight(if (state.layout.fpsCard) 0.60f else 1.0f)
                    .fillMaxHeight(),
            )
        }

        // Bottom row: Telemetry readouts
        if (state.layout.readouts == Readouts.FULL) {
            FullTelemetryRow(
                telemetry = state.telemetry,
                tempFahrenheit = state.tempFahrenheit,
                cardColor = cardColor,
                cardShape = cardShape,
                canFocus = canFocus,
                onToggleTempUnit = callbacks.onToggleTempUnit,
                modifier = Modifier
                    .weight(bottomWeight)
                    .fillMaxWidth()
                    .padding(top = 5.tdp),
            )
        } else if (state.layout.readouts == Readouts.LINE) {
            OneLineTelemetryCard(
                telemetry = state.telemetry,
                tempFahrenheit = state.tempFahrenheit,
                cardColor = cardColor,
                cardShape = cardShape,
                modifier = Modifier
                    .weight(bottomWeight)
                    .fillMaxWidth()
                    .padding(top = 5.tdp),
            )
        }
    }
}

@Composable
private fun FpsRefreshCard(
    fps: Int,
    refreshRateHz: Int,
    cardColor: androidx.compose.ui.graphics.Color,
    canFocus: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val is120 = refreshRateHz >= 90
    val pillFill = if (is120) palette.fps120Fill else palette.fps60Fill
    val pillLabel = if (is120) "120 HZ MODE" else "60 HZ MODE"
    val clampedFps = fps.coerceIn(0, refreshRateHz.coerceAtLeast(60))

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.tdp))
            .background(if (focused) palette.panelBackgroundSelected else cardColor)
            .onFocusChanged { focused = it.isFocused }
            .focusable(enabled = canFocus)
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Top 30%: Refresh-rate pill badge
        Box(
            modifier = Modifier
                .weight(0.30f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .verticalFill(pillFill, RoundedCornerShape(25.tdp))
                    .padding(horizontal = 15.tdp, vertical = 3.tdp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = pillLabel,
                    color = palette.fpsPillText,
                    fontSize = 16.tsp,
                    fontWeight = if (palette.isStock) FontWeight.Normal else FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        // Middle 40%: Canvas-drawn live FPS counter
        val primaryArgb = palette.primary.toArgb()
        val gapPx = with(LocalDensity.current) { 10.tdp.toPx() }
        val marginPx = with(LocalDensity.current) { 10.tdp.toPx() }

        Canvas(
            modifier = Modifier
                .weight(0.40f)
                .fillMaxWidth(),
        ) {
            val numberText = clampedFps.toString()
            val unitText = "FPS"

            val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = primaryArgb
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                textSize = size.height * 0.75f
            }
            val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = primaryArgb
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                textSize = size.height * 0.20f
            }

            val rawWidth = numberPaint.measureText(numberText) + gapPx + unitPaint.measureText(unitText)
            val availableWidth = (size.width - marginPx).coerceAtLeast(1f)
            val scale = if (rawWidth > availableWidth) {
                (availableWidth / rawWidth).coerceIn(0.5f, 1.0f)
            } else {
                1.0f
            }
            if (scale < 1.0f) {
                numberPaint.textSize *= scale
                unitPaint.textSize *= scale
            }

            val numW = numberPaint.measureText(numberText)
            val unitW = unitPaint.measureText(unitText)
            val scaledGap = gapPx * scale
            val totalW = numW + scaledGap + unitW
            val startX = (size.width - totalW) / 2f
            val fm = numberPaint.fontMetrics
            val baseline = size.height / 2f - (fm.ascent + fm.descent) / 2f

            drawContext.canvas.nativeCanvas.drawText(numberText, startX, baseline, numberPaint)
            drawContext.canvas.nativeCanvas.drawText(unitText, startX + numW + scaledGap, baseline, unitPaint)
        }

        // Bottom 30%: "CURRENT FPS" caption
        Box(
            modifier = Modifier
                .weight(0.30f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "CURRENT FPS",
                color = palette.tertiary,
                fontSize = 16.tsp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun QuickTogglesCard(
    tiles: List<QuickToggleTileUi>,
    columns: Int,
    rows: Int,
    showLabels: Boolean,
    pagerState: androidx.compose.foundation.pager.PagerState,
    pageCount: Int,
    cardColor: androidx.compose.ui.graphics.Color,
    cardShape: RoundedCornerShape,
    canFocus: Boolean,
    onTileClick: (PanelTile) -> Unit,
    onTileLongClick: (PanelTile) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val perPage = (columns * rows).coerceAtLeast(1)

    Column(
        modifier = modifier
            .clip(cardShape)
            .background(cardColor),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(0.92f)
                .fillMaxWidth()
                .padding(horizontal = 10.tdp),
        ) { pageIndex ->
            val start = pageIndex * perPage
            val pageTiles = if (start < tiles.size) {
                tiles.subList(start, (start + perPage).coerceAtMost(tiles.size))
            } else {
                emptyList()
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val cellW = maxWidth.value / columns.coerceAtLeast(1)
                val cellH = maxHeight.value / rows.coerceAtLeast(1)
                val baseTileW = 50.5f * ThorMetrics.THOR_DP_TO_CANONICAL
                val baseTileH = PanelLayout.baseTileHeight(
                    topGap = 8f * ThorMetrics.THOR_DP_TO_CANONICAL,
                    qsTileSize = 50.5f * ThorMetrics.THOR_DP_TO_CANONICAL,
                    showLabels = showLabels,
                    qsLabelTopGap = 0f,
                    qsTitleHeight = 29f * ThorMetrics.THOR_DP_TO_CANONICAL,
                )
                val tileScale = PanelLayout.tileScale(
                    cellW = cellW,
                    cellH = cellH,
                    tileW = baseTileW,
                    tileH = baseTileH,
                )
                val textScale = PanelLayout.textScale(tileScale)
                val labelMaxWidth = (cellW * 0.94f).dp

                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceEvenly,
                ) {
                    for (r in 0 until rows) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            for (c in 0 until columns) {
                                val idx = r * columns + c
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (idx < pageTiles.size) {
                                        val item = pageTiles[idx]
                                        PanelTileButton(
                                            icon = item.icon,
                                            label = item.label,
                                            selected = item.active,
                                            variant = PanelTileVariant.QUICK_SETTING,
                                            enabled = item.enabled,
                                            showLabel = showLabels,
                                            tileScale = tileScale,
                                            textScale = textScale,
                                            labelMaxWidth = labelMaxWidth,
                                            canFocus = canFocus,
                                            onClick = { onTileClick(item.tile) },
                                            onLongClick = if (item.tile.supportsLongPress) {
                                                { onTileLongClick(item.tile) }
                                            } else {
                                                null
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Page indicator bar (weight 0.08, dots only when pageCount > 1)
        Box(
            modifier = Modifier
                .weight(0.08f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            if (pageCount > 1) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.tdp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (i in 0 until pageCount) {
                        val isCurrent = i == pagerState.currentPage
                        Box(
                            modifier = Modifier
                                .size(6.tdp)
                                .clip(CircleShape)
                                .background(if (isCurrent) palette.accent else palette.secondary),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FullTelemetryRow(
    telemetry: TelemetrySnapshot,
    tempFahrenheit: Boolean,
    cardColor: androidx.compose.ui.graphics.Color,
    cardShape: RoundedCornerShape,
    canFocus: Boolean,
    onToggleTempUnit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val tempDisplay = formatTemperature(telemetry.cpuTempC, tempFahrenheit)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.tdp),
    ) {
        // Left 40%: TEMP + FAN cards
        Row(
            modifier = Modifier
                .weight(0.40f)
                .fillMaxHeight(),
            horizontalArrangement = Arrangement.spacedBy(10.tdp),
        ) {
            TelemetryStatCard(
                icon = PanelIcons.temp,
                iconTint = palette.tempIconTint(telemetry.cpuTempC),
                iconFraction = 0.20f,
                title = "TEMP",
                valueText = tempDisplay,
                cardColor = cardColor,
                cardShape = cardShape,
                clickable = true,
                canFocus = canFocus,
                onClick = onToggleTempUnit,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            TelemetryStatCard(
                icon = PanelIcons.fan,
                iconTint = palette.fanIconTint,
                iconFraction = 0.19f,
                title = "FAN",
                valueText = "${telemetry.fanPercent.coerceIn(0, 100)}%",
                cardColor = cardColor,
                cardShape = cardShape,
                clickable = false,
                canFocus = false,
                onClick = {},
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }

        // Right 60%: 4 Ring Gauges (CPU, GPU, PWR, RAM)
        Row(
            modifier = Modifier
                .weight(0.60f)
                .fillMaxHeight()
                .clip(cardShape)
                .background(cardColor)
                .padding(12.tdp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val cpuFraction = if (telemetry.cpuMaxFreqGhz > 0f) {
                (telemetry.cpuCurFreqGhz / telemetry.cpuMaxFreqGhz).coerceIn(0f, 1f)
            } else {
                0f
            }
            val gpuFraction = if (telemetry.gpuMaxFreqMhz > 0f) {
                (telemetry.gpuCurFreqMhz / telemetry.gpuMaxFreqMhz).coerceIn(0f, 1f)
            } else {
                0f
            }
            val pwrFraction = if (telemetry.powerWatts >= 0f) {
                (telemetry.powerWatts / TelemetryParsers.POWER_MAX_WATTS).coerceIn(0f, 1f)
            } else {
                (telemetry.powerWatts / kotlin.math.abs(TelemetryParsers.POWER_MIN_WATTS)).coerceIn(-1f, 0f)
            }
            val ramFraction = if (telemetry.ramTotalGb > 0f) {
                (telemetry.ramUsedGb / telemetry.ramTotalGb).coerceIn(0f, 1f)
            } else {
                0f
            }

            PanelRingGauge(
                title = "CPU",
                value = telemetry.cpuCurFreqGhz,
                fraction = cpuFraction,
                unit = "GHz",
                ringColor = palette.ringGaugeColors.cpuBase,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            PanelRingGauge(
                title = "GPU",
                value = telemetry.gpuCurFreqMhz,
                fraction = gpuFraction,
                unit = "MHz",
                ringColor = palette.ringGaugeColors.gpuBase,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            PanelRingGauge(
                title = "PWR",
                value = telemetry.powerWatts,
                fraction = pwrFraction,
                unit = "W",
                ringColor = palette.ringGaugeColors.pwrBase,
                bidirectional = true,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            PanelRingGauge(
                title = "RAM",
                value = telemetry.ramUsedGb,
                fraction = ramFraction,
                unit = "GB",
                ringColor = palette.ringGaugeColors.ramBase,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun TelemetryStatCard(
    icon: PanelIcon,
    iconTint: androidx.compose.ui.graphics.Color,
    iconFraction: Float,
    title: String,
    valueText: String,
    cardColor: androidx.compose.ui.graphics.Color,
    cardShape: RoundedCornerShape,
    clickable: Boolean,
    canFocus: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }

    val interactiveMod = if (clickable) {
        Modifier
            .onFocusChanged { focused = it.isFocused }
            .focusable(enabled = canFocus)
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
    } else {
        Modifier
    }

    BoxWithConstraints(
        modifier = modifier
            .clip(cardShape)
            .background(if (focused && clickable) palette.panelBackgroundSelected else cardColor)
            .then(interactiveMod),
    ) {
        val density = LocalDensity.current
        val minDim = min(maxWidth, maxHeight)
        val minDimPx = with(density) { minDim.toPx() }
        val iconSize = minDim * iconFraction
        val titleSp = with(density) { (minDimPx * 0.12f).toSp() }
        val valueSp = with(density) { (minDimPx * 0.25f).toSp() }
        val horizontalInset = maxWidth * 0.20f
        val verticalInset = maxHeight * 0.20f

        PanelIconImage(
            icon = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = horizontalInset, y = verticalInset)
                .size(iconSize),
        )

        Text(
            text = title,
            color = palette.tertiary,
            fontSize = titleSp,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = verticalInset, end = horizontalInset),
        )

        Text(
            text = valueText,
            color = palette.primary,
            fontSize = valueSp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = horizontalInset, bottom = verticalInset),
        )
    }
}

@Composable
private fun OneLineTelemetryCard(
    telemetry: TelemetrySnapshot,
    tempFahrenheit: Boolean,
    cardColor: androidx.compose.ui.graphics.Color,
    cardShape: RoundedCornerShape,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val items = listOf(
        "TEMP" to formatTemperature(telemetry.cpuTempC, tempFahrenheit),
        "FAN" to "${telemetry.fanPercent.coerceIn(0, 100)}%",
        "CPU" to "${fi.voima.thor.panel.model.RingGaugePolicy.formatValue(telemetry.cpuCurFreqGhz)}GHz",
        "GPU" to "${fi.voima.thor.panel.model.RingGaugePolicy.formatValue(telemetry.gpuCurFreqMhz)}MHz",
        "PWR" to "${fi.voima.thor.panel.model.RingGaugePolicy.formatValue(telemetry.powerWatts)}W",
        "RAM" to "${fi.voima.thor.panel.model.RingGaugePolicy.formatValue(telemetry.ramUsedGb)}GB",
    )

    Row(
        modifier = modifier
            .clip(cardShape)
            .background(cardColor)
            .padding(horizontal = 8.tdp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { (label, value) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    color = palette.secondary,
                    fontSize = 10.tsp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.width(4.tdp))
                Text(
                    text = value,
                    color = palette.primary,
                    fontSize = 13.tsp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PanelNavBar(
    modePageShown: Boolean,
    activeTab: Int,
    showTasksButton: Boolean,
    showEditButton: Boolean,
    cardAlpha: Float,
    canFocus: Boolean,
    onSelectTab: (Int) -> Unit,
    onTasksClick: () -> Unit,
    onEditClick: () -> Unit,
) {
    val palette = LocalPanelPalette.current
    val cardColor = palette.panelBackground.copy(alpha = cardAlpha)

    val items = buildList {
        if (modePageShown) {
            add(NavItem("Mode", PanelIcons.navMode, activeTab == 0) { onSelectTab(0) })
        }
        if (showTasksButton) {
            add(NavItem("Tasks", PanelIcons.navTasks, false, onTasksClick))
        }
        add(NavItem("Settings", PanelIcons.navSettings, activeTab == 1) { onSelectTab(1) })
        if (showEditButton) {
            add(NavItem("Edit", PanelIcons.navEdit, false, onEditClick))
        }
    }

    val rowFraction = when (items.size) {
        4 -> 0.82f
        3 -> 0.70f
        2 -> 0.54f
        else -> 0.27f
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 15.tdp, end = 15.tdp, top = 5.tdp, bottom = 15.tdp)
            .clip(RoundedCornerShape(20.tdp))
            .background(cardColor)
            .padding(vertical = 5.tdp),
        contentAlignment = Alignment.Center,
    ) {
        val barWidth = maxWidth
        val maxLabelWidth = (((barWidth * rowFraction) / items.size.coerceAtLeast(1)) - 16.tdp)
            .coerceAtLeast(64.dp)

        Row(
            modifier = Modifier.fillMaxWidth(rowFraction),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                PanelTileButton(
                    icon = item.icon,
                    label = item.label,
                    selected = item.selected,
                    variant = PanelTileVariant.NAV_BAR,
                    labelMaxWidth = maxLabelWidth,
                    canFocus = canFocus,
                    onClick = item.onClick,
                    modifier = Modifier.padding(horizontal = 8.tdp),
                )
            }
        }
    }
}

private data class NavItem(
    val label: String,
    val icon: PanelIcon,
    val selected: Boolean,
    val onClick: () -> Unit,
)

private fun formatTemperature(tempC: Float, fahrenheit: Boolean): String {
    val value = if (fahrenheit) (tempC * 9f / 5f + 32f) else tempC
    val rounded = if (value.isFinite()) value.roundToInt() else 0
    return if (fahrenheit) "${rounded}℉" else "${rounded}℃"
}
