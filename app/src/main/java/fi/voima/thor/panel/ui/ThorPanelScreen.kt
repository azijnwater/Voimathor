package fi.voima.thor.panel.ui

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.media.session.MediaSession
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.model.MinimizeTarget
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.controls.TriggerMode
import fi.voima.thor.panel.controls.VolumeStep
import fi.voima.thor.panel.edit.PanelEditState
import fi.voima.thor.panel.edit.PanelEditor
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.media.MediaCommand
import fi.voima.thor.panel.media.MediaOutputs
import fi.voima.thor.panel.media.MediaTrack
import fi.voima.thor.panel.media.RemoteRoutes
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelDetail
import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.theme.ThorMetrics
import fi.voima.thor.ui.percent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Turn the live Settings carousel to [page] (clamped). [seq] tells repeated requests for the same page apart. */
data class QuickTogglePageRequest(val page: Int, val seq: Long)

/** Render-ready item in the Settings quick-toggle grid. */
data class QuickToggleTileUi(
    val tile: PanelTile,
    val label: String = tile.defaultLabel,
    val active: Boolean = false,
    val enabled: Boolean = true,
    val icon: PanelIcon = PanelIcons.forTile(tile),
    /** A muted second line under [label], such as "Thor's own" on a vendor mode. */
)

/**
 * Immutable UI state for [ThorPanelScreen].
 *
 * Shared across the live Display 4 overlay, Setup Wizard preview, and Robolectric Compose tests.
 */
data class ThorPanelUiState(
    val palette: PanelPalette = PanelThemes.STOCK_DARK,
    val themeId: Int = PanelThemeId.STOCK_DARK,
    val style: PanelStyle = PanelStyle.AYN,
    val font: PanelFont = PanelFont.DEFAULT,
    val customAccentArgb: Int = PanelThemes.DEFAULT_CUSTOM_ACCENT.toArgb(),
    val customColors: CustomThemeColors = CustomThemeColors.DEFAULT,
    val systemDark: Boolean = true,
    val mediaEnabled: Boolean = false,
    val wallpaperVersion: Long = 0,
    val backgroundBlurPercent: Int = PanelRuntime.DEFAULT_BLUR_PERCENT,
    val softenWallpaper: Boolean = true,
    val backgroundTransparencyPercent: Int = 0,
    val cardTransparencyPercent: Int = 0,
    val oledPixelShift: Boolean = true,
    val oledIdleAutoDim: Boolean = false,
    val bottomOffWhenIdle: Boolean = false,
    val gameInFront: Boolean = false,
    val layout: PanelLayout = PanelLayout.STANDARD,
    val activeTab: Int = 0,
    val initialQuickTogglePage: Int = 0,
    /** A one-shot request to turn the Settings carousel, handled only by the live panel ([ThorPanelCallbacks.onPageRequestHandled]). */
    val pageRequest: QuickTogglePageRequest? = null,
    val showSwapScreensButton: Boolean = false,
    val showStickLightsSlider: Boolean = false,
    val showTasksButton: Boolean = true,
    val showEditButton: Boolean = true,
    /** Where no button of the console closes the panel. */
    val showCloseButton: Boolean = false,
    /** One-tap Problem Report button on devices under test (Duo, Thor Lite). */
    val showReportButton: Boolean = false,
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
    val availableTileKeys: Set<String> = PanelTile.allKeys,
    val quickTiles: List<QuickToggleTileUi> = emptyList(),
    /** The keys of [quickTiles] by page; null fills each page. */
    val tilePages: List<List<String>>? = null,
    val performanceOptions: List<PerformanceOption> = emptyList(),
    val gameScope: fi.voima.thor.panel.host.PanelGameScope? = null,
    val performanceMode: Int = 0,
    val fanMode: Int = 4,
    /** Fan modes in order; empty until the runtime reports them. */
    val fanOptions: List<PerformanceOption> = emptyList(),
    val fanCurveActive: Boolean = false,
    val customFanSpeed: Int = 60,
    /** The FPS target tile's menu: the targets the screen holds and the one in effect; null while it offers none. */
    val fpsTarget: HostTileState? = null,
    /** A short status over the FPS card's unit, such as "FG 2x" while the game uses frame generation. */
    val fpsBadge: String? = null,
    val controllerStyle: ControllerStyle = ControllerStyle.ODIN,
    val triggerMode: TriggerMode = TriggerMode.BOTH,
    val minimizeTarget: MinimizeTarget = MinimizeTarget.TOP,
    val screenshotDefaultTarget: Int = 2,
    val screenshotCombineBoth: Boolean = false,
    val recordInternalAudio: Boolean = true,
    val recordMicrophone: Boolean = false,
    val recordFps: Int = 60,
    val replaySaveOptions: List<ReplaySaveOption> = emptyList(),
    val replayDefaultOption: Int = 0,
    val replayEnabled: Boolean = false,
    val activeDialog: PanelDialog? = null,
    val edit: PanelEditState = PanelEditState(),
    val setupPreviewActive: Boolean = false,
    val setupCompanion: SetupCompanionState = SetupCompanionState(),
    /** The player's own panel is open over [setupCompanion]. */
    val panelOverSetup: Boolean = false,
) {
    /** The tiles as the panel shows them. A page that no longer fits, because the box got smaller, runs on to one more. */
    val tilePagesShown: List<List<QuickToggleTileUi>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val per = layout.perPage.coerceAtLeast(1)
        val tiles = quickTiles.associateBy { it.tile.key }
        val keys = (if (edit.active) edit.tilePages else tilePages) ?: listOf(quickTiles.map { it.tile.key })
        keys.flatMap { page -> page.mapNotNull(tiles::get).chunked(per).ifEmpty { listOf(emptyList()) } }
    }
}

internal const val OLED_DIM_SCRIM_TAG: String = "oled_idle_dim_scrim"
internal const val OLED_SHIFT_CONTENT_TAG: String = "oled_pixel_shift_content"

/** Callbacks emitted by [ThorPanelScreen]. */
data class ThorPanelCallbacks(
    val onSelectTab: (Int) -> Unit = {},
    val onTasksClick: () -> Unit = {},
    val onEditClick: () -> Unit = {},
    val onCloseClick: () -> Unit = {},
    val onReportClick: () -> Unit = {},
    val mediaOutputs: suspend (Int?) -> MediaOutputs = { MediaOutputs(emptyList(), available = false) },
    val remoteRoutes: suspend (String, MediaSession.Token?, String?) -> RemoteRoutes? = { _, _, _ -> null },
    /** Opens the media app [String] (a package), for what only the app itself can change. */
    val onOpenPlayer: (String) -> Unit = {},
    val onStopRecordingClick: () -> Unit = {},
    val onConfirmCleanMemory: () -> Unit = {},
    val onConfirmDisableController: () -> Unit = {},
    val onSelectDisplayMode: (Int) -> Unit = {},
    val onSwapScreensClick: () -> Unit = {},
    val onSwapScreensLongClick: () -> Unit = {},
    val onDualBrightnessChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onTopBrightnessChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onBottomBrightnessChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onStickLightsSliderChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onDualVolumeChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onTopVolumeChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onBottomVolumeChange: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    /** Mutes that slider, or gives its volume back. */
    val onVolumeIconClick: (slider: VolumeStep) -> Unit = {},
    val onToggleRefreshRate: () -> Unit = {},
    val onToggleTempUnit: () -> Unit = {},
    val onQuickTileClick: (PanelTile) -> Unit = {},
    val onQuickTileLongClick: (PanelTile) -> Unit = {},
    /** Takes the dragging while [ThorPanelUiState.edit] is active. */
    val editor: PanelEditor? = null,
    /** Null where Undo and Done are already beside the panel. */
    val onEditDone: (() -> Unit)? = {},
    val onQuickTogglePageChanged: (Int) -> Unit = {},
    val onPageRequestHandled: (seq: Long) -> Unit = {},
    val onDismissDialog: () -> Unit = {},
    val onSelectPerformanceMode: (Int) -> Unit = {},
    val onSelectFanMode: (Int) -> Unit = {},
    val onCustomFanSpeedChange: (speed: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onSelectFocusMode: (Int) -> Unit = {},
    val onSelectControllerStyle: (ControllerStyle) -> Unit = {},
    val onSelectTheme: (Int) -> Unit = {},
    val onSelectCustomAccent: (Int) -> Unit = {},
    val onSelectTriggerMode: (TriggerMode) -> Unit = {},
    val onSelectMinimizeTarget: (MinimizeTarget) -> Unit = {},
    /** A [fi.voima.thor.panel.host.HostTileOption.id] from [ThorPanelUiState.fpsTarget]. */
    val onSelectFpsTarget: (Int) -> Unit = {},
    val onCaptureScreenshot: (target: Int, combineBoth: Boolean) -> Unit = { _, _ -> },
    val onScreenshotCombineChange: (Boolean) -> Unit = {},
    val onStartScreenRecord: (target: Int) -> Unit = {},
    val onRecordInternalAudioChange: (Boolean) -> Unit = {},
    val onRecordMicrophoneChange: (Boolean) -> Unit = {},
    val onRecordFpsChange: (Int) -> Unit = {},
    val onSaveReplay: (Int) -> Unit = {},
    val onReplayEnabledChange: (Boolean) -> Unit = {},
    val onLightsSetSticks: (Sticks) -> Unit = {},
    val onLightsSetBrightness: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
    val onLightsPickChip: (String) -> Unit = {},
    val onLightsSetSameColour: (Boolean) -> Unit = {},
    val onLightsPickColour: (right: Boolean, colour: Rgb) -> Unit = { _, _ -> },
    val onLightsOpenInApp: () -> Unit = {},
    val onConfirmCloseBottomScreen: (doNotShowAgain: Boolean) -> Unit = {},
    val onIdleDimChanged: (Boolean) -> Unit = {},
    /** Nobody has touched the panel for so long that the bottom screen can go off, or somebody does again. */
    val onUnusedChanged: (Boolean) -> Unit = {},
)

/** True while a game is in front on the top screen, so ring gauges snap instead of animating every 1.5 s. */
internal val LocalPanelInGame = androidx.compose.runtime.compositionLocalOf { false }

/** Live slider values split from [ThorPanelUiState] so dragging a slider leaves unrelated cards alone. */
data class PanelSliderState(
    val dualBrightness: Int = 50,
    val topBrightness: Int = 50,
    val bottomBrightness: Int = 50,
    val isDualBrightnessActive: Boolean = true,
    val dualVolume: Int = 50,
    val topVolume: Int = 50,
    val bottomVolume: Int = 50,
    val isDualVolumeActive: Boolean = true,
    val stockLightsBrightness: Int = 50,
    val lightsBrightness: Int? = null,
    val customFanSpeed: Int = 60,
)

/**
 * Root Thor bottom-screen panel composable.
 *
 * The readings, status bar and continuous sliders change frequently while the rest of [state] stands still, so they
 * go to the cards and dialogs that show them as states of their own. A new value then leaves the pages, tiles and
 * unrelated cards alone.
 */
@Composable
fun ThorPanelScreen(
    state: ThorPanelUiState,
    callbacks: ThorPanelCallbacks = ThorPanelCallbacks(),
    modifier: Modifier = Modifier,
    media: MediaTrack? = null,
    onMediaCommand: (MediaCommand) -> Unit = {},
    /** Shows the island open and keeps it so: for a picture of the panel. */
    islandOpen: Boolean = false,
) {
    val statusBar = rememberUpdatedState(state.statusBar)
    val readings = remember { mutableStateOf(state.telemetry) }
    // Behind a page without them the readings stop at zero; the hidden cards keep their last ones.
    if (state.layout.parts[state.shownTab].any { it.part in READINGS }) readings.value = state.telemetry
    val sliders = rememberUpdatedState(
        PanelSliderState(
            dualBrightness = state.dualBrightness,
            topBrightness = state.topBrightness,
            bottomBrightness = state.bottomBrightness,
            isDualBrightnessActive = state.isDualBrightnessActive,
            dualVolume = state.dualVolume,
            topVolume = state.topVolume,
            bottomVolume = state.bottomVolume,
            isDualVolumeActive = state.isDualVolumeActive,
            stockLightsBrightness = state.stockLightsBrightness,
            lightsBrightness = state.lightsState?.brightness,
            customFanSpeed = state.customFanSpeed,
        ),
    )
    // Dialogs ask whether a recording runs, so that much of the status bar stays.
    val rest = state.copy(
        telemetry = TelemetrySnapshot(),
        statusBar = PanelStatusBarState(isRecording = state.statusBar.isRecording),
        dualBrightness = 0,
        topBrightness = 0,
        bottomBrightness = 0,
        isDualBrightnessActive = false,
        dualVolume = 0,
        topVolume = 0,
        bottomVolume = 0,
        isDualVolumeActive = false,
        stockLightsBrightness = 0,
        lightsState = state.lightsState?.copy(brightness = 0),
        customFanSpeed = 0,
    )
    PanelScreen(remember(rest) { rest }, statusBar, readings, sliders, callbacks, modifier, media, onMediaCommand, islandOpen)
}

/** The page on screen: 0 for Mode, 1 for Settings. */
private val ThorPanelUiState.shownTab: Int
    get() = if (!edit.active && !layout.modePageShown) 1 else activeTab.coerceIn(0, 1)

private val READINGS = setOf(PanelPart.FPS, PanelPart.TEMP, PanelPart.FAN, PanelPart.GAUGES, PanelPart.LINE)

@Composable
private fun PanelScreen(
    state: ThorPanelUiState,
    statusBar: State<PanelStatusBarState>,
    readings: State<TelemetrySnapshot>,
    sliders: State<PanelSliderState>,
    callbacks: ThorPanelCallbacks,
    modifier: Modifier,
    media: MediaTrack?,
    onMediaCommand: (MediaCommand) -> Unit,
    islandOpen: Boolean,
) {
    if (state.setupCompanion.active && state.setupCompanion.kind != SetupCompanionKind.LIVE_PANEL) {
        Box(modifier.fillMaxSize()) {
            PanelViewport(
                palette = state.palette,
                style = state.style,
                font = state.font,
                cardAlpha = 1f,
            ) {
                // The companion belongs to setup on the top screen, so it follows the app's theme, not the panel's.
                fi.voima.thor.ui.theme.VoimaTheme {
                    fi.voima.thor.ui.setup.SetupCompanionScreen(
                        state = state.setupCompanion,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            // It comes and goes as the panel's own window does.
            val ms = PanelOverlayHost.TRANSITION_DURATION_MS.toInt()
            AnimatedVisibility(
                visible = state.panelOverSetup,
                enter = slideInVertically(tween(ms, easing = LinearOutSlowInEasing)) { (it * PanelOverlayHost.SLIDE_FRACTION).toInt() } + fadeIn(tween(ms)),
                exit = slideOutVertically(tween(ms, easing = FastOutLinearInEasing)) { (it * PanelOverlayHost.SLIDE_FRACTION).toInt() } + fadeOut(tween(ms)),
            ) {
                PanelScreen(
                    // Setup's sample track stays out of it, also while it slides away.
                    state.copy(setupCompanion = SetupCompanionState(), setupPreviewActive = false, panelOverSetup = false), statusBar, readings, sliders, callbacks,
                    // A see-through panel would show setup's texts between its own.
                    Modifier.background(state.palette.primaryBackground), media, onMediaCommand, islandOpen,
                )
            }
        }
        return
    }

    val bgAlpha = ThorMetrics.surfaceAlpha(state.backgroundTransparencyPercent)
    val wallpaper = state.wallpaperVersion != 0L
    val opacity = ThorMetrics.surfaceAlpha(state.cardTransparencyPercent)
    val cardAlpha = if (wallpaper) 0.65f + 0.07f * opacity else opacity
    val palette = remember(state.palette, wallpaper) {
        val base = state.palette
        if (!wallpaper) base else base.copy(
            secondary = lerp(base.secondary, base.primary, 0.75f),
            tertiary = lerp(base.tertiary, base.primary, 0.75f),
        )
    }
    val editMode = state.edit.active
    val effectiveTab = state.shownTab
    val dialogOpen = !editMode && state.activeDialog != null
    // While setup shows the panel, an island that is switched on plays a sample track, so a player sees what Music
    // controls turns on. Nothing plays.
    val media = media ?: if (state.mediaEnabled && state.setupPreviewActive) rememberSetupSampleTrack() else null
    val island = if (media != null && !dialogOpen && !editMode) remember(islandOpen) { IslandState(pinned = islandOpen) } else null

    val pixelShiftActive = OledPixelShift.isActive(
        enabled = state.oledPixelShift,
        tileEditActive = editMode,
        setupCompanionActive = state.setupCompanion.active,
    )
    fun idleActive(enabled: Boolean) = OledIdleAutoDim.isActive(
        enabled = enabled,
        tileEditActive = editMode,
        setupPreviewActive = state.setupPreviewActive,
        setupCompanionActive = state.setupCompanion.active,
    )
    val idleAutoDimActive = idleActive(state.oledIdleAutoDim)
    val idleOffActive = idleActive(state.bottomOffWhenIdle)
    val watchesIdle = idleAutoDimActive || idleOffActive

    var shiftStep by remember { mutableIntStateOf(0) }
    LaunchedEffect(pixelShiftActive) {
        if (!pixelShiftActive) {
            shiftStep = 0
            return@LaunchedEffect
        }
        while (true) {
            delay(OledPixelShift.STEP_INTERVAL_MS)
            shiftStep = (shiftStep + 1) % OledPixelShift.ORBIT.size
        }
    }

    val interactionSignals = remember {
        MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    }
    var isIdleDimmed by remember { mutableStateOf(false) }
    fun recordPanelInteraction() {
        if (!watchesIdle) return
        if (isIdleDimmed) isIdleDimmed = false
        interactionSignals.tryEmit(Unit)
    }

    LaunchedEffect(idleAutoDimActive, idleOffActive) {
        isIdleDimmed = false
        if (!watchesIdle) return@LaunchedEffect
        suspend fun touchedWithin(ms: Long) = withTimeoutOrNull(ms) {
            interactionSignals.first()
            true
        } ?: false
        while (true) {
            if (touchedWithin(OledIdleAutoDim.IDLE_TIMEOUT_MS)) continue
            if (idleAutoDimActive) {
                isIdleDimmed = true
                PanelEvents.record("Dim when idle", "dimmed")
            }
            if (!idleOffActive) {
                interactionSignals.first()
            } else if (!touchedWithin(OledIdleAutoDim.OFF_AFTER_MS)) {
                callbacks.onUnusedChanged(true)
                interactionSignals.first()
                callbacks.onUnusedChanged(false)
            }
            if (idleAutoDimActive) {
                isIdleDimmed = false
                PanelEvents.record("Dim when idle", "undimmed")
            }
        }
    }

    LaunchedEffect(isIdleDimmed) {
        callbacks.onIdleDimChanged(isIdleDimmed)
    }

    val dimScrimAlpha = animateFloatAsState(
        targetValue = if (idleAutoDimActive && isIdleDimmed) OledIdleAutoDim.DIM_SCRIM_ALPHA else 0f,
        animationSpec = tween(
            durationMillis = if (isIdleDimmed) OledIdleAutoDim.DIM_FADE_IN_MS else OledIdleAutoDim.WAKE_FADE_OUT_MS,
        ),
        label = "oled_idle_dim_alpha",
    )

    val tilePages = state.tilePagesShown
    val pageCount = tilePages.size
    val clampedInitialPage = TileOrder.clampPage(state.initialQuickTogglePage, pageCount)
    val pagerState = rememberPagerState(
        initialPage = clampedInitialPage,
        pageCount = { pageCount },
    )
    val drag = remember { PanelDrag() }

    LaunchedEffect(pagerState.currentPage) {
        callbacks.onQuickTogglePageChanged(pagerState.currentPage)
    }
    // rememberPagerState's initialPage only applies when the pager is created; an open panel turns on request.
    LaunchedEffect(state.pageRequest?.seq, pageCount) {
        val request = state.pageRequest ?: return@LaunchedEffect
        pagerState.animateScrollToPage(TileOrder.clampPage(request.page, pageCount))
        callbacks.onPageRequestHandled(request.seq)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(watchesIdle) {
                if (!watchesIdle) return@pointerInput
                awaitPointerEventScope {
                    var swallowUntilAllUp = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (isIdleDimmed && !swallowUntilAllUp) {
                            swallowUntilAllUp = true
                        }
                        if (swallowUntilAllUp) {
                            event.changes.forEach { it.consume() }
                            if (event.changes.none { it.pressed }) {
                                swallowUntilAllUp = false
                            }
                        }
                        recordPanelInteraction()
                    }
                }
            },
    ) {
        PanelViewport(
            palette = palette,
            style = state.style,
            font = state.font,
            cardAlpha = cardAlpha,
            modifier = Modifier.background(state.palette.primaryBackground.copy(alpha = bgAlpha)),
        ) {
            val density = LocalDensity.current
            val shiftOffset = if (pixelShiftActive) OledPixelShift.offsetForStep(shiftStep) else OledShiftOffset(0f, 0f)
            val shiftXPx by animateFloatAsState(
                targetValue = with(density) { shiftOffset.xDp.dp.toPx() },
                animationSpec = tween(OledPixelShift.TRANSITION_DURATION_MS),
                label = "oled_shift_x",
            )
            val shiftYPx by animateFloatAsState(
                targetValue = with(density) { shiftOffset.yDp.dp.toPx() },
                animationSpec = tween(OledPixelShift.TRANSITION_DURATION_MS),
                label = "oled_shift_y",
            )

            Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
                if (wallpaper) {
                    PanelWallpaper.Background(
                        state.wallpaperVersion, state.softenWallpaper, palette.primaryBackground,
                        bgAlpha, state.backgroundBlurPercent,
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(OLED_SHIFT_CONTENT_TAG)
                        .padding(
                            horizontal = if (pixelShiftActive) OledPixelShift.MAX_OFFSET_X_DP.dp else 0.dp,
                            vertical = if (pixelShiftActive) OledPixelShift.MAX_OFFSET_Y_DP.dp else 0.dp,
                        )
                        .graphicsLayer {
                            translationX = shiftXPx
                            translationY = shiftYPx
                        },
                ) {
                    // The status bar sits on the background, not on a card.
                    CompositionLocalProvider(LocalPanelPalette provides LocalPanelPalette.current.onBackground()) {
                        PanelStatusBar(
                            state = statusBar.value,
                            islandVisible = island != null,
                            islandExpanded = island?.expanded == true,
                            onRecordingBadgeClick = callbacks.onStopRecordingClick,
                            isEditingLayout = editMode,
                            recordingStopInteractive = !editMode && !dialogOpen && !state.setupPreviewActive,
                        )
                    }

                    CompositionLocalProvider(LocalPanelInGame provides state.gameInFront) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                // A held part passes over the bar.
                                .zIndex(if (editMode) 1f else 0f)
                                .padding(start = 15.tdp, end = 15.tdp, bottom = 5.tdp),
                        ) {
                            val opened = remember { booleanArrayOf(false) }
                            repeat(PanelGrid.PAGES) { index ->
                                if (index == PanelGrid.MODE_PAGE && !state.layout.modePageShown && !editMode) return@repeat
                                val entrance = rememberPageEntrance(effectiveTab == index, if (index == PanelGrid.MODE_PAGE) -1f else 1f, still = editMode, opened[0])
                                RetainedPage(effectiveTab == index, state) { page ->
                                    PanelPage(page.layout.parts[index], page.edit, drag, Modifier.padding(top = 5.tdp), entrance) { part, size ->
                                        PartCard(part, size, page, readings, sliders, callbacks, pagerState)
                                    }
                                }
                            }
                            SideEffect { opened[0] = true }
                            if (editMode && callbacks.editor != null) {
                                PanelEditLayer(state, effectiveTab, callbacks.editor, drag, callbacks.onSelectTab, Modifier.padding(top = 5.tdp))
                            }
                        }
                    }

                    if (editMode) PanelEditBar(state.edit, effectiveTab, callbacks.editor, callbacks.onSelectTab, callbacks.onEditDone)
                    else PanelNavBar(
                        modePageShown = state.layout.modePageShown,
                        activeTab = effectiveTab,
                        showTasksButton = state.showTasksButton,
                        showEditButton = state.showEditButton,
                        showCloseButton = state.showCloseButton && !state.setupCompanion.active,
                        showReportButton = state.showReportButton && !state.setupCompanion.active,
                        onSelectTab = callbacks.onSelectTab,
                        onTasksClick = callbacks.onTasksClick,
                        onEditClick = callbacks.onEditClick,
                        onCloseClick = callbacks.onCloseClick,
                        onReportClick = callbacks.onReportClick,
                        pointAtEdit = SETUP_POINTS_AT_EDIT in state.setupCompanion.pointAt,
                    )
                }

                PanelDialogStage(state.activeDialog.takeIf { dialogOpen }) { PanelDialogHost(it, state, callbacks, sliders = sliders) }
                if (media != null && island != null) {
                    MediaIsland(island, media, onMediaCommand, callbacks.mediaOutputs,
                        callbacks.remoteRoutes, callbacks.onOpenPlayer)
                }
                // Only whether it shows is read here: the fade itself stays in its layer.
                val dimmed by remember(dimScrimAlpha) { derivedStateOf { dimScrimAlpha.value > 0.001f } }
                if (dimmed) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(OLED_DIM_SCRIM_TAG)
                            .graphicsLayer { alpha = dimScrimAlpha.value }
                            .background(Color.Black),
                    )
                }
            }
        }
    }
}

/** What [part] shows in a card of [size]. */
@Composable
private fun PartCard(
    part: PanelPart,
    size: DpSize,
    state: ThorPanelUiState,
    readings: State<TelemetrySnapshot>,
    sliders: State<PanelSliderState>,
    callbacks: ThorPanelCallbacks,
    pagerState: PagerState,
) {
    val hold = callbacks.onEditClick
    when (part) {
        PanelPart.FPS -> FpsRefreshCard(
            readings, state.fpsBadge, state.refreshRateHz, LocalPanelCardColor.current, state.layout.shows(PanelDetail.RATE),
            size, callbacks.onToggleRefreshRate, hold, Modifier.fillMaxSize(),
        )
        PanelPart.TILES -> if (state.edit.active) EditedTilesCard(state, size) else QuickTogglesCard(
            state.tilePagesShown, state.layout, pagerState, size,
            callbacks.onQuickTileClick, callbacks.onQuickTileLongClick, state.setupCompanion.pointAt,
        )
        PanelPart.TEMP -> TemperatureCard(readings, state.tempFahrenheit, size, callbacks.onToggleTempUnit, hold)
        PanelPart.FAN -> FanCard(readings, size, hold)
        PanelPart.GAUGES -> GaugesCard(readings, state.layout, size, hold)
        PanelPart.LINE -> OneLineTelemetryCard(readings, state.tempFahrenheit, size, hold)
        PanelPart.SCREENS -> ScreenModesCard(state, callbacks, size)
        PanelPart.BRIGHTNESS -> BrightnessCard(state, sliders, callbacks, size)
        PanelPart.VOLUME -> VolumeCard(state, sliders, callbacks, size)
    }
}

/** Keep a visited page composed until the overlay closes. Hidden pages skip measurement and drawing. */
@Composable
private fun RetainedPage(visible: Boolean, state: ThorPanelUiState, content: @Composable (ThorPanelUiState) -> Unit) {
    var lastVisible by remember { mutableStateOf<ThorPanelUiState?>(null) }
    if (visible) lastVisible = state
    val page = lastVisible ?: return
    Box(Modifier.layout { measurable, constraints ->
        if (visible) {
            val child = measurable.measure(constraints)
            layout(child.width, child.height) { child.place(0, 0) }
        } else {
            layout(constraints.minWidth, constraints.minHeight) {}
        }
    }) { content(page) }
}

@Composable
private fun PanelNavBar(
    modePageShown: Boolean,
    activeTab: Int,
    showTasksButton: Boolean,
    showEditButton: Boolean,
    showCloseButton: Boolean,
    showReportButton: Boolean = false,
    onSelectTab: (Int) -> Unit,
    onTasksClick: () -> Unit,
    onEditClick: () -> Unit,
    onCloseClick: () -> Unit,
    onReportClick: () -> Unit = {},
    pointAtEdit: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val style = LocalPanelStyle.current
    val cardColor = LocalPanelCardColor.current
    val navShape = RoundedCornerShape(20.tdp)

    val items = buildList {
        if (modePageShown) {
            add(NavItem(str(R.string.mode), PanelIcons.navMode, activeTab == 0) { onSelectTab(0) })
        }
        if (showTasksButton) {
            add(NavItem(style.pick(str(R.string.tasks), str(R.string.recent_apps)), PanelIcons.navTasks, false, onClick = onTasksClick))
        }
        add(NavItem(str(R.string.settings), PanelIcons.navSettings, activeTab == 1) { onSelectTab(1) })
        if (showEditButton) {
            add(NavItem(style.pick(str(R.string.edit), str(R.string.edit_panel)), PanelIcons.navEdit, false, pointAtEdit, onEditClick))
        }
        if (showReportButton) add(NavItem(str(R.string.report), PanelIcons.navReport, false, onClick = onReportClick))
        if (showCloseButton) add(NavItem(str(R.string.close), PanelIcons.navClose, false, onClick = onCloseClick))
    }

    val rowFraction = when {
        items.size >= 6 -> 0.98f
        items.size == 5 -> 0.92f
        items.size == 4 -> 0.82f
        items.size == 3 -> 0.70f
        items.size == 2 -> 0.54f
        else -> 0.27f
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 15.tdp, end = 15.tdp, top = 5.tdp, bottom = 15.tdp)
            .clip(navShape)
            .background(cardColor)
            .panelCardBorder(palette, navShape)
            .padding(vertical = 5.tdp),
        contentAlignment = Alignment.Center,
    ) {
        val barWidth = maxWidth
        val itemPad = if (items.size >= 5) 4.tdp else 8.tdp
        val maxLabelWidth = (((barWidth * rowFraction) / items.size.coerceAtLeast(1)) - itemPad * 2)
            .coerceAtLeast(if (items.size >= 5) 52.dp else 64.dp)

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
                    onClick = item.onClick,
                    modifier = Modifier.padding(horizontal = itemPad).setupPointer(item.pointAt),
                )
            }
        }
    }
}

private data class NavItem(
    val label: String,
    val icon: PanelIcon,
    val selected: Boolean,
    val pointAt: Boolean = false,
    val onClick: () -> Unit,
)

internal fun Modifier.panelCardBorder(palette: PanelPalette, shape: RoundedCornerShape): Modifier =
    palette.cardBorder?.let { border(1.dp, it, shape) } ?: this
