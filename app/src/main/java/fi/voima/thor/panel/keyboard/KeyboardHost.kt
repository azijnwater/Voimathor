package fi.voima.thor.panel.keyboard

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.KeyguardManager
import android.content.ClipboardManager
import android.content.Context
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import fi.voima.thor.R
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.overlay.DisplaySizeWatch
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.overlay.ExtraDim
import fi.voima.thor.panel.overlay.attachPreferringPrivilegedType
import fi.voima.thor.panel.overlay.realSize
import fi.voima.thor.panel.overlay.trimHwuiMemory
import fi.voima.thor.panel.root.KeyboardRecord
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.ThorMetrics
import fi.voima.thor.panel.ui.OledPixelShift
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.onFirstPicture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Opens and closes the bottom screen's keyboard and touchpad, and decides which input method Android uses. Lives with
 * the panel service; everything but [io] runs on the main thread.
 *
 * Closed, it holds no window, thread, virtual device or connection. The player's own input method is the selected one,
 * unless they chose ours for every text field and it can open right now.
 */
class KeyboardHost internal constructor(
    private val context: Context,
    private val runtime: PanelRuntime,
    private val isTouchLocked: () -> Boolean,
    private val panelShowing: () -> Boolean,
    /** The keyboard covers the bottom screen now, so a panel under it can go. */
    private val onOpened: () -> Unit,
    private val inputMethods: InputMethodSwitch = InputMethodSwitch(context),
) {
    constructor(
        context: Context,
        runtime: PanelRuntime,
        isTouchLocked: () -> Boolean,
        panelShowing: () -> Boolean,
        onOpened: () -> Unit,
    ) : this(context, runtime, isTouchLocked, panelShowing, onOpened, InputMethodSwitch(context))

    private val main = Handler(Looper.getMainLooper())
    private val io = ThreadPoolExecutor(1, 1, IDLE_THREAD_S, TimeUnit.SECONDS, LinkedBlockingQueue(), { Thread(it, "voima-keyboard") }, ThreadPoolExecutor.DiscardPolicy())
        .apply { allowCoreThreadTimeOut(true) }
    private val startedAt = SystemClock.elapsedRealtime()

    private var view: KeyboardView? = null
        set(value) {
            field = value
            runtime.keyboardOpen.value = value != null
        }

    /** [ExtraDim] of the bottom screen, whose layer is under this window. [lowKeys] are in the app's, under the layer. */
    var extraDim: Float = 0f
        set(value) {
            field = value
            view?.let { ExtraDim.cover(it, value) }
        }

    /** The keys in the input method's own window while they show, for a field on the bottom screen. Never along with [view]. */
    private var lowKeys: KeyboardView? = null
    private val shownKeys: KeyboardView? get() = view ?: lowKeys
    private var windowManager: WindowManager? = null
    private var leaving: KeyboardView? = null
    private val sizeWatch: DisplaySizeWatch = DisplaySizeWatch(context.getSystemService(DisplayManager::class.java), Thor.BOTTOM_DISPLAY, THOR_SIZE) { w, h ->
        val v = view ?: return@DisplaySizeWatch
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return@DisplaySizeWatch
        lp.width = w
        lp.height = h
        runCatching { windowManager?.updateViewLayout(v, lp) }
    }

    /** What the link hasn't got yet, because it is still being made. */
    private var waiting = ArrayList<IntArray>()
    private var link: KeyboardLink? = null

    /** Counts openings, so that nothing from an earlier one reaches a later one. */
    private var opening = 0
    private var suggester: Suggester? = null
    private var themeJob: Job? = null
    private var byPlayer = false

    /** The player hasn't touched the bar yet, so what the top screen turns out to show may still pick the layout. */
    private var choosing = false
    private val chosen = Runnable { choosing = false }

    /** Where to go back to when the text field is done. */
    private var returnTo: KeyboardMode? = null
    private var touchLockLifted = false

    /** The player's own input method has a text field ours can't take, until it is done. */
    private var handedOver = false
    private var lentAt = 0L

    /** What [apply] last asked for. Another input method while this is true was picked by someone else. */
    @Volatile private var expectOurs = false

    /**
     * Bumped whenever anything may touch the input method selection, so an idle [apply] only caches the clean state if
     * nothing newer started while it ran.
     */
    private val imeEpoch = AtomicInteger(0)

    /** True only after an idle [apply] confirmed ours is neither selected nor enabled and nothing touched it since. */
    @Volatile private var imeCleanlyInactive = false

    private fun invalidateImeIdle() {
        imeEpoch.incrementAndGet()
        imeCleanlyInactive = false
    }

    private var cursor = 0
    private var selecting = false
    private val expectedCursors = ArrayDeque<Int>()
    private var textRequest = 0

    val isOpen: Boolean get() = view != null

    /** The touch lock on the bottom screen is lifted for as long as the keyboard is open. */
    val liftsTouchLock: Boolean get() = touchLockLifted

    /** Back closes only what the text field opened: in a game or with the touchpad it belongs to the app. */
    val takesBack: Boolean get() = isOpen && !byPlayer

    private val sink: TypingSink = object : TypingSink {
        private val connection get() = KeyboardIme.current?.currentInputConnection

        override fun commit(text: String) {
            connection?.commitText(text, 1)
            expectCursor(text.length)
        }

        override fun deleteBefore(count: Int) {
            connection?.deleteSurroundingText(count, 0)
            expectCursor(-count)
        }

        // Android handles a key event after text that was sent later, so an app that stutters would see the next letter
        // first. The key is only for where text can't do it: an app that doesn't tell where the cursor is, or one that
        // listens for Backspace in an empty field.
        override fun backspace(count: Int) {
            val c = connection
            when {
                c == null || cursor < 0 || cursor == 0 && !selecting -> KeyboardIme.current?.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                selecting -> {
                    // The text is gone and the cursor is at its start, which the app reports.
                    selecting = false
                    c.commitText("", 1)
                }
                count > 0 -> {
                    c.deleteSurroundingText(count, 0)
                    expectCursor(-count)
                }
                else -> {
                    c.deleteSurroundingTextInCodePoints(1, 0)
                    expectCursor(-1)
                }
            }
        }

        override fun enter(action: EnterAction) {
            val ime = KeyboardIme.current ?: return
            if (action != EnterAction.NEW_LINE && ime.sendDefaultEditorAction(true)) return
            if (action == EnterAction.NEW_LINE && typist.field.lines) {
                commit("\n")
            } else {
                ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
        }

        override fun textBefore(then: (String?) -> Unit) {
            val c = connection ?: return then(null)
            // The app answers this one after everything typed before it, and it may take its time.
            io.execute {
                val text = runCatching { c.getTextBeforeCursor(TEXT_BEFORE, 0)?.toString() }.getOrNull()
                main.post { if (shownKeys != null) then(text) }
            }
        }

        override fun key(scan: Int, down: Boolean) = send(KeyboardRecord.KEY, scan, if (down) 1 else 0)
    }

    private val typist: Typist = Typist(
        sink,
        initialLayout = runtime.keyboardLayout.resolve(context),
        onLayoutChange = { runtime.keyboardLayout = it },
    ) {
        shownKeys?.refresh()
        askForWords()
    }.apply {
        onEmojiUsed = { glyph -> shownKeys?.recordEmoji(glyph) }
    }

    private val touches = KeyTouches(
        typist,
        object : KeyActions {
            override fun mode(mode: KeyboardMode) {
                choosing = false
                returnTo = null
                show(mode, animate = true)
            }

            override fun close() = this@KeyboardHost.close("closed with the arrow")
            override fun key(scan: Int, down: Boolean) = send(KeyboardRecord.KEY, scan, if (down) 1 else 0)
            override fun button(button: Int, down: Boolean) = send(KeyboardRecord.BUTTON, button, if (down) 1 else 0)
            override fun cursor(step: Int) {
                KeyboardIme.current?.sendDownUpKeyEvents(if (step < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)
            }
            override fun emojiGroup(group: EmojiGroup) {
                shownKeys?.showEmojiGroup(group)
            }
        },
        object : KeyTimer {
            override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel {
                val run = Runnable(block)
                main.postDelayed(run, ms)
                return KeyTimer.Cancel { main.removeCallbacks(run) }
            }
        },
        onChange = { shownKeys?.refresh() },
    )

    private val pad = TouchpadGestures(object : PointerSink {
        override fun move(dx: Int, dy: Int) = send(KeyboardRecord.MOVE, dx, dy)
        override fun button(button: Int, down: Boolean) = touches.padButton(button, down)
        override fun wheel(horizontal: Boolean, steps: Int) {
            touches.padWheel()
            send(KeyboardRecord.WHEEL, if (horizontal) 1 else 0, steps)
        }
    })

    private val selectionObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            invalidateImeIdle()
            if (expectOurs) io.execute(::checkSelection)
        }
    }

    private var listeningClip = false
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (shownKeys != null) offerClipboard(fresh = true)
    }

    init {
        current = this
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, selectionObserver,
        )
        reconcile()
    }

    // ---- Opening and closing ----

    /** The Keyboard tile. */
    fun toggle() = if (isOpen) close("closed from the panel") else openByPlayer()

    private fun openByPlayer() {
        if (runtime.controls.state.value.displayMode != DisplayMode.DUAL) {
            runtime.emitToast(str(R.string.keyboard_needs_both_screens))
            return
        }
        // Ours stays selected with the toggle on, and still knows the last field after it is done.
        val field = KeyboardIme.current?.takeIf { it.currentInputStarted }?.currentInputEditorInfo
        if (!open(KeyboardLayouts.startMode(TextFields.of(field).takesText, false, isGame(field?.packageName)), player = true)) {
            runtime.emitToast(str(R.string.couldnt_open_the_keyboard))
        }
    }

    private fun open(mode: KeyboardMode, player: Boolean): Boolean {
        invalidateImeIdle()
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Thor.BOTTOM_DISPLAY) ?: return false
        lowKeys?.let(::onKeysGone)
        refreshTypingLayout()
        Words.recheck()
        val on = context.applicationContext.createDisplayContext(display)
        val wm = on.getSystemService(WindowManager::class.java) ?: return false
        val v = KeyboardView(on, lookOf(on, runtime.uiState.value), typist, { touches }, pad).apply {
        }
        runtime.bridge.installWindowSessionProxy()
        liftTouchLock()
        val size = realSize(display, THOR_SIZE)
        val lp = PanelOverlayHost.buildOverlayLayoutParams(size.first, size.second).apply { title = "VoimathorKeyboard" }
        ExtraDim.cover(v, extraDim)
        view = v
        windowManager = wm
        if (!attachPreferringPrivilegedType(wm, v, lp, TAG, "Keyboard")) {
            view = null
            windowManager = null
            finishLeaving()
            restoreTouchLock()
            return false
        }
        sizeWatch.start(size)
        opening++
        byPlayer = player
        choosing = player
        returnTo = null
        if (choosing) main.postDelayed(chosen, CHOOSE_MS)
        onFieldChanged(KeyboardIme.current)
        startClipboard()
        show(mode, animate = false)
        slideIn(v)
        PanelEvents.record("Keyboard", "opened ${if (player) "from the panel" else "for a text field"} as ${mode.name.lowercase()}")
        connect(opening, player)
        schedulePixelShift(0)
        followTheme(v)
        return true
    }

    private fun lookOf(on: Context, state: ThorPanelUiState) = KeyboardLook(on, state.palette, state.style, state.font)

    /** A new theme, style, font, layout or language shows at once; the keys that are down stay down. */
    private fun followTheme(v: KeyboardView, onLook: (KeyboardLook) -> Unit = {}) {
        themeJob?.cancel()
        themeJob = runtime.scope.launch {
            combine(
                runtime.uiState.distinctUntilChangedBy { Triple(it.palette, it.style, it.font) },
                Words.language,
            ) { state, _ -> state }
                .drop(1)
                .collect { state ->
                    v.look = lookOf(v.context, state).also(onLook)
                }
        }
    }

    private fun connect(number: Int, giveFocus: Boolean) {
        invalidateImeIdle()
        val conditions = conditions()
        val forFields = runtime.keyboardForTextFields
        io.execute {
            invalidateImeIdle()
            // A tap on an app on the bottom screen took the keyboard focus from the game; keys would go there.
            if (giveFocus) runtime.bridge.focusTopScreen()
            val players = inputMethods.players()
            val connection = players?.let { runtime.bridge.daemon.openKeyboard(inputMethods.ours, it) }
            val made = connection?.let { c -> KeyboardLink(c) { main.post { onLinkLost(number) } } }
            main.post {
                when {
                    number != opening || !isOpen -> made?.close(restored = true)
                    made == null -> {
                        PanelEvents.record("Keyboard", "the helper couldn't make it")
                        if (byPlayer) runtime.emitToast(str(R.string.couldnt_open_the_keyboard)) else handOver()
                        close("closed: no virtual keyboard", animate = false)
                    }
                    else -> {
                        link = made
                        waiting.forEach { made.send(it[0], it[1], it[2]) }
                        waiting.clear()
                    }
                }
            }
            if (made != null) {
                apply(KeyboardSelection.wantsOurs(true, forFields, conditions, false), keepOurs = true)
                // Ours may only have become the selected IME just now, which is when Android allows reading the clipboard.
                main.post { if (number == opening && isOpen) offerClipboard(fresh = false) }
            }
        }
    }

    /**
     * Closes it, lets go of every key and gives the player's input method back. Without [hideField] Android still wants a
     * keyboard for the field. With [panelOpens] the touch lock stays lifted: the panel puts it back when it closes.
     */
    fun close(why: String, animate: Boolean = true, hideField: Boolean = true, panelOpens: Boolean = false) {
        val v = view ?: return
        PanelEvents.record("Keyboard", why)
        v.release()
        view = null
        sizeWatch.stop()
        themeJob?.cancel()
        themeJob = null
        main.removeCallbacks(closeSoon)
        main.removeCallbacks(shiftPixels)
        returnTo = null
        choosing = false
        main.removeCallbacks(chosen)
        stopClipboard()
        typist.forget()
        suggester?.close()
        suggester = null
        // Android would show the player's own keyboard for the field as soon as it is back.
        if (hideField) KeyboardIme.current?.requestHideSelf(0)
        val ended = link
        link = null
        waiting.clear()
        ended?.send(KeyboardRecord.RELEASE_ALL)
        val forFields = runtime.keyboardForTextFields
        val wanted = wantsOurs()
        invalidateImeIdle()
        val epoch = if (!wanted && !forFields) imeEpoch.get() else -1
        io.execute {
            // Also without a link: it may still have been in the making, and then ours is selected already.
            val restored = apply(wanted, keepOurs = forFields, idleEpoch = epoch) || wanted
            ended?.close(restored)
        }
        restoreTouchLock(panelOpens)
        if (animate) slideOut(v) else detach(v)
    }

    private fun onLinkLost(number: Int) {
        if (number == opening && isOpen) close("closed: lost the virtual keyboard", animate = false)
    }

    private fun send(type: Int, a: Int, b: Int) {
        if (lowKeys != null) {
            if (type == KeyboardRecord.KEY) KeyboardIme.current?.sendKey(a, down = b == 1)
            return
        }
        val l = link
        if (l != null) l.send(type, a, b) else if (isOpen && waiting.size < WAITING_LIMIT) waiting.add(intArrayOf(type, a, b))
    }

    private fun show(mode: KeyboardMode, animate: Boolean) {
        val v = view ?: return
        if (v.mode != mode) v.release()
        v.show(mode, animate)
        askForWords()
    }

    // ---- What Android tells the input method ----

    /** Android started our input method service, so idle reconciliation must verify selection state again. */
    internal fun onImeStarted() {
        invalidateImeIdle()
    }

    /** Android wants a keyboard for a text field. False when ours can't take it, so the player's own must. */
    internal fun onKeyboardAsked(ime: KeyboardIme): Boolean {
        invalidateImeIdle()
        main.removeCallbacks(closeSoon)
        if (ime.screen == Thor.BOTTOM_DISPLAY) {
            // The window over the whole screen would cover the very field it types into.
            if (isOpen) close("closed: the text field is on the bottom screen")
            lend()
            return false
        }
        if (isOpen) {
            val now = view?.mode
            if (now != KeyboardMode.TYPE) {
                returnTo = if (choosing) KeyboardLayouts.startMode(false, false, isGame(ime.currentInputEditorInfo?.packageName)) else now
                show(KeyboardMode.TYPE, animate = true)
            }
            choosing = false
            return true
        }
        if (runtime.keyboardForTextFields && conditions().ready && open(KeyboardMode.TYPE, player = false)) return true
        lend()
        return false
    }

    /** Whether the keys can show for a field on the bottom screen. The window over the whole screen makes room for them. */
    internal fun takesBottomField(): Boolean {
        invalidateImeIdle()
        if (!runtime.keyboardForTextFields || !conditions().ready) return false
        main.removeCallbacks(closeSoon)
        if (isOpen) close("closed: the text field is on the bottom screen", hideField = false)
        return true
    }

    internal fun keysFor(ime: KeyboardIme) =
        KeyboardView(ime, lookOf(ime, runtime.uiState.value), typist, { touches }, pad, low = true)

    internal fun onKeysShown(ime: KeyboardIme, v: KeyboardView) {
        invalidateImeIdle()
        if (isOpen || lowKeys === v) return
        lowKeys = v
        Words.recheck()
        v.look = lookOf(ime, runtime.uiState.value).also(ime::colorRowBelow)
        followTheme(v, ime::colorRowBelow)
        onFieldChanged(ime)
        startClipboard()
        v.refresh()
        PanelEvents.record("Keyboard", "opened for a text field on the bottom screen" + if (ime.isFullscreenMode) ", in full screen" else "")
    }

    internal fun onKeysGone(v: KeyboardView) {
        if (lowKeys !== v) return
        v.release()
        lowKeys = null
        main.removeCallbacks(fieldGone)
        themeJob?.cancel()
        themeJob = null
        stopClipboard()
        typist.forget()
        suggester?.close()
        suggester = null
    }

    /** The player's own input method takes this field, and ours comes back when it is done. */
    private fun lend() {
        invalidateImeIdle()
        expectOurs = false
        handedOver = true
        lentAt = SystemClock.uptimeMillis()
        main.removeCallbacks(checkLentField)
        main.postDelayed(checkLentField, FIELD_CHECK_MS)
    }

    /** The field is done, or the app put its keyboard away. */
    internal fun onKeyboardDone() {
        if (!isOpen) return
        // An app that moves from one field to the next often asks again at once.
        main.removeCallbacks(closeSoon)
        main.postDelayed(closeSoon, CLOSE_AFTER_MS)
    }

    private val closeSoon = Runnable {
        if (!byPlayer) {
            close("closed: the text field is done")
        } else {
            returnTo?.let { show(it, animate = true) }
            returnTo = null
        }
    }

    /** With [restarting] it is the same field, and the app set its text: some do that after each letter. */
    internal fun onFieldChanged(ime: KeyboardIme?, restarting: Boolean = false) {
        if (shownKeys == null) return
        main.removeCallbacks(fieldGone)
        val info = ime?.currentInputEditorInfo?.takeIf { ime.currentInputStarted }
        if (info == null) {
            // A field that restarts goes for a moment too.
            main.postDelayed(fieldGone, FIELD_GONE_MS)
            return
        }
        refreshTypingLayout()
        val field = TextFields.of(info)
        cursor = info.initialSelEnd
        selecting = info.initialSelStart != info.initialSelEnd
        expectedCursors.clear()
        textRequest++
        val before = if (field.secret) "" else info.getInitialTextBeforeCursor(TEXT_BEFORE, 0)?.toString().orEmpty()
        val after = if (field.secret) "" else info.getInitialTextAfterCursor(1, 0)?.toString().orEmpty()
        if (field == typist.field && field.takesText && (restarting || touches.active)) typist.textBefore(before, after) else typist.start(field, before, after)
        if (!restarting && field.takesText) offerClipboard(fresh = false)
        if (choosing && byPlayer) show(KeyboardLayouts.startMode(field.takesText, false, isGame(info.packageName)), animate = false)
    }

    private fun startClipboard() {
        if (listeningClip) return
        runCatching {
            context.getSystemService(ClipboardManager::class.java)?.addPrimaryClipChangedListener(clipListener)
            listeningClip = true
        }
    }

    private fun stopClipboard() {
        if (!listeningClip) return
        listeningClip = false
        runCatching { context.getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(clipListener) }
    }

    private fun offerClipboard(fresh: Boolean) {
        if (shownKeys == null || !typist.field.takesText) return
        typist.offerPaste(ClipboardClip.read(KeyboardIme.current ?: context), fresh)
    }

    private val fieldGone = Runnable { typist.start(TextFieldInfo(), "") }

    internal fun onCursorMoved(start: Int, end: Int) {
        if (shownKeys == null) return
        selecting = start != end
        if (typist.field.secret) {
            cursor = end
            return
        }
        if (start == end && end in expectedCursors) {
            while (expectedCursors.removeFirst() != end) Unit
            return
        }
        if (start == end && end == cursor) return
        cursor = end
        expectedCursors.clear()
        val number = ++textRequest
        val connection = KeyboardIme.current?.currentInputConnection ?: return
        // The app answers this one, and it may take its time.
        io.execute {
            val text = runCatching { connection.getTextBeforeCursor(TEXT_BEFORE, 0)?.toString() }.getOrNull() ?: return@execute
            val after = runCatching { connection.getTextAfterCursor(1, 0)?.toString() }.getOrNull().orEmpty()
            main.post { if (number == textRequest && shownKeys != null) typist.textBefore(text, after) }
        }
    }

    private fun expectCursor(by: Int) {
        // Typing over selected text ends the selection.
        selecting = false
        if (cursor < 0) return
        cursor = maxOf(0, cursor + by)
        expectedCursors.addLast(cursor)
        if (expectedCursors.size > EXPECTED_LIMIT) expectedCursors.removeFirst()
    }

    internal fun refreshTypingLayout() = typist.useLayout(runtime.keyboardLayout.resolve(context))

    private fun askForWords() {
        if (shownKeys?.mode != KeyboardMode.TYPE || !typist.field.suggest) return
        val layout = typist.typingLayout
        suggester?.takeUnless { it.layout == layout }?.let {
            it.close()
            suggester = null
        }
        val word = if (typist.insideWord) "" else typist.word
        if (word.isEmpty() && suggester == null) return
        val s = suggester ?: Suggester(context, layout) { w, words ->
            if (shownKeys != null && typist.typingLayout == layout) typist.suggest(w, words)
        }.also { suggester = it }
        s.ask(word)
    }

    // ---- Which input method Android uses ----

    private fun conditions(): KeyboardSelection.Conditions {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val secure = keyguard?.isDeviceSecure == true
        return KeyboardSelection.Conditions(
            setupDone = DirectBootOnboarding.isDone(context),
            panelInUse = runtime.takesOverStock,
            helperConnected = runtime.bridge.isDaemonConnected,
            unlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked != false && !(secure && keyguard?.isKeyguardLocked == true),
            // Without a PIN or password no text field waits behind the lock screen, and ours can stay selected.
            screenOn = !secure || context.getSystemService(PowerManager::class.java)?.isInteractive != false,
            bothScreens = runtime.controls.state.value.displayMode == DisplayMode.DUAL,
            displaysOff = runtime.displaysOff.value,
        )
    }

    private fun wantsOurs(): Boolean =
        isOpen || (runtime.keyboardForTextFields && !handedOver && KeyboardSelection.wantsOurs(false, true, conditions(), false))

    /** Call after anything in [conditions] or the setting changed. */
    fun reconcile() {
        val keep = runtime.keyboardForTextFields
        val open = isOpen
        if (!open && !keep && !expectOurs && imeCleanlyInactive) return
        val wanted = if (open) true else if (!keep || handedOver) false else KeyboardSelection.wantsOurs(false, true, conditions(), false)
        val epoch = if (!wanted && !keep && !open) imeEpoch.get() else {
            invalidateImeIdle()
            -1
        }
        io.execute {
            if (!wanted && !keep && !expectOurs && imeCleanlyInactive && imeEpoch.get() == epoch) return@execute
            // The player is typing with their own. Taking the field from it now would close it under their fingers.
            if (wanted && !open && inputMethods.selected() != inputMethods.ours && keyboardShowing()) main.post(::lend) else apply(wanted, keep, idleEpoch = epoch)
        }
    }

    /** Whether Android shows a keyboard now. False when that can't be read. */
    private fun keyboardShowing(): Boolean =
        runtime.bridge.runShellCommand("dumpsys input_method | grep -c mInputShown=true").getOrNull()?.trim().let { it != null && it != "0" }

    /** True when the player's own input method is the selected one afterwards. */
    private fun apply(ours: Boolean, keepOurs: Boolean, idleEpoch: Int = -1): Boolean {
        expectOurs = false
        if (!ours) {
            if (keepOurs || idleEpoch < 0) invalidateImeIdle()
            val restored = inputMethods.usePlayers(keepOurs)
            if (!keepOurs && idleEpoch >= 0 && inputMethods.cleanlyInactive && imeEpoch.get() == idleEpoch && !expectOurs) {
                imeCleanlyInactive = true
            }
            return restored
        }
        invalidateImeIdle()
        expectOurs = inputMethods.useOurs()
        return !expectOurs
    }

    /** The screen goes dark or the Thor shuts down with ours selected: the next text field may be the lock screen's. */
    fun beforeShutdown() {
        close("closed: shutting down", animate = false)
        invalidateImeIdle()
        expectOurs = false
        inputMethods.usePlayers(keepOurs = true)
    }

    /**
     * Someone picked another input method while ours was selected. That choice wins: it becomes the player's own, and
     * ours no longer opens for text fields. Right after a start the daemon may still be putting theirs back.
     */
    private fun checkSelection() {
        val now = inputMethods.selected()
        if (!expectOurs || now == inputMethods.ours || now.isNullOrBlank()) return
        if (SystemClock.elapsedRealtime() - startedAt < SETTLE_MS) {
            main.postDelayed(::reconcile, SETTLE_MS)
            return
        }
        expectOurs = false
        inputMethods.remember(now)
        main.post {
            if (!runtime.keyboardForTextFields) return@post
            PanelEvents.record("Keyboard", "another input method was picked; no longer opens for text fields")
            runtime.keyboardForTextFields = false
        }
    }

    private fun handOver() {
        lend()
        KeyboardIme.current?.handOver()
    }

    /** Only Android knows when the player's own keyboard is done with a field, and asking takes a root process. */
    private val checkLentField = object : Runnable {
        override fun run() {
            if (!handedOver) return
            // Ours can't open for the next field either. Once it can, [reconcile] asks.
            if (!runtime.keyboardForTextFields || !isOpen && !conditions().ready) {
                handedOver = false
                reconcile()
                return
            }
            val again = this
            io.execute {
                val showing = keyboardShowing()
                main.post {
                    if (!showing || !runtime.keyboardForTextFields) {
                        handedOver = false
                        reconcile()
                    } else {
                        val lent = SystemClock.uptimeMillis() - lentAt
                        main.postDelayed(again, if (lent < LONG_FIELD_MS) FIELD_CHECK_MS else LONG_FIELD_CHECK_MS)
                    }
                }
            }
        }
    }

    private fun isGame(pkg: String?): Boolean =
        pkg != null && runCatching { pkg in VoimaPower.of(context).store.value.games }.getOrDefault(false)

    // ---- Window ----

    private fun slideIn(v: KeyboardView) {
        // Opened again while the last one slides away: it goes on from there, and that one stays until this one is drawn.
        val before = leaving
        before?.animate()?.setListener(null)?.cancel()
        v.translationY = before?.translationY ?: (ThorMetrics.THOR_BOTTOM_HEIGHT_PX * PanelOverlayHost.SLIDE_FRACTION)
        v.alpha = before?.alpha ?: 0f
        v.onFirstPicture {
            finishLeaving()
            if (view !== v) return@onFirstPicture
            v.animate().translationY(0f).alpha(1f).setDuration(PanelOverlayHost.TRANSITION_DURATION_MS)
                .setInterpolator(DecelerateInterpolator()).withLayer()
                .withEndAction { if (view === v) onOpened() }
                .start()
        }
    }

    private fun slideOut(v: KeyboardView) {
        finishLeaving()
        leaving = v
        v.animate().translationY(ThorMetrics.THOR_BOTTOM_HEIGHT_PX * PanelOverlayHost.SLIDE_FRACTION).alpha(0f)
            .setDuration(PanelOverlayHost.TRANSITION_DURATION_MS).setInterpolator(AccelerateInterpolator()).withLayer()
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = finishLeaving()
            })
            .start()
    }

    private fun finishLeaving() {
        val v = leaving ?: return
        leaving = null
        v.animate().setListener(null).cancel()
        detach(v)
    }

    private fun detach(v: KeyboardView) {
        runCatching { v.context.getSystemService(WindowManager::class.java)?.removeViewImmediate(v) }
        if (!isOpen && !panelShowing()) trimHwuiMemory()
    }

    private var shiftStep = 0
    private val shiftPixels = Runnable { schedulePixelShift(shiftStep + 1) }

    private fun schedulePixelShift(step: Int) {
        val v = view ?: return
        shiftStep = step
        main.removeCallbacks(shiftPixels)
        if (!runtime.oledPixelShift) return
        if (step > 0) {
            val density = v.resources.displayMetrics.density
            val to = OledPixelShift.ORBIT[step % OledPixelShift.ORBIT.size]
            v.animate().translationX(to.xDp * density).translationY(to.yDp * density)
                .setDuration(OledPixelShift.TRANSITION_DURATION_MS.toLong()).start()
        }
        main.postDelayed(shiftPixels, OledPixelShift.STEP_INTERVAL_MS)
    }

    private fun liftTouchLock() {
        if (!isTouchLocked()) return
        touchLockLifted = true
        runtime.controls.touchLockBypassActive = true
        io.execute { runtime.bridge.setSystemProperty(ThorSystemControls.PROP_TEMP_DISABLED_TOUCH, ThorSystemControls.TOUCH_ENABLE_BOTH) }
    }

    private fun restoreTouchLock(panelOpens: Boolean = false) {
        if (!touchLockLifted) return
        touchLockLifted = false
        // An open panel lifted it too and puts it back itself. Its writes come from another thread, so one from here could come last.
        if (panelOpens || panelShowing()) return
        runtime.controls.touchLockBypassActive = false
        if (!isTouchLocked()) return
        io.execute { runtime.bridge.setSystemProperty(ThorSystemControls.PROP_TEMP_DISABLED_TOUCH, ThorSystemControls.TOUCH_DISABLE_BOTTOM) }
    }

    fun destroy() {
        close("closed: the panel service stopped", animate = false)
        lowKeys?.let(::onKeysGone)
        stopClipboard()
        finishLeaving()
        main.removeCallbacks(checkLentField)
        context.contentResolver.unregisterContentObserver(selectionObserver)
        if (current === this) current = null
        invalidateImeIdle()
        // Without this service ours can't open.
        io.execute { apply(ours = false, keepOurs = false) }
        io.shutdown()
    }

    companion object {
        private const val TAG = "KeyboardHost"
        private val THOR_SIZE = ThorMetrics.THOR_BOTTOM_WIDTH_PX to ThorMetrics.THOR_BOTTOM_HEIGHT_PX
        private const val IDLE_THREAD_S = 5L
        private const val WAITING_LIMIT = 200
        private const val CHOOSE_MS = 500L
        private const val CLOSE_AFTER_MS = 90L
        private const val FIELD_GONE_MS = 120L
        private const val FIELD_CHECK_MS = 2_000L

        /** A keyboard that has been up this long most likely stays a while. */
        private const val LONG_FIELD_MS = 60_000L
        private const val LONG_FIELD_CHECK_MS = 5_000L
        private const val SETTLE_MS = 10_000L
        private const val TEXT_BEFORE = Typist.KEEP
        private const val EXPECTED_LIMIT = 64

        /** The panel service's own; null while it doesn't run. */
        @Volatile var current: KeyboardHost? = null
            private set
    }
}
