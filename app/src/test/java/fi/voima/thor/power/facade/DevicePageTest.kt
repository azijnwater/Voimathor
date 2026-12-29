package fi.voima.thor.power.facade

import fi.voima.thor.panel.root.WatchdogPolicy
import fi.voima.thor.power.device.FakeFs
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.overlay.powerState
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class FakeDeviceAndroid : DeviceAndroid {
    var battery: BatteryFacts? = BatteryFacts(plugged = false, full = false, tempC = 31.5, currentUa = -400_000, voltageMv = 4_000)
    var batteryReads = 0
    var vendorFan: Int? = 4
    var mounts: String? = MOUNTS
    override fun battery(): BatteryFacts? {
        batteryReads++
        return battery
    }
    override fun displays() = listOf(DisplayReport(0, "Built-in Screen", 1920, 1080, listOf(60, 120)))
    override fun socModel() = "QCS8550"
    override fun prop(name: String) = if (name == DeviceReader.SOC_NAME_PROP) "kalama" else null
    override fun ramBytes() = 12L * 1024 * 1024 * 1024
    override fun android() = "Android 13 (API 33)"
    override fun vendorFanMode() = vendorFan
    override fun mounts() = mounts

    companion object {
        val MOUNTS = """
            /dev/block/dm-3 /metadata f2fs rw,lazytime 0 0
            tmpfs /dev tmpfs rw 0 0
            /dev/block/dm-45 /data f2fs rw,lazytime,seclabel 0 0
            /dev/fuse /storage/emulated fuse rw 0 0
        """.trimIndent()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DevicePageTest {
    private val fs = FakeThor.fs()
    private val android = FakeDeviceAndroid()
    private var settings = PowerSettings()
    private var game: String? = null
    private var baseline: Long? = 1_000_000
    private val reader = DeviceReader(fs, android, { powerState(settings, game).fanInEffect }, { Tables.read(fs) }, { baseline })

    private fun battery(full: Long?, design: Long?) {
        full?.let { fs.files["${DeviceReader.BATTERY}/charge_full"] = "$it\n" } ?: fs.files.remove("${DeviceReader.BATTERY}/charge_full")
        design?.let { fs.files["${DeviceReader.BATTERY}/charge_full_design"] = "$it\n" } ?: fs.files.remove("${DeviceReader.BATTERY}/charge_full_design")
    }

    @Test fun batteryHealthClasses() {
        fs.files["${DeviceReader.BATTERY}/cycle_count"] = "143\n"
        battery(4_600_000, 5_000_000)
        val b = reader.full().battery
        assertEquals(92, b.healthPercent)
        assertEquals("Healthy", b.healthText)
        assertEquals("5000 mAh", b.designText)
        assertEquals("143", b.cyclesText)
        assertEquals("31.5°C", b.tempText)

        battery(4_000_000, 5_000_000)
        assertEquals(BatteryHealth.HEALTHY, reader.full().battery.health)
        battery(3_500_000, 5_000_000)
        assertEquals("Some wear", reader.full().battery.healthText)
        battery(2_900_000, 5_000_000)
        assertEquals("Worn", reader.full().battery.healthText)
        battery(2_250_000, 5_000_000)
        assertEquals(45, reader.full().battery.healthPercent)
        assertEquals("Worn", reader.full().battery.healthText)
        battery(4_600_000, null)
        assertEquals("Health not reported", reader.full().battery.healthText)
        assertEquals(NOT_REPORTED, reader.full().battery.designText)
        battery(null, 5_000_000)
        assertEquals("Health not reported", reader.full().battery.healthText)
        battery(0, 5_000_000)
        assertEquals("Health not reported", reader.full().battery.healthText)
        battery(9_000_000, 5_000_000)
        assertEquals("Health not reported", reader.full().battery.healthText)
        fs.files["${DeviceReader.BATTERY}/cycle_count"] = "-1\n"
        assertEquals(NOT_REPORTED, reader.full().battery.cyclesText)
        fs.files["${DeviceReader.BATTERY}/cycle_count"] = "4294967295\n"
        assertEquals(NOT_REPORTED, reader.full().battery.cyclesText)
        android.battery = null
        assertEquals(NOT_REPORTED, reader.full().battery.tempText)
    }

    @Test fun healthShowsAtMostOneHundredPercent() {
        battery(6_354_000, 5_938_000)
        val b = reader.full().battery
        assertEquals(100, b.healthPercent)
        assertEquals("Healthy", b.healthText)
        assertEquals("5938 mAh", b.designText)
    }

    @Test fun designReportedATenthTooSmallIsScaled() {
        battery(4_600_000, 500_000)
        val b = reader.full().battery
        assertEquals("5000 mAh", b.designText)
        assertEquals(92, b.healthPercent)
        assertEquals(800_000L, DeviceReader.designUah(800_000, 400_000))
    }

    @Test fun storageWear() {
        assertEquals("Wear not reported", reader.full().storage.wearText)
        val dir = "${DeviceReader.PLATFORM_SOC}/1d84000.ufshc/health_descriptor"
        fs.files["$dir/life_time_estimation_a"] = "0x01\n"
        assertEquals("0 to 10% used", reader.full().storage.wearText)
        fs.files["$dir/life_time_estimation_b"] = "0x03\n"
        assertEquals("20 to 30% used", reader.full().storage.wearText)
        fs.files["$dir/life_time_estimation_b"] = "0x0B\n"
        assertEquals("Past its rated life", reader.full().storage.wearText)
        fs.files["$dir/life_time_estimation_a"] = "0x00\n"
        fs.files["$dir/life_time_estimation_b"] = "garbage\n"
        assertEquals("Wear not reported", reader.full().storage.wearText)
    }

    @Test fun writtenSinceSetupUsesTheDataPartitionAndTheBaseline() {
        fs.files["/sys/fs/f2fs/dm-45/lifetime_write_kbytes"] = "3000000\n"
        fs.files["/sys/fs/f2fs/dm-3/lifetime_write_kbytes"] = "9\n"
        assertEquals(3_000_000L, reader.lifetimeWriteKb())
        val s = reader.full().storage
        assertEquals(2_000_000L, s.writtenKb)
        assertEquals("2.0 GB", s.writtenText)
        baseline = null
        assertEquals(NOT_REPORTED, reader.full().storage.writtenText)
        baseline = 4_000_000
        assertNull(reader.full().storage.writtenKb)
        android.mounts = null
        assertNull(reader.lifetimeWriteKb())
    }

    @Test fun dataPartitionFromMounts() {
        assertEquals("dm-45", DataWrites.device(FakeDeviceAndroid.MOUNTS))
        assertEquals("/sys/fs/f2fs/dm-45/lifetime_write_kbytes", DataWrites.path(FakeDeviceAndroid.MOUNTS))
        val remounted = FakeDeviceAndroid.MOUNTS + "\n/dev/block/dm-46 /data f2fs rw 0 0\n/dev/block/dm-46 /data/user f2fs rw 0 0"
        assertEquals("dm-46", DataWrites.device(remounted))
        assertNull(DataWrites.device("/dev/block/sda20 /data ext4 rw 0 0\n/dev/block/dm-3 /metadata f2fs rw 0 0"))
        assertNull(DataWrites.device(""))
    }

    @Test fun chargingStates() {
        fs.files["${DeviceReader.UDC}/a600000.dwc3/maximum_speed"] = "super-speed\n"
        var c = reader.full().charging
        assertEquals("Not plugged in", c.text)
        assertEquals("USB-C, super-speed", c.portText)

        android.battery = BatteryFacts(plugged = true, full = false, tempC = 30.0, currentUa = 2_000_000, voltageMv = 9_000)
        c = reader.full().charging
        assertEquals(ChargeState.CHARGING, c.state)
        assertEquals("Charging 18.0 W", c.text)

        android.battery = BatteryFacts(plugged = true, full = false, tempC = 30.0, currentUa = -300_000, voltageMv = 4_200)
        assertEquals("On the charger", reader.full().charging.text)

        android.battery = BatteryFacts(plugged = true, full = true, tempC = 30.0, currentUa = 0, voltageMv = 4_400)
        assertEquals("Full", reader.full().charging.text)

        fs.files.remove("${DeviceReader.UDC}/a600000.dwc3/maximum_speed")
        assertEquals(NOT_REPORTED, reader.full().charging.portText)
    }

    @Test fun liveRowsRefresh() {
        android.batteryReads = 0
        val first = reader.full()
        assertEquals(1, android.batteryReads)
        android.battery = BatteryFacts(plugged = true, full = false, tempC = 36.0, currentUa = 1_000_000, voltageMv = 5_000)
        android.vendorFan = 5
        val next = reader.live(first)
        assertEquals(2, android.batteryReads)
        assertEquals("36.0°C", next.battery.tempText)
        assertEquals("Charging 5.0 W", next.charging.text)
        assertEquals("Performance", next.cooling.fanModeText)
        assertEquals(first.spec, next.spec)
    }

    @Test fun coolingFromTheStoreOrTheVendorAndTheSample() {
        var c = reader.full().cooling
        // The vendor's Smart (4) reads as Auto, the profile it migrates to.
        assertEquals("Auto", c.fanModeText)
        assertEquals(false, c.managed)
        settings = PowerSettings(fanMode = FanMode.CUSTOM)
        c = reader.full().withSample(PowerSample(fanPercent = 45, cpuC = 61, gpuC = 55)).cooling
        assertEquals("Custom", c.fanModeText)
        assertEquals(true, c.managed)
        assertEquals("45%", c.fanSpeedText)
        assertEquals("61°C", c.cpuText)
        assertEquals("55°C", c.gpuText)
        settings = PowerSettings()
        android.vendorFan = null
        assertEquals(NOT_REPORTED, reader.full().cooling.fanModeText)
        assertEquals(NOT_REPORTED, reader.full().cooling.cpuText)
    }

    @Test fun coolingNamesTheVendorsModeWhilePowerDoesNotManage() {
        settings = PowerSettings(manage = false, fanMode = FanMode.QUIET)
        android.vendorFan = 5
        val c = reader.full().cooling
        assertEquals("Performance", c.fanModeText)
        assertEquals(false, c.managed)
        assertNull("another power app", powerState(PowerSettings(fanMode = FanMode.QUIET)).copy(blocked = Blocked.STANDALONE).fanInEffect)
    }

    @Test fun coolingNamesTheFanOfTheGameInFront() {
        settings = PowerSettings(perGame = true, fanMode = FanMode.QUIET, games = mapOf("com.g" to GameSettings("com.g", fan = FanMode.PERFORMANCE)))
        assertEquals("Quiet", reader.full().cooling.fanModeText)
        game = "com.g"
        assertEquals("Performance", reader.full().cooling.fanModeText)
        settings = settings.copy(perGame = false)
        assertEquals("Quiet", reader.full().cooling.fanModeText)
    }

    @Test fun specSheet() {
        fs.files["/sys/class/kgsl/kgsl-3d0/gpu_model"] = "Adreno740v2\n"
        fs.files["/sys/class/kgsl/kgsl-3d0/max_clock_mhz"] = "719\n"
        fs.files["${DeviceReader.UFS_LUN}/device/vendor"] = "SAMSUNG \n"
        fs.files["${DeviceReader.UFS_LUN}/device/model"] = "KLUEG8UHGC-B0E1\n"
        fs.files["${DeviceReader.UFS_LUN}/size"] = "${500_000_000_000L / 512}\n"
        val s = reader.full().spec
        assertEquals("QCS8550, kalama", s.socText)
        assertEquals(listOf(ClusterSpec(0, 3, 2016), ClusterSpec(3, 4, 2803), ClusterSpec(7, 1, 3187)), s.clusters)
        assertEquals(listOf("3 × 2016 MHz", "4 × 2803 MHz", "1 × 3187 MHz"), s.clustersText)
        assertEquals("Adreno740v2, 719 MHz", s.gpuText)
        assertEquals("12 GB", s.ramText)
        assertEquals("SAMSUNG KLUEG8UHGC-B0E1, 500.0 GB", s.storageText)
        assertEquals("Android 13 (API 33)", s.android)
        assertEquals("1920 × 1080", reader.full().displays.single().resolutionText)
        assertEquals("60 / 120 Hz", reader.full().displays.single().refreshText)
    }

    @Test fun specSheetGapsSayNotReported() {
        val empty = DeviceReader(FakeFs(), object : DeviceAndroid by android {
            override fun socModel() = null
            override fun prop(name: String) = null
            override fun ramBytes() = null
        }, { null }, { null }, { null }).full().spec
        assertEquals(NOT_REPORTED, empty.socText)
        assertEquals(NOT_REPORTED, empty.gpuText)
        assertEquals(NOT_REPORTED, empty.ramText)
        assertEquals(NOT_REPORTED, empty.storageText)
        assertEquals(emptyList<ClusterSpec>(), empty.clusters)
    }

    private class CountingSysFs(private val delegate: SysFs) : SysFs {
        val singleReads = mutableListOf<String>()
        val batchReads = mutableListOf<List<String>>()
        val lists = mutableListOf<String>()

        fun reset() {
            singleReads.clear()
            batchReads.clear()
            lists.clear()
        }

        override fun read(path: String): String? {
            singleReads += path
            return delegate.read(path)
        }

        override fun readAll(paths: List<String>): Map<String, String> {
            batchReads += paths
            return delegate.readAll(paths)
        }

        override fun list(dir: String): List<String> {
            lists += dir
            return delegate.list(dir)
        }
    }

    @Test fun fullBatchesSysfsReadsListsSocOnceAndReusesCachedGpuTable() {
        fs.files["${DeviceReader.BATTERY}/charge_full"] = "4600000\n"
        fs.files["${DeviceReader.BATTERY}/charge_full_design"] = "5000000\n"
        fs.files["${DeviceReader.BATTERY}/cycle_count"] = "143\n"
        val wearDir = "${DeviceReader.PLATFORM_SOC}/1d84000.ufshc/health_descriptor"
        fs.files["$wearDir/life_time_estimation_a"] = "0x01\n"
        fs.files["$wearDir/life_time_estimation_b"] = "0x03\n"
        fs.files["/sys/fs/f2fs/dm-45/lifetime_write_kbytes"] = "3000000\n"
        fs.files["${DeviceReader.UDC}/a600000.dwc3/maximum_speed"] = "super-speed\n"
        fs.files["/sys/class/kgsl/kgsl-3d0/gpu_model"] = "Adreno740v2\n"
        fs.files["/sys/class/kgsl/kgsl-3d0/max_clock_mhz"] = "719\n"
        fs.files["${DeviceReader.UFS_LUN}/device/vendor"] = "SAMSUNG \n"
        fs.files["${DeviceReader.UFS_LUN}/device/model"] = "KLUEG8UHGC-B0E1\n"
        fs.files["${DeviceReader.UFS_LUN}/size"] = "${500_000_000_000L / 512}\n"

        val cachedTables = Tables.read(fs)
        val counting = CountingSysFs(fs)
        val countedReader = DeviceReader(counting, android, { powerState(settings, game).fanInEffect }, { cachedTables }, { baseline })

        val report = countedReader.full()
        assertEquals(1, counting.lists.count { it == DeviceReader.PLATFORM_SOC })
        assertEquals(1, counting.lists.count { it == DeviceReader.UDC })
        assertEquals(0, counting.singleReads.size)
        assertEquals(1, counting.batchReads.size)
        assertEquals(12, counting.batchReads.single().size)
        assertTrue(counting.batchReads.single().none { "gpu_available_frequencies" in it })
        assertTrue(counting.batchReads.single().all(WatchdogPolicy::isAllowedReadPath))
        assertEquals(92, report.battery.healthPercent)
        assertEquals(1, report.storage.wearA)
        assertEquals(3, report.storage.wearB)
        assertEquals(2_000_000L, report.storage.writtenKb)
        assertEquals("super-speed", report.charging.usbSpeed)
        assertEquals("Adreno740v2, 719 MHz", report.spec.gpuText)
        assertEquals("SAMSUNG KLUEG8UHGC-B0E1, 500.0 GB", report.spec.storageText)
    }

    @Test fun fullFallsBackToGpuProbeWhenCachedTablesLackGpu() {
        fs.files["/sys/class/kgsl/kgsl-3d0/gpu_model"] = "Adreno740v2\n"
        fs.files["/sys/class/kgsl/kgsl-3d0/max_clock_mhz"] = "719\n"
        val withoutGpu = Tables.read(fs).copy(gpu = null)
        val counting = CountingSysFs(fs)
        val countedReader = DeviceReader(counting, android, { powerState(settings, game).fanInEffect }, { withoutGpu }, { baseline })

        val report = countedReader.full()
        assertTrue(counting.singleReads.any { it.endsWith("/gpu_available_frequencies") })
        assertEquals(1, counting.batchReads.size)
        assertEquals("Adreno740v2, 719 MHz", report.spec.gpuText)
    }

    @Test fun liveSkipsUdcScanAndMaximumSpeedReadOnceKnown() {
        fs.files["${DeviceReader.UDC}/a600000.dwc3/maximum_speed"] = "super-speed\n"
        val cachedTables = Tables.read(fs)
        val counting = CountingSysFs(fs)
        val countedReader = DeviceReader(counting, android, { powerState(settings, game).fanInEffect }, { cachedTables }, { baseline })

        var report = countedReader.full()
        assertEquals("super-speed", report.charging.usbSpeed)
        counting.reset()

        repeat(10) {
            report = countedReader.live(report)
        }
        assertEquals(0, counting.lists.count { it == DeviceReader.UDC })
        assertEquals(0, counting.singleReads.size)
        assertEquals(0, counting.batchReads.size)
        assertEquals("super-speed", report.charging.usbSpeed)
        assertEquals("USB-C, super-speed", report.charging.portText)
    }

    @Test fun liveProbesUdcWhenInitiallyNullThenStopsOnceFound() {
        val cachedTables = Tables.read(fs)
        val counting = CountingSysFs(fs)
        val countedReader = DeviceReader(counting, android, { powerState(settings, game).fanInEffect }, { cachedTables }, { baseline })

        var report = countedReader.full()
        assertNull(report.charging.usbSpeed)

        fs.files["${DeviceReader.UDC}/a600000.dwc3/maximum_speed"] = "super-speed\n"
        counting.reset()

        repeat(10) {
            report = countedReader.live(report)
        }
        assertEquals(1, counting.lists.count { it == DeviceReader.UDC })
        assertEquals(0, counting.singleReads.size)
        assertEquals(1, counting.batchReads.size)
        assertEquals(listOf("${DeviceReader.UDC}/a600000.dwc3/maximum_speed"), counting.batchReads.single())
        assertEquals("super-speed", report.charging.usbSpeed)
    }

    @Test fun helperFirstFsBatchesReadAllAndFallsBackPerMissingPath() {
        val direct = CountingSysFs(FakeFs(mutableMapOf("/sys/a" to "directA\n", "/sys/b" to "directB\n")))
        val batchCalls = mutableListOf<List<String>>()
        var batchReply: ((List<String>) -> List<String>?) = { paths ->
            paths.map { if (it == "/sys/a") " helperA \n" else "" }
        }
        val helperFs = HelperFirstFs({ paths ->
            batchCalls += paths
            batchReply(paths)
        }, direct)

        assertEquals(emptyMap<String, String>(), helperFs.readAll(emptyList()))
        assertEquals(0, batchCalls.size)

        val first = helperFs.readAll(listOf("/sys/a", "/sys/b", "/sys/a", "/sys/missing"))
        assertEquals(1, batchCalls.size)
        assertEquals(listOf("/sys/a", "/sys/b", "/sys/missing"), batchCalls.single())
        assertEquals(mapOf("/sys/a" to "helperA", "/sys/b" to "directB"), first)
        assertEquals(listOf("/sys/b", "/sys/missing"), direct.singleReads)

        direct.reset()
        batchCalls.clear()
        batchReply = { null }
        val fallback = helperFs.readAll(listOf("/sys/a", "/sys/b"))
        assertEquals(1, batchCalls.size)
        assertEquals(mapOf("/sys/a" to "directA", "/sys/b" to "directB"), fallback)
        assertEquals(listOf("/sys/a", "/sys/b"), direct.singleReads)
    }
}
