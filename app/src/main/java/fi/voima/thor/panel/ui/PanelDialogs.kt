package fi.voima.thor.panel.ui

import fi.voima.thor.R
import fi.voima.thor.core.Feature
import fi.voima.thor.core.Thor
import fi.voima.thor.core.str
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.TriggerMode
import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PanelGameScope
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.host.StickColours
import fi.voima.thor.panel.host.THORS_OWN
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.MinimizeTarget
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.ui.lights.FieldHeight
import fi.voima.thor.ui.lights.Hsv
import fi.voima.thor.ui.lights.colourField
import fi.voima.thor.ui.percent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Every dialog the bottom-screen panel can open. */
sealed interface PanelDialog {
    data object PerformanceMode : PanelDialog
    data object FanControl : PanelDialog
    data object FpsTarget : PanelDialog
    data object FocusMode : PanelDialog
    data object ControllerStyle : PanelDialog
    data object ThemeMode : PanelDialog
    data object TriggerMode : PanelDialog
    data object Minimize : PanelDialog
    data object Screenshot : PanelDialog
    data object ScreenRecord : PanelDialog
    data object InstantReplay : PanelDialog
    data object Lights : PanelDialog
    data object CloseBottomScreenTip : PanelDialog
    data object ConfirmCleanMemory : PanelDialog
    data object ConfirmDisableController : PanelDialog
}

/** Leading visual for an option row inside [PanelOptionDialogFrame]. */
sealed interface OptionLeadingVisual {
    data class Icon(
        val icon: PanelIcon,
        val preserveNativeColors: Boolean = false,
    ) : OptionLeadingVisual

    /** A two-tone theme preview: [surfaceColor] card with an [accentColor] pill; [splitColor] fills the right half. */
    data class ThemeChip(
        val surfaceColor: Color,
        val accentColor: Color,
        val splitColor: Color? = null,
    ) : OptionLeadingVisual
}

/** A single selectable row in [PanelOptionDialogFrame]. */
data class PanelDialogOption(
    val id: Int,
    val title: String,
    val subtitle: String? = null,
    val leading: OptionLeadingVisual? = null,
    val contentDescription: String? = null,
)

private const val FAN_OFF = 0

private val THORS_OWN_MODES: String get() = str(R.string.x_modes, THORS_OWN)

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

@Composable
private fun Modifier.dialogCard(background: Color) = this
    .then(LocalDialogArrival.current)
    .clip(RoundedCornerShape(18.tdp))
    .background(background)
    .pointerInput(Unit) { detectTapGestures { } }

private const val OPTION_ROW_HEIGHT = 46
private const val OPTIONS_MAX_HEIGHT = 340

/** Snaps the fan slider between 0 % (Off) and the 20 % stall floor. */
internal fun snapFanSliderPercent(percent: Int): Int = when {
    percent < 10 -> 0
    percent < 20 -> 20
    else -> percent.coerceAtMost(100)
}

/**
 * Standard modal option dialog frame:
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
    subtitle: String? = null,
    /** False for options that act at once (take a screenshot): no radio column, no selected row. */
    showRadio: Boolean = true,
    rowHeight: Int = OPTION_ROW_HEIGHT,
) {
    val palette = LocalPanelPalette.current
    val style = LocalPanelStyle.current
    val answer = rememberAnswer(selectedId)
    val startIndex = remember(options) {
        options.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.dialogScrim)
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
        contentAlignment = Alignment.Center,
    ) {
        val dialogWidth = min(301.tdp, maxWidth * 0.78f)
        val dialogMaxHeight = maxHeight * 0.90f

        Column(
            modifier = Modifier
                .width(dialogWidth)
                .heightIn(max = dialogMaxHeight)
                .dialogCard(palette.dialogBackground)
                .padding(vertical = 12.tdp),
        ) {
            Text(
                text = style.label(title),
                color = palette.primary,
                fontSize = 16.tsp,
                fontWeight = if (style == PanelStyle.VOIMA) FontWeight.ExtraBold else FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.tdp)
                    .padding(bottom = if (subtitle == null) 8.tdp else 2.tdp),
            )
            if (subtitle != null) {
                Text(
                    text = style.label(subtitle),
                    color = palette.secondary,
                    fontSize = 12.tsp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.tdp)
                        .padding(bottom = 8.tdp),
                )
            }

            if (options.isNotEmpty()) {
                // Opens with the row in use in the middle.
                val rowsAbove = (rowHeight.tdp + 1.dp) * startIndex
                val roomAbove = (OPTIONS_MAX_HEIGHT.tdp - rowHeight.tdp) / 2
                val start = with(LocalDensity.current) { (rowsAbove - roomAbove).roundToPx() }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = OPTIONS_MAX_HEIGHT.tdp)
                        .verticalScroll(rememberScrollState(start.coerceAtLeast(0))),
                ) {
                    options.forEachIndexed { index, option ->
                        if (index > 0) {
                            PanelDialogDivider()
                        }
                        PanelOptionRow(
                            option = option,
                            selected = showRadio && option.id == answer.shown,
                            showRadio = showRadio,
                            rowHeight = rowHeight,
                            onClick = { answer.give(option.id); onSelect(option.id) },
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
    showRadio: Boolean = true,
    rowHeight: Int = OPTION_ROW_HEIGHT,
) {
    val palette = LocalPanelPalette.current
    val style = LocalPanelStyle.current
    val verticalPad = if (option.subtitle != null) 6.dp else 0.dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = rowHeight.tdp)
            .semantics {
                this.selected = selected
                option.contentDescription?.let { this.contentDescription = it }
            }
            .panelClick(role = if (showRadio) Role.RadioButton else Role.Button, onClick = onClick)
            .padding(horizontal = 20.tdp, vertical = verticalPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (val leading = option.leading) {
            // Voima Style keeps these small radio lists plain: the words say enough.
            is OptionLeadingVisual.Icon -> if (style == PanelStyle.AYN) {
                PanelIconImage(
                    icon = leading.icon,
                    contentDescription = null,
                    tint = if (leading.preserveNativeColors) null else palette.primary,
                    modifier = Modifier.size(20.tdp),
                )
                Spacer(modifier = Modifier.width(14.tdp))
            }
            is OptionLeadingVisual.ThemeChip -> {
                ThemeChip(leading)
                Spacer(modifier = Modifier.width(14.tdp))
            }
            null -> Unit
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = style.label(option.title),
                color = palette.primary,
                fontSize = 14.tsp,
                fontWeight = if (style == PanelStyle.VOIMA) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (option.subtitle != null) {
                Text(
                    text = style.label(option.subtitle),
                    color = palette.secondary,
                    fontSize = 10.9f.tsp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (showRadio) {
            Spacer(modifier = Modifier.width(12.tdp))
            PanelRadioCheck(checked = selected)
        }
    }
}

@Composable
private fun ThemeChip(chip: OptionLeadingVisual.ThemeChip) {
    val palette = LocalPanelPalette.current
    val shape = RoundedCornerShape(6.tdp)
    Box(
        modifier = Modifier
            .size(width = 34.tdp, height = 22.tdp)
            .clip(shape)
            .background(chip.surfaceColor)
            .then(
                if (chip.splitColor != null) {
                    Modifier.drawBehind {
                        drawRect(chip.splitColor, topLeft = androidx.compose.ui.geometry.Offset(size.width / 2f, 0f))
                    }
                } else {
                    Modifier
                },
            )
            .border(1.dp, palette.secondary.copy(alpha = 0.35f), shape),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(
            modifier = Modifier
                .padding(end = 4.tdp)
                .size(width = 12.tdp, height = 12.tdp)
                .clip(RoundedCornerShape(4.tdp))
                .background(chip.accentColor),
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
    sliders: State<PanelSliderState>? = null,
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
            val list = state.performanceOptions.ifEmpty { PowerPanelContract.STOCK_PERFORMANCE_OPTIONS }
            val general = state.gameScope?.generalMode
            val options = remember(list, general) {
                (listOfNotNull(general) + list).map { opt ->
                    PanelDialogOption(
                        id = opt.id,
                        title = opt.label,
                        leading = OptionLeadingVisual.Icon(PanelIcons.forPerformanceOption(opt)),
                    )
                }
            }
            PanelOptionDialogFrame(
                title = LocalPanelStyle.current.pick(str(R.string.performance_mode), str(R.string.performance)),
                subtitle = state.gameScope?.let { str(R.string.this_game) } ?: THORS_OWN_MODES.takeIf { list.all { it.thorsOwn } },
                options = options,
                selectedId = if (state.gameScope?.modeUsesGlobal == true && general != null) PanelGameScope.GENERAL else state.performanceMode,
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
            val fanList = state.fanOptions.ifEmpty { PowerPanelContract.STOCK_FAN_OPTIONS }
            val isStockFan = fanList.all { it.thorsOwn }
            val allowOff = state.performanceMode != 2
            val minFanSpeed = when {
                isStockFan -> 35
                allowOff -> 0
                else -> 20
            }
            val currentFanSpeed by remember(sliders, state.customFanSpeed) {
                derivedStateOf { sliders?.value?.customFanSpeed ?: state.customFanSpeed }
            }
            val general = state.gameScope?.generalFan
            val effectiveFanMode = if (state.gameScope?.fanUsesGlobal == true && general != null) PanelGameScope.GENERAL else state.fanMode
            var localFanMode by remember(effectiveFanMode) { mutableIntStateOf(effectiveFanMode) }
            var ignoreSliderUntilLift by remember { mutableStateOf(false) }
            var sliderDragging by remember { mutableStateOf(false) }
            LaunchedEffect(effectiveFanMode) {
                if (sliderDragging) ignoreSliderUntilLift = true
            }
            val initialSpeed = if (!isStockFan && localFanMode == FAN_OFF) 0 else currentFanSpeed.coerceIn(if (isStockFan) 35 else 20, 100)
            var localFanSpeed by remember(initialSpeed, localFanMode) {
                mutableIntStateOf(initialSpeed)
            }
            // Keep the row list stable while the dialog is open so dragging the slider never shifts rows.
            val openFanList = remember { fanList }
            val options = remember(state.performanceMode, openFanList, general, isStockFan) {
                // Max (id 2, stock and host alike) never lets the fan turn off. Host Off lives at 0 % on the slider.
                (listOfNotNull(general) + openFanList.filter { it.id != FAN_OFF || (isStockFan && allowOff) }).map { opt ->
                    PanelDialogOption(
                        opt.id,
                        opt.label,
                        leading = OptionLeadingVisual.Icon(
                            if (opt.iconRes != 0) PanelIcon.Drawable(opt.iconRes) else PanelIcons.forFanMode(opt.id),
                        ),
                    )
                }
            }
            val fanSubtitle = when {
                state.fanCurveActive -> str(R.string.custom_curve)
                isStockFan -> THORS_OWN_MODES
                else -> null
            }.let { listOfNotNull(state.gameScope?.let { str(R.string.this_game) }, it).joinToString(" · ").ifEmpty { null } }
            val sliderActive = !state.fanCurveActive && (localFanMode == 6 || (!isStockFan && localFanMode == FAN_OFF))
            val showSlider = !isStockFan || localFanMode == 6
            PanelOptionDialogFrame(
                title = LocalPanelStyle.current.pick(str(R.string.fan_control), str(R.string.fan)),
                subtitle = fanSubtitle,
                options = options,
                selectedId = if (state.fanCurveActive && localFanMode == 6) -1 else localFanMode,
                onSelect = { id ->
                    if (sliderDragging) ignoreSliderUntilLift = true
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
                rowHeight = if (options.size >= 7) 42 else OPTION_ROW_HEIGHT,
                footer = if (showSlider) {
                    {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.tdp)
                                .padding(horizontal = 20.tdp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PanelSlider(
                                value = localFanSpeed,
                                // Another mode, picked here or by a shortcut, takes the slider away from under a finger. It then
                                // saves its speed, which would bring this mode back.
                                onValueChange = { speed, temp ->
                                    if (ignoreSliderUntilLift) {
                                        if (!temp) {
                                            ignoreSliderUntilLift = false
                                            sliderDragging = false
                                        }
                                    } else {
                                        sliderDragging = temp
                                        val nextMode = if (!isStockFan && speed <= 0) FAN_OFF else 6
                                        localFanMode = nextMode
                                        localFanSpeed = speed
                                        autoDismissJob?.cancel()
                                        callbacks.onCustomFanSpeedChange(speed, temp)
                                    }
                                },
                                icon = PanelIcons.fanCustomProgress,
                                isFillDimmed = !sliderActive,
                                minValue = minFanSpeed,
                                maxValue = 100,
                                snap = if (!isStockFan && allowOff) ::snapFanSliderPercent else { v -> v },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                            Spacer(modifier = Modifier.width(8.tdp))
                            Text(
                                text = percent(localFanSpeed),
                                color = if (sliderActive) palette.primary else palette.secondary,
                                fontSize = 13.tsp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(46.tdp),
                            )
                        }
                    }
                } else {
                    null
                },
            )
        }

        PanelDialog.FpsTarget -> {
            val target = state.fpsTarget
            if (target == null) {
                LaunchedEffect(Unit) { callbacks.onDismissDialog() }
            } else {
                val options = remember(target.options) { target.options.map { PanelDialogOption(it.id, it.label) } }
                PanelOptionDialogFrame(
                    title = LocalPanelStyle.current.pick(str(R.string.fps_target), str(R.string.target_fps)),
                    subtitle = target.note,
                    options = options,
                    selectedId = target.selected ?: -1,
                    onSelect = { id ->
                        callbacks.onSelectFpsTarget(id)
                        scheduleDismiss(300L)
                    },
                    onDismiss = callbacks.onDismissDialog,
                    modifier = modifier,
                )
            }
        }

        PanelDialog.FocusMode -> {
            val style = LocalPanelStyle.current
            val options = remember(style) {
                listOf(
                    PanelDialogOption(DisplayMode.FOCUS_AUTO, style.pick(str(R.string.auto_lock), str(R.string.follow_touch)), leading = OptionLeadingVisual.Icon(PanelIcons.focusAuto)),
                    PanelDialogOption(DisplayMode.FOCUS_TOP, str(R.string.top_screen), leading = OptionLeadingVisual.Icon(PanelIcons.focusTop)),
                    PanelDialogOption(DisplayMode.FOCUS_BOTTOM, str(R.string.bottom_screen), leading = OptionLeadingVisual.Icon(PanelIcons.focusBottom)),
                )
            }
            PanelOptionDialogFrame(
                title = style.pick(str(R.string.focus_mode), str(R.string.focus)),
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
                    PanelDialogOption(ControllerStyle.XBOX.modeValue, str(R.string.xbox_abxy), leading = OptionLeadingVisual.Icon(PanelIcons.controllerXbox)),
                    PanelDialogOption(ControllerStyle.ODIN.modeValue, str(R.string.nintendo_bayx), leading = OptionLeadingVisual.Icon(PanelIcons.controllerStandard)),
                    PanelDialogOption(ControllerStyle.DISABLED.modeValue, str(R.string.disabled), leading = OptionLeadingVisual.Icon(PanelIcons.controllerDisabled)),
                )
            }
            PanelOptionDialogFrame(
                title = str(R.string.controller_layout),
                options = options,
                selectedId = state.controllerStyle.modeValue,
                onSelect = { id ->
                    val chosen = ControllerStyle.fromModeValue(id)
                    callbacks.onSelectControllerStyle(chosen)
                    if (chosen != ControllerStyle.DISABLED || state.controllerStyle == ControllerStyle.DISABLED) {
                        scheduleDismiss(300L)
                    } else {
                        autoDismissJob?.cancel()
                    }
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
            )
        }

        PanelDialog.ThemeMode -> {
            var localThemeId by remember(state.themeId) { mutableIntStateOf(PanelThemeId.migrate(state.themeId)) }
            val options = remember(state.customAccentArgb, state.customColors) {
                PanelThemes.ALL_THEME_IDS.map { id ->
                    val resolved = PanelThemes.resolve(id, systemDark = true, customAccentArgb = state.customAccentArgb, customColors = state.customColors)
                    val light = PanelThemes.resolve(id, systemDark = false)
                    PanelDialogOption(
                        id = id,
                        title = PanelStyle.titleCase(PanelThemes.name(id)),
                        leading = OptionLeadingVisual.ThemeChip(
                            surfaceColor = if (id == PanelThemeId.FOLLOW_SYSTEM) light.panelBackground else resolved.panelBackground,
                            accentColor = resolved.accent,
                            splitColor = resolved.panelBackground.takeIf { id == PanelThemeId.FOLLOW_SYSTEM },
                        ),
                    )
                }
            }
            PanelOptionDialogFrame(
                title = LocalPanelStyle.current.pick(str(R.string.theme_mode), str(R.string.theme)),
                options = options,
                selectedId = localThemeId,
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
                footer = if (PanelThemeId.supportsCustomAccent(localThemeId)) {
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
                    PanelDialogOption(TriggerMode.ANALOG.value, str(R.string.analog_only)),
                    PanelDialogOption(TriggerMode.DIGITAL.value, str(R.string.digital_only)),
                    PanelDialogOption(TriggerMode.BOTH.value, str(R.string.both_analog_digital)),
                )
            }
            PanelOptionDialogFrame(
                title = LocalPanelStyle.current.pick(str(R.string.l2_r2_trigger_mode), str(R.string.triggers)),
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

        PanelDialog.Minimize -> {
            val options = remember {
                MinimizeTarget.entries.map { target ->
                    val icon = when (target) {
                        MinimizeTarget.TOP -> PanelIcons.displayTopOnly
                        MinimizeTarget.BOTTOM -> PanelIcons.displayBottomOnly
                        MinimizeTarget.BOTH -> PanelIcons.displayDual
                    }
                    PanelDialogOption(target.ordinal, target.screenLabel, leading = OptionLeadingVisual.Icon(icon))
                }
            }
            PanelOptionDialogFrame(
                title = str(R.string.minimize),
                options = options,
                selectedId = state.minimizeTarget.ordinal,
                onSelect = { id ->
                    callbacks.onSelectMinimizeTarget(MinimizeTarget.entries[id])
                    scheduleDismiss(300L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
            )
        }

        PanelDialog.Screenshot -> {
            // Each choice takes the screenshot at once. The default target lives in the app (Capture > Screenshots).
            val options = remember {
                listOf(
                    PanelDialogOption(0, PanelStyle.titleCase(str(R.string.top_screen)), leading = OptionLeadingVisual.Icon(PanelIcons.displayTopOnly), contentDescription = str(R.string.capture_top_screen)),
                    PanelDialogOption(1, PanelStyle.titleCase(str(R.string.bottom_screen)), leading = OptionLeadingVisual.Icon(PanelIcons.displayBottomOnly), contentDescription = str(R.string.capture_bottom_screen)),
                    PanelDialogOption(2, PanelStyle.titleCase(str(R.string.both_screens)), leading = OptionLeadingVisual.Icon(PanelIcons.displayDual), contentDescription = str(R.string.capture_both_screens)),
                )
            }
            PanelOptionDialogFrame(
                title = LocalPanelStyle.current.pick(str(R.string.capture_screenshot), str(R.string.screenshot)),
                options = options,
                selectedId = state.screenshotDefaultTarget,
                showRadio = false,
                onSelect = { target ->
                    callbacks.onCaptureScreenshot(target, state.screenshotCombineBoth)
                    scheduleDismiss(0L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
                footer = {
                    PanelToggleRow(
                        label = str(R.string.join_both_screens),
                        checked = state.screenshotCombineBoth,
                        onCheckedChange = callbacks.onScreenshotCombineChange,
                    )
                },
            )
        }

        PanelDialog.ScreenRecord -> {
            val isRecording = state.statusBar.isRecording
            val options = remember(isRecording) {
                if (isRecording) {
                    emptyList()
                } else {
                    listOf(
                        PanelDialogOption(0, PanelStyle.titleCase(str(R.string.top_screen)), leading = OptionLeadingVisual.Icon(PanelIcons.displayTopOnly), contentDescription = str(R.string.record_top_screen)),
                        PanelDialogOption(1, PanelStyle.titleCase(str(R.string.bottom_screen)), leading = OptionLeadingVisual.Icon(PanelIcons.displayBottomOnly), contentDescription = str(R.string.record_bottom_screen)),
                        PanelDialogOption(2, PanelStyle.titleCase(str(R.string.both_screens)), leading = OptionLeadingVisual.Icon(PanelIcons.displayDual), contentDescription = str(R.string.record_both_screens)),
                    )
                }
            }
            PanelOptionDialogFrame(
                title = panelLabel(str(R.string.record_screen)),
                subtitle = if (isRecording) str(R.string.recording_in_progress_settings_apply_to_the) else null,
                options = options,
                selectedId = -1,
                showRadio = false,
                onSelect = { target ->
                    callbacks.onStartScreenRecord(target)
                    scheduleDismiss(0L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
                footer = {
                    PanelToggleRow(
                        label = str(R.string.internal_game_audio),
                        checked = state.recordInternalAudio,
                        onCheckedChange = callbacks.onRecordInternalAudioChange,
                    )
                    PanelDialogDivider()
                    PanelToggleRow(
                        label = str(R.string.microphone),
                        checked = state.recordMicrophone,
                        onCheckedChange = callbacks.onRecordMicrophoneChange,
                    )
                    PanelDialogDivider()
                    PanelSegmentedRow(
                        label = str(R.string.frame_rate),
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
            val palette = LocalPanelPalette.current
            PanelOptionDialogFrame(
                title = panelLabel(str(R.string.instant_replay)),
                options = options,
                selectedId = state.replayDefaultOption,
                showRadio = false,
                onSelect = { optionId ->
                    callbacks.onSaveReplay(optionId)
                    scheduleDismiss(0L)
                },
                onDismiss = callbacks.onDismissDialog,
                modifier = modifier,
                footer = {
                    PanelToggleRow(
                        label = str(R.string.keep_recording),
                        checked = state.replayEnabled,
                        onCheckedChange = callbacks.onReplayEnabledChange,
                    )
                    Text(
                        text = str(R.string.turning_off_clears_the_unsaved_replay),
                        color = palette.secondary,
                        fontSize = 11.tsp,
                        modifier = Modifier.padding(start = 20.tdp, end = 20.tdp, bottom = 6.tdp),
                    )
                },
            )
        }

        PanelDialog.Lights -> {
            val lightsBrightness by remember(sliders, state.lightsState, state.stockLightsBrightness) {
                derivedStateOf {
                    sliders?.value?.let { s -> s.lightsBrightness ?: s.stockLightsBrightness }
                        ?: state.lightsState?.brightness
                        ?: state.stockLightsBrightness
                }
            }
            val lights = state.lightsState?.copy(brightness = lightsBrightness) ?: LightsPanelState(
                title = if (state.stockLightsOn) str(R.string.stick_lights_2) else str(R.string.lights_off),
                sticks = if (state.stockLightsOn) Sticks.BOTH else Sticks.OFF,
                brightness = lightsBrightness,
                preview = LightDot(0xFFFFFF, 0xFFFFFF),
                chips = emptyList(),
                selectedId = null,
            )
            LightsPickerDialog(
                lights = lights,
                minBrightness = 0,
                onSetSticks = callbacks.onLightsSetSticks,
                onSetBrightness = callbacks.onLightsSetBrightness,
                onPickChip = callbacks.onLightsPickChip,
                onSetSameColour = callbacks.onLightsSetSameColour,
                onPickColour = callbacks.onLightsPickColour,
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

        PanelDialog.ConfirmCleanMemory -> {
            PanelConfirmDialog(
                title = panelLabel(str(R.string.close_background_apps)),
                message = str(R.string.you_may_lose_unsaved_work_apps_playing),
                confirmLabel = panelLabel(str(R.string.close_apps)),
                onCancel = callbacks.onDismissDialog,
                onConfirm = {
                    callbacks.onDismissDialog()
                    callbacks.onConfirmCleanMemory()
                },
                modifier = modifier,
            )
        }

        PanelDialog.ConfirmDisableController -> {
            PanelConfirmDialog(
                title = panelLabel(str(R.string.turn_off_the_built_in_controller)),
                message = str(R.string.you_can_turn_it_back_on_by_tapping),
                confirmLabel = panelLabel(str(R.string.turn_off_2)),
                onCancel = callbacks.onDismissDialog,
                onConfirm = {
                    callbacks.onDismissDialog()
                    callbacks.onConfirmDisableController()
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
            Box(
                modifier = Modifier
                    .size(26.tdp)
                    .clip(CircleShape)
                    .background(preset.color, CircleShape)
                    .then(
                        if (isSelected) {
                            Modifier.border(2.tdp, palette.primary, CircleShape)
                        } else {
                            Modifier
                        },
                    )
                    .panelClick(role = Role.RadioButton, onClick = { onSelectAccent(preset.argb) })
                    .semantics { contentDescription = preset.name; selected = isSelected },
            )
        }
    }
}

@Composable
private fun LightsPickerDialog(
    lights: LightsPanelState,
    minBrightness: Int,
    onSetSticks: (Sticks) -> Unit,
    onSetBrightness: (Int, Boolean) -> Unit,
    onPickChip: (String) -> Unit,
    onSetSameColour: (Boolean) -> Unit,
    onPickColour: (right: Boolean, colour: Rgb) -> Unit,
    onOpenInApp: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val chips = remember(lights.chips) { lights.chips.take(LightsPanelContract.MAX_CHIPS) }
    // The colours take the place of the presets, so the menu never gets longer.
    var picking by remember { mutableStateOf(false) }

    PanelOptionDialogFrame(
        title = str(R.string.lights),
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
                        lit = lights.sticks.left,
                        size = 30.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    SingleStickPreviewDot(
                        rgb = lights.preview.rightRgb,
                        rainbow = lights.preview.rainbow,
                        lit = lights.sticks.right,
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
                    if (lights.colours != null) {
                        val shape = RoundedCornerShape(10.tdp)
                        Text(
                            text = panelLabel(str(R.string.colours)),
                            color = if (picking) palette.onAccent else palette.primary,
                            fontSize = 12.tsp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(shape)
                                .background(if (picking) palette.accent else palette.fourth)
                                .semantics { selected = picking }
                                .panelClick(onClick = { picking = !picking })
                                .padding(horizontal = 14.tdp, vertical = 8.tdp),
                        )
                    }
                }

                // 2. Divider
                PanelDialogDivider(modifier = Modifier.padding(vertical = 4.dp))

                // 3. Which sticks are on
                if (lights.colours != null) {
                    PanelSegmentedRow(
                        label = str(R.string.sticks),
                        options = Sticks.entries.map { it to it.label },
                        selected = lights.sticks,
                        onSelect = onSetSticks,
                    )
                } else {
                    PanelToggleRow(
                        label = str(R.string.sticks),
                        checked = lights.sticksOn,
                        onCheckedChange = { onSetSticks(if (it) Sticks.BOTH else Sticks.OFF) },
                    )
                }

                // 4. Brightness slider row
                LightsSliderRow(
                    label = str(R.string.brightness),
                    value = lights.brightness.coerceIn(minBrightness, LightsPanelContract.MAX_BRIGHTNESS),
                    minValue = minBrightness,
                    dimmed = !lights.sticksOn,
                    onChange = onSetBrightness,
                )

                // 5. Divider + 6. The colours, or the preset chip grid (2 columns, up to 8 chips)
                if (picking && lights.colours != null) {
                    PanelDialogDivider(modifier = Modifier.padding(vertical = 4.dp))
                    StickColourRows(lights.colours, onSetSameColour, onPickColour)
                } else if (chips.isNotEmpty()) {
                    PanelDialogDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.tdp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val rows = chips.chunked(2)
                        rows.forEach { rowChips ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                rowChips.forEach { chip ->
                                    LightsPresetChip(
                                        chip = chip,
                                        selected = chip.id == lights.selectedId,
                                        onClick = { onPickChip(chip.id) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (rowChips.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // 7. and 8. Without the Lights page there is nowhere to lead.
                if (Thor.has(Feature.LIGHTS)) {
                    // 7. Divider
                    PanelDialogDivider(modifier = Modifier.padding(vertical = 4.dp))

                    // 8. Footer action row: "More in Voimathor"
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.tdp)
                            .panelClick(onClick = onOpenInApp)
                            .padding(horizontal = 20.tdp),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Text(
                            text = str(R.string.open_lights_on_top_screen),
                            color = palette.accentInk,
                            fontSize = 13.tsp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun LightsSliderRow(label: String, value: Int, onChange: (Int, Boolean) -> Unit, minValue: Int = 0, dimmed: Boolean = false) {
    val palette = LocalPanelPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.tdp)
            .padding(horizontal = 20.tdp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanelSlider(
            value = value,
            onValueChange = onChange,
            leading = {
                Text(label, color = palette.primary, fontSize = 13.tsp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(4.dp))
            },
            isFillDimmed = dimmed,
            minValue = minValue,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
        Text(
            text = percent(value),
            color = palette.primary,
            fontSize = 13.tsp,
            maxLines = 1,
            textAlign = TextAlign.End,
            modifier = Modifier.width(64.dp),
        )
    }
}

/** The Lights page's colours: one for both sticks, or one for each with the stick to pick for. */
@Composable
private fun StickColourRows(colours: StickColours, onSetSame: (Boolean) -> Unit, onPick: (right: Boolean, colour: Rgb) -> Unit) {
    var rightStick by remember { mutableStateOf(false) }
    PanelSegmentedRow(
        label = str(R.string.colour),
        options = listOf(true to str(R.string.same_for_both), false to str(R.string.each_stick)),
        selected = colours.same,
        onSelect = onSetSame,
    )
    if (!colours.same) {
        PanelSegmentedRow(
            label = str(R.string.stick),
            options = listOf(false to str(R.string.left_2), true to str(R.string.right)),
            selected = rightStick,
            onSelect = { rightStick = it },
        )
    }
    val right = rightStick && !colours.same
    key(right) { StickColourPicker(if (right) colours.right else colours.left) { onPick(right, it) } }
}

@Composable
private fun StickColourPicker(colour: Rgb, onPick: (Rgb) -> Unit) {
    val palette = LocalPanelPalette.current
    var hsv by remember { mutableStateOf(Hsv.of(colour)) }
    // The exact colour: the cursor's [hsv] rounds, and opening the picker must change nothing.
    var now by remember { mutableStateOf(colour) }
    var sent by remember { mutableStateOf(colour) }
    fun show(next: Hsv) {
        hsv = next
        now = next.rgb
    }
    fun send() {
        if (now == sent) return
        sent = now
        onPick(now)
    }
    // Each colour rebuilds the panel's state and is a settings write, so a finger's many steps go out in fewer.
    LaunchedEffect(Unit) {
        snapshotFlow { now }.collect {
            send()
            delay(COLOUR_STEP_MS)
        }
    }
    DisposableEffect(Unit) { onDispose { send() } }
    // Changed on the Lights page meanwhile. What comes back from here has caught up with the finger by then.
    LaunchedEffect(colour) {
        delay(COLOUR_SETTLE_MS)
        if (colour != now && now == sent) {
            sent = colour
            now = colour
            hsv = Hsv.of(colour)
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.tdp, vertical = 4.tdp)
            .height(FieldHeight)
            .semantics { contentDescription = str(R.string.colour_field); stateDescription = now.hex }
            .colourField(hsv, now, RoundedCornerShape(14.dp), ring = palette.primary, onMove = ::show),
    )
    LightsSliderRow(str(R.string.shade), hsv.value, onChange = { value, _ -> show(hsv.shade(value)) })
}

private const val COLOUR_STEP_MS = 50L
private const val COLOUR_SETTLE_MS = 500L

@Composable
private fun SingleStickPreviewDot(
    rgb: Int,
    rainbow: Boolean,
    lit: Boolean,
    size: Dp,
) {
    val palette = LocalPanelPalette.current
    Box(
        modifier = Modifier
            .size(size)
            .drawWithCache {
                val radius = this.size.minDimension / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val unlitStrokeWidth = 2.dp.toPx()
                val unlitStroke = Stroke(width = unlitStrokeWidth)
                val borderStrokeWidth = 1.dp.toPx()
                val borderStroke = Stroke(width = borderStrokeWidth)
                val rainbowBrush = if (rainbow) Brush.sweepGradient(RAINBOW_COLORS, center = center) else null
                onDrawBehind {
                    if (!lit) {
                        drawCircle(
                            color = palette.fourth,
                            radius = radius - unlitStrokeWidth / 2f,
                            center = center,
                            style = unlitStroke,
                        )
                    } else {
                        if (rainbowBrush != null) {
                            drawCircle(
                                brush = rainbowBrush,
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
                        drawCircle(
                            color = palette.tertiary,
                            radius = radius - borderStrokeWidth / 2f,
                            center = center,
                            style = borderStroke,
                        )
                    }
                }
            },
    )
}

@Composable
private fun SplitStickChipDot(
    dot: LightDot,
    size: Dp,
) {
    val palette = LocalPanelPalette.current
    Box(
        modifier = Modifier
            .size(size)
            .drawWithCache {
                val radius = this.size.minDimension / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val borderStrokeWidth = 1.dp.toPx()
                val borderStroke = Stroke(width = borderStrokeWidth)
                val rainbowBrush = if (dot.rainbow) Brush.sweepGradient(RAINBOW_COLORS, center = center) else null
                onDrawBehind {
                    if (rainbowBrush != null) {
                        drawCircle(
                            brush = rainbowBrush,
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
                    drawCircle(
                        color = palette.tertiary,
                        radius = radius - borderStrokeWidth / 2f,
                        center = center,
                        style = borderStroke,
                    )
                }
            },
    )
}

@Composable
private fun LightsPresetChip(
    chip: LightChip,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val shape = RoundedCornerShape(10.dp)

    val actionable = chip.id != "custom"
    Row(
        modifier = modifier
            .heightIn(min = 46.tdp)
            .clip(shape)
            .background(LocalPanelCardColor.current)
            .then(
                if (selected) {
                    Modifier.border(1.5.dp, palette.accent, shape)
                } else {
                    Modifier
                },
            )
            .semantics { this.selected = selected }
            .then(if (actionable) Modifier.panelClick(role = Role.RadioButton, onClick = onClick) else Modifier)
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
 * Close Bottom Screen Tip dialog:
 * - Width `420` raw dp (clamped `<= 80%` viewport), `18` raw dp radius, `dialogBackground`
 * - Header: `22` raw dp info icon + `"Tip"` (`17` raw sp Bold)
 * - Body text + `"Do not show again"` checkbox
 * - Horizontal & vertical gradient dividers (`Transparent -> #88E4E4ED -> Transparent`)
 * - `46` raw dp two-button footer: Cancel | Confirm
 */
@Composable
private fun CloseBottomScreenTipDialog(
    onCancel: () -> Unit,
    onConfirm: (doNotShowAgain: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    var doNotShowAgain by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.dialogScrim)
            .pointerInput(onCancel) { detectTapGestures { onCancel() } },
        contentAlignment = Alignment.Center,
    ) {
        val dialogWidth = min(420.tdp, maxWidth * 0.80f)

        Column(
            modifier = Modifier
                .width(dialogWidth)
                .dialogCard(palette.dialogBackground)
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
                    text = panelLabel(str(R.string.turn_off_bottom_screen)),
                    color = palette.primary,
                    fontSize = 17.tsp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Spacer(modifier = Modifier.height(14.tdp))

            Text(
                text = str(R.string.tap_the_ayn_button_to_turn_it_back_on),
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
                    .semantics {
                        toggleableState = if (doNotShowAgain) ToggleableState.On else ToggleableState.Off
                    }
                    .panelClick(role = Role.Checkbox, onClick = { doNotShowAgain = !doNotShowAgain })
                    .padding(horizontal = 16.tdp, vertical = 6.tdp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PanelCheckbox(checked = doNotShowAgain)
                Spacer(modifier = Modifier.width(8.tdp))
                Text(
                    text = panelLabel(str(R.string.do_not_show_again)),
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
                        .panelClick(onClick = onCancel),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = str(R.string.cancel),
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
                        .panelClick(onClick = { onConfirm(doNotShowAgain) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = panelLabel(str(R.string.turn_off_2)),
                        color = palette.accentInk,
                        fontSize = 15.tsp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/** Shared two-button confirmation dialog with Cancel and a named verb action. */
@Composable
internal fun PanelConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.dialogScrim)
            .pointerInput(onCancel) { detectTapGestures { onCancel() } },
        contentAlignment = Alignment.Center,
    ) {
        val dialogWidth = min(420.tdp, maxWidth * 0.80f)
        Column(
            modifier = Modifier
                .width(dialogWidth)
                .dialogCard(palette.dialogBackground)
                .padding(top = 18.tdp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                color = palette.primary,
                fontSize = 17.tsp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.tdp),
            )
            Spacer(modifier = Modifier.height(12.tdp))
            Text(
                text = message,
                color = palette.secondary,
                fontSize = 14.tsp,
                lineHeight = 18.tsp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.tdp),
            )
            Spacer(modifier = Modifier.height(16.tdp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, GRADIENT_DIVIDER_COLOR, Color.Transparent),
                        ),
                    ),
            )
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
                        .panelClick(onClick = onCancel),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = str(R.string.cancel),
                        color = palette.primary,
                        fontSize = 15.tsp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, GRADIENT_DIVIDER_COLOR, Color.Transparent),
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .panelClick(onClick = onConfirm),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = confirmLabel,
                        color = palette.accentInk,
                        fontSize = 15.tsp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
