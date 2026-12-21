package fi.voima.thor.panel.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.media.session.MediaSession
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.TelemetryParsers
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.controls.TriggerMode
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.media.MediaCommand
import fi.voima.thor.panel.media.MediaOutputs
import fi.voima.thor.panel.media.MediaTrack
import fi.voima.thor.panel.media.RemoteRoutes
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.theme.ThorMetrics
import fi.voima.thor.ui.gigabytes
import fi.voima.thor.ui.mhz
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.temperature
import fi.voima.thor.ui.watts
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Turn the live Settings carousel to [page] (clamped). [seq] tells repeated requests for the same page apart. */
data class QuickTogglePageRequest(val page: Int, val seq: Long)

/** Live tile-layout editor state mirrored onto Display 4 while editing on Display 0. */
data class TileEditUiState(
    val active: Boolean = false,
    /** Key of the tile currently selected on the board or picked from Display 0's Available tray. */
    val selectedKey: String? = null,
    /** True when [selectedKey] is a new tile picked from Display 0's Available tray (not yet on the panel). */
    val isPickingNewTile: Boolean = false,
    /** Display label for [selectedKey] shown in the edit banner on Display 4. */
    val selectedLabel: String? = null,
    /** Appends an extra empty page of `+` slots when the user taps "+ Page". */
    val extraEmptyPage: Boolean = false,
)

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
    val mediaEnabled: Boolean = false,
    val wallpaperVersion: Long = 0,
    val backgroundBlurPercent: Int = PanelRuntime.DEFAULT_BLUR_PERCENT,
    val softenWallpaper: Boolean = true,
    val backgroundTransparencyPercent: Int = 0,
    val cardTransparencyPercent: Int = 0,
    val oledPixelShift: Boolean = true,
    val oledIdleAutoDim: Boolean = false,
    val layout: PanelLayout = PanelLayout.STANDARD,
    val activeTab: Int = 0,
    /** False for a picture of the panel (the app's previews): nothing in it takes D-pad focus. */
    val focusable: Boolean = true,
    val initialQuickTogglePage: Int = 0,
    /** A one-shot request to turn the Settings carousel, handled only by the live panel ([ThorPanelCallbacks.onPageRequestHandled]). */
    val pageRequest: QuickTogglePageRequest? = null,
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
    val availableTileKeys: Set<String> = PanelTile.allKeys,
    val quickTiles: List<QuickToggleTileUi> = emptyList(),
    val performanceOptions: List<PerformanceOption> = emptyList(),
    val performanceScopeNote: String? = null,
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
    val screenshotDefaultTarget: Int = 2,
    val screenshotCombineBoth: Boolean = false,
    val recordInternalAudio: Boolean = true,
    val recordMicrophone: Boolean = false,
    val recordFps: Int = 60,
    val replaySaveOptions: List<ReplaySaveOption> = emptyList(),
    val replayDefaultOption: Int = 0,
    val replayEnabled: Boolean = false,
    val activeDialog: PanelDialog? = null,
    val tileEdit: TileEditUiState = TileEditUiState(),
    val setupPreviewActive: Boolean = false,
    val setupCompanion: SetupCompanionState = SetupCompanionState(),
)

internal const val OLED_DIM_SCRIM_TAG: String = "oled_idle_dim_scrim"
internal const val EDIT_ADD_PAGE_TAG: String = "edit_add_page"
internal const val EDIT_DROP_PAGE_TAG: String = "edit_drop_page"
internal const val OLED_SHIFT_CONTENT_TAG: String = "oled_pixel_shift_content"

/** Callbacks emitted by [ThorPanelScreen]. */
data class ThorPanelCallbacks(
    val onDismissPanel: () -> Unit = {},
    val onSelectTab: (Int) -> Unit = {},
    val onTasksClick: () -> Unit = {},
    val onEditClick: () -> Unit = {},
    val mediaOutputs: suspend (Int?) -> MediaOutputs = { MediaOutputs(emptyList(), available = false) },
    val remoteRoutes: suspend (String, MediaSession.Token?, String?) -> RemoteRoutes? = { _, _, _ -> null },
    /** Opens the media app [String] (a package), for what only the app itself can change. */
    val onOpenPlayer: (String) -> Unit = {},
    val onStopRecordingClick: () -> Unit = {},
    val onConfirmCleanMemory: () -> Unit = {},
    val onConfirmDisableController: () -> Unit = {},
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
    /** Direct slot tap on Display 4 while [ThorPanelUiState.tileEdit] is active. */
    val onEditSlotClick: (globalIndex: Int, tileKey: String?) -> Unit = { _, _ -> },
    /** "+" (true) or "−" (false) beside the edit-mode page numbers: add or drop the trailing empty page. */
    val onEditEmptyPage: (add: Boolean) -> Unit = {},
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
    val onLightsSetSticks: (Boolean) -> Unit = {},
    val onLightsSetBrightness: (percent: Int, temporary: Boolean) -> Unit = { _, _ -> },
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
    media: MediaTrack? = null,
    onMediaCommand: (MediaCommand) -> Unit = {},
    /** Shows the island open and keeps it so: for a picture of the panel. */
    islandOpen: Boolean = false,
) {
    if (state.setupCompanion.active && state.setupCompanion.kind != SetupCompanionKind.LIVE_PANEL) {
        PanelViewport(
            palette = state.palette,
            style = state.style,
            font = state.font,
            cardAlpha = 1f,
            modifier = modifier,
        ) {
            // The companion belongs to setup on the top screen, so it follows the app's theme, not the panel's.
            fi.voima.thor.ui.theme.VoimaTheme {
                fi.voima.thor.ui.setup.SetupCompanionScreen(
                    state = state.setupCompanion,
                    modifier = Modifier.fillMaxSize(),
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
    val editMode = state.tileEdit.active
    val effectiveTab = if (editMode || !state.layout.modePageShown) 1 else state.activeTab.coerceIn(0, 1)
    val dialogOpen = !editMode && state.activeDialog != null
    // While setup shows the panel, an island that is switched on plays a sample track, so a player sees what Music
    // controls turns on. Nothing plays.
    val media = media ?: if (state.mediaEnabled && state.setupPreviewActive) rememberSetupSampleTrack() else null
    val island = if (media != null && !dialogOpen && !editMode) remember(islandOpen) { IslandState(pinned = islandOpen) } else null
    val panelCanFocus = state.focusable && !dialogOpen

    val pixelShiftActive = OledPixelShift.isActive(
        enabled = state.oledPixelShift,
        tileEditActive = editMode,
        setupCompanionActive = state.setupCompanion.active,
    )
    val idleAutoDimActive = OledIdleAutoDim.isActive(
        enabled = state.oledIdleAutoDim,
        tileEditActive = editMode,
        setupPreviewActive = state.setupPreviewActive,
        setupCompanionActive = state.setupCompanion.active,
    )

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
        if (!idleAutoDimActive) return
        if (isIdleDimmed) isIdleDimmed = false
        interactionSignals.tryEmit(Unit)
    }

    LaunchedEffect(idleAutoDimActive) {
        if (!idleAutoDimActive) {
            isIdleDimmed = false
            return@LaunchedEffect
        }
        while (true) {
            val interacted = withTimeoutOrNull(OledIdleAutoDim.IDLE_TIMEOUT_MS) {
                interactionSignals.first()
                true
            } ?: false
            if (!interacted) {
                isIdleDimmed = true
                PanelEvents.record("Dim when idle", "dimmed")
                interactionSignals.first()
                isIdleDimmed = false
                PanelEvents.record("Dim when idle", "undimmed")
            }
        }
    }

    val dimScrimAlpha by animateFloatAsState(
        targetValue = if (idleAutoDimActive && isIdleDimmed) OledIdleAutoDim.DIM_SCRIM_ALPHA else 0f,
        animationSpec = tween(
            durationMillis = if (isIdleDimmed) OledIdleAutoDim.DIM_FADE_IN_MS else OledIdleAutoDim.WAKE_FADE_OUT_MS,
        ),
        label = "oled_idle_dim_alpha",
    )

    val perPage = state.layout.perPage
    val basePageCount = TileOrder.pageCount(state.quickTiles.size, perPage)
    val pageCount = if (editMode && state.tileEdit.extraEmptyPage) basePageCount + 1 else basePageCount
    val clampedInitialPage = TileOrder.clampPage(state.initialQuickTogglePage, pageCount)
    val pagerState = rememberPagerState(
        initialPage = clampedInitialPage,
        pageCount = { pageCount },
    )
    val scope = rememberCoroutineScope()

    LaunchedEffect(pagerState.currentPage) {
        callbacks.onQuickTogglePageChanged(pagerState.currentPage)
    }
    // rememberPagerState's initialPage only applies when the pager is created; an open panel turns on request.
    // A request for the editor's new empty page can arrive just before the page itself; it waits for it.
    LaunchedEffect(state.pageRequest?.seq, pageCount) {
        val request = state.pageRequest ?: return@LaunchedEffect
        pagerState.animateScrollToPage(TileOrder.clampPage(request.page, pageCount))
        if (request.page < pageCount || !editMode) callbacks.onPageRequestHandled(request.seq)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(idleAutoDimActive) {
                if (!idleAutoDimActive) return@pointerInput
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
            modifier = Modifier
                .background(state.palette.primaryBackground.copy(alpha = bgAlpha))
                .onPreviewKeyEvent { event ->
                    recordPanelInteraction()
                    val native = event.nativeKeyEvent
                    if (island?.key(native) == true) return@onPreviewKeyEvent true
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
                            state = state.statusBar,
                            islandVisible = island != null,
                            islandExpanded = island?.expanded == true,
                            onRecordingBadgeClick = callbacks.onStopRecordingClick,
                            isEditingLayout = editMode,
                            recordingStopInteractive = !editMode && !dialogOpen && !state.setupPreviewActive,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(start = 15.tdp, end = 15.tdp, bottom = 5.tdp),
                    ) {
                        if (state.layout.modePageShown) RetainedPage(effectiveTab == 0, state) { page ->
                            ModePage(
                                state = page,
                                callbacks = callbacks,
                                canFocus = panelCanFocus,
                            )
                        }
                        RetainedPage(effectiveTab == 1, state) { page ->
                            SettingsPage(
                                island = island,
                                state = page,
                                callbacks = callbacks,
                                pagerState = pagerState,
                                pageCount = pageCount,
                                canFocus = panelCanFocus,
                            )
                        }
                    }

                    PanelNavBar(
                        modePageShown = state.layout.modePageShown,
                        activeTab = effectiveTab,
                        showTasksButton = state.showTasksButton,
                        showEditButton = state.showEditButton,
                        enabled = !editMode,
                        canFocus = panelCanFocus && !editMode,
                        onSelectTab = callbacks.onSelectTab,
                        onTasksClick = callbacks.onTasksClick,
                        onEditClick = callbacks.onEditClick,
                    )
                }

                if (dialogOpen) {
                    PanelDialogHost(
                        dialog = state.activeDialog!!,
                        state = state,
                        callbacks = callbacks,
                    )
                }
                if (media != null && island != null) {
                    MediaIsland(island, media, onMediaCommand, callbacks.mediaOutputs,
                        callbacks.remoteRoutes, callbacks.onOpenPlayer)
                }
                if (dimScrimAlpha > 0.001f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(OLED_DIM_SCRIM_TAG)
                            .graphicsLayer { alpha = dimScrimAlpha }
                            .background(Color.Black),
                    )
                }
            }
        }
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
private fun ModePage(
    state: ThorPanelUiState,
    callbacks: ThorPanelCallbacks,
    canFocus: Boolean,
) {
    val palette = LocalPanelPalette.current
    val cardColor = LocalPanelCardColor.current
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
                        .panelCardBorder(palette, cardShape)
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
                            label = LocalPanelStyle.current.pick("Dual Screen", "Both"),
                            selected = state.displayMode == DisplayMode.DUAL,
                            variant = PanelTileVariant.MODE,
                            labelMaxWidth = maxLabelWidth,
                            canFocus = canFocus,
                            onClick = { callbacks.onSelectDisplayMode(DisplayMode.DUAL) },
                            modifier = Modifier.padding(horizontal = 15.tdp, vertical = 6.tdp),
                        )
                        PanelTileButton(
                            icon = PanelIcons.displayTopOnly,
                            label = LocalPanelStyle.current.label("Top Only"),
                            selected = state.displayMode == DisplayMode.TOP_ONLY,
                            variant = PanelTileVariant.MODE,
                            labelMaxWidth = maxLabelWidth,
                            canFocus = canFocus,
                            onClick = { callbacks.onSelectDisplayMode(DisplayMode.TOP_ONLY) },
                            modifier = Modifier.padding(horizontal = 15.tdp, vertical = 6.tdp),
                        )
                        PanelTileButton(
                            icon = PanelIcons.displayBottomOnly,
                            label = LocalPanelStyle.current.label("Bottom Only"),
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
                                label = LocalPanelStyle.current.pick("Swap Screens", "Swap"),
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
                                .panelCardBorder(palette, cardShape)
                                .padding(horizontal = 10.tdp, vertical = dynamicCardVerticalPad),
                            verticalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            PanelHorizontalSlider(
                                value = state.dualBrightness,
                                onValueChange = callbacks.onDualBrightnessChange,
                                label = LocalPanelStyle.current.pick("Dual Screen", "Both"),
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
                                label = LocalPanelStyle.current.pick("Top Screen", "Top"),
                                icon = PanelIcons.forBrightness(state.topBrightness),
                                canFocus = canFocus,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(dynamicSliderHeight),
                            )
                            PanelHorizontalSlider(
                                value = state.bottomBrightness,
                                onValueChange = callbacks.onBottomBrightnessChange,
                                label = LocalPanelStyle.current.pick("Bottom Screen", "Bottom"),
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
                                    label = LocalPanelStyle.current.pick("Stick lights", "Sticks"),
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
                                .panelCardBorder(palette, cardShape)
                                .padding(horizontal = 10.tdp, vertical = dynamicCardVerticalPad),
                            verticalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            PanelHorizontalSlider(
                                value = state.dualVolume,
                                onValueChange = callbacks.onDualVolumeChange,
                                label = LocalPanelStyle.current.pick("Dual Screen", "Both"),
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
                                label = LocalPanelStyle.current.pick("Top Screen", "Top"),
                                icon = PanelIcons.forVolume(state.topVolume),
                                canFocus = canFocus,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(dynamicSliderHeight),
                            )
                            PanelHorizontalSlider(
                                value = state.bottomVolume,
                                onValueChange = callbacks.onBottomVolumeChange,
                                label = LocalPanelStyle.current.pick("Bottom Screen", "Bottom"),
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
    island: IslandState?,
    state: ThorPanelUiState,
    callbacks: ThorPanelCallbacks,
    pagerState: androidx.compose.foundation.pager.PagerState,
    pageCount: Int,
    canFocus: Boolean,
) {
    val cardColor = LocalPanelCardColor.current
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

    val editMode = state.tileEdit.active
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
                    badge = state.fpsBadge,
                    frameTimesMs = state.telemetry.frameTimesMs,
                    refreshRateHz = state.refreshRateHz,
                    cardColor = cardColor,
                    enabled = !editMode,
                    canFocus = canFocus && !editMode,
                    onClick = callbacks.onToggleRefreshRate,
                    modifier = Modifier
                        .weight(0.40f)
                        .fillMaxHeight(),
                )
            }

            QuickTogglesCard(
                island = island,
                tiles = state.quickTiles,
                columns = state.layout.shownColumns,
                rows = state.layout.shownRows,
                showLabels = state.layout.namesShown,
                pagerState = pagerState,
                pageCount = pageCount,
                cardColor = cardColor,
                cardShape = cardShape,
                canFocus = canFocus,
                tileEdit = state.tileEdit,
                onTileClick = callbacks.onQuickTileClick,
                onTileLongClick = callbacks.onQuickTileLongClick,
                onEditSlotClick = callbacks.onEditSlotClick,
                onEditEmptyPage = callbacks.onEditEmptyPage,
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
                enabled = !editMode,
                canFocus = canFocus && !editMode,
                onToggleTempUnit = callbacks.onToggleTempUnit,
                modifier = Modifier
                    .weight(bottomWeight)
                    .fillMaxWidth()
                    .padding(top = 5.tdp)
                    .then(if (editMode) Modifier.alpha(0.45f) else Modifier),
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
                    .padding(top = 5.tdp)
                    .then(if (editMode) Modifier.alpha(0.45f) else Modifier),
            )
        }
    }
}

@Composable
private fun FpsRefreshCard(
    fps: Int,
    badge: String?,
    frameTimesMs: List<Float>,
    refreshRateHz: Int,
    cardColor: androidx.compose.ui.graphics.Color,
    enabled: Boolean,
    canFocus: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    var focused by remember { mutableStateOf(false) }
    val is120 = refreshRateHz >= 90
    val pillFill = if (is120) palette.fps120Fill else palette.fps60Fill
    val style = LocalPanelStyle.current
    val voima = style == PanelStyle.VOIMA
    val hz = if (is120) 120 else 60
    val pillLabel = style.pick("$hz HZ MODE", "$hz Hz")
    val showFrameTime = frameTimesMs.size >= 2
    val clampedFps = fps.coerceIn(0, refreshRateHz.coerceAtLeast(60))

    val fpsCardShape = RoundedCornerShape(20.tdp)
    Column(
        modifier = modifier
            .then(if (enabled) Modifier else Modifier.alpha(0.45f))
            .clip(fpsCardShape)
            .background(if (focused) palette.panelBackgroundSelected else cardColor)
            .panelCardBorder(palette, fpsCardShape)
            .onFocusChanged { focused = it.isFocused }
            .then(if (enabled) Modifier.panelClick(canFocus = canFocus, onClick = onClick) else Modifier),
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
                    fontWeight = if (voima) FontWeight.Bold else if (palette.isStock) FontWeight.Normal else FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        // Middle 40%: Canvas-drawn live FPS counter
        val primaryArgb = palette.primary.toArgb()
        val unitArgb = (if (voima) palette.secondary else palette.primary).toArgb()
        val context = LocalContext.current
        val font = LocalPanelFont.current
        // Roboto keeps AYN's bold number over a regular unit; the bundled fonts go a step heavier.
        val roboto = font == PanelFont.ROBOTO
        val numberTypeface = remember(font) { font.typeface(context, if (roboto) 700 else 800) }
        val unitTypeface = remember(font) { font.typeface(context, if (roboto) 400 else 700) }
        val gapPx = with(LocalDensity.current) { 10.tdp.toPx() }
        val marginPx = with(LocalDensity.current) { 10.tdp.toPx() }

        val numberPaint = remember(primaryArgb, numberTypeface) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = primaryArgb
                typeface = numberTypeface
            }
        }
        val unitPaint = remember(unitArgb, unitTypeface) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = unitArgb
                typeface = unitTypeface
            }
        }
        val fontMetrics = remember { Paint.FontMetrics() }
        val numberText = clampedFps.toString()
        Canvas(
            modifier = Modifier
                // Voima uses the extra space for the counter until frame times arrive.
                .weight(if (voima && !showFrameTime) 0.55f else 0.40f)
                .fillMaxWidth(),
        ) {
            val unitText = "FPS"
            numberPaint.textSize = size.height * 0.75f
            unitPaint.textSize = size.height * 0.20f

            val rawWidth = numberPaint.measureText(numberText) + gapPx +
                maxOf(unitPaint.measureText(unitText), badge?.let { unitPaint.measureText(it) } ?: 0f)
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
            val unitW = maxOf(unitPaint.measureText(unitText), badge?.let { unitPaint.measureText(it) } ?: 0f)
            val scaledGap = gapPx * scale
            val totalW = numW + scaledGap + unitW
            val startX = (size.width - totalW) / 2f
            numberPaint.getFontMetrics(fontMetrics)
            val baseline = size.height / 2f - (fontMetrics.ascent + fontMetrics.descent) / 2f

            drawContext.canvas.nativeCanvas.drawText(numberText, startX, baseline, numberPaint)
            drawContext.canvas.nativeCanvas.drawText(unitText, startX + numW + scaledGap, baseline, unitPaint)
            // Stacked over the unit, inside the number's height, so the card keeps its layout.
            if (badge != null) {
                drawContext.canvas.nativeCanvas.drawText(badge, startX + numW + scaledGap, baseline - unitPaint.textSize * 1.15f, unitPaint)
            }
        }

        // Keep the caption until there are enough samples to draw a line.
        Box(
            modifier = Modifier
                .weight(if (voima && !showFrameTime) 0.15f else 0.30f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            if (showFrameTime) {
                FrameTime(frameTimesMs, hz)
            } else if (!voima) Text(
                text = "CURRENT FPS",
                color = if (palette.isDark) palette.tertiary else palette.secondary,
                fontSize = 16.tsp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun FrameTime(samples: List<Float>, hz: Int) {
    val palette = LocalPanelPalette.current
    val peak = samples.max()
    val ink = lerp(palette.accent, palette.primary, 0.35f)
    // The graph always shows, so steady pacing is a flat line rather than a different card.
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.tdp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().fillMaxHeight(0.46f)) {
            val target = 1000f / hz
            // From zero to well above the slowest frame or the target, so a flat line sits clear of the top edge.
            val ceiling = maxOf(peak, target) * 1.3f
            fun y(ms: Float) = size.height * (1f - ms / ceiling)
            val step = size.width / samples.lastIndex.coerceAtLeast(1)
            val line = Path().apply {
                moveTo(0f, y(samples.first()))
                if (samples.size == 1) lineTo(size.width, y(samples.first()))
                for (i in 1..samples.lastIndex) lineTo(i * step, y(samples[i]))
            }
            drawPath(line, ink, style = Stroke(2.dp.toPx()))
            line.lineTo(size.width, size.height)
            line.lineTo(0f, size.height)
            line.close()
            drawPath(line, palette.accent.copy(alpha = 0.22f))
            drawLine(
                palette.primary.copy(alpha = 0.55f), Offset(0f, y(target)), Offset(size.width, y(target)),
                1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
            )
            drawCircle(ink, 2.5.dp.toPx(), Offset(size.width, y(samples.last())))
        }
        Text(
            "${samples.last().roundToInt()} ms",
            color = palette.secondary, fontSize = 13.tsp, fontWeight = FontWeight.Normal, maxLines = 1,
        )
    }
}

@Composable
private fun QuickTogglesCard(
    island: IslandState?,
    tiles: List<QuickToggleTileUi>,
    columns: Int,
    rows: Int,
    showLabels: Boolean,
    pagerState: androidx.compose.foundation.pager.PagerState,
    pageCount: Int,
    cardColor: androidx.compose.ui.graphics.Color,
    cardShape: RoundedCornerShape,
    canFocus: Boolean,
    tileEdit: TileEditUiState,
    onTileClick: (PanelTile) -> Unit,
    onTileLongClick: (PanelTile) -> Unit,
    onEditSlotClick: (globalIndex: Int, tileKey: String?) -> Unit,
    modifier: Modifier = Modifier,
    onEditEmptyPage: (add: Boolean) -> Unit = {},
) {
    val palette = LocalPanelPalette.current
    val perPage = (columns * rows).coerceAtLeast(1)
    val editMode = tileEdit.active
    val pagerScope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .clip(cardShape)
            .background(cardColor)
            .then(
                if (editMode) {
                    Modifier.border(2.dp, palette.accent.copy(alpha = 0.7f), cardShape)
                } else {
                    Modifier.panelCardBorder(palette, cardShape)
                },
            ),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(if (editMode) 0.89f else 0.92f)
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
                val slotShape = RoundedCornerShape(14.tdp)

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
                                val globalIndex = start + idx
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .padding(if (editMode) 3.tdp else 0.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (idx < pageTiles.size) {
                                        val item = pageTiles[idx]
                                        val isSelected = editMode && tileEdit.selectedKey == item.tile.key
                                        val isDropTarget = editMode && tileEdit.selectedKey != null && !isSelected
                                        val slotModifier = when {
                                            isSelected -> Modifier
                                                .fillMaxSize()
                                                .clip(slotShape)
                                                .background(palette.accent.copy(alpha = 0.20f))
                                                .border(2.5.dp, palette.accent, slotShape)
                                            isDropTarget -> Modifier
                                                .fillMaxSize()
                                                .clip(slotShape)
                                                .border(1.dp, palette.accent.copy(alpha = 0.35f), slotShape)
                                            else -> Modifier
                                        }
                                        Box(
                                            modifier = slotModifier,
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            PanelTileButton(
                                                modifier = island?.tileModifier(r == 0) ?: Modifier,
                                                icon = item.icon,
                                                label = item.label,
                                                selected = item.active,
                                                variant = PanelTileVariant.QUICK_SETTING,
                                                enabled = if (editMode) true else item.enabled,
                                                showLabel = showLabels,
                                                tileScale = tileScale,
                                                textScale = textScale,
                                                labelMaxWidth = labelMaxWidth,
                                                canFocus = canFocus,
                                                onClick = {
                                                    if (editMode) {
                                                        onEditSlotClick(globalIndex, item.tile.key)
                                                    } else {
                                                        onTileClick(item.tile)
                                                    }
                                                },
                                                onLongClick = if (!editMode && item.tile.supportsLongPress) {
                                                    { onTileLongClick(item.tile) }
                                                } else {
                                                    null
                                                },
                                            )
                                        }
                                    } else if (editMode) {
                                        val hasPick = tileEdit.selectedKey != null
                                        val isNextInsertionSlot = globalIndex == tiles.size
                                        val highlightSlot = hasPick && isNextInsertionSlot
                                        val circleSize = 50.5f.tdp * tileScale
                                        val topGap = 8f.tdp * tileScale
                                        val labelHeight = 29f.tdp * tileScale
                                        val strokeColor = if (highlightSlot) {
                                            palette.accent
                                        } else {
                                            palette.secondary.copy(alpha = 0.55f)
                                        }
                                        val fillColor = if (highlightSlot) {
                                            palette.accent.copy(alpha = 0.14f)
                                        } else {
                                            palette.fifth.copy(alpha = 0.55f)
                                        }
                                        Column(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.tdp))
                                                .panelClick(canFocus = false) {
                                                    onEditSlotClick(globalIndex, null)
                                                },
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Spacer(modifier = Modifier.height(topGap))
                                            Box(
                                                modifier = Modifier.size(circleSize),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Canvas(modifier = Modifier.fillMaxSize()) {
                                                    val strokePx = (if (highlightSlot) 2.dp else 1.5.dp).toPx()
                                                    val dashPx = 5.dp.toPx()
                                                    val gapPx = 4.dp.toPx()
                                                    val radius = (size.minDimension - strokePx) / 2f
                                                    drawCircle(color = fillColor, radius = radius)
                                                    drawCircle(
                                                        color = strokeColor,
                                                        radius = radius,
                                                        style = Stroke(
                                                            width = strokePx,
                                                            pathEffect = PathEffect.dashPathEffect(
                                                                floatArrayOf(dashPx, gapPx),
                                                            ),
                                                        ),
                                                    )
                                                }
                                                Text(
                                                    text = "+",
                                                    color = if (highlightSlot) palette.accent else palette.secondary,
                                                    fontSize = 22f.tsp * tileScale,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                            }
                                            if (showLabels) {
                                                Box(
                                                    modifier = Modifier
                                                        .width(labelMaxWidth)
                                                        .height(labelHeight),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        text = "Add",
                                                        color = if (highlightSlot) palette.accent else palette.secondary.copy(alpha = 0.8f),
                                                        fontSize = 11f.tsp * textScale,
                                                        lineHeight = 12.5f.tsp * textScale,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Page indicator bar (dots normally; numbered pills with generous room in edit mode)
        Box(
            modifier = Modifier
                .weight(if (editMode) 0.11f else 0.08f)
                .fillMaxWidth()
                .padding(bottom = if (editMode) 3.tdp else 0.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (pageCount > 1 || editMode) {
                val pillScrollState = rememberScrollState()
                Row(
                    modifier = if (editMode) Modifier.horizontalScroll(pillScrollState) else Modifier,
                    horizontalArrangement = Arrangement.spacedBy(if (editMode) 12.tdp else 8.tdp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (i in 0 until pageCount) {
                        val isCurrent = i == pagerState.currentPage
                        if (editMode) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.tdp))
                                    .background(
                                        if (isCurrent) palette.accent else palette.secondary.copy(alpha = 0.25f),
                                    )
                                    .panelClick(canFocus = false) {
                                        pagerScope.launch { pagerState.animateScrollToPage(i) }
                                    }
                                    .padding(horizontal = 10.tdp, vertical = 2.tdp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${i + 1}",
                                    color = if (isCurrent) palette.activeTileIconTint else palette.primary,
                                    fontSize = 11.tsp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(6.tdp)
                                    .clip(CircleShape)
                                    .background(if (isCurrent) palette.accent else palette.secondary),
                            )
                        }
                    }
                    if (editMode) {
                        // One empty page at a time: "+" is offered when the last page is full, "−" drops it again.
                        val adding = !tileEdit.extraEmptyPage
                        val lastPageFull = tiles.isNotEmpty() && tiles.size % perPage == 0
                        if (!adding || lastPageFull) {
                            Box(
                                modifier = Modifier
                                    .testTag(if (adding) EDIT_ADD_PAGE_TAG else EDIT_DROP_PAGE_TAG)
                                    .clip(RoundedCornerShape(10.tdp))
                                    .border(1.dp, palette.secondary.copy(alpha = 0.45f), RoundedCornerShape(10.tdp))
                                    .semantics { contentDescription = if (adding) "Add an empty page" else "Remove the empty page" }
                                    .panelClick(canFocus = false) {
                                        onEditEmptyPage(adding)
                                    }
                                    .padding(horizontal = 10.tdp, vertical = 2.tdp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (adding) "+" else "\u2212",
                                    color = palette.primary,
                                    fontSize = 11.tsp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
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
    enabled: Boolean,
    canFocus: Boolean,
    onToggleTempUnit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val tempDisplay = temperature(telemetry.cpuTempC, tempFahrenheit)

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
                title = LocalPanelStyle.current.pick("TEMP", "Temp"),
                valueText = tempDisplay,
                cardColor = cardColor,
                cardShape = cardShape,
                clickable = enabled,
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
                title = LocalPanelStyle.current.pick("FAN", "Fan"),
                valueText = percent(telemetry.fanPercent.coerceIn(0, 100)),
                cardColor = cardColor,
                cardShape = cardShape,
                // Readings, not buttons: no tap, no press feedback, no D-pad stop (the Temp card keeps AYN's unit swap).
                clickable = false,
                canFocus = false,
                onClick = {},
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }

        // Right 60%: 4 Ring Gauges (CPU, GPU, PWR, RAM), a reading only.
        Row(
            modifier = Modifier
                .weight(0.60f)
                .fillMaxHeight()
                .clip(cardShape)
                .background(cardColor)
                .panelCardBorder(palette, cardShape)
                .padding(12.tdp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val cpuFraction = if (telemetry.cpuMaxFreqMhz > 0f) {
                (telemetry.cpuCurFreqMhz / telemetry.cpuMaxFreqMhz).coerceIn(0f, 1f)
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
                value = telemetry.cpuCurFreqMhz.roundToInt().toFloat(),
                fraction = cpuFraction,
                unit = "MHz",
                ringColor = palette.ringGaugeColors.cpuBase,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            PanelRingGauge(
                title = "GPU",
                value = telemetry.gpuCurFreqMhz.roundToInt().toFloat(),
                fraction = gpuFraction,
                unit = "MHz",
                ringColor = palette.ringGaugeColors.gpuBase,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            PanelRingGauge(
                title = if (telemetry.powerWatts < 0f) "Charging" else LocalPanelStyle.current.pick("PWR", "Power"),
                value = kotlin.math.abs(telemetry.powerWatts),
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

    val interactiveMod = if (clickable) {
        Modifier
            .onFocusChanged { focused = it.isFocused }
            .panelClick(canFocus = canFocus, onClick = onClick)
    } else {
        Modifier
    }

    BoxWithConstraints(
        modifier = modifier
            .clip(cardShape)
            .background(if (focused && clickable) palette.panelBackgroundSelected else cardColor)
            .panelCardBorder(palette, cardShape)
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
    val style = LocalPanelStyle.current
    val items = listOf(
        style.pick("TEMP", "Temp") to temperature(telemetry.cpuTempC, tempFahrenheit),
        style.pick("FAN", "Fan") to percent(telemetry.fanPercent.coerceIn(0, 100)),
        "CPU" to mhz(telemetry.cpuCurFreqMhz.roundToInt()),
        "GPU" to mhz(telemetry.gpuCurFreqMhz.roundToInt()),
        if (telemetry.powerWatts < 0f) "Charging" to watts(-telemetry.powerWatts.toDouble()) else style.pick("PWR", "Power") to watts(telemetry.powerWatts.toDouble()),
        "RAM" to gigabytes(telemetry.ramUsedGb.toDouble()),
    )

    Row(
        modifier = modifier
            .clip(cardShape)
            .background(cardColor)
            .panelCardBorder(palette, cardShape)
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
    enabled: Boolean = true,
    canFocus: Boolean,
    onSelectTab: (Int) -> Unit,
    onTasksClick: () -> Unit,
    onEditClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val style = LocalPanelStyle.current
    val cardColor = LocalPanelCardColor.current
    val navShape = RoundedCornerShape(20.tdp)

    val items = buildList {
        if (modePageShown) {
            add(NavItem("Mode", PanelIcons.navMode, activeTab == 0) { onSelectTab(0) })
        }
        if (showTasksButton) {
            add(NavItem(style.pick("Tasks", "Recent apps"), PanelIcons.navTasks, false, onTasksClick))
        }
        add(NavItem("Settings", PanelIcons.navSettings, activeTab == 1) { onSelectTab(1) })
        if (showEditButton) {
            add(NavItem(style.pick("Edit", "Edit tiles"), PanelIcons.navEdit, false, onEditClick))
        }
    }

    val rowFraction = when (items.size) {
        4 -> 0.82f
        3 -> 0.70f
        2 -> 0.54f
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
                    enabled = enabled,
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

private fun Modifier.panelCardBorder(palette: PanelPalette, shape: RoundedCornerShape): Modifier =
    palette.cardBorder?.let { border(1.dp, it, shape) } ?: this
