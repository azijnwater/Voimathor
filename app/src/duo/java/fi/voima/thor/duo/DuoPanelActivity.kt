package fi.voima.thor.duo

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.R
import fi.voima.thor.core.ReportScrub
import fi.voima.thor.core.str
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.model.PanelDetail
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.PlacedPart
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.PanelDialog
import fi.voima.thor.panel.ui.PanelStatusBarState
import fi.voima.thor.panel.ui.QuickToggleTileUi
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.ThorPanelUiState
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Voimathor's real 2-page panel as an ordinary window on the second screen, using only what an ordinary Android app
 * can read safely on the Duo. Back or the test page closes it. Also listens passively for touches, window focus,
 * bottom-screen button broadcasts, lid hall sensor events and gamepad input while open.
 */
class DuoPanelActivity : ComponentActivity() {
    private var lastHallValue: Float? = null

    private val buttonReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val extras = intent.extras?.keySet()?.sorted()?.mapNotNull { key ->
                @Suppress("DEPRECATION")
                val v = intent.extras?.get(key)
                val safe = when (v) {
                    is Int, is Long, is Boolean, is Float, is Double -> v.toString()
                    is String -> if (v.length <= 24 && v.all { it.isLetterOrDigit() || it in "_-." }) ReportScrub.scrub(v) else "(text)"
                    null -> "null"
                    else -> v.javaClass.simpleName
                }
                "$key=$safe"
            }.orEmpty()
            PanelTrial.recordBroadcast(if (extras.isEmpty()) action else "$action (${extras.joinToString(", ")})")
        }
    }

    private val hallListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values.firstOrNull() ?: return
            if (lastHallValue != v) {
                val prev = lastHallValue
                lastHallValue = v
                PanelTrial.recordLid("hall_effect ${prev ?: "init"} -> $v")
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        PanelTrial.open.value = this
        setContent { DuoPanel(::setWindowBrightness, ::finish) }
        window.decorView.post {
            val view = window.decorView
            PanelTrial.recordShown(view.display?.displayId, "${view.width} x ${view.height}, system bars ${bars()}")
        }
        runCatching {
            val filter = IntentFilter(ACTION_TCC_BUTTON).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            registerReceiver(buttonReceiver, filter, RECEIVER_EXPORTED)
        }
        runCatching {
            val sm = getSystemService(SensorManager::class.java)
            val hall = sm.getSensorList(Sensor.TYPE_ALL).firstOrNull { it.stringType.contains("hall", ignoreCase = true) }
            if (hall != null) sm.registerListener(hallListener, hall, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    private fun bars(): String = window.decorView.rootWindowInsets
        ?.getInsets(android.view.WindowInsets.Type.systemBars())?.let { "top ${it.top}, bottom ${it.bottom}, left ${it.left}, right ${it.right}" } ?: "unknown"

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val tool = when (event.getToolType(0)) {
                MotionEvent.TOOL_TYPE_FINGER -> "finger"
                MotionEvent.TOOL_TYPE_STYLUS -> "stylus"
                MotionEvent.TOOL_TYPE_MOUSE -> "mouse"
                else -> "tool${event.getToolType(0)}"
            }
            val dev = event.device
            val label = when {
                dev == null -> "unknown"
                dev.isExternal -> "external"
                else -> dev.name.take(24)
            }
            PanelTrial.recordTouch(event.x.roundToInt(), event.y.roundToInt(), tool, label)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val dev = event.device
            val origin = when {
                dev == null -> "sys"
                dev.isExternal -> "ext"
                else -> dev.name.take(16)
            }
            val name = KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")
            PanelTrial.recordGamepadKey("$name (scan ${event.scanCode}, $origin)")
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_JOYSTICK != 0 && event.action == MotionEvent.ACTION_MOVE) {
            for (axis in TRACKED_AXES) {
                val v = event.getAxisValue(axis)
                if (abs(v) > 0.15f) {
                    PanelTrial.recordGamepadAxis(MotionEvent.axisToString(axis).removePrefix("AXIS_"), v)
                }
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        PanelTrial.recordFocus(if (hasFocus) "focus gained" else "focus lost (overlay or another window)")
    }

    override fun onResume() {
        super.onResume()
        PanelTrial.recordFocus("resumed")
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        PanelTrial.recordFocus("userLeaveHint (home or switched away)")
    }

    override fun onPause() {
        super.onPause()
        PanelTrial.recordFocus(if (isFinishing) "paused (finishing)" else "paused")
    }

    override fun onStop() {
        super.onStop()
        PanelTrial.recordFocus(if (isFinishing) "stopped (finishing)" else "stopped")
    }

    private fun setWindowBrightness(percent: Int) {
        window.attributes = window.attributes.apply { screenBrightness = percent.coerceIn(5, 100) / 100f }
        PanelTrial.state.update { it.copy(brightness = percent) }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(buttonReceiver) }
        runCatching { getSystemService(SensorManager::class.java).unregisterListener(hallListener) }
        PlayLog.stop()
        PanelTrial.open.compareAndSet(this, null)
    }

    companion object {
        const val ACTION_TCC_BUTTON = "action.tcc.button.key.event"
        private val TRACKED_AXES = intArrayOf(
            MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
            MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y,
        )

        /** The built-in second screen, or null. An outside screen gets a higher id than one that is there from the start. */
        fun secondScreen(context: Context): Display? = context.getSystemService(DisplayManager::class.java).displays
            .filter { it.displayId != Display.DEFAULT_DISPLAY && it.flags and Display.FLAG_PRIVATE == 0 }.minByOrNull { it.displayId }

        /** Asks Android to open the panel on [screen]; false when it said no. */
        fun open(context: Context, screen: Display): Boolean {
            val intent = Intent(context, DuoPanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val allowed = context.getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(context, screen.displayId, intent)
            val refused = if (!allowed) "windows from apps aren't allowed there" else runCatching {
                context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(screen.displayId).toBundle())
            }.exceptionOrNull()?.javaClass?.simpleName
            PanelTrial.recordOpen(screen.displayId, refused)
            return refused == null
        }
    }
}

private val MODE_BRIGHTNESS = PlacedPart(PanelPart.BRIGHTNESS, 0, 0, 5, 10)
private val MODE_VOLUME = PlacedPart(PanelPart.VOLUME, 5, 0, 5, 10)
private val SETTINGS_TILES = PlacedPart(PanelPart.TILES, 0, 0, 10, 5)
private val SETTINGS_TEMP = PlacedPart(PanelPart.TEMP, 0, 5, 3, 5)
private val SETTINGS_GAUGES = PlacedPart(PanelPart.GAUGES, 3, 5, 7, 5)

/** Real 2-page Voimathor layout tailored to the Duo's 1280×960 bottom screen: Mode sliders + Settings tiles, temp and gauges. */
internal fun duoLayout(cpuReadable: Boolean, gpuReadable: Boolean) = PanelLayout(
    columns = 3,
    rows = 1,
    pages = listOf(
        listOf(MODE_BRIGHTNESS, MODE_VOLUME),
        listOf(SETTINGS_TILES, SETTINGS_TEMP, SETTINGS_GAUGES),
    ),
    hidden = setOfNotNull(
        PanelDetail.CPU.key.takeUnless { cpuReadable }, PanelDetail.GPU.key.takeUnless { gpuReadable },
        PanelDetail.BRIGHTNESS_DUAL.key, PanelDetail.BRIGHTNESS_TOP.key, PanelDetail.VOLUME_TOP.key, PanelDetail.VOLUME_BOTTOM.key,
    ),
)

/** Live hardware snapshot for the Duo panel. */
internal data class PanelReadings(
    val telemetry: TelemetrySnapshot,
    val cpu: Boolean,
    val gpu: Boolean,
    val gpuLoadPercent: Int?,
    val batteryTempC: Float,
    val refreshRateHz: Int,
    val topRefreshRateHz: Int? = null,
    val modes: DuoModes,
    val status: PanelStatusBarState,
)

private class ReadingsSource(private val context: Context) {
    private val sys = SysPaths()
    private val prime = sys.cpuClusters().lastOrNull()
    private val gpuMax = sys.read("${SysPaths.GPU}/max_clock_mhz")?.toFloatOrNull()?.takeIf { it > 0f }
    private val cpuTempZone: String? = findCpuTempZone()

    private fun findCpuTempZone(): String? {
        val entries = sys.names(SysPaths.THERMAL).orEmpty().filter { it.startsWith("thermal_zone") }
        val byType = entries.mapNotNull { z -> sys.read("${SysPaths.THERMAL}/$z/type")?.let { it to "${SysPaths.THERMAL}/$z/temp" } }
        return byType.firstOrNull { it.first == "cpuss-0" }?.second
            ?: byType.firstOrNull { it.first.startsWith("cpuss") }?.second
            ?: byType.firstOrNull { it.first.startsWith("cpu-") }?.second
    }

    fun now(): PanelReadings {
        val cpu = prime?.let { sys.read("${it.dir}/scaling_cur_freq")?.toFloatOrNull()?.takeIf { f -> f > 0f }?.div(1000f) }
        val gpu = gpuMax?.let { sys.read("${SysPaths.GPU}/clock_mhz")?.toFloatOrNull()?.takeIf { f -> f > 0f } }
        val gpuLoad = sys.read("${SysPaths.GPU}/gpu_busy_percentage")?.removeSuffix("%")?.trim()?.toIntOrNull()
        val battery = batteryNow(context)
        val rawCpuTemp = cpuTempZone?.let { sys.read(it)?.toFloatOrNull() }
        val cpuTempC = when {
            rawCpuTemp != null && rawCpuTemp > 200f -> rawCpuTemp / 1000f
            rawCpuTemp != null && rawCpuTemp > 0f -> rawCpuTemp
            else -> battery.celsius
        }
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val dm = context.getSystemService(DisplayManager::class.java)
        val topRate = dm.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate?.roundToInt()
        val rate = (DuoPanelActivity.secondScreen(context) ?: dm.getDisplay(Display.DEFAULT_DISPLAY))?.refreshRate?.roundToInt() ?: 60
        return PanelReadings(
            telemetry = TelemetrySnapshot(
                cpuTempC = cpuTempC,
                cpuCurFreqMhz = cpu ?: 0f,
                cpuMaxFreqMhz = (prime?.maxKhz ?: 1_000_000L) / 1000f,
                gpuCurFreqMhz = gpu ?: 0f,
                gpuMaxFreqMhz = gpuMax ?: 1f,
                powerWatts = battery.watts,
                ramUsedGb = (memory.totalMem - memory.availMem) / GB,
                ramTotalGb = memory.totalMem / GB,
            ),
            cpu = cpu != null,
            gpu = gpu != null,
            gpuLoadPercent = gpuLoad,
            batteryTempC = battery.celsius,
            refreshRateHz = rate,
            topRefreshRateHz = topRate,
            modes = DuoModes.read(context),
            status = PanelStatusBarState(
                clockText = DateFormat.getTimeFormat(context).format(Date()),
                batteryPercent = battery.percent,
                batteryCharging = battery.charging,
            ),
        )
    }

    private companion object {
        const val GB = 1024f * 1024f * 1024f
    }
}

@Composable
private fun DuoPanel(onBrightness: (Int) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("duo_panel_prefs", Context.MODE_PRIVATE) }
    var readings by remember { mutableStateOf<PanelReadings?>(null) }
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val loudest = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    fun heard() = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / loudest).roundToInt()
    var volume by remember { mutableIntStateOf(heard()) }
    var lastUnmutedVolume by remember { mutableIntStateOf(heard().coerceAtLeast(30)) }
    var movedAt by remember { mutableLongStateOf(0L) }
    var brightness by remember { mutableIntStateOf(50) }
    var theme by remember { mutableIntStateOf(prefs.getInt("theme_id", PanelThemeId.VOIMATHOR)) }
    var accent by remember { mutableIntStateOf(prefs.getInt("accent_argb", PanelThemes.DEFAULT_CUSTOM_ACCENT.toArgb())) }
    var tempFahrenheit by remember { mutableStateOf(prefs.getBoolean("temp_f", false)) }
    val style by PanelTrial.style.collectAsState()
    val font by PanelTrial.font.collectAsState()
    val logMs by PlayLog.elapsedMs.collectAsState()

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val source = ReadingsSource(context.applicationContext)
            while (true) {
                readings = source.now()
                // The volume buttons move the slider too, but not while a finger is on it.
                if (SystemClock.elapsedRealtime() - movedAt > 1_500) volume = heard()
                delay(1_000)
            }
        }
    }

    fun applyVolume(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        if (clamped > 0) lastUnmutedVolume = clamped
        volume = clamped
        movedAt = SystemClock.elapsedRealtime()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (clamped * loudest / 100f).roundToInt(), 0)
        PanelTrial.state.update { trial -> trial.copy(volume = clamped) }
    }

    DuoPanelContent(
        readings = readings,
        logMs = logMs,
        brightness = brightness,
        volume = volume,
        themeId = theme,
        accentArgb = accent,
        style = style,
        font = font,
        tempFahrenheit = tempFahrenheit,
        onSelectTheme = {
            theme = it
            prefs.edit().putInt("theme_id", it).apply()
            PanelTrial.recordTileAction()
        },
        onSelectAccent = {
            accent = it
            prefs.edit().putInt("accent_argb", it).apply()
            PanelTrial.recordTileAction()
        },
        onToggleTempUnit = {
            tempFahrenheit = !tempFahrenheit
            prefs.edit().putBoolean("temp_f", tempFahrenheit).apply()
            PanelTrial.recordTileAction()
        },
        onToggleMute = {
            PanelTrial.recordTileAction()
            applyVolume(if (volume > 0) 0 else lastUnmutedVolume)
        },
        onToggleLog = {
            PanelTrial.recordTileAction()
            if (logMs != null) PlayLog.stop() else PlayLog.start(context.applicationContext)
        },
        onBrightness = { brightness = it; onBrightness(it) },
        onVolume = ::applyVolume,
        onClose = onClose,
    )
}

@Composable
internal fun DuoPanelContent(
    readings: PanelReadings?,
    logMs: Long?,
    brightness: Int,
    volume: Int,
    themeId: Int = PanelThemeId.VOIMATHOR,
    accentArgb: Int = PanelThemes.DEFAULT_CUSTOM_ACCENT.toArgb(),
    style: PanelStyle = PanelStyle.VOIMA,
    font: PanelFont = PanelFont.DEFAULT,
    tempFahrenheit: Boolean = false,
    initialTab: Int = 1,
    onSelectTheme: (Int) -> Unit = {},
    onSelectAccent: (Int) -> Unit = {},
    onToggleTempUnit: () -> Unit = {},
    onToggleMute: () -> Unit = {},
    onToggleLog: () -> Unit = {},
    onBrightness: (Int) -> Unit = {},
    onVolume: (Int) -> Unit = {},
    onClose: () -> Unit = {},
) {
    var activeTab by remember { mutableIntStateOf(initialTab) }
    var dialog by remember { mutableStateOf<PanelDialog?>(null) }
    val palette = remember(themeId, accentArgb) { PanelThemes.resolve(themeId, customAccentArgb = accentArgb) }
    val muted = volume == 0
    val tiles = listOf(
        QuickToggleTileUi(PanelTile.THEME_MODE, active = dialog == PanelDialog.ThemeMode),
        QuickToggleTileUi(PanelTile.MUTE, active = muted),
        QuickToggleTileUi(
            PanelTile.SCREEN_RECORD,
            label = str(if (logMs != null) R.string.duo_log_tile_stop else R.string.duo_log_tile),
            active = logMs != null,
        ),
    )

    Column(Modifier.fillMaxSize().background(palette.primaryBackground).systemBarsPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    palette = palette,
                    themeId = themeId,
                    style = style,
                    font = font,
                    customAccentArgb = accentArgb,
                    layout = duoLayout(readings?.cpu == true, readings?.gpu == true),
                    showTasksButton = false,
                    showEditButton = false,
                    activeTab = activeTab,
                    statusBar = (readings?.status ?: PanelStatusBarState(clockText = "")).copy(
                        isRecording = logMs != null,
                        recordingElapsedText = clock(logMs ?: 0),
                    ),
                    bottomBrightness = brightness,
                    dualVolume = volume,
                    refreshRateHz = readings?.refreshRateHz ?: 120,
                    telemetry = readings?.telemetry ?: TelemetrySnapshot(),
                    tempFahrenheit = tempFahrenheit,
                    quickTiles = tiles,
                    activeDialog = dialog,
                ),
                callbacks = ThorPanelCallbacks(
                    onSelectTab = { activeTab = it; PanelTrial.recordTileAction() },
                    onStopRecordingClick = { PlayLog.stop(); PanelTrial.recordTileAction() },
                    onToggleTempUnit = onToggleTempUnit,
                    onQuickTileClick = { tile ->
                        when (tile) {
                            PanelTile.THEME_MODE -> { dialog = PanelDialog.ThemeMode; PanelTrial.recordTileAction() }
                            PanelTile.MUTE -> onToggleMute()
                            PanelTile.SCREEN_RECORD -> onToggleLog()
                            else -> Unit
                        }
                    },
                    onQuickTileLongClick = { tile ->
                        if (tile == PanelTile.THEME_MODE) { dialog = PanelDialog.ThemeMode; PanelTrial.recordTileAction() }
                    },
                    onDismissDialog = { dialog = null },
                    onSelectTheme = onSelectTheme,
                    onSelectCustomAccent = onSelectAccent,
                    onBottomBrightnessChange = { percent, _ -> onBrightness(percent) },
                    onDualVolumeChange = { percent, _ -> onVolume(percent) },
                    onVolumeIconClick = { onToggleMute() },
                ),
            )
        }
        DuoModeStrip(readings, palette)
    }
}

/** Read-only strip showing the Duo's current hardware modes, GPU load and refresh rate. Non-clickable: readings never look like buttons. */
@Composable
private fun DuoModeStrip(readings: PanelReadings?, palette: PanelPalette) {
    val shape = RoundedCornerShape(14.dp)
    val modes = readings?.modes ?: DuoModes()
    val gpuLoad = readings?.gpuLoadPercent?.let { "$it%" } ?: "–"
    val batTemp = readings?.let { String.format(Locale.US, "%.0f°C", it.batteryTempC) } ?: "–"
    val rate = readings?.let { r ->
        if (r.topRefreshRateHz != null && r.topRefreshRateHz != r.refreshRateHz) "${r.topRefreshRateHz}/${r.refreshRateHz}"
        else "${r.refreshRateHz} Hz"
    } ?: "–"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 15.dp, end = 15.dp, bottom = 10.dp)
            .clip(shape)
            .background(palette.panelBackground)
            .let { m -> palette.cardBorder?.let { m.border(1.dp, it, shape) } ?: m }
            .padding(horizontal = 14.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModeItem(str(R.string.duo_mode_fan), modes.fanLabel(), palette)
        ModeItem(str(R.string.duo_mode_power), modes.powerLabel(), palette)
        ModeItem(str(R.string.duo_mode_charge), modes.chargeLabel(), palette)
        ModeItem(str(R.string.duo_mode_layout), modes.layoutLabel(), palette)
        ModeItem("GPU", gpuLoad, palette)
        ModeItem("Bat", batTemp, palette)
        ModeItem("Hz", rate, palette)
    }
}

@Composable
private fun ModeItem(label: String, value: String, palette: PanelPalette) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = palette.secondary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, color = palette.primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun clock(ms: Long): String = "%02d:%02d".format(Locale.US, ms / 60_000, ms / 1000 % 60)
