package fi.voima.thor.dual

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.Context
import android.content.Intent
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import android.view.KeyEvent
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.Thor
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.panel.model.GateRules
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ControllerShortcut
import fi.voima.thor.replay.ReplaySettings
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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

    private val panel = PanelRuntime.get(app)
    /** Presses the app passes to the game, apart from [loop] so a slow action doesn't hold them up. */
    private val pad = Executors.newSingleThreadExecutor { r -> Thread(r, "voima-pad").apply { isDaemon = true } }

    private val combos = combine(settings.state, panel.homeNeedsTwo) { s, two -> CaptureShortcuts.combos(s.shortcuts, two) }.distinctUntilChanged()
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
                        // The helper's hand-back switched it on again.
                        panel.setKeepsHomeLock(false)
                        holding = false
                    }
                }
            }
        }
        scope.launch {
            // What each new helper is told: the combos (none while recording, so recording fires nothing), the live report and
            // the buttons that come from the app.
            val sync = ShortcutSync()
            combine(combos, recording, panel.heardButtons, client.status(HelperOwner.INPUT), panel.homeNeedsTwo) { c, r, h, s, two ->
                // Only while the app hears of Home: a press nobody keeps would go home at once with AYN's lock off.
                val keepLock = two && CaptureShortcuts.KEY_HOME in h && c.any { CaptureShortcuts.KEY_HOME in it.codes }
                (s as? HelperStatus.Up)?.connection to InputWants(if (r) emptyList() else c, r, h, keepLock)
            }.distinctUntilChanged().collect { (conn, wants) ->
                loop.execute {
                    sync.sync(
                        conn = conn,
                        wants = wants,
                        sendHeard = { client.heard(it).onFailure { e -> Log.w(TAG, "heard", e) }.isSuccess },
                        sendHolds = { client.holds(it).onFailure { e -> Log.w(TAG, "holds", e) }.isSuccess },
                        sendLive = { client.live(it).onFailure { e -> Log.w(TAG, "live", e) }.isSuccess },
                        sendKeepLock = ::keepHomeLock,
                        keptLock = panel.keepsHomeLock.value,
                    )
                }
            }
        }
        scope.launch {
            // Without the helper no shortcut runs, so every press is left to the system and the game.
            combine(settings.state, panel.homeNeedsTwo, recording, status) { s, two, r, now ->
                if (now == ShortcutsStatus.Ready) GateRules(CaptureShortcuts.gated(s.shortcuts, two), two, r) else GateRules()
            }.distinctUntilChanged().collect {
                panel.buttonGate.rules = it
                panel.wantedButtons.value = it.heard
            }
        }
        panel.buttonGate.report = { code, down ->
            pad.execute { client.press(code, down).onFailure { Log.w(TAG, "press", it) } }
        }
        panel.buttonGate.pass = { code, down, soon ->
            val passed = pad.submit { client.pass(code, down).onFailure { Log.w(TAG, "pass", it) } }
            if (soon) runCatching { passed.get(PASS_WAIT_MS, TimeUnit.MILLISECONDS) }
        }
        panel.buttonGate.goHome = { loop.execute(::goHome) }
        val power = VoimaPower.of(app)
        scope.launch {
            // The in-game quick menu had a shortcut of its own. A backup from then can bring one back.
            power.state.map { it.settings.shortcut to it.settings.quickMenu }.distinctUntilChanged().collect { (codes, on) ->
                if (codes.isEmpty()) return@collect
                val buttons = codes.mapTo(mutableSetOf()) { if (it == OLD_HOME) CaptureShortcuts.KEY_HOME else it }
                if (on) settings.update {
                    if (CaptureShortcuts.find(it.shortcuts, buttons, ButtonPress.CLICK) != null) it
                    else it.copy(shortcuts = CaptureShortcuts.with(it.shortcuts, buttons, ButtonPress.CLICK, ShortcutPick(ShortcutAction.QUICK_MENU), ControllerShortcut.DEFAULT_HOLD_MS))
                }
                power.setShortcut(emptyList())
            }
        }
        scope.launch {
            client.pushes.collect { p ->
                when (p) {
                    is HelperPush.Began -> {
                        panel.onAynButtonClaimed?.invoke()
                        panel.buttonGate.claim(buttonsOf(p.id))
                    }
                    is HelperPush.Held -> {
                        panel.buttonGate.claim(buttonsOf(p.id))
                        fire(p.id)
                    }
                    is HelperPush.Pressed -> if (recording.value) {
                        if (CaptureShortcuts.KEY_AYN in p.codes) panel.onAynButtonClaimed?.invoke()
                        _pressed.value = p.codes.filter { it in CaptureShortcuts.BUTTONS }
                    }
                    else -> Unit
                }
            }
        }
    }

    /** Said before AYN's setting goes off, so that isn't taken for the player's choice. */
    private fun keepHomeLock(keep: Boolean): Boolean {
        // The Home lock tile switched it off: then it stays off.
        val left = !keep && !panel.keepsHomeLock.value
        if (keep) panel.setKeepsHomeLock(true)
        val done = client.homeLock(if (left) null else !keep).onFailure { Log.w(TAG, "home lock", it) }.isSuccess
        if (keep != done) panel.setKeepsHomeLock(false)
        return done
    }

    private fun buttonsOf(id: Int): Collection<Int> = settings.value.shortcuts.firstOrNull { it.id == id }?.buttons.orEmpty()

    private fun goHome() {
        client.key(KeyEvent.KEYCODE_HOME).onFailure {
            Log.w(TAG, "home", it)
            // The helper just stopped, and the player still wants to go home.
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { app.startActivity(home) }.onFailure { e -> Log.w(TAG, "home", e) }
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
    fun run(action: ShortcutPick) {
        if (settings.value.shortcutVibration && action.action != ShortcutAction.NOTHING) vibrate(app)
        ShortcutActions.run(app, action)
    }

    companion object {
        private const val TAG = "VoimaShortcuts"

        /**
         * A short soft tick, felt as soon as the held combo fires. Accessibility usage, because Android 13 drops every
         * other usage while the system's Vibrate setting is off, and this vibration has its own switch on the Shortcuts page.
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

        /** How long the next press may wait for one the game gets first. AYN's service waits along. */
        private const val PASS_WAIT_MS = 20L

        /** Home in the quick menu's old shortcut: BTN_MODE. */
        private const val OLD_HOME = 316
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

/** What the helper has to know for the shortcuts. */
internal data class InputWants(val combos: List<HoldCombo> = emptyList(), val live: Boolean = false, val heard: Set<Int> = emptySet(), val keepLock: Boolean? = false)

/**
 * Tracks what was last sent to the helper for [HelperOwner.INPUT].
 * Resets whenever [HelperOwner.INPUT] drops out (`conn == null`) so re-acquiring the same live helper
 * connection (kept alive by Power or Lights) re-sends everything after `inputHandBack()`.
 */
internal class ShortcutSync {
    private var sentTo: Int? = null
    private var sent = InputWants()

    fun sync(
        conn: Int?,
        wants: InputWants,
        sendHeard: (Set<Int>) -> Boolean,
        sendHolds: (List<HoldCombo>) -> Boolean,
        sendLive: (Boolean) -> Boolean,
        sendKeepLock: (Boolean) -> Boolean = { true },
        keptLock: Boolean = false,
    ) {
        // An earlier helper may have died with the lock off, so then either answer is news.
        if (conn != sentTo) sent = InputWants(keepLock = if (keptLock) null else false)
        sentTo = conn
        if (conn == null) return
        // First, so a press isn't counted twice: from the app and from the gamepad.
        if (wants.heard != sent.heard && sendHeard(wants.heard)) sent = sent.copy(heard = wants.heard)
        if (wants.combos != sent.combos && sendHolds(wants.combos)) sent = sent.copy(combos = wants.combos)
        if (wants.keepLock != sent.keepLock && wants.keepLock != null && sendKeepLock(wants.keepLock)) sent = sent.copy(keepLock = wants.keepLock)
        if (wants.live != sent.live && sendLive(wants.live)) sent = sent.copy(live = wants.live)
    }
}
