package fi.voima.thor.ui.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.edit.PanelEditState
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.ThorMetrics
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.rememberSetupSampleTrack
import fi.voima.thor.ui.theme.Voima
import kotlin.math.roundToInt

private val PANEL_W = 538.dp
private val PANEL_H = 468.dp

/**
 * The real panel ([ThorPanelScreen]) on its Settings page, drawn at the bottom screen's size and scaled to
 * [width]. It reads the same stores the panel does, so it changes as the step's controls do. Touch and focus stay
 * out: it is a picture. [page] picks the toggle page it shows (the panel's remembered page when null); the preview
 * never takes the live panel's page requests. [island] opens the media island on setup's sample track, and
 * [height] shows only the panel's top part, in the panel's own dp.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PanelPreview(
    width: Dp = 290.dp,
    blurPercent: Int = 0,
    page: Int? = null,
    island: Boolean = false,
    height: Dp = PANEL_H,
) {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val uiState by runtime.uiState.collectAsState()
    val previewState = remember(uiState, page) {
        uiState.copy(
            wallpaperVersion = 0,
            activeTab = 1,
            focusable = false,
            activeDialog = null,
            pageRequest = null,
            initialQuickTogglePage = page ?: uiState.initialQuickTogglePage,
            edit = PanelEditState(),
            oledPixelShift = false,
            oledIdleAutoDim = false,
        )
    }
    Box(Modifier.clip(RoundedCornerShape(14.dp)).clearAndSetSemantics { }) {
        if (uiState.backgroundTransparencyPercent > 0) {
            val radius = width * (blurPercent / ThorMetrics.CANONICAL_SHORT_SIDE_DP) * (PANEL_H / PANEL_W)
            val accent = Voima.Accent
            val muted = Voima.Muted
            Canvas(Modifier.matchParentSize().background(Voima.Text).blur(radius)) {
                drawCircle(accent, size.width * 0.48f, Offset.Zero)
                drawCircle(muted, size.width * 0.55f, Offset(size.width, size.height))
            }
        }
        // A picture holds no focus targets, so D-pad search passes over it to the next real element. Its own
        // focusables are off (focusable = false) and its clickables see touch mode, which keeps them unfocusable.
        Box(Modifier.panelAt(width, height)) {
            CompositionLocalProvider(
                LocalTextStyle provides remember { Typography().bodyLarge },
                LocalInputModeManager provides TouchOnly,
            ) {
                // A whole panel is the heaviest thing on its page, so the page comes first and this a frame later. The size
                // is fixed above, so nothing moves.
                var ready by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { withFrameNanos { ready = true } }
                // The pager reads its first page only when created, so a new page makes a new pager.
                if (ready) key(previewState.initialQuickTogglePage) {
                    ThorPanelScreen(
                        state = previewState,
                        media = if (island) rememberSetupSampleTrack() else null,
                        islandOpen = island,
                    )
                }
            }
        }
        Box(
            Modifier.matchParentSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            },
        )
    }
}

/** Lays the panel out at the bottom screen's size and scales it to [width]; [height] keeps only its top part. */
private fun Modifier.panelAt(width: Dp, height: Dp = PANEL_H): Modifier = layout { m, _ ->
    val scale = width / PANEL_W
    val p = m.measure(Constraints.fixed(PANEL_W.roundToPx(), PANEL_H.roundToPx()))
    layout((p.width * scale).roundToInt(), (height.roundToPx() * scale).roundToInt()) {
        p.placeWithLayer(0, 0) { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f) }
    }
}

/** The panel to arrange right here, for when the bottom screen can't show it beside this page. */
@Composable
internal fun EditablePanel(width: Dp) {
    val ctx = LocalContext.current
    val runtime = remember(ctx) { PanelRuntime.get(ctx) }
    val uiState by runtime.uiState.collectAsState()
    val callbacks = remember(runtime) { runtime.callbacks.copy(onEditDone = null) }
    Box(Modifier.clip(RoundedCornerShape(14.dp)).panelAt(width)) {
        CompositionLocalProvider(
            LocalTextStyle provides remember { Typography().bodyLarge },
            LocalInputModeManager provides TouchOnly,
        ) {
            ThorPanelScreen(
                state = uiState.copy(
                    wallpaperVersion = 0, focusable = false, activeDialog = null, oledPixelShift = false, oledIdleAutoDim = false,
                ),
                callbacks = callbacks,
            )
        }
    }
}

/** Keeps clickables in the preview unfocusable: they only take focus outside touch mode. */
private object TouchOnly : InputModeManager {
    override val inputMode: InputMode = InputMode.Touch

    @ExperimentalComposeUiApi
    override fun requestInputMode(inputMode: InputMode): Boolean = false
}
