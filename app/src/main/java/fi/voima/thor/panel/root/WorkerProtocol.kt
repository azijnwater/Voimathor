package fi.voima.thor.panel.root

import android.os.IBinder

/**
 * Shared Binder transaction contract between [PanelWorkerMain] (UID 0 `app_process`)
 * and [PanelWorkerClient] (in-app client).
 */
object WorkerProtocol {
    const val DESCRIPTOR: String = "fi.voima.thor.panel.root.IPanelWorker"
    const val PROTOCOL_VERSION: Int = 10

    const val TX_PING: Int = IBinder.FIRST_CALL_TRANSACTION + 0
    const val TX_REGISTER_CLIENT: Int = IBinder.FIRST_CALL_TRANSACTION + 1
    const val TX_SET_INTERACTIVE: Int = IBinder.FIRST_CALL_TRANSACTION + 2
    const val TX_SHUTDOWN: Int = IBinder.FIRST_CALL_TRANSACTION + 3

    const val TX_SET_BRIGHTNESS: Int = IBinder.FIRST_CALL_TRANSACTION + 10
    const val TX_GET_BRIGHTNESS: Int = IBinder.FIRST_CALL_TRANSACTION + 11
    const val TX_GET_PIN_SCREEN_MODE: Int = IBinder.FIRST_CALL_TRANSACTION + 12
    const val TX_SET_PIN_SCREEN_MODE: Int = IBinder.FIRST_CALL_TRANSACTION + 13

    const val TX_SET_TOP_SCREEN_BLANKED: Int = IBinder.FIRST_CALL_TRANSACTION + 14
    const val TX_SET_BOTTOM_SCREEN_BLANKED: Int = IBinder.FIRST_CALL_TRANSACTION + 15
    const val TX_WINDOW_SESSION_TRANSACT: Int = IBinder.FIRST_CALL_TRANSACTION + 16

    const val TX_SWAP_DISPLAY_TASKS: Int = IBinder.FIRST_CALL_TRANSACTION + 17
    const val TX_CLEAR_ALL_RECENT_TASKS: Int = IBinder.FIRST_CALL_TRANSACTION + 18

    const val TX_SET_FPS_TRACKING_ACTIVE: Int = IBinder.FIRST_CALL_TRANSACTION + 19
    const val TX_GET_GAME_FPS: Int = IBinder.FIRST_CALL_TRANSACTION + 20

    /** The app's number for this screenshot and the target mode. The answer means that the pixels are in, not that they are saved. */
    const val TX_CAPTURE_SCREENSHOT: Int = IBinder.FIRST_CALL_TRANSACTION + 21

    const val TX_GET_SCREEN_CAST_STATE: Int = IBinder.FIRST_CALL_TRANSACTION + 22
    const val TX_DISCONNECT_SCREEN_CAST: Int = IBinder.FIRST_CALL_TRANSACTION + 23

    const val TX_START_SCREEN_RECORD: Int = IBinder.FIRST_CALL_TRANSACTION + 24
    const val TX_STOP_SCREEN_RECORD: Int = IBinder.FIRST_CALL_TRANSACTION + 25
    const val TX_GET_SCREEN_RECORD_STATE: Int = IBinder.FIRST_CALL_TRANSACTION + 26
    // FIRST_CALL_TRANSACTION + 27 is retired; don't reuse it.
    const val TX_GET_MIC_MUTED: Int = IBinder.FIRST_CALL_TRANSACTION + 28
    const val TX_SET_MIC_MUTED: Int = IBinder.FIRST_CALL_TRANSACTION + 29
    const val TX_SET_DISPLAY_WAKE_ON_KEY: Int = IBinder.FIRST_CALL_TRANSACTION + 30
    const val TX_GET_SF_FLIPS: Int = IBinder.FIRST_CALL_TRANSACTION + 31
    const val TX_PUT_SETTING: Int = IBinder.FIRST_CALL_TRANSACTION + 32
    const val TX_MEDIA_OUTPUTS: Int = IBinder.FIRST_CALL_TRANSACTION + 33

    const val TX_REMOTE_ROUTES: Int = IBinder.FIRST_CALL_TRANSACTION + 34

    /** A window's SurfaceControl, to be left out of screenshots and virtual displays (skip-screenshot flag). */
    const val TX_SKIP_SCREENSHOT: Int = IBinder.FIRST_CALL_TRANSACTION + 35
    /** Sets (a callback binder) or clears (null) the receiver of brightness changes on the Thor's two screens. */
    const val TX_SET_BRIGHTNESS_CALLBACK: Int = IBinder.FIRST_CALL_TRANSACTION + 36

    /** Gives the keyboard focus to the app on the top screen when an app on the bottom one has it. */
    const val TX_FOCUS_TOP_SCREEN: Int = IBinder.FIRST_CALL_TRANSACTION + 37

    /** The binder of a service that already runs, for one Android closes to other apps. Takes the action and the component. */
    const val TX_RUNNING_SERVICE: Int = IBinder.FIRST_CALL_TRANSACTION + 38

    /** Closes the player's apps that nothing uses. Answers how many, or -1 when it couldn't tell which those are. */
    const val TX_CLOSE_BACKGROUND_APPS: Int = IBinder.FIRST_CALL_TRANSACTION + 39

    /**
     * The number of a screenshot that was taken, then three optional file descriptors (top, bottom, both stitched) to write
     * PNGs into. The worker lets go of the pixels, also when it gets no file. The answer is whether they were written, then
     * whether something records or casts the screen ([RECORDING_YES], [RECORDING_NO] or [RECORDING_UNKNOWN]).
     */
    const val TX_SAVE_SCREENSHOT: Int = IBinder.FIRST_CALL_TRANSACTION + 40

    /** One request of the recent apps screen: which one, a task and a screen, as [RecentTasks.serve] reads them. */
    const val TX_RECENT_TASKS: Int = IBinder.FIRST_CALL_TRANSACTION + 41

    /** 0, because that is what reading an answer that isn't there gives. */
    const val RECORDING_UNKNOWN: Int = 0
    const val RECORDING_YES: Int = 1
    const val RECORDING_NO: Int = 2

    const val DISPLAY_WAKE_CALLBACK_DESCRIPTOR: String = "fi.voima.thor.panel.root.IDisplayWakeCallback"
    const val TX_ON_DISPLAY_WAKE_KEY: Int = IBinder.FIRST_CALL_TRANSACTION + 1

    /** Oneway call on the brightness callback binder; carries the display id as an int. */
    const val BRIGHTNESS_CALLBACK_DESCRIPTOR: String = "fi.voima.thor.panel.root.IBrightnessCallback"
    const val TX_ON_BRIGHTNESS_CHANGED: Int = IBinder.FIRST_CALL_TRANSACTION + 2
}

data class ScreenRecordState(
    val recording: Boolean = false,
    val targetMode: Int = RECORD_TARGET_TOP,
    val elapsedMs: Long = 0L,
    val outputPath: String? = null,
    val lastStopReason: String? = null,
    val internalAudioActive: Boolean = false,
    val micAudioActive: Boolean = false,
) {
    companion object {
        const val RECORD_TARGET_TOP: Int = 0
        const val RECORD_TARGET_BOTTOM: Int = 1
        const val RECORD_TARGET_BOTH: Int = 2
    }
}
