package fi.voima.thor.core

/** Hardware facts for the AYN Thor (kalama, QCS8550, Android 13). Verified on device unless noted. */
object Thor {
    const val TOP_DISPLAY = 0
    /** "Screen-2", 1080x1240 portrait-native, used as 1240x1080 landscape. */
    const val BOTTOM_DISPLAY = 4

    const val STOCK_ASSISTANT = "com.odin.dualscreen.assistant"
    const val STOCK_ASSISTANT_SERVICE = "$STOCK_ASSISTANT/.services.TccServices"
    const val STOCK_ASSISTANT_BOOT = "$STOCK_ASSISTANT/.receivers.BootBroadcastReceiver"
}
