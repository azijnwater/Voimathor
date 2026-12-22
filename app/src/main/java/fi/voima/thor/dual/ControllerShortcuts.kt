package fi.voima.thor.dual

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import fi.voima.thor.core.Thor
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.Replay
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.replay.ShortcutAction
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Whether the controller shortcuts can work right now, for the Shortcuts page. */
sealed interface ShortcutsStatus {
    /** No shortcut is set and nothing is being recorded, so the button reader is off. */
    data object Idle : ShortcutsStatus
    data object Starting : ShortcutsStatus
    data object Ready : ShortcutsStatus
    data class Unavailable(val message: String) : ShortcutsStatus
}

/**
 * Runs the controller shortcuts: holds the root helper as [HelperOwner.INPUT] while a shortcut is set (or a binding is
 * being recorded), has it time the combos, and runs each shortcut's action when its combo fires. The helper reads
 * the buttons on blocked threads and ticks only while a bound combo is held, so a set shortcut costs nothing at rest,
 * and it needs neither Manage power nor Manage lights.
 */
class ControllerShortcuts private constructor(private val app: Context, private val supported: Boolean) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val client = HelperClient.of(app)
    private val settings = ReplaySettings.get(app)
    /** Helper calls block, so they run here, in order. */
    private val loop = Executors.newSingleThreadExecutor { r -> Thread(r, "voima-shortcuts").apply { isDaemon = true } }

    private val recording = MutableStateFlow(false)
    private val _pressed = MutableStateFlow<List<Int>>(emptyList())

    /** The bindable buttons held now, while [record] is on. */
    val pressed: StateFlow<List<Int>> = _pressed.asStateFlow()

    private val combos = settings.state.map { CaptureShortcuts.combos(it.shortcuts) }.distinctUntilChanged()
    private val wanted = combine(combos, recording) { c, r -> supported && (c.isNotEmpty() || r) }.distinctUntilChanged()

    val status: StateFlow<ShortcutsStatus> = combine(wanted, client.status(HelperOwner.INPUT)) { want, s ->
        when {
            !supported -> ShortcutsStatus.Unavailable(str(R.string.controller_shortcuts_work_on_the_ayn_thor))
            !want -> ShortcutsStatus.Idle
            s is HelperStatus.Up -> ShortcutsStatus.Ready
            s is HelperStatus.NotRunning -> ShortcutsStatus.Unavailable(str(R.string.shortcuts_need_root_access_and_the_root))
            else -> ShortcutsStatus.Starting
        }
    }.stateIn(scope, SharingStarted.Eagerly, if (supported) ShortcutsStatus.Idle else ShortcutsStatus.Unavailable(""))

    init {
        scope.launch {
            val latestWanted = java.util.concurrent.atomic.AtomicBoolean(false)
            var holding = false
            wanted.collect { want ->
                latestWanted.set(want)
                loop.execute {
                    val currentWant = latestWanted.get()
                    if (currentWant && !holding) {
                        client.start(HelperOwner.INPUT)
                        holding = true
                    } else if (!currentWant && holding) {
                        client.stop(HelperOwner.INPUT)
                        holding = false
                    }
                }
            }
        }
        scope.launch {
            // What each new helper is told: the combos (none while recording, so recording fires nothing) and the live report.
            val sync = ShortcutSync()
            combine(combos, recording, client.status(HelperOwner.INPUT)) { c, r, s ->
                Triple(if (r) emptyList() else c, r, (s as? HelperStatus.Up)?.connection)
            }.distinctUntilChanged().collect { (c, r, conn) ->
                loop.execute {
                    sync.sync(
                        conn = conn,
                        combos = c,
                        live = r,
                        sendHolds = { client.holds(it).onFailure { e -> Log.w(TAG, "holds", e) }.isSuccess },
                        sendLive = { client.live(it).onFailure { e -> Log.w(TAG, "live", e) }.isSuccess },
                    )
                }
            }
        }
        scope.launch {
            client.pushes.collect { p ->
                when (p) {
                    is HelperPush.Held -> fire(p.id)
                    is HelperPush.Pressed -> if (recording.value) _pressed.value = p.codes.filter { it in CaptureShortcuts.BUTTONS }
                    else -> Unit
                }
            }
        }
    }

    /** Starts or stops reporting held buttons for a binding; shortcuts don't fire meanwhile. */
    fun record(on: Boolean) {
        _pressed.value = emptyList()
        recording.value = on
    }

    /** Asks for the helper again after it gave up (root denied, or it kept failing). */
    fun retry() {
        if (supported && (recording.value || settings.value.shortcuts.isNotEmpty())) client.start(HelperOwner.INPUT)
    }

    private fun fire(id: Int) {
        if (recording.value) return
        val shortcut = settings.value.shortcuts.firstOrNull { it.id == id } ?: return
        run(shortcut.action)
    }

    /** What a fired shortcut does: vibrate first, so it is felt at the hold, then the action. Public for the debug driver. */
    fun run(action: ShortcutAction) {
        if (settings.value.shortcutVibration) vibrate(app)
        when (action) {
            ShortcutAction.SAVE_CLIP -> Replay.get(app).saveFromShortcut()
            ShortcutAction.SCREENSHOT -> PanelRuntime.get(app).takeScreenshot()
        }
    }

    companion object {
        private const val TAG = "VoimaShortcuts"

        /**
         * A short soft tick, felt as soon as the held combo fires. Accessibility usage, because Android 13 drops every
         * other usage while the system's Vibrate setting is off, and this vibration has its own switch on the Capture page.
         */
        internal fun vibrate(context: Context) {
            val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
            if (!vibrator.hasVibrator()) return
            val effect = if (vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)) {
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, VIBRATION_SCALE)
                    .compose()
            } else {
                VibrationEffect.createOneShot(VIBRATION_MS, VIBRATION_AMPLITUDE)
            }
            runCatching {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY))
            }.onFailure { Log.w(TAG, "vibrate", it) }
        }

        private const val VIBRATION_SCALE = 0.6f
        private const val VIBRATION_MS = 25L
        private const val VIBRATION_AMPLITUDE = 110
        @Volatile private var instance: ControllerShortcuts? = null

        /** The app's one instance; the first call starts it. */
        fun get(context: Context): ControllerShortcuts = instance ?: synchronized(this) {
            instance ?: ControllerShortcuts(context.applicationContext, Thor.supported()).also { instance = it }
        }

        /** Test seam: the UI as on a Thor. No helper starts while no shortcut is set and nothing records. */
        @androidx.annotation.VisibleForTesting
        fun installForTest(context: Context, supported: Boolean = true) {
            instance = ControllerShortcuts(context.applicationContext, supported)
        }
    }
}

/**
 * Tracks what combos and live flag were last sent to the helper for [HelperOwner.INPUT].
 * Resets whenever [HelperOwner.INPUT] drops out (`conn == null`) so re-acquiring the same live helper
 * connection (kept alive by Power or Lights) re-sends holds and live state after `inputHandBack()`.
 */
internal class ShortcutSync {
    private var sentTo: Int? = null
    private var sent: Pair<List<HoldCombo>, Boolean> = emptyList<HoldCombo>() to false

    fun sync(
        conn: Int?,
        combos: List<HoldCombo>,
        live: Boolean,
        sendHolds: (List<HoldCombo>) -> Boolean,
        sendLive: (Boolean) -> Boolean,
    ) {
        if (conn == null) {
            sentTo = null
            sent = emptyList<HoldCombo>() to false
            return
        }
        val known = if (conn == sentTo) sent else emptyList<HoldCombo>() to false
        var nextCombos = known.first
        var nextLive = known.second
        if (combos != known.first && sendHolds(combos)) nextCombos = combos
        if (live != known.second && sendLive(live)) nextLive = live
        sentTo = conn
        sent = nextCombos to nextLive
    }
}
