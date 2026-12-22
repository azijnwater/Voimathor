package fi.voima.thor.panel.keyboard

import android.inputmethodservice.InputMethodService
import android.os.ResultReceiver
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo

/**
 * Lets the bottom screen's keyboard put text into the field on the top screen. It draws nothing: Android asks it for a
 * keyboard and hears when the field is done, and [KeyboardHost] opens and closes the real one. Where that can't open,
 * it hands the field to the player's own input method.
 */
class KeyboardIme : InputMethodService() {
    override fun onCreate() {
        super.onCreate()
        current = this
    }

    override fun onDestroy() {
        if (current === this) {
            current = null
            KeyboardHost.current?.onFieldChanged(null)
        }
        super.onDestroy()
    }

    override fun onCreateInputMethodInterface(): AbstractInputMethodImpl = object : InputMethodImpl() {
        override fun showSoftInput(flags: Int, resultReceiver: ResultReceiver?) {
            super.showSoftInput(flags, resultReceiver)
            val host = KeyboardHost.current
            // With a physical keyboard connected, Android's own setting may say that nothing should open.
            if (host?.isOpen != true && !super@KeyboardIme.onEvaluateInputViewShown()) return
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
        KeyboardHost.current?.onFieldChanged(this)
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
        if (keyCode == KeyEvent.KEYCODE_BACK && KeyboardHost.current?.takesBack == true) {
            event.startTracking()
            return true
        }
        return false
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.isTracking && !event.isCanceled && KeyboardHost.current?.takesBack == true) {
            requestHideSelf(0)
            return true
        }
        return false
    }

    override fun onCreateInputView(): View? = null
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return false
    }
    override fun onEvaluateFullscreenMode(): Boolean = false

    companion object {
        /** The running service; null while ours isn't the selected input method. */
        @Volatile var current: KeyboardIme? = null
            private set
    }
}
