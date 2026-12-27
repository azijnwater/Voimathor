package fi.voima.thor.ui.setup

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.R
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

/**
 * Display 4 Setup Companion rendered in canonical 720dp coordinates inside [fi.voima.thor.panel.ui.PanelViewport].
 *
 * Calm, airy, softly lit visuals with our little seal companion guiding the user through each step
 * on the bottom screen of the AYN Thor clamshell. The words change with the step; Voima is one and the same throughout.
 */
@Composable
fun SetupCompanionScreen(
    state: SetupCompanionState,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        state.kind.scene?.let {
            val light = skyFrom(Color(state.stickLeftArgb), Color(state.stickRightArgb), state.stickBrightness)
            SetupScenery(rememberSceneChange(it, state.stepIndex), Voima.Dark, Modifier.fillMaxSize(), light.takeIf { state.kind == SetupCompanionKind.LIGHTS })
        }
        AnimatedContent(
            targetState = state,
            contentKey = { it.kind },
            transitionSpec = {
                arrivalTransform((targetState.kind.scene ?: SetupScene.CLOUDS).arrival, targetState.stepIndex >= initialState.stepIndex)
            },
            label = "companion_step",
        ) { target ->
            // What the last step said fades out as it is.
            val speech = { if (target.kind == state.kind) SealStage.flight?.speech ?: 1f else 1f }
            when (target.kind) {
                SetupCompanionKind.LANGUAGE -> LanguageCompanion(speech)
                SetupCompanionKind.WELCOME -> WelcomeCompanion(speech)
                SetupCompanionKind.ACCESS -> AccessCompanion(speech)
                SetupCompanionKind.LIGHTS -> LightsCompanion(target, speech)
                SetupCompanionKind.REPLAY -> ReplayCompanion(target, speech)
                SetupCompanionKind.SLEEP -> SleepCompanion(target, speech)
                SetupCompanionKind.FINISH -> FinishCompanion(speech)
                SetupCompanionKind.LIVE_PANEL -> Unit
            }
        }
        if (state.kind != SetupCompanionKind.LIVE_PANEL) SettledSeal(state, Modifier.align(Alignment.TopCenter))
    }
}

/** What Voima does on a step. A new [cue] starts the movement again. */
private data class SealAct(val mood: SealMood, val cue: Any? = null, val left: Color = Color.Transparent, val right: Color = Color.Transparent, val wear: SealWear? = null)

/** Voima in its one place on this screen, or on the way to or from there. */
@Composable
private fun SettledSeal(state: SetupCompanionState, modifier: Modifier) {
    val language by Words.language.collectAsState()
    val brightness = glow(state.stickBrightness)
    val act = when (state.kind) {
        SetupCompanionKind.LANGUAGE -> SealAct(SealMood.WORLDLY, AppLanguage.shown(language))
        SetupCompanionKind.LIGHTS -> SealAct(
            SealMood.GLOWING, state.stickLabel, Color(state.stickLeftArgb).copy(alpha = brightness), Color(state.stickRightArgb).copy(alpha = brightness),
        )
        SetupCompanionKind.ACCESS -> SealAct(SealMood.PATIENT)
        SetupCompanionKind.REPLAY -> SealAct(if (state.replayEnabled) SealMood.PLAYFUL else SealMood.PEEKING)
        SetupCompanionKind.SLEEP -> SealAct(if (state.sleepEnabled) SealMood.SLEEPY else SealMood.PATIENT)
        SetupCompanionKind.FINISH -> SealAct(SealMood.CHEERING)
        else -> SealAct(SealMood.WAVING)
    }.copy(wear = state.kind.scene?.wear)
    // It leaves in the pose it had, and takes the new one out of sight.
    val leaving by remember { derivedStateOf { SealStage.flight?.leaving == true } }
    val here by remember { derivedStateOf { SealStage.flight.let { it == null || it.height != null } } }
    val last = remember { arrayOf(act) }
    if (!leaving) last[0] = act
    val shown = last[0]
    if (!here) return
    SealCompanion(
        shown.mood,
        modifier.padding(top = SEAL_TOP.dp).graphicsLayer {
            val height = SealStage.flight?.height ?: 0f
            // Below its place Voima squashes instead of sinking.
            translationY = -height.coerceAtLeast(0f) * (SEAL_TOP + SEAL + 30).dp.toPx()
            val squash = (-height).coerceIn(0f, 0.3f)
            scaleX = 1f + squash
            scaleY = 1f - squash
            transformOrigin = TransformOrigin(0.5f, 0.84f)
        },
        size = SEAL.dp, glowLeft = shown.left, glowRight = shown.right, wear = shown.wear, alive = true, cue = shown.cue,
    )
}

private const val SEAL = 260

/** Dim sticks still show their colour here; at 0 % they are out. */
private fun glow(brightness: Float) = if (brightness <= 0f) 0f else brightness.coerceIn(0.15f, 1f)
private const val SEAL_TOP = 104

/** The northern lights in the colours of the sticks. With the sticks dim or off there is still a sky. */
internal fun skyFrom(left: Color, right: Color, brightness: Float): Pair<Color, Color> {
    val alpha = 0.45f + 0.55f * brightness.coerceIn(0f, 1f)
    return left.copy(alpha = alpha) to right.copy(alpha = alpha)
}

/** What a step says, under Voima. */
@Composable
private fun UnderSeal(speech: () -> Float, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, top = (SEAL_TOP + SEAL + 18).dp).graphicsLayer {
            val shown = speech()
            alpha = shown.coerceIn(0f, 1f)
            scaleX = 0.6f + 0.4f * shown
            scaleY = scaleX
            transformOrigin = TransformOrigin(0.5f, 0f)
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

private val SetupCompanionKind.scene: SetupScene?
    get() = when (this) {
        SetupCompanionKind.LANGUAGE -> Step.LANGUAGE.scene
        SetupCompanionKind.WELCOME -> Step.WELCOME.scene
        SetupCompanionKind.ACCESS -> Step.ACCESS.scene
        SetupCompanionKind.LIGHTS -> Step.LIGHTS.scene
        SetupCompanionKind.REPLAY -> Step.REPLAY.scene
        SetupCompanionKind.SLEEP -> Step.SLEEP.scene
        SetupCompanionKind.FINISH -> Step.FINISH.scene
        SetupCompanionKind.LIVE_PANEL -> null
    }

@Composable
private fun CompanionBubble(title: String, line: String, night: Boolean = false) {
    val fill = when {
        night -> Color(0xFF273149)
        Voima.Dark -> Voima.Sunken
        else -> Voima.Raised
    }
    Column(
        Modifier.speechBubble(fill, belowSeal = true).padding(horizontal = 32.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Txt(
            title,
            style = VoimaType.Title.copy(
                fontSize = 30.sp, lineHeight = 36.sp,
                color = if (night) Color.White else Voima.Text, textAlign = TextAlign.Center,
            ),
            maxLines = 2,
        )
        Txt(
            line,
            style = VoimaType.Body.copy(
                fontSize = 21.sp, lineHeight = 28.sp,
                color = if (night) Color(0xFFD4DFF5) else Voima.Muted, textAlign = TextAlign.Center,
            ),
        )
    }
}

/** Hello in the language the app speaks now, and in the others below it, so nobody has to read a sentence. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguageCompanion(speech: () -> Float) = UnderSeal(speech) {
    val language by Words.language.collectAsState()
    val shown = AppLanguage.shown(language)
    Txt(
        shown.hello,
        Modifier.speechBubble(if (Voima.Dark) Voima.Sunken else Voima.Raised, belowSeal = true).padding(horizontal = 44.dp, vertical = 18.dp),
        style = VoimaType.Title.copy(fontSize = 46.sp, lineHeight = 56.sp),
    )
    Spacer(Modifier.height(26.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppLanguage.entries.filter { it != AppLanguage.SYSTEM && it != shown }.forEach {
            Txt(
                it.hello,
                Modifier.background(Voima.Raised.copy(alpha = 0.6f), RoundedCornerShape(50)).padding(horizontal = 24.dp, vertical = 10.dp),
                style = VoimaType.BodyStrong.copy(fontSize = 26.sp, lineHeight = 34.sp, color = Voima.Muted),
            )
        }
    }
}

@Composable
private fun WelcomeCompanion(speech: () -> Float) = UnderSeal(speech) {
    CompanionBubble(str(R.string.hi_im_voima), str(R.string.ill_take_the_bottom_bunk_you_take_the_top))
    Spacer(Modifier.height(28.dp))
    MiniClamshellBadge(label = str(R.string.choose_above_preview_below))
}

@Composable
private fun AccessCompanion(speech: () -> Float) = UnderSeal(speech) {
    CompanionBubble(str(R.string.may_i), str(R.string.ill_wait_right_here))
}

@Composable
private fun LightsCompanion(state: SetupCompanionState, speech: () -> Float) {
    val brightness = glow(state.stickBrightness)
    Row(
        Modifier.fillMaxWidth().padding(start = 44.dp, end = 44.dp, top = SEAL_TOP.dp).height(SEAL.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlowingStickRing("L", Color(state.stickLeftArgb), brightness)
        GlowingStickRing("R", Color(state.stickRightArgb), brightness)
    }
    UnderSeal(speech) {
        CompanionBubble(
            state.stickLabel,
            when (state.stickLabel) {
                THORS_OWN -> str(R.string.pick_a_colour_for_my_flippers)
                str(R.string.ember) -> str(R.string.toasty_flippers_just_how_i_like_them)
                str(R.string.ice) -> str(R.string.brrr_feels_like_home)
                str(R.string.rainbow) -> str(R.string.why_pick_just_one_colour)
                else -> str(R.string.look_my_flippers_match_your_sticks)
            },
            night = true,
        )
    }
}

@Composable
private fun GlowingStickRing(label: String, color: Color, intensity: Float) {
    Box(modifier = Modifier.size(190.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension * 0.34f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = (0.48f * intensity).coerceAtMost(0.75f)), Color.Transparent),
                    center = c,
                    radius = size.minDimension * 0.50f,
                ),
                radius = size.minDimension * 0.50f,
                center = c,
            )
            drawCircle(
                color = Color(0xFF1F2636),
                radius = r,
                center = c,
            )
            drawCircle(
                color = color.copy(alpha = if (intensity > 0f) intensity.coerceAtLeast(0.25f) else 0.1f),
                radius = r,
                center = c,
                style = Stroke(width = 14.dp.toPx()),
            )
            drawCircle(
                color = Color(0xFF2B3448),
                radius = r * 0.58f,
                center = c,
            )
        }
        Txt(label, style = VoimaType.Title.copy(fontSize = 28.sp, color = Color.White.copy(alpha = 0.88f)))
    }
}

@Composable
private fun ReplayCompanion(state: SetupCompanionState, speech: () -> Float) = UnderSeal(speech) {
    if (state.replayEnabled) {
        CompanionBubble(str(R.string.replay_on), str(R.string.while_recording_tap_instant_replay_to_save, state.replayLengthLabel))
    } else {
        CompanionBubble(str(R.string.replay_off), str(R.string.tap_instant_replay_to_turn_it_on_tap_again))
    }
}

@Composable
private fun SleepCompanion(state: SetupCompanionState, speech: () -> Float) = UnderSeal(speech) {
    CompanionBubble(
        if (state.sleepEnabled) str(R.string.sleep_mode_on) else str(R.string.sleep_mode_off),
        if (state.sleepEnabled) str(R.string.one_little_nap_ill_put_things_back_when_you)
        else str(R.string.still_awake_your_thor_will_sleep_as_usual),
        night = true,
    )
}

@Composable
private fun FinishCompanion(speech: () -> Float) = UnderSeal(speech) {
    CompanionBubble(str(R.string.high_flipper), str(R.string.we_did_it_what_are_we_playing_first))
}

@Composable
private fun MiniClamshellBadge(label: String) {
    Row(
        modifier = Modifier
            .background(Voima.Raised, RoundedCornerShape(50))
            .border(1.dp, Voima.Border.copy(alpha = 0.7f), RoundedCornerShape(50))
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val accent = Voima.Accent
        Canvas(modifier = Modifier.size(width = 30.dp, height = 26.dp)) {
            val w = size.width
            val h = size.height
            drawRoundRect(
                color = accent,
                topLeft = Offset(w * 0.08f, 0f),
                size = Size(w * 0.84f, h * 0.44f),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
            drawRoundRect(
                color = accent.copy(alpha = 0.45f),
                topLeft = Offset(w * 0.16f, h * 0.56f),
                size = Size(w * 0.68f, h * 0.42f),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
        }
        Txt(label, style = VoimaType.BodyStrong.copy(fontSize = 16.sp, color = Voima.Text))
    }
}
