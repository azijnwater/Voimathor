package fi.voima.thor.core

import android.os.Build
import fi.voima.thor.BuildConfig

/** The devices there is a build for, one each. Base, Pro and Max share one chip and firmware; the Lite has its own. */
enum class ThorModel(val soc: String) {
    /** Base, Pro and Max (kalama). Every hardware fact in this app was measured on this one. */
    THOR("QCS8550"),

    /**
     * Thor Lite (Snapdragon 865, kona). Nobody has tested Voimathor on one, so its power
     * and fan stay with AYN's firmware ([fi.voima.thor.power.facade.Blocked.LITE]).
     */
    LITE("SM8250"),

    /** Retroid Pocket Duo (Android 16). Known from a player's device reports; nobody here has one. */
    DUO("CQ7790S"),
}

/** Hardware facts for the AYN Thor (Android 13). Verified on a QCS8550 Thor unless noted. */
object Thor {
    const val MODEL_PREFIX = "AYN Thor"
    const val LITE_MODEL_PREFIX = "AYN Thor Lite"
    private const val LINEAGE_MODEL = "Thor"
    /** The whole name: the Duo Lite and Duo Lite Plus are other devices. */
    const val DUO_MODEL = "Retroid Pocket Duo"

    /** Both the model and the chip have to match: another device may share either. Null for anything else. */
    fun modelOf(model: String?, soc: String?): ThorModel? = when {
        model == null -> null
        soc == ThorModel.THOR.soc && model.startsWith(MODEL_PREFIX) -> ThorModel.THOR
        soc == ThorModel.LITE.soc && model.startsWith(LITE_MODEL_PREFIX) -> ThorModel.LITE
        soc == ThorModel.DUO.soc && model.trim() == DUO_MODEL -> ThorModel.DUO
        else -> null
    }

    /**
     * The device this build is for: the Lite only with -Pvoimathor.lite=true, the Duo only with -Pvoimathor.retroid=true.
     * Only tests change it.
     */
    internal var builtFor: ThorModel = when {
        BuildConfig.RETROID_DUO -> ThorModel.DUO
        BuildConfig.THOR_LITE -> ThorModel.LITE
        else -> ThorModel.THOR
    }

    /**
     * A Thor with ThorOS, a build of LineageOS. It calls itself "Thor" and AYN's firmware says "AYN Thor", so on AYN's
     * this compares one name and reads nothing.
     */
    val isLineageThor: Boolean get() = Build.MODEL == LINEAGE_MODEL && builtFor == ThorModel.THOR && lineage.value

    /** Read once. Only tests change it. */
    internal var lineage: Lazy<Boolean> = lazy { isLineageDevice(Build.MODEL, Build.SOC_MODEL, Build.DEVICE, buildFlavor()) }

    // The device name alone is shared with other ROMs. Require LineageOS too.
    internal fun isLineageDevice(model: String?, soc: String?, device: String?, flavor: String?) =
        model == LINEAGE_MODEL && soc == ThorModel.THOR.soc && device == "odin2thor" &&
            flavor?.substringBefore("-") == "lineage_odin2thor"

    /** LineageOS keeps ro.lineage.version from ordinary apps; this one they may read. */
    private fun buildFlavor(): String? = runCatching {
        val process = ProcessBuilder("/system/bin/getprop", "ro.build.flavor").start()
        val value = process.inputStream.bufferedReader().use { it.readText().trim() }
        if (process.waitFor() == 0) value else null
    }.getOrNull()

    /** This device, or null when it isn't the Thor this build is for. */
    fun model(): ThorModel? = if (isLineageThor) ThorModel.THOR else modelOf(Build.MODEL, Build.SOC_MODEL).takeIf { it == builtFor }

    /** This device is the Thor this build is for. Nothing in Voimathor starts until it is. */
    fun supported(): Boolean = model() != null

    fun isLite(): Boolean = model() == ThorModel.LITE

    fun isDuo(): Boolean = model() == ThorModel.DUO

    /** A device nobody here has: it keeps the diagnostics a player's problem report needs ([DuoDiagnostics]). */
    fun underTest(): Boolean = isDuo() || isLite()

    /** What this device has and what may be done to it. */
    val profile: DeviceProfile get() = if (isLineageThor) DeviceProfile.LINEAGE else DeviceProfile.of(model())

    /** Says nothing about whether there is a build for this device: that is [supported]. */
    fun has(feature: Feature): Boolean = profile.has(feature)

    /** The chip exported power setups are for. */
    fun soc(): String = (model() ?: ThorModel.THOR).soc

    const val TOP_DISPLAY = 0
    /** On a Thor "Screen-2", 1080x1240 portrait-native, used as 1240x1080 landscape. The Lite's logs show the same id. */
    val BOTTOM_DISPLAY: Int get() = profile.bottomDisplay

    val STOCK_ASSISTANT: String get() = profile.stockAssistant
}
