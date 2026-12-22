package fi.voima.thor.core

import android.os.Build
import fi.voima.thor.BuildConfig

/** The Thors there is a build for, one each. Base, Pro and Max share one chip and firmware; the Lite has its own. */
enum class ThorModel(val soc: String) {
    /** Base, Pro and Max (kalama). Every hardware fact in this app was measured on this one. */
    THOR("QCS8550"),

    /**
     * Thor Lite (Snapdragon 865, kona). Nobody has tested Voimathor on one, so its power
     * and fan stay with AYN's firmware ([fi.voima.thor.power.facade.Blocked.LITE]).
     */
    LITE("SM8250"),
}

/** Hardware facts for the AYN Thor (Android 13). Verified on a QCS8550 Thor unless noted. */
object Thor {
    const val MODEL_PREFIX = "AYN Thor"
    const val LITE_MODEL_PREFIX = "AYN Thor Lite"

    /** Both the model and the chip have to match: another device may share either. Null for anything else. */
    fun modelOf(model: String?, soc: String?): ThorModel? = when {
        model == null -> null
        soc == ThorModel.THOR.soc && model.startsWith(MODEL_PREFIX) -> ThorModel.THOR
        soc == ThorModel.LITE.soc && model.startsWith(LITE_MODEL_PREFIX) -> ThorModel.LITE
        else -> null
    }

    /** The Thor this build is for: the Lite only with -Pvoimathor.lite=true. Only tests change it. */
    internal var builtFor: ThorModel = if (BuildConfig.THOR_LITE) ThorModel.LITE else ThorModel.THOR

    /** This device, or null when it isn't the Thor this build is for. */
    fun model(): ThorModel? = modelOf(Build.MODEL, Build.SOC_MODEL).takeIf { it == builtFor }

    /** This device is the Thor this build is for. Nothing in Voimathor starts until it is. */
    fun supported(): Boolean = model() != null

    fun isLite(): Boolean = model() == ThorModel.LITE

    /** The chip exported power setups are for. */
    fun soc(): String = (model() ?: ThorModel.THOR).soc

    const val TOP_DISPLAY = 0
    /** "Screen-2", 1080x1240 portrait-native, used as 1240x1080 landscape. The Lite's logs show the same id. */
    const val BOTTOM_DISPLAY = 4

    const val STOCK_ASSISTANT = "com.odin.dualscreen.assistant"
    const val STOCK_ASSISTANT_SERVICE = "$STOCK_ASSISTANT/.services.TccServices"
    const val STOCK_ASSISTANT_BOOT = "$STOCK_ASSISTANT/.receivers.BootBroadcastReceiver"
}
