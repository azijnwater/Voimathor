package fi.voima.thor.ui.setup

import fi.voima.thor.R
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

/**
 * Display 4 Setup Companion rendered in canonical 720dp coordinates inside [fi.voima.thor.panel.ui.PanelViewport].
 *
 * Calm, airy, softly lit visuals with our little seal companion guiding the user through each step
 * on the bottom screen of the AYN Thor clamshell.
 */
@Composable
fun SetupCompanionScreen(
    state: SetupCompanionState,
    modifier: Modifier = Modifier,
) {
    val bgTop = when (state.kind) {
        SetupCompanionKind.LIGHTS -> Color(0xFF141824)
        SetupCompanionKind.SLEEP -> Color(0xFF161C2E)
        else -> if (Voima.Dark) Voima.Raised else Color(0xFFE7ECF5)
    }
    val bgBottom = when (state.kind) {
        SetupCompanionKind.LIGHTS -> Color(0xFF0E121C)
        SetupCompanionKind.SLEEP -> Color(0xFF101524)
        else -> if (Voima.Dark) Voima.Surface else Color(0xFFDCE4F2)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(bgTop, bgBottom))),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = state,
            contentKey = { it.kind },
            transitionSpec = {
                val forward = targetState.stepIndex >= initialState.stepIndex
                val enter = slideInHorizontally(
                    animationSpec = tween(340, easing = FastOutSlowInEasing),
                    initialOffsetX = { if (forward) it / 4 else -it / 4 },
                ) + fadeIn(tween(280))
                val exit = slideOutHorizontally(
                    animationSpec = tween(260, easing = FastOutSlowInEasing),
                    targetOffsetX = { if (forward) -it / 5 else it / 5 },
                ) + fadeOut(tween(200))
                (enter togetherWith exit).using(SizeTransform(clip = false))
            },
            label = "companion_step",
        ) { target ->
            when (target.kind) {
                SetupCompanionKind.LANGUAGE -> LanguageCompanion()
                SetupCompanionKind.WELCOME -> WelcomeCompanion()
                SetupCompanionKind.LIGHTS -> LightsCompanion(target)
                SetupCompanionKind.REPLAY -> ReplayCompanion(target)
                SetupCompanionKind.SLEEP -> SleepCompanion(target)
                SetupCompanionKind.FINISH -> FinishCompanion()
                SetupCompanionKind.LIVE_PANEL -> Unit
            }
        }
    }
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
private fun LanguageCompanion() {
    val language by Words.language.collectAsState()
    val shown = AppLanguage.shown(language)
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        key(shown) { SealCompanion(mood = SealMood.WORLDLY, size = 300.dp) }
        Spacer(Modifier.height(18.dp))
        Txt(
            shown.hello,
            Modifier.speechBubble(if (Voima.Dark) Voima.Sunken else Voima.Raised, belowSeal = true)
                .padding(horizontal = 44.dp, vertical = 18.dp),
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
}

@Composable
private fun WelcomeCompanion() {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SealCompanion(mood = SealMood.WAVING, size = 280.dp)
        Spacer(Modifier.height(18.dp))
        CompanionBubble(str(R.string.hi_im_voima), str(R.string.ill_take_the_bottom_bunk_you_take_the_top))
        Spacer(Modifier.height(28.dp))
        MiniClamshellBadge(label = str(R.string.choose_above_preview_below))
    }
}

@Composable
private fun LightsCompanion(state: SetupCompanionState) {
    val leftColor = Color(state.stickLeftArgb)
    val rightColor = Color(state.stickRightArgb)
    val brightness = state.stickBrightness.coerceIn(0.15f, 1f)

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 44.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlowingStickRing("L", leftColor, brightness)
            key(state.stickLabel) {
                SealCompanion(
                    mood = SealMood.GLOWING,
                    size = 220.dp,
                    glowLeft = leftColor.copy(alpha = brightness),
                    glowRight = rightColor.copy(alpha = brightness),
                )
            }
            GlowingStickRing("R", rightColor, brightness)
        }
        Spacer(Modifier.height(22.dp))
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
                color = color.copy(alpha = intensity.coerceIn(0.25f, 1f)),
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
private fun ReplayCompanion(state: SetupCompanionState) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SealCompanion(if (state.replayEnabled) SealMood.PLAYFUL else SealMood.PEEKING, size = 260.dp)
        Spacer(Modifier.height(18.dp))
        if (state.replayEnabled) {
            CompanionBubble(
                str(R.string.replay_on),
                str(R.string.while_recording_tap_instant_replay_to_save, state.replayLengthLabel),
            )
        } else {
            CompanionBubble(
                str(R.string.replay_off),
                str(R.string.tap_instant_replay_to_turn_it_on_tap_again),
            )
        }
    }
}

@Composable
private fun SleepCompanion(state: SetupCompanionState) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // Gentle crescent moon + stars above the curled-up seal.
        Canvas(modifier = Modifier.width(360.dp).height(70.dp)) {
            val moonCenter = Offset(size.width * 0.78f, size.height * 0.50f)
            val moonR = 24.dp.toPx()
            drawCircle(Color(0xFFFDE68A), radius = moonR, center = moonCenter)
            drawCircle(Color(0xFF151B2D), radius = moonR * 0.88f, center = Offset(moonCenter.x + moonR * 0.42f, moonCenter.y - moonR * 0.15f))
            // Soft little stars.
            drawCircle(Color(0xFFE0E7FF).copy(alpha = 0.8f), radius = 3.dp.toPx(), center = Offset(size.width * 0.18f, size.height * 0.40f))
            drawCircle(Color(0xFFE0E7FF).copy(alpha = 0.55f), radius = 2.dp.toPx(), center = Offset(size.width * 0.34f, size.height * 0.22f))
            drawCircle(Color(0xFFE0E7FF).copy(alpha = 0.7f), radius = 2.5.dp.toPx(), center = Offset(size.width * 0.56f, size.height * 0.30f))
        }
        SealCompanion(if (state.sleepEnabled) SealMood.SLEEPY else SealMood.PATIENT, size = 250.dp)
        Spacer(Modifier.height(18.dp))
        CompanionBubble(
            if (state.sleepEnabled) str(R.string.sleep_mode_on) else str(R.string.sleep_mode_off),
            if (state.sleepEnabled) str(R.string.one_little_nap_ill_put_things_back_when_you)
            else str(R.string.still_awake_your_thor_will_sleep_as_usual),
            night = true,
        )
    }
}

@Composable
private fun FinishCompanion() {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SealCompanion(mood = SealMood.CHEERING, size = 280.dp)
        Spacer(Modifier.height(18.dp))
        CompanionBubble(str(R.string.high_flipper), str(R.string.we_did_it_what_are_we_playing_first))
    }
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
