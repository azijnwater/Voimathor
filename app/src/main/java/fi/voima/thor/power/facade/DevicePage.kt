package fi.voima.thor.power.facade

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.ui.mhz
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.celsius
import fi.voima.thor.ui.watts
import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.engine.Tables
import java.util.Locale
import kotlin.math.roundToInt

enum class BatteryHealth(@StringRes private val textRes: Int) {
    HEALTHY(R.string.healthy), SOME_WEAR(R.string.some_wear), WORN(R.string.worn);

    val text: String get() = str(textRes)
}

data class BatteryReport(
    /** `charge_full` over `charge_full_design`, at most 100: the Thor's own estimate of full can pass the design. */
    val healthPercent: Int?,
    val designMah: Int?,
    val cycles: Int?,
    val tempC: Double?,
) {
    val health: BatteryHealth? get() = healthPercent?.let {
        when {
            it >= 80 -> BatteryHealth.HEALTHY
            it >= 60 -> BatteryHealth.SOME_WEAR
            else -> BatteryHealth.WORN
        }
    }
    val healthText: String get() = health?.text ?: str(R.string.health_not_reported)
    val designText: String get() = designMah?.let { "$it mAh" } ?: NOT_REPORTED
    val cyclesText: String get() = cycles?.toString() ?: NOT_REPORTED
    val tempText: String get() = tempC?.let { celsius(it, 1) } ?: NOT_REPORTED
}

data class StorageReport(
    /** UFS `life_time_estimation_a` and `_b`: 1 means 0 to 10 % of rated life used, each step 10 %, 11 past it. */
    val wearA: Int?,
    val wearB: Int?,
    /** f2fs writes to /data since the baseline; null when either reading is missing. */
    val writtenKb: Long?,
) {
    /** The more worn of the two estimates. */
    val wear: Int? get() = listOfNotNull(wearA, wearB).maxOrNull()
    val wearText: String get() = when (val w = wear) {
        null -> str(R.string.wear_not_reported)
        11 -> str(R.string.past_its_rated_life)
        else -> str(R.string.x_to_x_used, (w - 1) * 10, percent(w * 10))
    }
    val writtenText: String get() = writtenKb?.let { bytes(it * 1024) } ?: NOT_REPORTED
}

enum class ChargeState { UNPLUGGED, ON_CHARGER, CHARGING, FULL }

data class ChargingReport(val state: ChargeState, val wattsIn: Double?, val usbSpeed: String?) {
    val text: String get() = when (state) {
        ChargeState.UNPLUGGED -> str(R.string.not_plugged_in)
        ChargeState.ON_CHARGER -> str(R.string.on_the_charger)
        ChargeState.FULL -> str(R.string.full)
        ChargeState.CHARGING -> wattsIn?.let { str(R.string.charging_x, watts(it)) } ?: str(R.string.charging)
    }
    val portText: String get() = usbSpeed?.let { "USB-C, $it" } ?: NOT_REPORTED
}

data class DisplayReport(val id: Int, val name: String, val width: Int, val height: Int, val refreshHz: List<Int>) {
    val resolutionText: String get() = "$width × $height"
    val refreshText: String get() = if (refreshHz.isEmpty()) NOT_REPORTED else refreshHz.joinToString(" / ") + " Hz"
}

data class CoolingReport(
    /** Power's fan mode while it manages the fan, else the vendor's `fan_mode`. */
    val fanMode: FanMode?,
    val managed: Boolean,
    val fanPercent: Int? = null,
    val cpuC: Int? = null,
    val gpuC: Int? = null,
    /** Board/skin thermistor (`xo-therm`). */
    val boardC: Double? = null,
) {
    val fanModeText: String get() = fanMode?.let(Banner::fanName) ?: NOT_REPORTED
    val fanSpeedText: String get() = fanPercent?.let { percent(it) } ?: NOT_REPORTED
    val cpuText: String get() = cpuC?.let { celsius(it) } ?: NOT_REPORTED
    val gpuText: String get() = gpuC?.let { celsius(it) } ?: NOT_REPORTED
    val boardText: String get() = boardC?.let { celsius(it, 1) } ?: NOT_REPORTED
}

data class ClusterSpec(val policy: Int, val cores: Int, val topMhz: Int)

data class SpecSheet(
    val socModel: String?,
    val socName: String?,
    val clusters: List<ClusterSpec>,
    val gpuModel: String?,
    val gpuMaxMhz: Int?,
    val ramBytes: Long?,
    val storageVendor: String?,
    val storageModel: String?,
    val storageBytes: Long?,
    val android: String,
) {
    val socText: String get() = listOfNotNull(socModel, socName).distinct().joinToString(", ").ifEmpty { NOT_REPORTED }
    val clustersText: List<String> get() = clusters.map { "${it.cores} × ${mhz(it.topMhz)}" }
    val gpuText: String get() = listOfNotNull(gpuModel, gpuMaxMhz?.let { mhz(it) }).joinToString(", ").ifEmpty { NOT_REPORTED }
    val ramText: String get() = ramBytes?.let { "${(it / GIB).roundToInt()} GB" } ?: NOT_REPORTED
    val storageText: String get() = listOfNotNull(
        listOfNotNull(storageVendor, storageModel).joinToString(" ").ifEmpty { null },
        storageBytes?.let { bytes(it) },
    ).joinToString(", ").ifEmpty { NOT_REPORTED }
}

/** The Device health readings. The live rows (battery temperature, charging, cooling) refresh every 2 s. */
data class DeviceReport(
    val battery: BatteryReport,
    val storage: StorageReport,
    val charging: ChargingReport,
    val displays: List<DisplayReport>,
    val cooling: CoolingReport,
    val spec: SpecSheet,
) {
    fun withSample(s: PowerSample): DeviceReport =
        copy(cooling = cooling.copy(fanPercent = s.fanPercent, cpuC = s.shownCpuC, gpuC = s.gpuC, boardC = s.skinC))
}

val NOT_REPORTED: String get() = str(R.string.not_reported)
private const val GIB = 1024.0 * 1024 * 1024

/** Bytes as GB (decimal, as storage is sold), MB below 1 GB, TB from 1000 GB. */
fun bytes(n: Long): String = when {
    n >= 1e12 -> "%.2f TB".format(Locale.US, n / 1e12)
    n >= 1e9 -> "%.1f GB".format(Locale.US, n / 1e9)
    else -> "${(n / 1e6).roundToInt()} MB"
}

/** The battery as the sticky `ACTION_BATTERY_CHANGED` intent and `CURRENT_NOW` report it. */
data class BatteryFacts(
    val plugged: Boolean,
    val full: Boolean,
    val tempC: Double?,
    val currentUa: Int?,
    val voltageMv: Int?,
)

/** What the Device page asks Android. */
interface DeviceAndroid {
    fun battery(): BatteryFacts?
    fun displays(): List<DisplayReport>
    /** `Build.SOC_MODEL`. */
    fun socModel(): String?
    fun prop(name: String): String?
    fun ramBytes(): Long?
    fun android(): String
    /** The vendor's `fan_mode` setting. */
    fun vendorFanMode(): Int?
    /** The app's own `/proc/self/mounts`. */
    fun mounts(): String?
}

/** f2fs's write counter for the partition mounted on /data. */
object DataWrites {
    const val F2FS = "/sys/fs/f2fs"

    /** The block device's name (such as `dm-45`) of the last f2fs mount on `/data` in [mounts]. */
    fun device(mounts: String): String? = mounts.lineSequence()
        .map { it.trim().split(WS) }
        .lastOrNull { it.size >= 3 && it[1] == "/data" && it[2] == "f2fs" }
        ?.get(0)?.substringAfterLast('/')?.ifEmpty { null }

    fun path(mounts: String): String? = device(mounts)?.let { "$F2FS/$it/lifetime_write_kbytes" }

    private val WS = Regex("\\s+")
}

/**
 * Fills [DeviceReport] from [fs] (the helper's reads when it is up, else direct) and [android]. [baselineKb] is the
 * write counter saved when power first started after setup.
 */
class DeviceReader(
    private val fs: SysFs,
    private val android: DeviceAndroid,
    /** [PowerState.fanInEffect]. */
    private val fanMode: () -> FanMode?,
    private val tables: () -> Tables?,
    private val baselineKb: () -> Long?,
) {
    fun full(): DeviceReport {
        val b = android.battery()
        val currentTables = tables()
        val policies = currentTables?.policies ?: ThorLayout.policies(fs)
        val gpuDir = currentTables?.gpu?.dir ?: ThorLayout.gpu(fs)?.dir ?: ThorLayout.GPU
        val ufsDirs = fs.list(PLATFORM_SOC).filter { it.endsWith(".ufshc") }.sorted()
        val udcDirs = fs.list(UDC).sorted()
        val writePath = android.mounts()?.let { DataWrites.path(it) }

        val paths = buildList {
            add("$BATTERY/charge_full")
            add("$BATTERY/charge_full_design")
            add("$BATTERY/cycle_count")
            for (dir in ufsDirs) {
                add("$PLATFORM_SOC/$dir/health_descriptor/life_time_estimation_a")
                add("$PLATFORM_SOC/$dir/health_descriptor/life_time_estimation_b")
            }
            if (writePath != null) add(writePath)
            for (dir in udcDirs) add("$UDC/$dir/maximum_speed")
            add("$gpuDir/max_clock_mhz")
            add("$gpuDir/gpu_model")
            add("$UFS_LUN/device/vendor")
            add("$UFS_LUN/device/model")
            add("$UFS_LUN/size")
        }
        val values = fs.readAll(paths)
        val usbSpeed = udcDirs.firstNotNullOfOrNull { values["$UDC/$it/maximum_speed"]?.ifEmpty { null } }

        return DeviceReport(
            battery = battery(b, values),
            storage = StorageReport(wear(ufsDirs, "a", values), wear(ufsDirs, "b", values), writtenKb(writePath, values)),
            charging = charging(b, usbSpeed),
            displays = android.displays(),
            cooling = cooling(),
            spec = spec(policies, currentTables, gpuDir, values),
        )
    }

    /** [r] with its live rows read again. */
    fun live(r: DeviceReport): DeviceReport {
        val b = android.battery()
        // maximum_speed is the USB controller's fixed hardware limit; keep it once read.
        val usbSpeed = r.charging.usbSpeed ?: readUsbSpeed()
        return r.copy(battery = r.battery.copy(tempC = b?.tempC), charging = charging(b, usbSpeed), cooling = cooling())
    }

    /** The f2fs write counter of /data now, in kB. */
    fun lifetimeWriteKb(): Long? = android.mounts()?.let { DataWrites.path(it) }?.let { fs.read(it)?.toLongOrNull() }

    private fun battery(b: BatteryFacts?, values: Map<String, String>): BatteryReport {
        val full = values["$BATTERY/charge_full"]?.toLongOrNull()?.takeIf { it > 0 }
        val design = designUah(values["$BATTERY/charge_full_design"]?.toLongOrNull(), full)
        return BatteryReport(
            healthPercent = if (full != null && design != null && design > 0) {
                (full * 100.0 / design).takeIf { it <= 125.0 }?.roundToInt()?.takeIf { it > 0 }?.coerceAtMost(100)
            } else {
                null
            },
            designMah = design?.let { (it / 1000).toInt() },
            cycles = values["$BATTERY/cycle_count"]?.toLongOrNull()?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt(),
            tempC = b?.tempC,
        )
    }

    private fun wear(ufsDirs: List<String>, which: String, values: Map<String, String>): Int? =
        ufsDirs.firstNotNullOfOrNull { dir ->
            values["$PLATFORM_SOC/$dir/health_descriptor/life_time_estimation_$which"]
                ?.let { runCatching { Integer.decode(it) }.getOrNull() }
                ?.takeIf { it in 1..11 }
        }

    private fun writtenKb(writePath: String?, values: Map<String, String>): Long? {
        val now = writePath?.let { values[it]?.toLongOrNull() } ?: return null
        val base = baselineKb() ?: return null
        return (now - base).takeIf { it >= 0 }
    }

    private fun readUsbSpeed(): String? {
        val paths = fs.list(UDC).sorted().map { "$UDC/$it/maximum_speed" }
        if (paths.isEmpty()) return null
        val values = fs.readAll(paths)
        return paths.firstNotNullOfOrNull { values[it]?.ifEmpty { null } }
    }

    private fun charging(b: BatteryFacts?, speed: String?): ChargingReport {
        if (b == null || !b.plugged) return ChargingReport(ChargeState.UNPLUGGED, null, speed)
        val (watts, charging) = BatteryNow(null, b.currentUa, b.voltageMv, b.plugged).power()
        val state = when {
            b.full -> ChargeState.FULL
            charging -> ChargeState.CHARGING
            else -> ChargeState.ON_CHARGER
        }
        return ChargingReport(state, watts.takeIf { state == ChargeState.CHARGING }, speed)
    }

    private fun cooling(): CoolingReport {
        val own = fanMode()
        return CoolingReport(own ?: android.vendorFanMode()?.let { FanMode.of(it) }, managed = own != null)
    }

    private fun spec(
        policies: List<CpuPolicy>,
        currentTables: Tables?,
        gpuDir: String,
        values: Map<String, String>,
    ): SpecSheet {
        val gpuMax = values["$gpuDir/max_clock_mhz"]?.toIntOrNull()
            ?: currentTables?.gpu?.let { it.khz(0) / 1000 }
        return SpecSheet(
            socModel = android.socModel()?.ifBlank { null },
            socName = android.prop(SOC_NAME_PROP)?.ifBlank { null },
            clusters = policies.map { ClusterSpec(it.id, it.cpus.size, it.top / 1000) },
            gpuModel = values["$gpuDir/gpu_model"]?.ifEmpty { null },
            gpuMaxMhz = gpuMax,
            ramBytes = android.ramBytes(),
            storageVendor = values["$UFS_LUN/device/vendor"]?.ifEmpty { null },
            storageModel = values["$UFS_LUN/device/model"]?.ifEmpty { null },
            storageBytes = values["$UFS_LUN/size"]?.toLongOrNull()?.let { it * SECTOR },
            android = android.android(),
        )
    }

    companion object {
        const val BATTERY = "/sys/class/power_supply/battery"
        const val PLATFORM_SOC = "/sys/devices/platform/soc"
        const val UDC = "/sys/class/udc"
        const val UFS_LUN = "/sys/block/sda"
        const val SOC_NAME_PROP = "ro.vendor.qti.soc_name"
        private const val SECTOR = 512L

        /**
         * The design capacity in µAh. Some firmware reports it a tenth too small; a value under 1 000 000 whose tenfold
         * is within 30 % of `charge_full` is taken as that (the same rule as the sleep page).
         */
        fun designUah(raw: Long?, full: Long?): Long? {
            if (raw == null || raw <= 0) return null
            val scaled = full != null && raw < 1_000_000 && raw * 10.0 in full * 0.7..full * 1.3
            return if (scaled) raw * 10 else raw
        }
    }
}
