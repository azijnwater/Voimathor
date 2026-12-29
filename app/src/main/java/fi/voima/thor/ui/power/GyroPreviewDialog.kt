package fi.voima.thor.ui.power

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import fi.voima.thor.BuildConfig
import fi.voima.thor.R
import fi.voima.thor.core.Thor
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.core.str
import fi.voima.thor.dual.ControllerShortcuts
import fi.voima.thor.power.gyro.GyroBiasTracker
import fi.voima.thor.power.gyro.GyroConfig
import fi.voima.thor.power.gyro.GyroHoldButton
import fi.voima.thor.power.gyro.GyroMode
import fi.voima.thor.power.gyro.GyroStick
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.FilledFocusOutset
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.ShortSounds
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.WithFocusNavigation
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.holdsFocus
import fi.voima.thor.ui.lights.curvedStick
import fi.voima.thor.ui.theme.LocalVoimaColors
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.flow.map
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.exp
import kotlin.math.hypot

/**
 * A round of archery to try Gyro aiming in. Turning the Thor turns the view with the [GyroStick] sensitivity, Invert Y-axis and
 * activation of [config], and the right stick turns it too, as in a game. R2 draws the bow and shoots when let go; so does a
 * finger on the view. Sensitivity and Invert Y-axis change in the header, in the middle of a round.
 */
@Composable
internal fun GyroPreviewDialog(
    config: GyroConfig,
    onChange: (GyroConfig) -> Unit,
    onClose: () -> Unit,
    initialYawDeg: Float = 0f,
    initialPitchDeg: Float = 0f,
    freezeForShot: Boolean = false,
    prepare: (GyroArchery) -> Unit = {},
) {
    val ctx = LocalContext.current
    val settings = remember { VoimaSettings.get(ctx) }
    val best by settings.state.map { it.archeryRecord }.collectAsState(settings.value.archeryRecord)
    // What this round has to beat.
    var toBeat by remember { mutableIntStateOf(settings.value.archeryRecord) }
    val sounds = remember { if (!freezeForShot && settings.value.sounds) ArcherySounds(ctx) else null }
    DisposableEffect(sounds) { onDispose { sounds?.release() } }
    val game = remember { GyroArchery(onEvent = { sounds?.play(it) }).also(prepare) }
    LaunchedEffect(game.score) { if (game.score > settings.value.archeryRecord) settings.update { it.copy(archeryRecord = game.score) } }
    val again = { toBeat = settings.value.archeryRecord; game.restart() }
    val curConfig by rememberUpdatedState(config)
    val curOnChange by rememberUpdatedState(onChange)
    val doneFocus = remember { FocusRequester() }
    val againFocus = remember { FocusRequester() }

    var yawDeg by remember { mutableFloatStateOf(initialYawDeg) }
    var pitchDeg by remember { mutableFloatStateOf(initialPitchDeg) }
    var animSec by remember { mutableFloatStateOf(if (freezeForShot) 1f else 0f) }
    var buttonHeld by remember { mutableStateOf(false) }

    // Latest sensor/stick inputs updated off-composition and drained smoothly at 60 fps.
    val input = remember { GyroPreviewInput() }
    var sensorActive by remember { mutableStateOf(true) }

    // Register real gyroscope + gravity while open and resumed; clean up completely on pause or dispose.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        sensorActive = true
        game.paused = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        sensorActive = false
        input.reset()
        buttonHeld = false
        game.ease()
        game.paused = true
    }
    if (!freezeForShot) LifecycleResumeEffect(Unit) {
        val shortcuts = ControllerShortcuts.get(ctx)
        shortcuts.play(true)
        onPauseOrDispose { shortcuts.play(false) }
    }

    val curButtonHeld by rememberUpdatedState(buttonHeld)

    DisposableEffect(ctx, sensorActive, freezeForShot) {
        if (!sensorActive || freezeForShot) return@DisposableEffect onDispose {}
        val sm = ctx.getSystemService(SensorManager::class.java)
        val gyroSensor = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val gravSensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val display = ctx.getSystemService(DisplayManager::class.java)?.getDisplay(Thor.TOP_DISPLAY)
        val bias = GyroBiasTracker()
        val listener = object : SensorEventListener {
            private var hasGravity = false
            private var gx = 0f
            private var gy = 0f
            private var gz = 0f
            private var lastGyroTs = 0L

            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_GRAVITY -> {
                        gx = e.values[0]
                        gy = e.values[1]
                        gz = e.values[2]
                        hasGravity = true
                    }
                    Sensor.TYPE_ACCELEROMETER -> {
                        if (!hasGravity) {
                            gx = e.values[0]
                            gy = e.values[1]
                            gz = e.values[2]
                            hasGravity = true
                        } else {
                            gx += 0.15f * (e.values[0] - gx)
                            gy += 0.15f * (e.values[1] - gy)
                            gz += 0.15f * (e.values[2] - gz)
                        }
                    }
                    Sensor.TYPE_GYROSCOPE -> if (!GyroTestFeed.feeding) turn(e.values[0], e.values[1], e.values[2], e.timestamp)
                }
            }

            fun turn(x: Float, y: Float, z: Float, at: Long) {
                val c = bias.correct(x, y, z)
                val prevTs = lastGyroTs
                lastGyroTs = at
                if (prevTs == 0L) return
                val dtSec = ((at - prevTs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                val cfg = curConfig
                val gyroOn = cfg.mode == GyroMode.ALWAYS || (cfg.mode == GyroMode.WHILE_HELD && curButtonHeld)
                if (!gyroOn) return
                val r = GyroStick.rates(
                    c[0], c[1], c[2],
                    gravX = if (hasGravity) gx else null,
                    gravY = if (hasGravity) gy else null,
                    gravZ = if (hasGravity) gz else null,
                    rotation = display?.rotation ?: 0,
                    flip = cfg.invertY,
                )
                val mag = hypot(r.right.toDouble(), r.down.toDouble()).toFloat()
                if (!mag.isFinite() || mag < PREVIEW_STILL_DEG_S) return
                val scale = GyroStick.previewScale(cfg.sensitivity)
                input.addGyroDelta(r.right * scale * dtSec, -r.down * scale * dtSec)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sm != null && gyroSensor != null) {
            sm.registerListener(listener, gyroSensor, GYRO_PERIOD_US)
            if (gravSensor != null) {
                sm.registerListener(listener, gravSensor, GRAVITY_PERIOD_US)
            }
        }
        if (BuildConfig.DEBUG) {
            GyroTestFeed.turn = listener::turn
            GyroTestFeed.state = { "yaw=$yawDeg pitch=$pitchDeg draw=${game.draw} shot=${game.shot} score=${game.score} over=${game.over} held=$buttonHeld clock=${game.clock} " + game.targets.joinToString(";") { "${it.state},${it.angle},${it.x},${it.y},${it.z},${it.worth}" } }
        }
        onDispose {
            GyroTestFeed.turn = null
            GyroTestFeed.state = null
            sm?.unregisterListener(listener)
            input.reset()
        }
    }

    // Smooth 60 fps drain of accumulated sensor-timestamped gyro deltas + right stick into camera yaw/pitch.
    LaunchedEffect(freezeForShot) {
        if (freezeForShot) return@LaunchedEffect
        val startNanos = withFrameNanos { it }
        var prevNanos = startNanos
        while (true) {
            withFrameNanos { now ->
                val dt = ((now - prevNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                prevNanos = now
                animSec = (now - startNanos) / 1_000_000_000f

                val cfg = curConfig
                val (gYaw, gPitch) = input.consumeGyroDelta()
                val (srx, sry) = curvedStick(input.rx, input.ry)

                val dYaw = gYaw + srx * STICK_DEG_PER_SEC * dt
                val stickPitchDir = if (cfg.invertY) 1f else -1f
                val dPitch = gPitch + sry * stickPitchDir * STICK_DEG_PER_SEC * dt

                if (game.over) {
                    // The view turns back to the front, where the board comes up, and the next round starts from there.
                    val stay = exp(-7f * dt)
                    yawDeg *= stay
                    pitchDeg *= stay
                } else if (dYaw != 0f || dPitch != 0f) {
                    yawDeg = wrapDegrees(yawDeg + dYaw)
                    pitchDeg = (pitchDeg + dPitch).coerceIn(-60f, 60f)
                }
                game.step(dt, animSec, yawDeg, pitchDeg)
            }
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        InterceptGyroDialogInput(
            hold = config.hold.takeIf { config.mode == GyroMode.WHILE_HELD },
            onRightStick = { rx, ry ->
                input.rx = rx
                input.ry = ry
            },
            onHoldChanged = { held -> buttonHeld = held },
            onTrigger = { down ->
                if (!down) game.release()
                else {
                    if (game.canRestart) again()
                    game.pull()
                }
            },
            onFocus = { inFront ->
                if (!inFront) game.ease()
                game.paused = !inFront
            },
        )
        WithFocusNavigation {
            FocusArea {
                Column(
                    Modifier
                        .padding(12.dp)
                        .widthIn(max = 640.dp)
                        .holdsFocus { runCatching { (if (game.over) againFocus else doneFocus).requestFocus() } }
                        .background(Voima.Raised, RowShape)
                        .padding(14.dp)
                        .onKeyEvent { e ->
                            if (e.key != Key.Back && e.key != Key.ButtonB && e.key != Key.Escape) return@onKeyEvent false
                            if (e.type == KeyEventType.KeyUp) onClose()
                            true
                        },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FocusStrip {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Txt(str(R.string.sensitivity), style = VoimaType.Muted, maxLines = 1)
                            SmallButton("−") {
                                game.hold()
                                if (config.sensitivity > GyroConfig.MIN_SENSITIVITY) {
                                    curOnChange(config.copy(sensitivity = config.sensitivity - 1))
                                }
                            }
                            Txt("${config.sensitivity}", style = VoimaType.Metric, maxLines = 1)
                            SmallButton("+") {
                                game.hold()
                                if (config.sensitivity < GyroConfig.MAX_SENSITIVITY) {
                                    curOnChange(config.copy(sensitivity = config.sensitivity + 1))
                                }
                            }
                            InvertChip(config.invertY) {
                                game.hold()
                                curOnChange(config.copy(invertY = !config.invertY))
                            }
                            Spacer(Modifier.weight(1f))
                            SmallButton(str(R.string.center)) {
                                yawDeg = 0f
                                pitchDeg = 0f
                            }
                            PrimaryButton(str(R.string.done), Modifier.focusRequester(doneFocus)) { onClose() }
                        }
                    }

                    val shape = remember { RoundedCornerShape(14.dp) }
                    val colors = LocalVoimaColors.current
                    val typeface = nunito()
                    var shotOnce by remember { mutableStateOf(false) }
                    if (game.started) SideEffect { shotOnce = true }
                    val newBest = game.score > toBeat
                    val hasGyro = remember(ctx, freezeForShot) {
                        freezeForShot || ctx.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
                    }
                    val gyroActive = hasGyro && (config.mode == GyroMode.ALWAYS || buttonHeld)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 308.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .heightIn(max = 308.dp)
                                .aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
                                .clip(shape)
                                .border(1.5.dp, colors.border, shape)
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown()
                                        if (game.over) return@awaitEachGesture
                                        game.pull()
                                        val lifted = drag(down.id) { change ->
                                            val by = change.positionChange()
                                            change.consume()
                                            yawDeg = wrapDegrees(yawDeg - by.x * 0.22f)
                                            pitchDeg = (pitchDeg + by.y * 0.22f).coerceIn(-60f, 60f)
                                        }
                                        if (lifted) game.release() else game.ease()
                                    }
                                },
                        ) {
                            Spacer(
                                Modifier.fillMaxSize().drawWithCache {
                                    val range = GyroRange(size.width, size.height, density, ctx.resources, typeface)
                                    onDrawBehind { range.draw(drawContext.canvas.nativeCanvas, yawDeg, pitchDeg, animSec, game, game.over && newBest) }
                                },
                            )
                            if (game.over) {
                                RoundOver(game.score, best, newBest, still = freezeForShot, againFocus, again) { runCatching { doneFocus.requestFocus() } }
                                return@Box
                            }
                            Pill(Modifier.align(Alignment.TopStart)) {
                                Txt("${game.score}", style = VoimaType.Metric.copy(color = Color.White), maxLines = 1)
                                if (best > 0) Txt(str(R.string.best_score, best), style = VoimaType.Label.copy(color = Color.White.copy(alpha = 0.8f)), maxLines = 1)
                            }
                            Clock(game.clock, Modifier.align(Alignment.TopCenter))
                            // Top-right activation status pill
                            val statusText = when {
                                !hasGyro -> str(R.string.no_gyroscope)
                                config.mode == GyroMode.ALWAYS -> str(R.string.gyro_active)
                                buttonHeld -> str(R.string.gyro_hold_active, config.hold.label)
                                else -> str(R.string.hold_x_to_aim, config.hold.label)
                            }
                            Pill(Modifier.align(Alignment.TopEnd)) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .background(
                                            if (gyroActive) Color(0xFF34E082) else Color.White.copy(alpha = 0.45f),
                                            CircleShape,
                                        ),
                                )
                                Txt(
                                    statusText,
                                    style = VoimaType.Label.copy(color = Color.White),
                                    maxLines = 1,
                                )
                            }
                            // Until the player has done it once.
                            if (!shotOnce) Pill(Modifier.align(Alignment.BottomStart)) {
                                Txt(str(R.string.hold_x_release_to_shoot, GyroHoldButton.R2.label), style = VoimaType.Label.copy(color = Color.White), maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { if (!game.over) runCatching { doneFocus.requestFocus() } }
    }
}

/** What is written over the view. */
@Composable
private fun Pill(modifier: Modifier, content: @Composable RowScope.() -> Unit) = Row(
    modifier.padding(10.dp).background(Color.Black.copy(alpha = 0.56f), ChipShape).padding(horizontal = 10.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    content = content,
)

/** The time that is left. In the last seconds it is red and jumps with every one of them. */
@Composable
private fun Clock(seconds: Int, modifier: Modifier) {
    val late = seconds <= GyroArchery.LAST_S
    val jump = remember { Animatable(1f) }
    LaunchedEffect(seconds) {
        if (!late) return@LaunchedEffect
        jump.snapTo(1.28f)
        jump.animateTo(1f, tween(380))
    }
    Box(
        modifier.padding(10.dp).graphicsLayer { scaleX = jump.value; scaleY = jump.value; transformOrigin = TransformOrigin(0.5f, 0.2f) }
            .background(if (late) Color(0xFFD5304C) else Color.Black.copy(alpha = 0.56f), ChipShape)
            .padding(horizontal = 14.dp, vertical = 3.dp),
    ) {
        Txt("0:%02d".format(java.util.Locale.ROOT, seconds), style = VoimaType.Metric.copy(color = Color.White, fontSize = 22.sp, lineHeight = 26.sp), maxLines = 1)
    }
}

/**
 * The end of a round: a wooden board rises from the snow with the score on it, and Voima and the others gather round
 * ([GyroRange]). Play again takes the focus, and gives it back through [leave] when a new round starts.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun BoxScope.RoundOver(score: Int, best: Int, newBest: Boolean, still: Boolean, focus: FocusRequester, again: () -> Unit, leave: () -> Unit) {
    val input = LocalInputModeManager.current
    val rise = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(Unit) {
        // After a touch no control takes the focus until Android is told that buttons are used.
        runCatching { input.requestInputMode(InputMode.Keyboard) }
        runCatching { focus.requestFocus() }
        rise.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 170f))
    }
    DisposableEffect(Unit) { onDispose(leave) }
    Column(
        Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp).graphicsLayer { translationY = (1f - rise.value) * (size.height + 24.dp.toPx()) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            Modifier.width(206.dp).drawBehind { board() }.padding(top = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Txt("$score", style = VoimaType.Title.copy(color = BoardInk, fontSize = 64.sp, lineHeight = 66.sp, fontFeatureSettings = "tnum"), maxLines = 1)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.height(46.dp), contentAlignment = Alignment.Center) {
                val lettering = VoimaType.Title.copy(color = BoardInk, fontSize = 21.sp, lineHeight = 26.sp)
                if (newBest) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    PaintedStar()
                    Txt(str(R.string.new_best), style = lettering, maxLines = 1)
                    PaintedStar()
                } else Txt(str(R.string.best_score, best), style = lettering, maxLines = 1)
            }
        }
        FocusStrip { PrimaryButton(str(R.string.play_again), Modifier.focusRequester(focus), onClick = again) }
    }
}

private val BoardInk = Color(0xFF43260F)

/** In the same paint as the letters beside it. */
@Composable
private fun PaintedStar() = Canvas(Modifier.size(15.dp)) {
    val star = Path()
    for (i in 0 until 10) {
        val far = size.width * if (i % 2 == 0) 0.44f else 0.21f
        val turn = i * PI.toFloat() / 5f
        val x = size.width / 2f + far * sin(turn)
        val y = size.height * 0.53f - far * cos(turn)
        if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
    }
    star.close()
    drawPath(star, BoardInk)
    drawPath(star, BoardInk, style = Stroke(size.width * 0.12f, join = StrokeJoin.Round))
}

/** A tall plank for the score and a low one for the best, on two posts, with snow on top. */
private fun DrawScope.board() {
    val line = Color(0xFF6B4226)
    val edge = 3.dp.toPx()
    val round = CornerRadius(9.dp.toPx())
    for (x in floatArrayOf(size.width * 0.2f, size.width * 0.8f)) {
        val wide = 15.dp.toPx()
        val from = Offset(x - wide / 2f, 6.dp.toPx())
        val long = Size(wide, size.height + 58.dp.toPx())
        drawOval(Color(0x40336FA8), Offset(x - wide * 1.6f, from.y + long.height - 5.dp.toPx()), Size(wide * 3.2f, 11.dp.toPx()))
        drawRoundRect(Color(0xFFA9713F), from, long, round)
        drawRoundRect(line, from, long, round, style = Stroke(edge))
    }
    val low = 46.dp.toPx()
    for (i in 0..1) {
        // Not quite the same length, as planks are.
        val inset = if (i == 0) 0f else 5.dp.toPx()
        val at = Offset(inset, if (i == 0) 0f else size.height - low)
        val whole = Size(size.width - 2 * inset, if (i == 0) size.height - low else low)
        drawRoundRect(if (i == 0) Color(0xFFE0AC72) else Color(0xFFD9A066), at, whole, round)
        drawRoundRect(line, at, whole, round, style = Stroke(edge))
        for (side in 0..1) drawCircle(line, 2.4.dp.toPx(), Offset(if (side == 0) at.x + 13.dp.toPx() else at.x + whole.width - 13.dp.toPx(), at.y + whole.height / 2f))
    }
    val snow = Path().apply {
        val high = 9.dp.toPx()
        moveTo(1.dp.toPx(), high * 0.7f)
        cubicTo(0f, -high, size.width * 0.14f, -high * 1.1f, size.width * 0.3f, -high * 0.9f)
        cubicTo(size.width * 0.5f, -high * 1.5f, size.width * 0.8f, -high * 1.2f, size.width * 0.93f, -high * 0.9f)
        cubicTo(size.width * 1.02f, -high * 0.6f, size.width, high * 0.6f, size.width * 0.97f, high * 0.7f)
        cubicTo(size.width * 0.93f, high * 1.6f, size.width * 0.88f, high * 0.4f, size.width * 0.8f, high * 0.6f)
        cubicTo(size.width * 0.72f, high * 1.0f, size.width * 0.70f, high * 1.9f, size.width * 0.63f, high * 0.9f)
        cubicTo(size.width * 0.5f, high * 0.2f, size.width * 0.4f, high * 0.9f, size.width * 0.27f, high * 0.7f)
        cubicTo(size.width * 0.20f, high * 0.6f, size.width * 0.17f, high * 2.0f, size.width * 0.10f, high * 1.1f)
        cubicTo(size.width * 0.06f, high * 0.7f, size.width * 0.03f, high * 1.3f, 1.dp.toPx(), high * 0.7f)
        close()
    }
    drawPath(snow, Color.White)
    drawPath(snow, Color(0xFFB4D2EC), style = Stroke(1.6.dp.toPx()))
}

/** The app's own sounds, at the media volume. */
private class ArcherySounds(context: Context) {
    private val sounds = ShortSounds(
        context,
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        files = listOf(R.raw.setup_roll, R.raw.setup_land, R.raw.setup_light, R.raw.setup_seal_2, R.raw.setup_move),
    )

    fun play(event: GyroArchery.Event) = when (event) {
        GyroArchery.Event.RELEASE -> sounds.play(R.raw.setup_roll, 0.3f)
        GyroArchery.Event.HIT -> sounds.play(R.raw.setup_land, 0.4f)
        GyroArchery.Event.BULLSEYE -> sounds.play(R.raw.setup_light, 0.35f)
        GyroArchery.Event.OVER -> sounds.play(R.raw.setup_seal_2, 0.35f)
        GyroArchery.Event.LAST_SECONDS -> sounds.play(R.raw.setup_move, 0.35f)
    }

    fun release() = sounds.release()
}

/** Lets a debug build turn the view as the gyroscope would, over ADB. Empty while the popup is closed. */
internal object GyroTestFeed {
    /** x, y and z in rad/s, and the time in nanoseconds. */
    @Volatile var turn: ((Float, Float, Float, Long) -> Unit)? = null
    @Volatile var state: (() -> String)? = null
    /** The real one keeps quiet meanwhile. */
    @Volatile var feeding = false
}

private class GyroPreviewInput {
    private var pendingYaw = 0f
    private var pendingPitch = 0f
    @Volatile var rx: Float = 0f
    @Volatile var ry: Float = 0f

    @Synchronized fun addGyroDelta(dYaw: Float, dPitch: Float) {
        pendingYaw += dYaw
        pendingPitch += dPitch
    }

    @Synchronized fun consumeGyroDelta(): Pair<Float, Float> {
        val out = pendingYaw to pendingPitch
        pendingYaw = 0f
        pendingPitch = 0f
        return out
    }

    @Synchronized fun reset() {
        pendingYaw = 0f
        pendingPitch = 0f
        rx = 0f
        ry = 0f
    }
}

@Composable
private fun InvertChip(inverted: Boolean, onClick: () -> Unit) {
    val fg = if (inverted) Voima.OnAccent else Voima.Text
    Row(
        Modifier
            .defaultMinSize(minHeight = 36.dp)
            .focusClick(ChipShape, role = Role.Switch, outset = if (inverted) FilledFocusOutset else DpSize.Zero, selected = inverted, onClick = onClick)
            .semantics { selected = inverted; contentDescription = str(R.string.invert_y_axis) }
            .background(if (inverted) Voima.AccentFill else Voima.Sunken, ChipShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(str(R.string.invert_y_axis), style = VoimaType.Label.copy(color = fg), maxLines = 1)
    }
}

/** A button of the gamepad that is a key, and for the triggers an axis as well. */
private class HeldButton(private val changed: (Boolean) -> Unit) {
    private var key = false
    private var axis = false
    private val down get() = key || axis

    fun key(on: Boolean) = set { key = on }

    /** Lets go a little higher than it takes hold, so a finger that trembles there doesn't do both. */
    fun axis(value: Float) = set { axis = value > if (axis) 0.25f else 0.35f }

    fun release() = set { key = false; axis = false }

    private inline fun set(change: () -> Unit) {
        val before = down
        change()
        if (down != before) changed(down)
    }
}

/** Takes the right stick, the [hold] button and R2, which shoots, before they reach the controls of the popup. */
@Composable
private fun InterceptGyroDialogInput(
    hold: GyroHoldButton?,
    onRightStick: (rx: Float, ry: Float) -> Unit,
    onHoldChanged: (Boolean) -> Unit,
    onTrigger: (Boolean) -> Unit,
    onFocus: (Boolean) -> Unit,
) {
    val view = LocalView.current
    val curHold by rememberUpdatedState(hold)
    val curRightStick by rememberUpdatedState(onRightStick)
    val curHoldChanged by rememberUpdatedState(onHoldChanged)
    val curTrigger by rememberUpdatedState(onTrigger)
    val curFocus by rememberUpdatedState(onFocus)

    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window
        val prev = window?.callback
        val aim = HeldButton { curHoldChanged(it) }
        val shoot = HeldButton { curTrigger(it) }
        fun letGo() {
            // First, so that this isn't a shot.
            curFocus(false)
            curRightStick(0f, 0f)
            aim.release()
            shoot.release()
        }
        if (window != null && prev != null) {
            window.callback = object : Window.Callback by prev {
                override fun dispatchKeyEvent(event: AndroidKeyEvent?): Boolean {
                    val aims = event != null && event.keyCode == curHold?.let(::androidKeyCode)
                    val shoots = event != null && event.keyCode == AndroidKeyEvent.KEYCODE_BUTTON_R2
                    if (!aims && !shoots) return prev.dispatchKeyEvent(event)
                    val down = event?.action == AndroidKeyEvent.ACTION_DOWN
                    if (aims) aim.key(down)
                    if (shoots) shoot.key(down)
                    return true
                }

                override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean {
                    if (event != null &&
                        (event.source and InputDevice.SOURCE_CLASS_JOYSTICK) != 0 &&
                        event.action == MotionEvent.ACTION_MOVE
                    ) {
                        val z = event.getAxisValue(MotionEvent.AXIS_Z)
                        val rz = event.getAxisValue(MotionEvent.AXIS_RZ)
                        val hasZ = abs(z) > 0.01f || abs(rz) > 0.01f
                        val rx = if (hasZ) z else event.getAxisValue(MotionEvent.AXIS_RX)
                        val ry = if (hasZ) rz else event.getAxisValue(MotionEvent.AXIS_RY)
                        curRightStick(rx, ry)

                        val left = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
                        val right = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
                        when (curHold) {
                            GyroHoldButton.L2 -> aim.axis(left)
                            GyroHoldButton.R2 -> aim.axis(right)
                            else -> Unit
                        }
                        shoot.axis(right)
                    }
                    return prev.dispatchGenericMotionEvent(event)
                }

                override fun onWindowFocusChanged(hasFocus: Boolean) {
                    if (hasFocus) curFocus(true) else letGo()
                    prev.onWindowFocusChanged(hasFocus)
                }
            }
        }
        onDispose {
            letGo()
            if (window != null && prev != null) {
                window.callback = prev
            }
        }
    }
}

private fun androidKeyCode(button: GyroHoldButton): Int = when (button) {
    GyroHoldButton.L1 -> AndroidKeyEvent.KEYCODE_BUTTON_L1
    GyroHoldButton.L2 -> AndroidKeyEvent.KEYCODE_BUTTON_L2
    GyroHoldButton.R1 -> AndroidKeyEvent.KEYCODE_BUTTON_R1
    GyroHoldButton.R2 -> AndroidKeyEvent.KEYCODE_BUTTON_R2
    GyroHoldButton.L3 -> AndroidKeyEvent.KEYCODE_BUTTON_THUMBL
    GyroHoldButton.R3 -> AndroidKeyEvent.KEYCODE_BUTTON_THUMBR
}

internal fun wrapDegrees(deg: Float): Float {
    var d = deg % 360f
    if (d > 180f) d -= 360f
    if (d < -180f) d += 360f
    return d
}

private const val GYRO_PERIOD_US = 10_000
private const val GRAVITY_PERIOD_US = 20_000
private const val PREVIEW_STILL_DEG_S = 0.5f
private const val STICK_DEG_PER_SEC = 165f

/** The app's own font for what is written on the native canvas, in its heaviest weight. */
@Composable
private fun nunito(): Typeface? {
    val ctx = LocalContext.current
    return remember {
        runCatching {
            val font = Font.Builder(ctx.resources, R.font.nunito).setFontVariationSettings("'wght' 800").build()
            Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).build()
        }.getOrNull()
    }
}
