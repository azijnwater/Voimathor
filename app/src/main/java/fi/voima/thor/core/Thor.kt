package fi.voima.thor.core

import android.os.Build

/** Hardware facts for the AYN Thor (kalama, QCS8550, Android 13). Verified on device unless noted. */
object Thor {
    const val MODEL_PREFIX = "AYN Thor"
    const val SOC = "QCS8550"

    /** The model and the chip: the Thor Lite also names itself "AYN Thor..." but has another chip. */
    fun isThor(model: String?, soc: String?): Boolean = model?.startsWith(MODEL_PREFIX) == true && soc == SOC

    /** This device is a Thor. Nothing in Voimathor starts until it is. */
    fun supported(): Boolean = isThor(Build.MODEL, Build.SOC_MODEL)

    const val TOP_DISPLAY = 0
    /** "Screen-2", 1080x1240 portrait-native, used as 1240x1080 landscape. */
    const val BOTTOM_DISPLAY = 4

    const val STOCK_ASSISTANT = "com.odin.dualscreen.assistant"
    const val STOCK_ASSISTANT_SERVICE = "$STOCK_ASSISTANT/.services.TccServices"
    const val STOCK_ASSISTANT_BOOT = "$STOCK_ASSISTANT/.receivers.BootBroadcastReceiver"
}
