package fi.voima.thor.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.RealDeviceIo
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.lights.StickChip
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.RealSysFs
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.PowerGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import java.io.File

/** What each device gets, and that the writers themselves keep to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeviceProfileTest {
    @get:Rule val builtFor = BuiltFor(ThorModel.THOR)
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun on(model: ThorModel?) {
        val (name, soc) = when (model) {
            ThorModel.THOR -> "AYN Thor" to "QCS8550"
            ThorModel.LITE -> "AYN Thor Lite" to "SM8250"
            ThorModel.DUO -> "Retroid Pocket Duo" to "CQ7790S"
            null -> "Pixel 8" to "Tensor G3"
        }
        ShadowBuild.setModel(name)
        ShadowBuild.setSystemOnChipModel(soc)
        if (model != null) Thor.builtFor = model
    }

    @Test fun theThorKeepsEveryValueItHad() {
        on(ThorModel.THOR)
        val thor = Thor.profile
        assertEquals(4, Thor.BOTTOM_DISPLAY)
        assertEquals(131 to 132, thor.topPort to thor.bottomPort)
        assertEquals(1240 to 1080, thor.bottomWidth to thor.bottomHeight)
        assertEquals("com.odin.dualscreen.assistant", Thor.STOCK_ASSISTANT)
        assertEquals("com.odin.mapping", thor.mappingPackage)
        assertEquals("/sys/devices/virtual/thermal/thermal_zone48", thor.cpuZone)
        assertEquals(Feature.entries.toSet(), thor.features)
        assertTrue(thor.hardware.open && thor.hasFanReading && !thor.proveRoot)
        assertNull(thor.vendorKeys)
        assertNull(thor.tiles)
        for (command in WRITES + "cat ${FanNodes.DUTY}") assertTrue(command, HardwareGate.mayRun(command))
    }

    @Test fun onlyTheDuoItselfIsADuo() {
        assertEquals(ThorModel.DUO, Thor.modelOf("Retroid Pocket Duo", "CQ7790S"))
        assertNull(Thor.modelOf("Retroid Pocket Duo Lite", "QCS6125"))
        assertNull(Thor.modelOf("Retroid Pocket Duo Lite Plus", "CQ7790S"))
        assertNull(Thor.modelOf("Retroid Pocket Duo", "SM8250"))
        on(ThorModel.DUO)
        assertTrue(Thor.supported())
        assertEquals(2, Thor.BOTTOM_DISPLAY)
        Thor.builtFor = ThorModel.THOR
        assertFalse("a regular build on a Duo", Thor.supported())
        assertEquals(DeviceProfile.UNKNOWN, Thor.profile)
    }

    @Test fun aDuoAndAnUnknownDeviceGetNoHardwareWrites() {
        for (model in listOf(ThorModel.DUO, null)) {
            on(model)
            for (path in PATHS) assertFalse("$model $path", HardwareGate.mayWrite(path))
            for (command in WRITES) assertFalse("$model $command", HardwareGate.mayRun(command))
            assertFalse("the fan isn't even read", HardwareGate.mayRun("cat ${FanNodes.DUTY}"))
            assertFalse(HardwareGate.mayRead(FanNodes.STATE))
        }
    }

    @Test fun readingsStayPossibleOnADuo() {
        on(ThorModel.DUO)
        for (command in listOf(
            "cat /sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq 2>/dev/null",
            "cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>&1",
            "settings get system performance_mode",
            "service call SurfaceFlinger 1013",
            "svc wifi enable",
            "settings put system screen_brightness_mode 0",
        )) assertTrue(command, HardwareGate.mayRun(command))
        assertTrue(HardwareGate.mayWrite("/data/data/fi.voima.thor/files/x"))
    }

    @Test fun theRootClientRefusesTheCommandAndTheScript() {
        on(ThorModel.DUO)
        val sent = mutableListOf<String>()
        val root = RootClient(RootTransport { sent += it; "0".toByteArray() })
        for (command in WRITES) assertTrue(command, root.exec(command).isFailure)
        assertTrue(root.runScript(tmp.root, "s.sh", "#!/system/bin/sh\necho 1 > ${FanNodes.DUTY}\n").isFailure)
        assertFalse(root.runAll(WRITES))
        assertEquals(emptyList<String>(), sent)
        assertTrue(root.exec("id -u").isSuccess)
        on(ThorModel.THOR)
        assertTrue(root.exec(WRITES.first()).isSuccess)
    }

    /** The files are real ones with a driver's name in their path, so a write that got through would show. */
    @Test fun theRootHelperRefusesTheFileItsModeAndTheShell() {
        val files = listOf("cpufreq/scaling_max_freq", "kgsl/max_pwrlevel", "gpio5_pwm2/duty", "qcom-battery/input", "bl_power", "leds/red")
            .map { File(tmp.root, it).apply { parentFile!!.mkdirs(); writeText("old") } }
        // The tests run on Windows too, and a driver's path has forward slashes.
        fun File.unix() = path.replace('\\', '/')
        val modes = mutableListOf<String>()
        val io = RealDeviceIo({ path, _ -> modes += path })
        val duo = listOf("cpufreq", "kgsl", "gpio5_pwm2", "qcom-battery", "bl_power", "leds")
        on(ThorModel.DUO)
        for ((file, name) in files.zip(duo)) {
            assertFalse(name, io.write(file.unix(), "new"))
            assertFalse(name, io.chmod(file.unix(), "666"))
            assertNull(name, io.shell("echo new > ${file.unix()}"))
            assertEquals(name, "old", file.readText())
        }
        assertEquals(emptyList<String>(), modes)
        on(ThorModel.THOR)
        on(ThorModel.DUO)
        val fan = files[2].unix()
        assertNull("the helper's read", io.read(fan))
        assertNull("the app's read", RealSysFs.read(fan))
        on(ThorModel.THOR)
        assertEquals("old", RealSysFs.read(fan))
        assertTrue(files.all { io.write(it.unix(), "new") && it.readText() == "new" })
    }

    @Test fun theStickLightsStayShutOnADuo() {
        on(ThorModel.DUO)
        assertFalse(HardwareGate.mayWrite(StickChip.LEFT))
        assertFalse(VendorFirmware(ThorModel.DUO, { true }) { "1,1" }.hasLights())
        VoimaLights.start(ctx)
        assertFalse(VoimaLights.of(ctx).state.value.supported)
    }

    @Test fun ofTheMakersKeysOnlyBrightnessAndVolumeMayChangeOnADuo() {
        // Every key is there, as on the player's Duo, so only the profile holds the others back.
        val firmware = VendorFirmware(ThorModel.DUO, { true }) { "1" }
        assertEquals(
            setOf(ThorSystemControls.KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL, ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL),
            VendorFirmware.KEYS.filterTo(mutableSetOf(), firmware::has),
        )
        assertFalse(firmware.hasChargingSwitch())
        assertFalse(firmware.hasTouchSwitch())
        assertEquals(DeviceProfile.DUO.tiles, PanelTile.entries.filterTo(mutableSetOf(), firmware::offers))
        // A key this firmware doesn't have is not made.
        assertFalse(VendorFirmware(ThorModel.DUO, { true }) { null }.has(ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL))
    }

    @Test fun thePanelNeverTouchesRetroidsOwnPanelOrPowerKeys() {
        on(ThorModel.DUO)
        val bridge = PanelPrivilegedBridge(ctx)
        assertFalse(bridge.setStockSuppressionActive(true))
        assertFalse(bridge.suppressStockAssistant())
        assertFalse(bridge.thawStock(true))
        assertFalse(bridge.refreezeStock())
        assertTrue(bridge.resumeStockAssistant())
        assertFalse(bridge.putSetting(SettingsNamespace.SYSTEM, PowerPlans.PERF_MODE, "2"))
        assertFalse(bridge.putSetting(SettingsNamespace.SYSTEM, FanPlans.KEY_MODE, "5"))
        assertNull(bridge.readSysfsOrProc(FanNodes.DUTY))
    }

    @Test fun powerIsBlockedOnADuo() =
        assertEquals(Blocked.LITE, PowerGate.check(ThorModel.DUO, standalone = false, setupDone = true))

    @Test fun theCpusZoneIsFoundByName() {
        val types = mapOf("thermal_zone3" to "cpuss-1", "thermal_zone7" to "cpuss-0", "thermal_zone10" to "gpuss-0")
        val fs = object : SysFs {
            override fun read(path: String) = types[path.removeSuffix("/type").substringAfterLast('/')]
            override fun list(dir: String) = types.keys.toList()
        }
        assertTrue(ThorLayout.cpuZone(fs, "cpuss-0")!!.endsWith("/thermal_zone7"))
        assertTrue(ThorLayout.cpuZone(fs, null)!!.endsWith("/thermal_zone3"))
        assertTrue(ThorLayout.cpuZone(fs, "gone")!!.endsWith("/thermal_zone3"))
    }

    private companion object {
        val PATHS = listOf(
            "/sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq", "/sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq",
            "/sys/class/kgsl/kgsl-3d0/max_pwrlevel", "/sys/class/gpio5_pwm2/duty", "/sys/class/gpio5_pwm2/state",
            "/sys/class/qcom-battery/charge_control_en", "/sys/class/power_supply/battery/current_max",
            "/sys/class/backlight/panel0-backlight/bl_power", "/sys/class/backlight/panel1-backlight/brightness",
            "/sys/class/leds/red/brightness", StickChip.LEFT, StickChip.RIGHT, "/sys/class/something_new/value",
        )
        val WRITES = PATHS.map { "echo 1 > $it" } + listOf(
            "chmod 444 /sys/class/kgsl/kgsl-3d0/max_pwrlevel",
            "echo 1 >/dev/null; echo 0 | tee /sys/class/qcom-battery/usb_in_disable",
            "settings put system performance_mode 2",
            WifiDebugLog.CMD_STOP,
            "settings put system fan_mode 6",
            "settings put system fan_speed 20000",
            "settings put system is_charging_separation 1",
            "settings put system percent_80_charge_limit 1",
            "settings put system joystick_light_enabled 1,1",
            "content insert --uri content://settings/system --bind name:s:fan_mode --bind value:i:5",
        )
    }

    /** A new player's tap on an access has to work on every device ([fi.voima.thor.core.priv.Privileges]). */
    @Test fun everyDeviceMayLiftAndroidsBlockOnAnAccess() {
        val lift = "appops set fi.voima.thor ACCESS_RESTRICTED_SETTINGS allow && echo ok"
        for (model in ThorModel.entries) assertTrue(model.name, HardwareGate.mayRun(lift, DeviceProfile.of(model).hardware))
    }
}
