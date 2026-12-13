package fi.voima.thor.panel.ui

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.TriggerMode
import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** All Thor bottom-screen overlay dialogs (per locked owner decisions). */
sealed interface PanelDialog {
    data object PerformanceMode : PanelDialog
    data object FanControl : PanelDialog
    data object FocusMode : PanelDialog
    data object ControllerStyle : PanelDialog
    data object ThemeMode : PanelDialog
    data object TriggerMode : PanelDialog
    data object Screenshot : PanelDialog
    data object ScreenRecord : PanelDialog
    data object InstantReplay : PanelDialog
    data object Lights : PanelDialog
    data object CloseBottomScreenTip : PanelDialog
}

/** Leading visual for an option row inside [PanelOptionDialogFrame]. */
sealed interface OptionLeadingVisual {
    data class Icon(
        val icon: PanelIcon,
        val preserveNativeColors: Boolean = false,
    ) : OptionLeadingVisual

    data class DualSwatch(
        val surfaceColor: Color,
        val accentColor: Color,
    ) : OptionLeadingVisual
}

/** A single selectable row in [PanelOptionDialogFrame]. */
data class PanelDialogOption(
    val id: Int,
    val title: String,
    val subtitle: String? = null,
    val leading: OptionLeadingVisual? = null,
)

private val GRADIENT_DIVIDER_COLOR = Color(0x88E4E4ED)

private val RAINBOW_COLORS = listOf(
    Color(0xFFFF3B30),
    Color(0xFFFF9500),
    Color(0xFFFFCC00),
    Color(0xFF34C759),
    Color(0xFF00C7BE),
    Color(0xFF007AFF),
    Color(0xFFAF52DE),
    Color(0xFFFF3B30),
)

/**
 * Standard modal option dialog frame (§4.1):
 * - `#73000000` backdrop scrim (tap to dismiss)
 * - Width `301` raw dp (clamped `<= 78%` viewport), max height `90%` viewport
 * - `18` raw dp corner radius, opaque `dialogBackground`, `12` raw dp vertical padding
 * - Centered `16` raw sp Bold header + scrollable option list (max `320` raw dp) + optional footer
 */
@Composable
fun PanelOptionDialogFrame(
    title: String,
    options: List<PanelDialogOption>,
    selectedId: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    customBody: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val palette = LocalPanelPalette.current
    val scrimInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }
    val initialFocusIndex = remember(options, selectedId) {
        options.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
    }
    val initialFocusRequester = remember { FocusRequester() }

    LaunchedEffect(options.size) {
        if (options.isNotEmpty()) {
            runCatching { initialFocusRequester.requestFocus() }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.dialogScrim)
            .clickable(
                interactionSource = scrimInteraction,
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val dialogWidth = min(301.tdp, maxWidth * 0.78f)
        val dialogMaxHeight = maxHeight * 0.90f

        Column(
            modifier = Modifier
                .width(dialogWidth)
                .heightIn(max = dialogMaxHeight)
                .clip(RoundedCornerShape(18.tdp))
                .background(palette.dialogBackground)
                .clickable(
                    interactionSource = cardInteraction,
                    indication = null,
                    onClick = {},
                )
                .padding(vertical = 12.tdp),
        ) {
            Text(
                text = title,
                color = palette.primary,
                fontSize = 16.tsp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.tdp)
                    .padding(bottom = 8.tdp),
            )

            if (options.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.tdp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    options.forEachIndexed { index, option ->
                        if (index > 0) {
                            PanelDialogDivider()
                        }
                        PanelOptionRow(
                            option = option,
                            selected = option.id == selectedId,
                            onClick = { onSelect(option.id) },
                            modifier = if (index == initialFocusIndex) {
                                Modifier.focusRequester(initialFocusRequester)
                            } else {
                                Modifier
                            },
                        )
                    }
                }
            }

            if (customBody != null) {
                customBody()
            }

            if (footer != null) {
                if (options.isNotEmpty()) {
                    PanelDialogDivider()
                }
                footer()
            }
        }
    }
}

@Composable
private fun PanelDialogDivider(modifier: Modifier = Modifier) {
    val palette = LocalPanelPalette.current
    HorizontalDivider(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.tdp),
        thickness = 1.dp,
        color = palette.fourth,
    )
}

@Composable
private fun PanelOptionRow(
    option: PanelDialogOption,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val verticalPad = if (option.subtitle != null) 6.dp else 0.dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 46.tdp)
            .background(if (focused) palette.panelBackgroundSelected else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .semantics { this.selected = selected }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 20.tdp, vertical = verticalPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (val leading = option.leading) {
            is OptionLeadingVisual.Icon -> {
                PanelIconImage(
                    icon = leading.icon,
                    contentDescription = null,
                    tint = if (leading.preserveNativeColors) null else palette.primary,
                    modifier = Modifier.size(20.tdp),
                )
                Spacer(modifier = Modifier.width(14.tdp))
            }
            is OptionLeadingVisual.DualSwatch -> {
                ThemeDualSwatch(
                    surfaceColor = leading.surfaceColor,
                    accentColor = leading.accentColor,
                )
                Spacer(modifier = Modifier.width(14.tdp))
            }
            null -> Unit
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = option.title,
                color = palette.primary,
                fontSize = 14.tsp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (option.subtitle != null) {
                Text(
                    text = option.subtitle,
                    color = palette.secondary,
                    fontSize = 10.9f.tsp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.width(12.tdp))
        PanelRadioCheck(checked = selected)
    }
}

@Composable
private fun ThemeDualSwatch(
    surfaceColor: Color,
    accentColor: Color,
) {
    Box(
        modifier = Modifier
            .size(20.tdp)
            .clip(CircleShape)
            .background(surfaceColor, CircleShape)
            .border(1.5f.tdp, accentColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(9.tdp)
                .clip(CircleShape)
                .background(accentColor, CircleShape),
        )
    }
}

/** Renders the active [PanelDialog] inside [ThorPanelScreen]. */
@Composable
fun PanelDialogHost(
    dialog: PanelDialog,
    state: ThorPanelUiState,
    callbacks: ThorPanelCallbacks,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var autoDismissJob by remember { mutableStateOf<Job?>(null) }

    fun scheduleDismiss(delayMs: Long = 300L) {
        autoDismissJob?.cancel()
        if (delayMs <= 0L) {
            callbacks.onDismissDialog()
        } else {
            autoDismissJob = scope.launch {
                delay(delayMs)
                callbacks.onDismissDialog()
            }
        }
    }

    when (dialog) {
        PanelDialog.PerformanceMode -> {
            val options = remember(state.performanceOptions) {
                val list = state.performanceOptions.ifEmpty {
                    listOf(
                        PerformanceOption(0, "Standard"),
                        PerformanceOption(1, "Performance"),
                        PerformanceOption(2, "High Performance"),
                    )
                }
                list.map { opt ->
                    PanelDialogOption(
                        id = opt.id,
                        title = opt.label,
                        leading = OptionLeadingVisual.Icon(PanelIcons.forPerformanceOption(opt)),
                    )
                }
            }
            PanelOptionDialogFrame(
                title = "Performance Mode",
                options = options,
                selectedId = state.performanceMode,
                onSelect = { id ->
                    callbacks.onSelectPerformanceMode(id)
                    scheduleDismiss(300L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
            )
        }

        PanelDialog.FanControl -> {
            val palette = LocalPanelPalette.current
            var localFanMode by remember(state.fanMode) { mutableIntStateOf(state.fanMode) }
            var localFanSpeed by remember(state.customFanSpeed) {
                mutableIntStateOf(state.customFanSpeed.coerceIn(35, 100))
            }
            val options = remember(state.performanceMode) {
                buildList {
                    if (state.performanceMode != 2) {
                        add(PanelDialogOption(0, "Turned Off", leading = OptionLeadingVisual.Icon(PanelIcons.fanOff)))
                    }
                    add(PanelDialogOption(1, "Quiet Mode", leading = OptionLeadingVisual.Icon(PanelIcons.fanQuiet)))
                    add(PanelDialogOption(4, "Smart Mode", leading = OptionLeadingVisual.Icon(PanelIcons.fanSmart)))
                    add(PanelDialogOption(5, "Sports Mode", leading = OptionLeadingVisual.Icon(PanelIcons.fanSport)))
                    add(PanelDialogOption(6, "Custom", leading = OptionLeadingVisual.Icon(PanelIcons.fanCustom)))
                }
            }
            PanelOptionDialogFrame(
                title = "Fan Control",
                options = options,
                selectedId = localFanMode,
                onSelect = { id ->
                    localFanMode = id
                    callbacks.onSelectFanMode(id)
                    if (id != 6) {
                        scheduleDismiss(300L)
                    } else {
                        autoDismissJob?.cancel()
                    }
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
                footer = if (localFanMode == 6) {
                    {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.tdp)
                                .padding(horizontal = 20.tdp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PanelIconImage(
                                icon = PanelIcons.fanCustomProgress,
                                contentDescription = null,
                                tint = palette.primary,
                                modifier = Modifier.size(20.tdp),
                            )
                            Spacer(modifier = Modifier.width(12.tdp))
                            Slider(
                                value = localFanSpeed.toFloat(),
                                onValueChange = { raw ->
                                    val speed = raw.roundToInt().coerceIn(35, 100)
                                    localFanSpeed = speed
                                    callbacks.onCustomFanSpeedChange(speed)
                                },
                                valueRange = 35f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = palette.accent,
                                    activeTrackColor = palette.accent,
                                    inactiveTrackColor = palette.tertiary,
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(8.tdp))
                            Text(
                                text = "$localFanSpeed%",
                                color = palette.primary,
                                fontSize = 13.tsp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                } else {
                    null
                },
            )
        }

        PanelDialog.FocusMode -> {
            val options = remember {
                listOf(
                    PanelDialogOption(DisplayMode.FOCUS_AUTO, "Auto-lock", leading = OptionLeadingVisual.Icon(PanelIcons.focusAuto)),
                    PanelDialogOption(DisplayMode.FOCUS_TOP, "Top screen", leading = OptionLeadingVisual.Icon(PanelIcons.focusTop)),
                    PanelDialogOption(DisplayMode.FOCUS_BOTTOM, "Bottom screen", leading = OptionLeadingVisual.Icon(PanelIcons.focusBottom)),
                )
            }
            PanelOptionDialogFrame(
                title = "Focus Mode",
                options = options,
                selectedId = state.focusLock,
                onSelect = { id ->
                    callbacks.onSelectFocusMode(id)
                    scheduleDismiss(300L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
            )
        }

        PanelDialog.ControllerStyle -> {
            val options = remember {
                listOf(
                    PanelDialogOption(ControllerStyle.DISABLED.modeValue, "Ban On Use", leading = OptionLeadingVisual.Icon(PanelIcons.controllerDisabled)),
                    PanelDialogOption(ControllerStyle.XBOX.modeValue, "XBox Style", leading = OptionLeadingVisual.Icon(PanelIcons.controllerXbox)),
                    PanelDialogOption(ControllerStyle.ODIN.modeValue, "Standard Style", leading = OptionLeadingVisual.Icon(PanelIcons.controllerStandard)),
                )
            }
            PanelOptionDialogFrame(
                title = "Handle Style",
                options = options,
                selectedId = state.controllerStyle.modeValue,
                onSelect = { id ->
                    callbacks.onSelectControllerStyle(ControllerStyle.fromModeValue(id))
                    scheduleDismiss(300L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
            )
        }

        PanelDialog.ThemeMode -> {
            val palette = LocalPanelPalette.current
            val preserveStockIcons = palette.isDark
            var localThemeId by remember(state.themeId) { mutableIntStateOf(state.themeId) }
            val options = remember(preserveStockIcons, state.customAccentArgb) {
                buildList {
                    add(
                        PanelDialogOption(
                            id = PanelThemeId.FOLLOW_SYSTEM,
                            title = "Follow System (Stock)",
                            leading = OptionLeadingVisual.Icon(PanelIcons.themeSystem, preserveNativeColors = preserveStockIcons),
                        ),
                    )
                    add(
                        PanelDialogOption(
                            id = PanelThemeId.STOCK_LIGHT,
                            title = "Light (Stock)",
                            leading = OptionLeadingVisual.Icon(PanelIcons.themeLight, preserveNativeColors = preserveStockIcons),
                        ),
                    )
                    add(
                        PanelDialogOption(
                            id = PanelThemeId.STOCK_DARK,
                            title = "Dark (Stock)",
                            leading = OptionLeadingVisual.Icon(PanelIcons.themeDark, preserveNativeColors = preserveStockIcons),
                        ),
                    )
                    for (id in PanelThemes.CUSTOM_THEME_IDS) {
                        val resolved = PanelThemes.resolve(id, customAccentArgb = state.customAccentArgb)
                        add(
                            PanelDialogOption(
                                id = id,
                                title = resolved.name,
                                leading = OptionLeadingVisual.DualSwatch(
                                    surfaceColor = resolved.panelBackground,
                                    accentColor = resolved.accent,
                                ),
                            ),
                        )
                    }
                }
            }
            val selectedThemeNormalized = if (localThemeId == PanelThemeId.LEGACY_DARK) {
                PanelThemeId.STOCK_DARK
            } else {
                localThemeId
            }
            PanelOptionDialogFrame(
                title = "Theme Mode",
                options = options,
                selectedId = selectedThemeNormalized,
                onSelect = { id ->
                    localThemeId = id
                    callbacks.onSelectTheme(id)
                    if (!PanelThemeId.supportsCustomAccent(id)) {
                        scheduleDismiss(300L)
                    } else {
                        autoDismissJob?.cancel()
                    }
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
                footer = if (PanelThemeId.supportsCustomAccent(selectedThemeNormalized)) {
                    {
                        AccentSwatchRow(
                            selectedAccentArgb = state.customAccentArgb,
                            onSelectAccent = callbacks.onSelectCustomAccent,
                        )
                    }
                } else {
                    null
                },
            )
        }

        PanelDialog.TriggerMode -> {
            val options = remember {
                listOf(
                    PanelDialogOption(TriggerMode.ANALOG.value, "Analog Only"),
                    PanelDialogOption(TriggerMode.DIGITAL.value, "Digital Only"),
                    PanelDialogOption(TriggerMode.BOTH.value, "Both (Analog + Digital)"),
                )
            }
            PanelOptionDialogFrame(
                title = "L2 / R2 Trigger Mode",
                options = options,
                selectedId = state.triggerMode.value,
                onSelect = { id ->
                    callbacks.onSelectTriggerMode(TriggerMode.fromValue(id))
                    scheduleDismiss(300L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
            )
        }

        PanelDialog.Screenshot -> {
            val options = remember {
                listOf(
                    PanelDialogOption(0, "Top Screen", leading = OptionLeadingVisual.Icon(PanelIcons.displayTopOnly)),
                    PanelDialogOption(1, "Bottom Screen", leading = OptionLeadingVisual.Icon(PanelIcons.displayBottomOnly)),
                    PanelDialogOption(2, "Both Screens", leading = OptionLeadingVisual.Icon(PanelIcons.displayDual)),
                )
            }
            var setAsDefault by remember { mutableStateOf(false) }
            PanelOptionDialogFrame(
                title = "Capture Screenshot",
                options = options,
                selectedId = state.screenshotDefaultTarget,
                onSelect = { target ->
                    callbacks.onCaptureScreenshot(target, state.screenshotCombineBoth, setAsDefault)
                    scheduleDismiss(0L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
                footer = {
                    PanelToggleRow(
                        label = "Combine both screens",
                        checked = state.screenshotCombineBoth,
                        onCheckedChange = callbacks.onScreenshotCombineChange,
                    )
                    PanelDialogDivider()
                    PanelToggleRow(
                        label = "Set as default",
                        checked = setAsDefault,
                        onCheckedChange = { setAsDefault = it },
                    )
                },
            )
        }

        PanelDialog.ScreenRecord -> {
            val options = remember {
                listOf(
                    PanelDialogOption(0, "Top Screen", leading = OptionLeadingVisual.Icon(PanelIcons.displayTopOnly)),
                    PanelDialogOption(1, "Bottom Screen", leading = OptionLeadingVisual.Icon(PanelIcons.displayBottomOnly)),
                    PanelDialogOption(2, "Both Screens", leading = OptionLeadingVisual.Icon(PanelIcons.displayDual)),
                )
            }
            PanelOptionDialogFrame(
                title = "Record Screen",
                options = options,
                selectedId = -1,
                onSelect = { target ->
                    callbacks.onStartScreenRecord(target)
                    scheduleDismiss(0L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
                footer = {
                    PanelToggleRow(
                        label = "Internal Game Audio",
                        checked = state.recordInternalAudio,
                        onCheckedChange = callbacks.onRecordInternalAudioChange,
                    )
                    PanelDialogDivider()
                    PanelToggleRow(
                        label = "Microphone",
                        checked = state.recordMicrophone,
                        onCheckedChange = callbacks.onRecordMicrophoneChange,
                    )
                    PanelDialogDivider()
                    PanelSegmentedRow(
                        label = "Frame Rate",
                        options = listOf(30 to "30 FPS", 60 to "60 FPS"),
                        selected = state.recordFps,
                        onSelect = callbacks.onRecordFpsChange,
                    )
                },
            )
        }

        PanelDialog.InstantReplay -> {
            val options = remember(state.replaySaveOptions) {
                state.replaySaveOptions.map { opt: ReplaySaveOption ->
                    PanelDialogOption(id = opt.id, title = opt.label)
                }
            }
            PanelOptionDialogFrame(
                title = "Instant replay",
                options = options,
                selectedId = state.replayDefaultOption,
                onSelect = { optionId ->
                    callbacks.onSaveReplay(optionId)
                    scheduleDismiss(0L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
                footer = {
                    PanelToggleRow(
                        label = "Keep recording",
                        checked = state.replayEnabled,
                        onCheckedChange = callbacks.onReplayEnabledChange,
                    )
                },
            )
        }

        PanelDialog.Lights -> {
            val lights = state.lightsState ?: LightsPanelState(
                title = if (state.stockLightsOn) "Stick lights" else "Lights off",
                sticksOn = state.stockLightsOn,
                brightness = state.stockLightsBrightness,
                preview = LightDot(0xFFFFFF, 0xFFFFFF),
                chips = emptyList(),
                selectedId = null,
            )
            LightsPickerDialog(
                lights = lights,
                onSetSticks = callbacks.onLightsSetSticks,
                onSetBrightness = callbacks.onLightsSetBrightness,
                onPickChip = callbacks.onLightsPickChip,
                onOpenInApp = {
                    callbacks.onDismissDialog()
                    callbacks.onLightsOpenInApp()
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
            )
        }

        PanelDialog.CloseBottomScreenTip -> {
            CloseBottomScreenTipDialog(
                onCancel = callbacks.onDismissDialog,
                onConfirm = { doNotShowAgain ->
                    callbacks.onConfirmCloseBottomScreen(doNotShowAgain)
                    callbacks.onDismissDialog()
                },
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun AccentSwatchRow(
    selectedAccentArgb: Int,
    onSelectAccent: (Int) -> Unit,
) {
    val palette = LocalPanelPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 18.tdp, vertical = 10.tdp),
        horizontalArrangement = Arrangement.spacedBy(10.tdp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanelThemes.ACCENT_PRESETS.forEach { preset ->
            val isSelected = (preset.argb and 0x00FFFFFF) == (selectedAccentArgb and 0x00FFFFFF)
            var focused by remember { mutableStateOf(false) }
            val interactionSource = remember { MutableInteractionSource() }
            val borderColor = when {
                isSelected -> palette.primary
                focused -> palette.accent
                else -> Color.Transparent
            }
            Box(
                modifier = Modifier
                    .size(26.tdp)
                    .clip(CircleShape)
                    .background(preset.color, CircleShape)
                    .then(
                        if (borderColor != Color.Transparent) {
                            Modifier.border(2.tdp, borderColor, CircleShape)
                        } else {
                            Modifier
                        },
                    )
                    .onFocusChanged { focused = it.isFocused }
                    .focusable()
                    .onKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                            onSelectAccent(preset.argb)
                            true
                        } else {
                            false
                        }
                    }
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.RadioButton,
                        onClick = { onSelectAccent(preset.argb) },
                    )
                    .semantics { contentDescription = preset.name },
            )
        }
    }
}

@Composable
private fun LightsPickerDialog(
    lights: LightsPanelState,
    onSetSticks: (Boolean) -> Unit,
    onSetBrightness: (Int) -> Unit,
    onPickChip: (String) -> Unit,
    onOpenInApp: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val chips = remember(lights.chips) { lights.chips.take(LightsPanelContract.MAX_CHIPS) }
    val selectedChipIndex = remember(chips, lights.selectedId) {
        chips.indexOfFirst { it.id == lights.selectedId }.takeIf { it >= 0 } ?: 0
    }
    val initialChipFocus = remember { FocusRequester() }
    var moreFocused by remember { mutableStateOf(false) }
    val moreInteraction = remember { MutableInteractionSource() }

    LaunchedEffect(chips.size) {
        if (chips.isNotEmpty()) {
            runCatching { initialChipFocus.requestFocus() }
        }
    }

    PanelOptionDialogFrame(
        title = "Lights",
        options = emptyList(),
        selectedId = -1,
        onSelect = {},
        onDismiss = onDismiss,
        modifier = modifier,
        customBody = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                // 1. Preview row: two 30 canonical dp stick previews + look title
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.tdp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SingleStickPreviewDot(
                        rgb = lights.preview.leftRgb,
                        rainbow = lights.preview.rainbow,
                        lit = lights.sticksOn,
                        size = 30.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    SingleStickPreviewDot(
                        rgb = lights.preview.rightRgb,
                        rainbow = lights.preview.rainbow,
                        lit = lights.sticksOn,
                        size = 30.dp,
                    )
                    Spacer(modifier = Modifier.width(14.tdp))
                    Text(
                        text = lights.title,
                        color = palette.primary,
                        fontSize = 14.tsp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                // 2. Divider
                PanelDialogDivider(modifier = Modifier.padding(vertical = 4.dp))

                // 3. Sticks switch row
                PanelToggleRow(
                    label = "Sticks",
                    checked = lights.sticksOn,
                    onCheckedChange = onSetSticks,
                )

                // 4. Brightness slider row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.tdp)
                        .padding(horizontal = 20.tdp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PanelHorizontalSlider(
                        value = lights.brightness.coerceIn(
                            LightsPanelContract.MIN_BRIGHTNESS,
                            LightsPanelContract.MAX_BRIGHTNESS,
                        ),
                        onValueChange = { pct, _ ->
                            onSetBrightness(pct.coerceAtLeast(LightsPanelContract.MIN_BRIGHTNESS))
                        },
                        label = "Brightness",
                        labelWidth = 76.tdp,
                        icon = null,
                        isFillDimmed = !lights.sticksOn,
                        minValue = LightsPanelContract.MIN_BRIGHTNESS,
                        maxValue = LightsPanelContract.MAX_BRIGHTNESS,
                        consumeHorizontalDpadDown = true,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    Text(
                        text = "${lights.brightness.coerceIn(0, 100)} %",
                        color = palette.primary,
                        fontSize = 13.tsp,
                        maxLines = 1,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(64.dp),
                    )
                }

                // 5. Divider + 6. Preset chip grid (2 columns, up to 8 chips)
                if (chips.isNotEmpty()) {
                    PanelDialogDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.tdp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val rows = chips.chunked(2)
                        rows.forEachIndexed { rowIdx, rowChips ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                rowChips.forEachIndexed { colIdx, chip ->
                                    val flatIndex = rowIdx * 2 + colIdx
                                    LightsPresetChip(
                                        chip = chip,
                                        selected = chip.id == lights.selectedId,
                                        onClick = { onPickChip(chip.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .then(
                                                if (flatIndex == selectedChipIndex) {
                                                    Modifier.focusRequester(initialChipFocus)
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                    )
                                }
                                if (rowChips.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // 7. Divider
                PanelDialogDivider(modifier = Modifier.padding(vertical = 4.dp))

                // 8. Footer action row: "More in Voimathor"
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.tdp)
                        .background(if (moreFocused) palette.panelBackgroundSelected else Color.Transparent)
                        .onFocusChanged { moreFocused = it.isFocused }
                        .focusable()
                        .onKeyEvent { event ->
                            val native = event.nativeKeyEvent
                            if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                                onOpenInApp()
                                true
                            } else {
                                false
                            }
                        }
                        .clickable(
                            interactionSource = moreInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onOpenInApp,
                        )
                        .padding(horizontal = 20.tdp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = "More in Voimathor",
                        color = palette.accent,
                        fontSize = 13.tsp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        },
    )
}

@Composable
private fun SingleStickPreviewDot(
    rgb: Int,
    rainbow: Boolean,
    lit: Boolean,
    size: Dp,
) {
    val palette = LocalPanelPalette.current
    Canvas(modifier = Modifier.size(size)) {
        val radius = this.size.minDimension / 2f
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        if (!lit) {
            val stroke = 2.dp.toPx()
            drawCircle(
                color = palette.fourth,
                radius = radius - stroke / 2f,
                center = center,
                style = Stroke(width = stroke),
            )
        } else {
            if (rainbow) {
                drawCircle(
                    brush = Brush.sweepGradient(RAINBOW_COLORS, center = center),
                    radius = radius,
                    center = center,
                )
            } else {
                drawCircle(
                    color = Color(0xFF000000.toInt() or (rgb and 0x00FFFFFF)),
                    radius = radius,
                    center = center,
                )
            }
            val borderStroke = 1.dp.toPx()
            drawCircle(
                color = palette.tertiary,
                radius = radius - borderStroke / 2f,
                center = center,
                style = Stroke(width = borderStroke),
            )
        }
    }
}

@Composable
private fun SplitStickChipDot(
    dot: LightDot,
    size: Dp,
) {
    val palette = LocalPanelPalette.current
    Canvas(modifier = Modifier.size(size)) {
        val radius = this.size.minDimension / 2f
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        if (dot.rainbow) {
            drawCircle(
                brush = Brush.sweepGradient(RAINBOW_COLORS, center = center),
                radius = radius,
                center = center,
            )
        } else {
            val leftColor = Color(0xFF000000.toInt() or (dot.leftRgb and 0x00FFFFFF))
            val rightColor = Color(0xFF000000.toInt() or (dot.rightRgb and 0x00FFFFFF))
            drawArc(
                color = leftColor,
                startAngle = 90f,
                sweepAngle = 180f,
                useCenter = true,
            )
            drawArc(
                color = rightColor,
                startAngle = -90f,
                sweepAngle = 180f,
                useCenter = true,
            )
        }
        val borderStroke = 1.dp.toPx()
        drawCircle(
            color = palette.tertiary,
            radius = radius - borderStroke / 2f,
            center = center,
            style = Stroke(width = borderStroke),
        )
    }
}

@Composable
private fun LightsPresetChip(
    chip: LightChip,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(10.dp)

    Row(
        modifier = modifier
            .heightIn(min = 46.tdp)
            .clip(shape)
            .background(if (focused) palette.panelBackgroundSelected else palette.panelBackground)
            .then(
                if (selected) {
                    Modifier.border(1.5.dp, palette.accent, shape)
                } else {
                    Modifier
                },
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .semantics { this.selected = selected }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SplitStickChipDot(dot = chip.dot, size = 20.tdp)
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = chip.label,
            color = palette.primary,
            fontSize = 14.tsp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(6.dp))
        PanelRadioCheck(checked = selected)
    }
}

/**
 * Close Bottom Screen Tip dialog (§4.2 #11):
 * - Width `420` raw dp (clamped `<= 80%` viewport), `18` raw dp radius, `dialogBackground`
 * - Header: `22` raw dp info icon + `"Tip"` (`17` raw sp Bold)
 * - Body text + `"Do not show again"` checkbox
 * - Horizontal & vertical gradient dividers (`Transparent -> #88E4E4ED -> Transparent`)
 * - `46` raw dp two-button footer: Cancel | Confirm (initial focus on Confirm)
 */
@Composable
private fun CloseBottomScreenTipDialog(
    onCancel: () -> Unit,
    onConfirm: (doNotShowAgain: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    var doNotShowAgain by remember { mutableStateOf(false) }
    var cancelFocused by remember { mutableStateOf(false) }
    var confirmFocused by remember { mutableStateOf(false) }
    var checkboxFocused by remember { mutableStateOf(false) }
    val confirmFocusRequester = remember { FocusRequester() }

    val scrimInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }
    val checkInteraction = remember { MutableInteractionSource() }
    val cancelInteraction = remember { MutableInteractionSource() }
    val confirmInteraction = remember { MutableInteractionSource() }

    LaunchedEffect(Unit) {
        runCatching { confirmFocusRequester.requestFocus() }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.dialogScrim)
            .clickable(
                interactionSource = scrimInteraction,
                indication = null,
                onClick = onCancel,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val dialogWidth = min(420.tdp, maxWidth * 0.80f)

        Column(
            modifier = Modifier
                .width(dialogWidth)
                .clip(RoundedCornerShape(18.tdp))
                .background(palette.dialogBackground)
                .clickable(
                    interactionSource = cardInteraction,
                    indication = null,
                    onClick = {},
                )
                .padding(top = 18.tdp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Header row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                PanelIconImage(
                    icon = PanelIcons.tip,
                    contentDescription = null,
                    tint = palette.secondary,
                    modifier = Modifier.size(22.tdp),
                )
                Spacer(modifier = Modifier.width(8.tdp))
                Text(
                    text = "Tip",
                    color = palette.primary,
                    fontSize = 17.tsp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Spacer(modifier = Modifier.height(14.tdp))

            Text(
                text = "After closing the bottom screen, press the AYN key at any time to wake it again.",
                color = palette.primary,
                fontSize = 14.tsp,
                lineHeight = 18.tsp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.tdp),
            )

            Spacer(modifier = Modifier.height(14.tdp))

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.tdp))
                    .background(if (checkboxFocused) palette.panelBackgroundSelected else Color.Transparent)
                    .onFocusChanged { checkboxFocused = it.isFocused }
                    .focusable()
                    .onKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                            doNotShowAgain = !doNotShowAgain
                            true
                        } else {
                            false
                        }
                    }
                    .clickable(
                        interactionSource = checkInteraction,
                        indication = null,
                        role = Role.Checkbox,
                        onClick = { doNotShowAgain = !doNotShowAgain },
                    )
                    .padding(horizontal = 16.tdp, vertical = 6.tdp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PanelRadioCheck(checked = doNotShowAgain)
                Spacer(modifier = Modifier.width(8.tdp))
                Text(
                    text = "Do not show again",
                    color = palette.secondary,
                    fontSize = 13.tsp,
                )
            }

            Spacer(modifier = Modifier.height(12.tdp))

            // Horizontal gradient divider
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                GRADIENT_DIVIDER_COLOR,
                                Color.Transparent,
                            ),
                        ),
                    ),
            )

            // Two-button footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.tdp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(if (cancelFocused) palette.panelBackgroundSelected else Color.Transparent)
                        .onFocusChanged { cancelFocused = it.isFocused }
                        .focusable()
                        .onKeyEvent { event ->
                            val native = event.nativeKeyEvent
                            if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                                onCancel()
                                true
                            } else {
                                false
                            }
                        }
                        .clickable(
                            interactionSource = cancelInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onCancel,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Cancel",
                        color = palette.primary,
                        fontSize = 15.tsp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                // Vertical gradient divider
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    GRADIENT_DIVIDER_COLOR,
                                    Color.Transparent,
                                ),
                            ),
                        ),
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .focusRequester(confirmFocusRequester)
                        .background(if (confirmFocused) palette.panelBackgroundSelected else Color.Transparent)
                        .onFocusChanged { confirmFocused = it.isFocused }
                        .focusable()
                        .onKeyEvent { event ->
                            val native = event.nativeKeyEvent
                            if (native.action == AndroidKeyEvent.ACTION_UP && isConfirmKey(native.keyCode)) {
                                onConfirm(doNotShowAgain)
                                true
                            } else {
                                false
                            }
                        }
                        .clickable(
                            interactionSource = confirmInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = { onConfirm(doNotShowAgain) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Confirm",
                        color = palette.accent,
                        fontSize = 15.tsp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
