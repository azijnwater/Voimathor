package fi.voima.thor.power.facade

import fi.voima.thor.core.About
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import fi.voima.thor.BuildConfig
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.engine.Tables
import java.io.File
import kotlin.math.roundToInt

/** [DeviceAndroid] and [DiagnosticsReads] on the real device. */
class AndroidDeviceFacts(context: Context, private val fs: SysFs, private val rootUp: () -> Boolean?) : DeviceAndroid, DiagnosticsReads {
    private val app = context.applicationContext

    override fun battery(): BatteryFacts? {
        val sticky = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val current = app.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Int.MIN_VALUE }
        val plugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return BatteryFacts(
            plugged = plugged,
            full = plugged && sticky.getIntExtra(BatteryManager.EXTRA_STATUS, 0) == BatteryManager.BATTERY_STATUS_FULL,
            tempC = sticky.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 },
            currentUa = current,
            voltageMv = sticky.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0).takeIf { it > 0 },
        )
    }

    override fun displays(): List<DisplayReport> = app.getSystemService(DisplayManager::class.java)?.displays.orEmpty().map { d ->
        val mode = d.mode
        DisplayReport(
            id = d.displayId,
            name = d.name,
            width = mode.physicalWidth,
            height = mode.physicalHeight,
            refreshHz = d.supportedModes.filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
                .map { it.refreshRate.roundToInt() }.distinct().sorted(),
        )
    }

    override fun socModel(): String? = Build.SOC_MODEL

    override fun prop(name: String): String? = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String?
    }.getOrNull()?.ifEmpty { null }

    override fun ramBytes(): Long? = app.getSystemService(ActivityManager::class.java)?.let { am ->
        ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem.takeIf { it > 0 }
    }

    override fun android(): String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

    override fun vendorFanMode(): Int? = system(FanPlans.KEY_MODE)?.trim()?.toIntOrNull()

    override fun mounts(): String? = runCatching { File("/proc/self/mounts").readText() }.getOrNull()

    override fun about() = About(
        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        android = android(),
        model = "${Build.MANUFACTURER} ${Build.MODEL}",
        soc = listOfNotNull(Build.SOC_MODEL, prop(DeviceReader.SOC_NAME_PROP)).joinToString(", "),
    )

    override fun rootUp(): Boolean? = rootUp.invoke()

    override fun now(tables: Tables?): DeviceNow = DeviceNow.read(fs, tables ?: Tables.read(fs), system(FanPlans.KEY_MODE))

    private fun system(key: String): String? = runCatching { Settings.System.getString(app.contentResolver, key) }.getOrNull()
}

/** Reads through the daemon or helper in batches when available, else directly; lists directories directly. */
class HelperFirstFs(private val helper: (List<String>) -> List<String>?, private val direct: SysFs) : SysFs {
    override fun read(path: String): String? =
        helper(listOf(path))?.firstOrNull()?.trim()?.ifEmpty { null } ?: direct.read(path)

    override fun readAll(paths: List<String>): Map<String, String> {
        if (paths.isEmpty()) return emptyMap()
        val unique = paths.distinct()
        val replies = helper(unique)
        return buildMap(unique.size) {
            unique.forEachIndexed { index, path ->
                val value = replies?.getOrNull(index)?.trim()?.ifEmpty { null } ?: direct.read(path)
                if (value != null) put(path, value)
            }
        }
    }

    override fun list(dir: String): List<String> = direct.list(dir)
}
