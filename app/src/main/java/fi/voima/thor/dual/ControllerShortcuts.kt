package fi.voima.thor.dual

import fi.voima.thor.core.Feature
import fi.voima.thor.BuildConfig
import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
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
import fi.voima.thor.panel.keyboard.KeyboardHost
import fi.voima.thor.panel.model.GateRules
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.gyro.GyroHoldButton
import fi.voima.thor.power.helper.TwoWayPresses
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.power.overlay.Notices
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ControllerShortcut
import fi.voima.thor.replay.ReplaySettings
import java.util.concurrent.Callable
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Whether the controller shortcuts can work right now, for the Shortcuts page. */
sealed interface ShortcutsStatus {
    /** No shortcut and no Home app is set and nothing is being recorded, so the helper isn't needed. */
    data object Idle : ShortcutsStatus
    data object Starting : ShortcutsStatus
    data object Ready : ShortcutsStatus
    data class Unavailable(val message: String) : ShortcutsStatus
}

/**
 * Runs the controller shortcuts: holds the root helper as [HelperOwner.INPUT] while a shortcut is set (or a binding is
 * being recorded), has it time the combos, and runs each shortcut's action when its combo fires. The helper reads
 * the buttons on blocked threads and ticks only while a bound combo is held, so a set shortcut costs nothing at rest,
 * and it needs neither Manage power nor Manage lights. A picked Home app holds the helper too: [HomeButton] asks it which
 * screen is in use.
 */
class ControllerShortcuts @androidx.annotation.VisibleForTesting internal constructor(
    private val app: Context,
    private val supported: Boolean,
    private val client: HelperClient = HelperClient.of(app),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings = ReplaySettings.get(app)
    /** Helper calls block, so they run here, in order. */
    private val loop = Executors.newSingleThreadExecutor { r -> Thread(r, "voima-shortcuts").apply { isDaemon = true } }

    private val recording = MutableStateFlow(false)
    private val _pressed = MutableStateFlow<List<Int>>(emptyList())

    /** The bindable buttons held now, while [record] is on. */
    val pressed: StateFlow<List<Int>> = _pressed.asStateFlow()

    private val panel = PanelRuntime.get(app)

    /**
     * The app in front has the other controller layout, so the buttons a shortcut was made with send each other's codes. The
     * shortcuts stay on the same buttons.
     */
    private val swapped = if (supported) VoimaPower.of(app).ownButtons.map { it != null }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, false)
    else MutableStateFlow(false)
    private val allShortcuts = combine(settings.state, swapped) { s, other -> onOwnButtons(s.shortcuts, other) }.distinctUntilChanged()
    private val playing = MutableStateFlow(false)
    private val shortcuts = combine(allShortcuts, playing) { all, plays -> if (plays) all.filterNot(::onlyPlayButtons) else all }.distinctUntilChanged()

    /** Presses the app passes to the game, apart from [loop] so a slow action doesn't hold them up. */
    private val pad = Executors.newSingleThreadExecutor { r -> Thread(r, "voima-pad").apply { isDaemon = true } }

    // The kernel takes a press of a key the gamepad doesn't have and drops it, so Home is asked for first. Back is, too, by the gate.
    private val padPasses = PadPasses({ code, down ->
        (code != CaptureShortcuts.KEY_HOME || client.canPass(code).getOrDefault(false)) &&
            client.pass(code, down).onFailure { Log.w(TAG, "pass", it) }.isSuccess
    }) { key ->
        if (client.key(key).isFailure) panel.bridge.runShellCommand("input keyevent $key").onFailure { Log.w(TAG, "key $key", it) }
    }
    /** Per-button deadline until which an eagerly fired RECENT_APPS click is suppressed because a second press arrived. */
    private val suppressedEagerUntil = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    /** What opened recent apps without waiting for a second press. Only their own second press takes it back. */
    @Volatile private var eagerButtons = emptySet<Int>()

    /** Apart from [loop], so a call that hangs there doesn't hold up Home. */
    private val home = Executors.newSingleThreadExecutor { r -> Thread(r, "voima-home").apply { isDaemon = true } }
    private val homeButton = HomeButton(app, { askForHome(client::focusedDisplay) }, { askForHome { client.key(KeyEvent.KEYCODE_HOME) } })
    private val homePicked = panel.prefs.revision.map { panel.homeAppPicked }.distinctUntilChanged()

    /** The shortcuts keep to the Thor's Home Lock themselves only when every press of Home is theirs. */
    private val keepsLock = combine(shortcuts, panel.homeNeedsTwo) { s, two -> two && !CaptureShortcuts.leavesHome(s) }.distinctUntilChanged()
    private val combos = combine(shortcuts, panel.homeNeedsTwo) { s, two -> CaptureShortcuts.combos(s, two) }.distinctUntilChanged()
    // Asked of all of them, so the helper doesn't stop and start again around a round of archery.
    private val wanted = combine(allShortcuts, panel.homeNeedsTwo, recording, homePicked) { s, two, r, h ->
        supported && (CaptureShortcuts.combos(s, two).isNotEmpty() || r || h)
    }.distinctUntilChanged()

    /** Counts the input devices that were added while the helper reads the buttons. It has to open a new gamepad itself. */
    private val devicesAdded = MutableStateFlow(0)
    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = devicesAdded.update { it + 1 }
        override fun onInputDeviceRemoved(deviceId: Int) = Unit
        override fun onInputDeviceChanged(deviceId: Int) = Unit
    }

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
            val devices = app.getSystemService(InputManager::class.java)
            val main = Handler(Looper.getMainLooper())
            wanted.collect { if (it) devices?.registerInputDeviceListener(deviceListener, main) else devices?.unregisterInputDeviceListener(deviceListener) }
        }
        scope.launch {
            // What each new helper is told: the combos (none while recording, so recording fires nothing), the live report and
            // the buttons that come from the app.
            val sync = ShortcutSync()
            combine(combos, recording, panel.heardButtons, client.status(HelperOwner.INPUT), keepsLock) { c, r, h, s, keeps ->
                // Only while the app hears of Home: a press nobody keeps would go home at once with AYN's lock off.
                val keepLock = keeps && CaptureShortcuts.KEY_HOME in h && c.any { CaptureShortcuts.KEY_HOME in it.codes }
                (s as? HelperStatus.Up)?.connection to InputWants(if (r) emptyList() else c, r, h, keepLock)
            }.combine(devicesAdded) { (conn, wants), added -> conn to wants.copy(devices = added) }
                .combine(swapped) { (conn, wants), other -> conn to wants.copy(swapped = other) }.distinctUntilChanged().collect { (conn, wants) ->
                loop.execute {
                    sync.sync(
                        conn = conn,
                        wants = wants,
                        sendHeard = { client.heard(it.heard, it.swapped).onFailure { e -> Log.w(TAG, "heard", e) }.isSuccess },
                        sendHolds = { client.holds(it).onFailure { e -> Log.w(TAG, "holds", e) }.isSuccess },
                        sendLive = { client.live(it).onFailure { e -> Log.w(TAG, "live", e) }.isSuccess },
                        sendKeepLock = ::keepHomeLock,
                        keptLock = panel.keepsHomeLock.value,
                    )
                    val back = CaptureShortcuts.KEY_BACK in wants.heard
                    panel.buttonGate.canReturnBack = conn != null && back && client.canPass(CaptureShortcuts.KEY_BACK).getOrDefault(false)
                    panel.buttonGate.canReturnPad = conn != null && client.canPass(fi.voima.thor.power.device.InputDeviceList.BTN_SOUTH).getOrDefault(false)
                    if (BuildConfig.DEBUG && conn != null) Log.d(TwoWayPresses.TAG, "service takes Back: $back, can be given back: ${panel.buttonGate.canReturnBack}, pad: ${panel.buttonGate.canReturnPad}")
                    if (conn != null) pad.execute(padPasses::letGo)
                }
            }
        }
        scope.launch {
            combine(shortcuts, panel.homeNeedsTwo, recording, status, homePicked) { s, two, r, now, picked ->
                gateRules(now, s, two, r, picked)
            }.distinctUntilChanged().collect {
                panel.buttonGate.rules = it
                panel.wantedButtons.value = it.heard
            }
        }
        panel.buttonGate.report = { code, down ->
            val at = System.nanoTime() / 1_000_000
            pad.execute { client.press(code, down, at).onFailure { Log.w(TAG, "press", it) } }
        }
        panel.buttonGate.onDown = { code, secondPress, heldCount ->
            when {
                secondPress -> {
                    suppressedEagerUntil[code] = android.os.SystemClock.elapsedRealtime() + EAGER_SUPPRESS_MS
                    secondPress(setOf(code))
                }
                heldCount > 1 -> panel.recentApps.cancelPrewarm()
                !panel.recentApps.isOpen.value -> {
                    val own = onOwnButtons(settings.value.shortcuts, swapped.value)
                    val opensRecents = own.any {
                        it.press == ButtonPress.CLICK &&
                            it.action.action == ShortcutAction.RECENT_APPS &&
                            it.buttons.size == 1 &&
                            code in it.buttons
                    }
                    if (opensRecents && !(playing.value && code in PLAY_BUTTONS)) panel.recentApps.buttonDown()
                }
            }
        }
        panel.buttonGate.pass = { code, down, soon ->
            // Another app answers it, and would open under the recent apps screen.
            if (code == CaptureShortcuts.KEY_HOME && down) panel.recentApps.dismiss()
            val passed = pad.submit { padPasses.pass(code, down) }
            if (soon) runCatching { passed.get(PASS_WAIT_MS, TimeUnit.MILLISECONDS) }
        }
        if (BuildConfig.DEBUG) panel.buttonGate.trace = { Log.d(TwoWayPresses.TAG, it) }
        panel.buttonGate.goHome = { home.execute(homeButton::press) }
        // With AYN's lock still on, AYN's own message shows.
        panel.buttonGate.askAgain = { if (panel.keepsHomeLock.value) Notices.show(app, str(R.string.press_home_again)) }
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
                        val buttons = buttonsOf(p.id).toSet()
                        if (CaptureShortcuts.KEY_AYN in buttons) panel.onAynButtonClaimed?.invoke()
                        panel.buttonGate.began(buttons)
                    }
                    is HelperPush.Held -> {
                        // What is left to other apps is the gate's to give on.
                        val shortcut = settings.value.shortcuts.firstOrNull { it.id == p.id }
                        val btns = buttonsOf(p.id)
                        val types = KeyboardHost.current?.typesWith(btns) == true
                        if (shortcut != null && shortcut.action.action != ShortcutAction.LEAVE && !types) {
                            if (shortcut.press == ButtonPress.CLICK && shortcut.action.action == ShortcutAction.RECENT_APPS) {
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (btns.any { (suppressedEagerUntil[it] ?: 0L) > now }) {
                                    panel.recentApps.cancelPrewarm()
                                } else {
                                    panel.buttonGate.claim(btns)
                                    val hasTwice = settings.value.shortcuts.any {
                                        it.press == ButtonPress.TWICE && it.buttons == shortcut.buttons
                                    }
                                    if (settings.value.shortcutVibration) vibrate(app)
                                    eagerButtons = if (hasTwice) btns.toSet() else emptySet()
                                    panel.openRecents(eager = hasTwice)
                                }
                            } else {
                                if (shortcut.press == ButtonPress.TWICE) secondPress(btns)
                                else panel.recentApps.cancelPrewarm()
                                panel.buttonGate.claim(btns)
                                fire(p.id)
                            }
                        }
                    }
                    is HelperPush.Pressed -> if (recording.value) {
                        if (CaptureShortcuts.KEY_AYN in p.codes) panel.onAynButtonClaimed?.invoke()
                        _pressed.value = p.codes.filter { it in CaptureShortcuts.BUTTONS }.map { if (swapped.value) CaptureShortcuts.swapped(it) else it }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun secondPress(buttons: Collection<Int>) =
        if (buttons.any { it in eagerButtons }) panel.recentApps.cancelEager() else panel.recentApps.cancelPrewarm()

    /** Said before AYN's setting goes off, so that isn't taken for the player's choice. */
    private fun keepHomeLock(keep: Boolean): Boolean {
        // The Home lock tile switched it off: then it stays off.
        val left = !keep && !panel.keepsHomeLock.value
        if (keep) panel.setKeepsHomeLock(true)
        val done = client.homeLock(if (left) null else !keep).onFailure { Log.w(TAG, "home lock", it) }.isSuccess
        if (keep != done) panel.setKeepsHomeLock(false)
        return done
    }

    private fun buttonsOf(id: Int): Collection<Int> = onOwnButtons(settings.value.shortcuts, swapped.value).firstOrNull { it.id == id }?.buttons.orEmpty()

    /** A helper that hangs must not hold up Home, which then opens without it. */
    private fun <T> askForHome(request: () -> Result<T>): Result<T> {
        val asked = pad.submit(Callable { request().getOrThrow() })
        return runCatching { asked.get(HOME_WAIT_MS, TimeUnit.MILLISECONDS) }.onFailure { asked.cancel(false) }
    }

    /** Starts or stops reporting held buttons for a binding; shortcuts don't fire meanwhile. */
    fun record(on: Boolean) {
        _pressed.value = emptyList()
        recording.value = on
    }

    /** While the player shoots under Test gyro, a shortcut on only the buttons for that stays quiet. One with Home, Back, AYN, Start or Select still runs. */
    fun play(on: Boolean) {
        playing.value = on
    }

    /** Asks for the helper again after it gave up (root denied, or it kept failing). */
    fun retry() {
        if (supported && (recording.value || CaptureShortcuts.anyRuns(settings.value.shortcuts) || panel.homeAppPicked)) client.start(HelperOwner.INPUT)
    }

    private fun fire(id: Int) {
        if (recording.value) return
        val shortcut = settings.value.shortcuts.firstOrNull { it.id == id } ?: return
        if (playing.value && onlyPlayButtons(shortcut)) return
        run(shortcut.action)
    }

    /** What a fired shortcut does: vibrate first, so it is felt at the hold, then the action. Public for the debug driver. */
    fun run(action: ShortcutPick) {
        if (settings.value.shortcutVibration && action.action.runs) vibrate(app)
        ShortcutActions.run(app, action)
    }

    companion object {
        private const val TAG = "VoimaShortcuts"
        private const val EAGER_SUPPRESS_MS = 300L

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

        /** How long Home waits for each answer of the helper, before the app opens the Thor's own home itself. */
        private const val HOME_WAIT_MS = 500L

        /** Home in the quick menu's old shortcut: BTN_MODE. */
        private const val OLD_HOME = 316
        private const val VIBRATION_SCALE = 0.6f
        private const val VIBRATION_MS = 25L
        private const val VIBRATION_AMPLITUDE = 110
        @Volatile private var instance: ControllerShortcuts? = null

        /** The app's one instance; the first call starts it. */
        fun get(context: Context): ControllerShortcuts = instance ?: synchronized(this) {
            instance ?: ControllerShortcuts(context.applicationContext, Thor.supported() && Thor.has(Feature.SHORTCUTS)).also { instance = it }
        }

        /** Test seam: the UI as on a Thor. No helper starts while no shortcut is set and nothing records. */
        @androidx.annotation.VisibleForTesting
        fun installForTest(context: Context, supported: Boolean = true) {
            instance = ControllerShortcuts(context.applicationContext, supported)
        }
    }
}

/**
 * Presses that the app gives to the game or app after all, all on one thread. When the gamepad can't be written, Back goes as an
 * Android key, so it isn't lost, and so does Home. A release that failed is kept for the next helper, so no button stays down.
 */
internal class PadPasses(private val write: (code: Int, down: Boolean) -> Boolean, private val pressKey: (keyCode: Int) -> Unit) {
    private val down = mutableSetOf<Int>()
    private val owed = mutableSetOf<Int>()

    fun pass(code: Int, press: Boolean) {
        val done = write(code, press)
        owed -= code
        when {
            press && done -> down += code
            press -> KEYS[code]?.let(pressKey)
            done -> down -= code
            code in down -> owed += code
        }
    }

    /** A helper is there: lets go of what the last one couldn't. */
    fun letGo() = owed.toList().forEach { pass(it, press = false) }

    private companion object {
        val KEYS = mapOf(
            CaptureShortcuts.KEY_BACK to KeyEvent.KEYCODE_BACK,
            CaptureShortcuts.KEY_HOME to KeyEvent.KEYCODE_HOME,
            314 to KeyEvent.KEYCODE_BUTTON_SELECT,
            315 to KeyEvent.KEYCODE_BUTTON_START,
        )
    }
}

/** [shortcuts] with the codes their buttons send now. [swapped]: the app in front has the other controller layout. */
internal fun onOwnButtons(shortcuts: List<ControllerShortcut>, swapped: Boolean): List<ControllerShortcut> =
    if (swapped) shortcuts.map { s -> s.copy(buttons = s.buttons.mapTo(mutableSetOf(), CaptureShortcuts::swapped)) } else shortcuts

/** Without the helper no shortcut runs and no Home app opens, so every press is left to the system and the game. */
internal fun gateRules(status: ShortcutsStatus, shortcuts: List<ControllerShortcut>, homeNeedsTwo: Boolean, recording: Boolean, homePicked: Boolean): GateRules {
    val homeLeft = CaptureShortcuts.homeLeft(shortcuts, homeNeedsTwo)
    if (status != ShortcutsStatus.Ready) return GateRules(homeLeft = homeLeft)
    return GateRules(CaptureShortcuts.gated(shortcuts, homeNeedsTwo), homeNeedsTwo, recording, homePicked, homeLeft)
}

/** What the helper has to know for the shortcuts. It looks for new gamepads when it gets the combos, so a new [devices] sends them again. */
internal data class InputWants(
    val combos: List<HoldCombo> = emptyList(),
    val live: Boolean = false,
    val heard: Set<Int> = emptySet(),
    val keepLock: Boolean? = false,
    val devices: Int = 0,
    /** The app in front has the other controller layout. */
    val swapped: Boolean = false,
)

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
        sendHeard: (InputWants) -> Boolean,
        sendHolds: (List<HoldCombo>) -> Boolean,
        sendLive: (Boolean) -> Boolean,
        sendKeepLock: (Boolean) -> Boolean = { true },
        keptLock: Boolean = false,
    ) {
        // An earlier helper may have died with the lock off, so then either answer is news.
        if (conn != sentTo) sent = InputWants(keepLock = if (keptLock) null else false, devices = wants.devices)
        sentTo = conn
        if (conn == null) return
        // First, so a press isn't counted twice: from the app and from the gamepad.
        if ((wants.heard != sent.heard || wants.swapped != sent.swapped) && sendHeard(wants)) sent = sent.copy(heard = wants.heard, swapped = wants.swapped)
        if ((wants.combos != sent.combos || wants.devices != sent.devices) && sendHolds(wants.combos)) sent = sent.copy(combos = wants.combos, devices = wants.devices)
        if (wants.keepLock != sent.keepLock && wants.keepLock != null && sendKeepLock(wants.keepLock)) sent = sent.copy(keepLock = wants.keepLock)
        if (wants.live != sent.live && sendLive(wants.live)) sent = sent.copy(live = wants.live)
    }
}

/** The triggers, shoulder buttons and sticks: what Test gyro is played with. */
private val PLAY_BUTTONS = GyroHoldButton.entries.mapTo(mutableSetOf()) { it.code }

internal fun onlyPlayButtons(shortcut: ControllerShortcut): Boolean = PLAY_BUTTONS.containsAll(shortcut.buttons)
