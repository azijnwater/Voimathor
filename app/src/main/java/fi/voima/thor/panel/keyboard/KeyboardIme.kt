package fi.voima.thor.panel.keyboard

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.ResultReceiver
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import fi.voima.thor.core.Thor

/**
 * Lets the bottom screen's keyboard put text into the field on the top screen. For that it draws nothing: Android asks it
 * for a keyboard and hears when the field is done, and [KeyboardHost] opens and closes the real one. A field on the bottom
 * screen gets the keys in the input method's own window, so Android moves the app out from under them. Where neither can
 * open, it hands the field to the player's own input method.
 */
class KeyboardIme : InputMethodService() {
    /** The field that asked last is on the bottom screen, and ours takes it. */
    private var showsKeys = false
    private var keys: KeyboardView? = null
    private var keysOf: KeyboardHost? = null
    private var metaState = 0
    private var decidesFullscreen = false
    private var upright: Pair<Resources, Resources>? = null

    override fun onCreate() {
        super.onCreate()
        current = this
        KeyboardHost.current?.onImeStarted()
    }

    override fun onDestroy() {
        putKeysAway()
        if (current === this) {
            current = null
            KeyboardHost.current?.onFieldChanged(null)
        }
        super.onDestroy()
    }

    override fun onCreateInputMethodInterface(): AbstractInputMethodImpl = object : InputMethodImpl() {
        override fun showSoftInput(flags: Int, resultReceiver: ResultReceiver?) {
            val host = KeyboardHost.current
            // With a physical keyboard connected, Android's own setting may say that nothing should open.
            val wanted = host?.isOpen == true || super@KeyboardIme.onEvaluateInputViewShown()
            showsKeys = wanted && screen == Thor.BOTTOM_DISPLAY && host?.takesBottomField() == true
            super.showSoftInput(flags, resultReceiver)
            if (!wanted || showsKeys) return
            if (host == null || !host.onKeyboardAsked(this@KeyboardIme)) handOver()
        }

        override fun hideSoftInput(flags: Int, resultReceiver: ResultReceiver?) {
            super.hideSoftInput(flags, resultReceiver)
            KeyboardHost.current?.onKeyboardDone()
        }
    }

    /** The field stays focused, so Android shows the player's own keyboard for it at once. */
    fun handOver() {
        val players = InputMethodSwitch(this).players() ?: return
        runCatching { switchInputMethod(players) }
    }

    /** The screen the field is on: Android moves an input method to the screen of the app it types into. */
    val screen: Int get() = runCatching { display?.displayId }.getOrNull() ?: 0

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        KeyboardHost.current?.onFieldChanged(this, restarting)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val host = KeyboardHost.current ?: return
        val v = keys?.takeIf { keysOf === host } ?: host.keysFor(this).also {
            keys = it
            keysOf = host
            setInputView(it)
        }
        host.onKeysShown(this, v)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        putKeysAway()
    }

    /** Android's own row under the keys, with the arrow that closes them. */
    fun colorRowBelow(look: KeyboardLook) {
        val w = window?.window ?: return
        w.isNavigationBarContrastEnforced = false
        w.navigationBarColor = look.background
        val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        w.insetsController?.setSystemBarsAppearance(if (Color.luminance(look.background) > 0.5f) light else 0, light)
    }

    private fun putKeysAway() {
        metaState = 0
        keys?.let { keysOf?.onKeysGone(it) }
    }

    /** A key for the app on the bottom screen. The virtual keyboard's would go to the screen that has the focus. */
    fun sendKey(scan: Int, down: Boolean) {
        val code = KeyCodes.of(scan) ?: return
        val meta = when (scan) {
            Scan.CTRL -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            Scan.SHIFT -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            Scan.ALT -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
            else -> 0
        }
        metaState = if (down) metaState or meta else metaState and meta.inv()
        val now = SystemClock.uptimeMillis()
        currentInputConnection?.sendKeyEvent(
            KeyEvent(
                now, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
            ),
        )
    }

    override fun onFinishInput() {
        KeyboardHost.current?.onFieldChanged(null)
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        KeyboardHost.current?.onCursorMoved(newSelStart, newSelEnd)
    }

    /** Back closes a keyboard that opened by itself before it does anything in the app, as Android's own does. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (KeyboardHost.current?.onController(event) == true) return true
        if (isInputViewShown) return super.onKeyDown(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_BACK && KeyboardHost.current?.takesBack == true) {
            event.startTracking()
            return true
        }
        return false
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (KeyboardHost.current?.onController(event) == true) return true
        if (isInputViewShown) return super.onKeyUp(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_BACK && event.isTracking && !event.isCanceled && KeyboardHost.current?.takesBack == true) {
            requestHideSelf(0)
            return true
        }
        return false
    }

    /** The sticks, and the d-pad and triggers of controllers that have them as axes. */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        KeyboardHost.current?.onController(event) == true || super.onGenericMotionEvent(event)

    /** After another theme, font size or language Android makes the window's content again, and the keys were in the old one. */
    override fun onInitializeInterface() {
        putKeysAway()
        keys = null
    }

    override fun onCreateInputView(): View? = null
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return showsKeys
    }

    /** Keys over the whole screen leave the app under them as it is: pushed into no room at all, it could lose its field. */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        if (keys?.coversApp != true) return
        val height = window?.window?.decorView?.height ?: return
        outInsets.contentTopInsets = height
        outInsets.visibleTopInsets = height
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_FRAME
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * AYN's Android decides about full screen without asking [onEvaluateFullscreenMode]: every input method that isn't on its
     * own list gets it on a screen that is wider than high, as both of the Thor's are. Android's typing box then covers the
     * app above the keys. It reads that shape from [getResources], so for the length of the decision those say upright.
     */
    @Suppress("OVERRIDE_DEPRECATION")
    override fun updateFullscreenMode() {
        decidesFullscreen = true
        try {
            super.updateFullscreenMode()
        } finally {
            decidesFullscreen = false
        }
    }

    override fun getResources(): Resources {
        val real = super.getResources()
        if (!decidesFullscreen || real.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return real
        return upright?.takeIf { it.first === real }?.second
            ?: createConfigurationContext(Configuration().apply { orientation = Configuration.ORIENTATION_PORTRAIT }).resources
                .also { upright = real to it }
    }

    companion object {
        /** The running service; null while ours isn't the selected input method. */
        @Volatile var current: KeyboardIme? = null
            private set
    }
}

/** Android's key codes for the scan codes the layouts use. */
internal object KeyCodes {
    private val signs = mapOf(
        '-' to KeyEvent.KEYCODE_MINUS, '=' to KeyEvent.KEYCODE_EQUALS, '[' to KeyEvent.KEYCODE_LEFT_BRACKET,
        ']' to KeyEvent.KEYCODE_RIGHT_BRACKET, ';' to KeyEvent.KEYCODE_SEMICOLON, '\'' to KeyEvent.KEYCODE_APOSTROPHE,
        '`' to KeyEvent.KEYCODE_GRAVE, '\\' to KeyEvent.KEYCODE_BACKSLASH, ',' to KeyEvent.KEYCODE_COMMA,
        '.' to KeyEvent.KEYCODE_PERIOD, '/' to KeyEvent.KEYCODE_SLASH, ' ' to KeyEvent.KEYCODE_SPACE,
    )
    private val codes: Map<Int, Int> = buildMap {
        ('a'..'z').forEach { put(Scan.of(it)!!.scan, KeyEvent.KEYCODE_A + (it - 'a')) }
        ('0'..'9').forEach { put(Scan.of(it)!!.scan, KeyEvent.KEYCODE_0 + (it - '0')) }
        signs.forEach { (c, code) -> put(Scan.of(c)!!.scan, code) }
        put(Scan.ESC, KeyEvent.KEYCODE_ESCAPE)
        put(Scan.TAB, KeyEvent.KEYCODE_TAB)
        put(Scan.ENTER, KeyEvent.KEYCODE_ENTER)
        put(Scan.BACKSPACE, KeyEvent.KEYCODE_DEL)
        put(Scan.CTRL, KeyEvent.KEYCODE_CTRL_LEFT)
        put(Scan.SHIFT, KeyEvent.KEYCODE_SHIFT_LEFT)
        put(Scan.ALT, KeyEvent.KEYCODE_ALT_LEFT)
        put(Scan.LEFT, KeyEvent.KEYCODE_DPAD_LEFT)
        put(Scan.RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
        put(Scan.UP, KeyEvent.KEYCODE_DPAD_UP)
        put(Scan.DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
        Scan.F.forEachIndexed { i, scan -> put(scan, KeyEvent.KEYCODE_F1 + i) }
        put(Scan.LINE_START, KeyEvent.KEYCODE_MOVE_HOME)
        put(Scan.LINE_END, KeyEvent.KEYCODE_MOVE_END)
        put(Scan.PAGE_UP, KeyEvent.KEYCODE_PAGE_UP)
        put(Scan.PAGE_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)
        put(Scan.INSERT, KeyEvent.KEYCODE_INSERT)
        put(Scan.DELETE, KeyEvent.KEYCODE_FORWARD_DEL)
    }

    fun of(scan: Int): Int? = codes[scan]
}
