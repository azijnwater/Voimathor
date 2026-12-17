package fi.voima.thor.ui.setup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.ui.celsius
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
        else -> Color(0xFFE7ECF5)
    }
    val bgBottom = when (state.kind) {
        SetupCompanionKind.LIGHTS -> Color(0xFF0E121C)
        SetupCompanionKind.SLEEP -> Color(0xFF101524)
        else -> Color(0xFFDCE4F2)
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
                SetupCompanionKind.WELCOME -> WelcomeCompanion()
                SetupCompanionKind.COOLING -> CoolingCompanion(target)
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
private fun WelcomeCompanion() {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            SealCompanion(mood = SealMood.WAVING, size = 280.dp)
        }
        Spacer(Modifier.height(16.dp))
        Txt(
            "Hi, I'm Voima!",
            style = VoimaType.Title.copy(fontSize = 34.sp, lineHeight = 40.sp, textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(10.dp))
        Txt(
            "I'll hang out down here while we set up your Thor.",
            style = VoimaType.Body.copy(fontSize = 20.sp, lineHeight = 28.sp, color = Voima.Muted, textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(28.dp))
        MiniClamshellBadge(label = "Both screens active")
    }
}

@Composable
private fun CoolingCompanion(state: SetupCompanionState) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 44.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SealCompanion(mood = SealMood.BREEZY, size = 180.dp)
                Box(
                    modifier = Modifier
                        .background(Voima.Accent.copy(alpha = 0.14f), RoundedCornerShape(50))
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    Txt(
                        state.fanProfileName,
                        style = VoimaType.BodyStrong.copy(fontSize = 18.sp, color = Voima.Accent),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .background(Voima.Raised, RoundedCornerShape(28.dp))
                    .border(1.dp, Voima.Border.copy(alpha = 0.6f), RoundedCornerShape(28.dp))
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt("Fan curve", style = VoimaType.Heading.copy(fontSize = 22.sp))
                    val tempText = state.liveSocC?.let(::celsius) ?: "Ready"
                    Txt(tempText, style = VoimaType.Label.copy(fontSize = 16.sp, color = Voima.Accent))
                }
                CompanionFanCurveGraph(
                    points = state.fanCurvePoints,
                    liveSocC = state.liveSocC,
                    liveFanPercent = state.liveFanPercent,
                    modifier = Modifier.fillMaxWidth().height(250.dp),
                )
                Txt(
                    state.fanProfileCaption,
                    style = VoimaType.Body.copy(fontSize = 16.sp, color = Voima.Muted),
                )
            }
        }
    }
}

@Composable
private fun CompanionFanCurveGraph(
    points: List<Pair<Int, Int>>,
    liveSocC: Int?,
    liveFanPercent: Int?,
    modifier: Modifier = Modifier,
) {
    val curve = if (points.size >= 2) points else listOf(35 to 0, 50 to 25, 65 to 55, 80 to 85, 92 to 100)
    Canvas(modifier = modifier) {
        val padL = 36.dp.toPx()
        val padR = 16.dp.toPx()
        val padT = 16.dp.toPx()
        val padB = 26.dp.toPx()
        val gw = (size.width - padL - padR).coerceAtLeast(1f)
        val gh = (size.height - padT - padB).coerceAtLeast(1f)

        val minT = 30f
        val maxT = 95f
        fun xOf(t: Int): Float = padL + ((t - minT) / (maxT - minT)).coerceIn(0f, 1f) * gw
        fun yOf(p: Int): Float = padT + (1f - (p / 100f).coerceIn(0f, 1f)) * gh

        // Soft horizontal grid lines.
        val gridColor = Voima.Border.copy(alpha = 0.55f)
        for (pct in listOf(0, 25, 50, 75, 100)) {
            val y = yOf(pct)
            drawLine(gridColor, Offset(padL, y), Offset(padL + gw, y), strokeWidth = 1.dp.toPx())
        }

        // Smooth area fill & curve line.
        val linePath = Path()
        val fillPath = Path()
        curve.forEachIndexed { i, (t, p) ->
            val x = xOf(t)
            val y = yOf(p)
            if (i == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, padT + gh)
                fillPath.lineTo(x, y)
            } else {
                val (pt, pp) = curve[i - 1]
                val px = xOf(pt)
                val py = yOf(pp)
                val midX = (px + x) * 0.5f
                linePath.cubicTo(midX, py, midX, y, x, y)
                fillPath.cubicTo(midX, py, midX, y, x, y)
            }
            if (i == curve.lastIndex) {
                fillPath.lineTo(x, padT + gh)
                fillPath.close()
            }
        }
        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(Voima.Accent.copy(alpha = 0.28f), Voima.Accent.copy(alpha = 0.02f)),
                startY = padT,
                endY = padT + gh,
            ),
        )
        drawPath(
            path = linePath,
            color = Voima.Accent,
            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Curve knots.
        curve.forEach { (t, p) ->
            val c = Offset(xOf(t), yOf(p))
            drawCircle(Color.White, radius = 6.dp.toPx(), center = c)
            drawCircle(Voima.Accent, radius = 4.dp.toPx(), center = c)
        }

        // Live operating dot if available.
        if (liveSocC != null && liveFanPercent != null) {
            val live = Offset(xOf(liveSocC), yOf(liveFanPercent))
            drawCircle(Voima.Ok.copy(alpha = 0.25f), radius = 14.dp.toPx(), center = live)
            drawCircle(Voima.Ok, radius = 6.dp.toPx(), center = live)
        }
    }
}

@Composable
private fun LightsCompanion(state: SetupCompanionState) {
    val leftColor = Color(state.stickLeftArgb)
    val rightColor = Color(state.stickRightArgb)
    val brightness = state.stickBrightness.coerceIn(0.15f, 1f)
    val glowScale = rememberInfiniteTransition(label = "lights_glow").animateFloat(
        initialValue = 0.90f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glow",
    )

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
            GlowingStickRing("L", leftColor, brightness * glowScale.value)
            SealCompanion(
                mood = SealMood.GLOWING,
                size = 220.dp,
                glowLeft = leftColor.copy(alpha = brightness),
                glowRight = rightColor.copy(alpha = brightness),
            )
            GlowingStickRing("R", rightColor, brightness * glowScale.value)
        }
        Spacer(Modifier.height(28.dp))
        Box(
            modifier = Modifier
                .background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(50))
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(50))
                .padding(horizontal = 24.dp, vertical = 10.dp),
        ) {
            Txt(
                state.stickLabel,
                style = VoimaType.Heading.copy(fontSize = 22.sp, color = Color.White),
            )
        }
        Spacer(Modifier.height(10.dp))
        Txt(
            "Your real sticks update as you pick.",
            style = VoimaType.Body.copy(fontSize = 18.sp, color = Color(0xFFB5C0D6)),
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
    val activeColor = if (state.replayEnabled) Color(0xFF10B981) else Voima.Accent
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            SealCompanion(mood = SealMood.PLAYFUL, size = 230.dp)
            Column(
                modifier = Modifier
                    .width(340.dp)
                    .background(Voima.Raised, RoundedCornerShape(28.dp))
                    .border(1.5.dp, activeColor.copy(alpha = 0.45f), RoundedCornerShape(28.dp))
                    .padding(26.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .background(activeColor.copy(alpha = 0.22f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(10.dp).background(activeColor, CircleShape))
                    }
                    Txt(
                        if (state.replayEnabled) "Buffering" else "Off for now",
                        style = VoimaType.Heading.copy(fontSize = 22.sp, color = activeColor),
                    )
                }
                Txt(
                    "Last ${state.replayLengthLabel}",
                    style = VoimaType.Title.copy(fontSize = 36.sp, lineHeight = 42.sp),
                )
                Txt(
                    "Tap Instant Replay on the panel to save a clip. Your sticks flash green when it's saved.",
                    style = VoimaType.Body.copy(fontSize = 17.sp, lineHeight = 24.sp, color = Voima.Muted),
                )
            }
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
        SealCompanion(mood = SealMood.SLEEPY, size = 250.dp)
        Spacer(Modifier.height(14.dp))
        Txt(
            if (state.sleepEnabled) "Sleep mode on" else "Sleep mode off",
            style = VoimaType.Title.copy(fontSize = 30.sp, color = Color(0xFFF1F5F9)),
        )
        Spacer(Modifier.height(8.dp))
        Txt(
            "Shut the lid and toss it in your bag. Battery lasts way longer overnight.",
            style = VoimaType.Body.copy(fontSize = 18.sp, lineHeight = 26.sp, color = Color(0xFFA5B4CE), textAlign = TextAlign.Center),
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
        Spacer(Modifier.height(16.dp))
        Txt(
            "All set! Go play.",
            style = VoimaType.Title.copy(fontSize = 36.sp, lineHeight = 42.sp, textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(10.dp))
        Txt(
            "You can change any of this in Voimathor at any time.",
            style = VoimaType.Body.copy(fontSize = 19.sp, lineHeight = 27.sp, color = Voima.Muted, textAlign = TextAlign.Center),
        )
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
        Canvas(modifier = Modifier.size(width = 30.dp, height = 26.dp)) {
            val w = size.width
            val h = size.height
            drawRoundRect(
                color = Voima.Accent,
                topLeft = Offset(w * 0.08f, 0f),
                size = Size(w * 0.84f, h * 0.44f),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
            drawRoundRect(
                color = Voima.Accent.copy(alpha = 0.45f),
                topLeft = Offset(w * 0.16f, h * 0.56f),
                size = Size(w * 0.68f, h * 0.42f),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
        }
        Txt(label, style = VoimaType.BodyStrong.copy(fontSize = 16.sp, color = Voima.Text))
    }
}
