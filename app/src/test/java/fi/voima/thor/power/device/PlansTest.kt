package fi.voima.thor.power.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeCapsTest {
    private val fs = FakeThor.fs()
    private val policies = ThorLayout.policies(fs)
    private val gpu = ThorLayout.gpu(fs)

    @Test fun maxAndAutoLeaveEverythingAtTheTop() {
        val top = Caps(mapOf(0 to 2016000, 3 to 2803200, 7 to 3187200), 0)
        val held = gpu!!.level(ModeCaps.MAX_GPU_KHZ)
        assertEquals("Max keeps the GPU at 615 MHz", 615_000, gpu!!.khz(held))
        assertEquals(top.copy(gpuLevel = held, gpuHeldAt = held), ModeCaps.of(PowerMode.MAX, policies, gpu))
        assertEquals("or at the top, when the player wants that", top.copy(gpuHeldAt = 0), ModeCaps.of(PowerMode.MAX, policies, gpu, gpuAtTop = true))
        assertEquals(top, ModeCaps.of(PowerMode.AUTO, policies, gpu))
    }

    @Test fun balancedCapsEveryClusterAt80PercentOnARealEntryAndLeavesTheGpu() {
        assertEquals(Caps(mapOf(0 to 1612800, 3 to 2304000, 7 to 2419200), 0), ModeCaps.of(PowerMode.BALANCED, policies, gpu))
    }

    @Test fun eachUnderclockIsSlowerThanTheOneBeforeAndSmallLeavesTheGpu() {
        val steps = (listOf(PowerMode.BALANCED) + PowerMode.UNDERCLOCKS).map { ModeCaps.of(it, policies, gpu) }
        steps.zipWithNext { a, b ->
            for (id in a.cpuKhz.keys) assertTrue("policy $id: $a, $b", b.cpuKhz.getValue(id) < a.cpuKhz.getValue(id))
        }
        assertEquals(0, steps[1].gpuLevel)
        assertTrue(steps[1].gpuLevel!! < steps[2].gpuLevel!! && steps[2].gpuLevel!! < steps[3].gpuLevel!!)
    }

    @Test fun batterySaverCaps55PercentAndGpu45Percent() {
        assertEquals(Caps(mapOf(0 to 1094400, 3 to 1401600, 7 to 1804800), 6), ModeCaps.of(PowerMode.BATTERY_SAVER, policies, gpu))
    }

    @Test fun batterySaverStepsTheBigCoreDownWhen55PercentLandsOnItsTopTwoSteps() {
        val sparse = ThorLayout.policies(FakeThor.fs(big = listOf(1000000, 1700000, 3187200)))
        assertEquals(1000000, ModeCaps.of(PowerMode.BATTERY_SAVER, sparse, gpu).cpuKhz[7])
        val mid = CpuPolicy(3, listOf(3, 4, 5, 6), listOf(1000000, 1100000, 2000000), emptyList())
        assertEquals("the rule is for the big core only", 1100000, ModeCaps.of(PowerMode.BATTERY_SAVER, listOf(mid), null).cpuKhz[3])
    }

    @Test fun customUsesTheOwnersLimitsMovedToRealEntries() {
        val caps = ModeCaps.of(PowerMode.CUSTOM, policies, gpu, Limits(mapOf(0 to 1500000, 3 to 9_999_999), gpuKhz = 500000))
        assertEquals(Caps(mapOf(0 to 1401600, 3 to 2803200, 7 to 3187200), 4), caps)
        assertEquals(Caps(mapOf(0 to 2016000, 3 to 2803200, 7 to 3187200), 0), ModeCaps.of(PowerMode.CUSTOM, policies, gpu))
    }

    @Test fun boostIsTheTopForAutoMaxCustomAndHandBackButNotTheBaseForBalancedAndSaver() {
        val fs = FakeThor.fs()
        for ((id, table) in listOf(3 to FakeThor.MID, 7 to FakeThor.BIG)) {
            fs.files["${FakeThor.CPUFREQ}/policy$id/scaling_available_frequencies"] = table.dropLast(1).joinToString(" ")
            fs.files["${FakeThor.CPUFREQ}/policy$id/scaling_boost_frequencies"] = "${table.last()}"
        }
        val boosted = ThorLayout.policies(fs)
        for (mode in listOf(PowerMode.AUTO, PowerMode.MAX, PowerMode.CUSTOM)) {
            assertEquals(mode.name, mapOf(0 to 2016000, 3 to 2803200, 7 to 3187200), ModeCaps.of(mode, boosted, gpu).cpuKhz)
        }
        assertEquals(3187200, ModeCaps.of(PowerMode.CUSTOM, boosted, gpu, Limits(mapOf(7 to 3_200_000))).cpuKhz[7])
        // 80 % of 2611200, the mid cluster's top below boost; 80 % of the boost step would be 2304000.
        assertEquals(2016000, ModeCaps.of(PowerMode.BALANCED, boosted, gpu).cpuKhz[3])
        assertEquals(Caps(mapOf(0 to 1094400, 3 to 1401600, 7 to 1804800), 6), ModeCaps.of(PowerMode.BATTERY_SAVER, boosted, gpu))
        val handBack = PowerPlans.handBack(boosted, gpu, (0..7).toList(), HandBackState())
        for ((id, top) in listOf(3 to 2803200, 7 to 3187200)) {
            assertTrue(Step.Write("${FakeThor.CPUFREQ}/policy$id/scaling_max_freq", "$top", PowerPlans.WRITABLE, PowerPlans.STOCK_MODE) in handBack)
        }
    }

    @Test fun noGpuMeansNoGpuCap() {
        assertEquals(null, ModeCaps.of(PowerMode.BATTERY_SAVER, policies, null).gpuLevel)
    }

    @Test fun governorIsWaltElseSchedutilAndPerformanceForMax() {
        val both = listOf("walt", "schedutil", "performance", "powersave")
        val noWalt = listOf("schedutil", "performance")
        assertEquals("walt", ModeCaps.governor(PowerMode.BALANCED, both))
        assertEquals("walt", ModeCaps.governor(PowerMode.AUTO, both))
        assertEquals("schedutil", ModeCaps.governor(PowerMode.BATTERY_SAVER, noWalt))
        assertEquals("performance", ModeCaps.governor(PowerMode.MAX, both))
        assertEquals("performance", ModeCaps.governor(PowerMode.CUSTOM, both, CustomGovernor.PERFORMANCE))
        assertEquals("walt", ModeCaps.governor(PowerMode.CUSTOM, both, CustomGovernor.BALANCED))
        assertEquals("powersave", ModeCaps.governor(PowerMode.CUSTOM, both, CustomGovernor.POWER_SAVE))
        assertEquals("schedutil", ModeCaps.governor(PowerMode.CUSTOM, noWalt, CustomGovernor.POWER_SAVE))
    }
}

class PowerPlansTest {
    private val fs = FakeThor.fs()
    private val policies = ThorLayout.policies(fs)
    private val gpu = ThorLayout.gpu(fs)!!
    private val p0 = "/sys/devices/system/cpu/cpufreq/policy0"
    private val kgsl = "/sys/class/kgsl/kgsl-3d0"

    @Test fun cpuCapIsWrittenWritableThenLockedReadOnly() {
        assertEquals(
            listOf("chmod 666 $p0/scaling_max_freq", "echo 1612800 > $p0/scaling_max_freq", "chmod 444 $p0/scaling_max_freq"),
            PowerPlans.cpuCap(policies[0], 1612800, currentMinKhz = 307200).statements(),
        )
    }

    @Test fun minAboveTheNewCapGoesToTheBottomFirst() {
        val steps = PowerPlans.cpuCap(policies[0], 1094400, currentMinKhz = 1401600)
        assertEquals(
            listOf(
                Step.Write("$p0/scaling_min_freq", "307200", "666", "444"),
                Step.Write("$p0/scaling_max_freq", "1094400", "666", "444"),
            ),
            steps,
        )
    }

    @Test fun aMinPinnedAtTheTopGoesToTheBottomEvenUnderAFullCap() {
        val top = policies[0].top
        val steps = PowerPlans.cpuCap(policies[0], top, currentMinKhz = top)
        assertEquals(
            listOf(
                Step.Write("$p0/scaling_min_freq", "307200", "666", "444"),
                Step.Write("$p0/scaling_max_freq", top.toString(), "666", "444"),
            ),
            steps,
        )
    }

    @Test fun aMinAtTheBottomIsLeftAlone() {
        val steps = PowerPlans.cpuCap(policies[0], policies[0].top, currentMinKhz = 307200)
        assertEquals(listOf(Step.Write("$p0/scaling_max_freq", policies[0].top.toString(), "666", "444")), steps)
    }

    @Test fun gpuWritesMinSlowestBeforeMaxAndLocksBoth() {
        assertEquals(
            listOf(
                "chmod 666 $kgsl/min_pwrlevel", "echo 8 > $kgsl/min_pwrlevel", "chmod 444 $kgsl/min_pwrlevel",
                "chmod 666 $kgsl/max_pwrlevel", "echo 4 > $kgsl/max_pwrlevel", "chmod 444 $kgsl/max_pwrlevel",
            ),
            PowerPlans.gpuCap(gpu, 4).statements(),
        )
    }

    /** The Pro's table: 124.8 MHz is there, but the GPU may only go there when the cap itself says so. */
    @Test fun theGpuStaysOffItsSlowestClockUnlessTheCapIsThatSlow() {
        val pro = GpuTable(kgsl, listOf(680, 615, 550, 475, 401, 348, 295, 220).map { it * 1_000_000L } + 124_800_000L)
        assertEquals(7, pro.floor)
        fun writes(level: Int) = PowerPlans.gpuCap(pro, level).filterIsInstance<Step.Write>()
            .map { it.path.substringAfterLast('/') to it.value }
        assertEquals(listOf("min_pwrlevel" to "8", "max_pwrlevel" to "0", "min_pwrlevel" to "7"), writes(0))
        assertEquals(listOf("min_pwrlevel" to "8", "max_pwrlevel" to "8"), writes(8))
    }

    @Test fun applyRunsGovernorThenCpuCapsThenGpuThenParkedCores() {
        val caps = ModeCaps.of(PowerMode.BATTERY_SAVER, policies, gpu)
        val governors = PowerPlans.governors(PowerMode.BATTERY_SAVER, policies)
        val steps = PowerPlans.apply(policies, gpu, caps, governors, offline = setOf(7)).filterIsInstance<Step.Write>()
        assertEquals(
            listOf(
                "policy0/scaling_governor", "policy3/scaling_governor", "policy7/scaling_governor",
                "policy0/scaling_max_freq", "policy3/scaling_max_freq", "policy7/scaling_max_freq",
                "kgsl-3d0/min_pwrlevel", "kgsl-3d0/max_pwrlevel", "cpu7/online",
            ),
            steps.map { it.path.split('/').takeLast(2).joinToString("/") },
        )
        assertEquals(listOf("walt", "walt", "walt"), steps.take(3).map { it.value })
        assertEquals("0", steps.last().value)
    }

    @Test fun readBackListsWhatApplyShouldLeave() {
        val caps = Caps(mapOf(0 to 1612800), 3)
        val checks = PowerPlans.readBack(policies.take(1), gpu, caps, mapOf(0 to "walt"))
        assertEquals(
            listOf(
                Step.ExpectFile("$p0/scaling_governor", "walt"),
                Step.ExpectFile("$p0/scaling_max_freq", "1612800"),
                Step.ExpectFile("$kgsl/max_pwrlevel", "3"),
            ),
            checks,
        )
    }

    @Test fun onlyCpu7IsEverParkedAndCpu0IsNeverTouched() {
        assertEquals(Step.Write("/sys/devices/system/cpu/cpu7/online", "0"), PowerPlans.coreOnline(7, false))
        assertEquals(Step.Write("/sys/devices/system/cpu/cpu7/online", "1"), PowerPlans.coreOnline(7, true))
        assertThrows(IllegalArgumentException::class.java) { PowerPlans.coreOnline(3, false) }
        assertThrows(IllegalArgumentException::class.java) { PowerPlans.coreOnline(0, true) }
    }

    @Test fun handBackRestoresStockClocksGovernorsGpuAndCores() {
        val steps = PowerPlans.handBack(policies, gpu, (0..7).toList(), HandBackState(governors = mapOf(3 to "schedutil")))
        val writes = steps.filterIsInstance<Step.Write>()
        assertTrue(Step.Write("$p0/scaling_max_freq", "2016000", "666", "644") in writes)
        assertTrue(Step.Write("$p0/scaling_min_freq", "307200", "666", "644") in writes)
        assertTrue(Step.Write("$p0/scaling_governor", "walt") in writes)
        assertTrue("ledger's governor wins", Step.Write("${policies[1].dir}/scaling_governor", "schedutil") in writes)
        assertTrue(Step.Write("$kgsl/max_pwrlevel", "0", "666", "644") in writes)
        assertTrue(Step.Write("$kgsl/min_pwrlevel", "8", "666", "644") in writes)
        assertEquals((1..7).map { "/sys/devices/system/cpu/cpu$it/online" }, writes.filter { it.path.endsWith("/online") }.map { it.path })
        assertTrue(writes.filter { it.path.endsWith("/online") }.all { it.value == "1" })
        assertTrue("nothing else without a ledger", steps.none { it is Step.Shell })
    }

    @Test fun handBackClearsFrameCapsAndResetsTheFan() {
        val state = HandBackState(
            framePackages = setOf("com.example.game"),
            fanDriven = true,
        )
        val shell = PowerPlans.handBack(policies, gpu, listOf(0, 7), state).filterIsInstance<Step.Shell>().map { it.command }
        assertEquals(
            FrameCap.clear("com.example.game").map { (it as Step.Shell).command } +
                FanPlans.vendorRaw(FanPlans.VENDOR_SMART).filterIsInstance<Step.Shell>().map { it.command },
            shell,
        )
    }
}

class FanPlansTest {
    @Test fun stockBouncesThroughSilentThenSetsQuickSetAndReadsBack() {
        assertEquals(
            listOf(
                Step.Shell("settings put system fan_mode 1"),
                Step.Shell("settings put system fan_mode 4"),
                Step.Shell("settings put system is_quick_set_performance_and_fan_enable 1"),
                Step.ExpectOutput("settings get system fan_mode", "4"),
            ),
            FanPlans.vendorRaw(FanPlans.VENDOR_SMART),
        )
    }

    @Test fun anotherVendorModeBouncesThroughSmart() {
        val steps = FanPlans.vendorRaw(0)
        assertEquals(Step.Shell("settings put system fan_mode 4"), steps[0])
        assertEquals(Step.Shell("settings put system fan_mode 0"), steps[1])
        assertThrows(IllegalArgumentException::class.java) { FanPlans.vendorRaw(FanPlans.VENDOR_CUSTOM) }
    }

    @Test fun enterCustomSetsTheVendorSpeedThenPassthroughAndTheEntryDutyInOneCommand() {
        assertEquals(
            listOf(
                Step.Shell(
                    "settings put system fan_speed 20500; settings put system fan_mode 6; " +
                        "echo 20500 > /sys/class/gpio5_pwm2/duty",
                ),
                Step.ExpectOutput("settings get system fan_mode", "6"),
            ),
            FanPlans.enterCustom(20500),
        )
    }

    @Test fun customStartsFromTheRunningDutyWithinTheFloorAndPeriod() {
        assertEquals(20500, FanPlans.entryDuty(20500, 50000))
        assertEquals(10000, FanPlans.entryDuty(3000, 50000))
        assertEquals(10000, FanPlans.entryDuty(null, 50000))
        assertEquals(50000, FanPlans.entryDuty(60000, 50000))
    }

    @Test fun screenOffSwitchOffWritesDutyThenStateAndChecksState() {
        assertEquals(
            listOf(
                Step.Write("/sys/class/gpio5_pwm2/duty", "0"),
                Step.Write("/sys/class/gpio5_pwm2/state", "0"),
                Step.ExpectFile("/sys/class/gpio5_pwm2/state", "0"),
            ),
            FanPlans.switchOff(),
        )
    }

    @Test fun fanModeValuesAndLegacyMigration() {
        assertEquals(listOf(0, 1, 4, 5, 6, 7, 8), FanMode.entries.map { it.value })
        assertEquals(listOf(FanMode.AUTO, FanMode.QUIET, FanMode.BALANCED, FanMode.PERFORMANCE, FanMode.CUSTOM), FanMode.PROFILES)
        // Stored ints are the shipped vendor values: Silent 1, Smart 4, Sport 5, Custom 6.
        assertEquals(FanMode.OFF, FanMode.of(0))
        assertEquals(FanMode.QUIET, FanMode.of(1))
        assertEquals(FanMode.AUTO, FanMode.of(4))
        assertEquals(FanMode.PERFORMANCE, FanMode.of(5))
        assertEquals(FanMode.CUSTOM, FanMode.of(6))
        assertEquals(FanMode.STOCK, FanMode.of(7))
        assertEquals(FanMode.BALANCED, FanMode.of(8))
        assertEquals(null, FanMode.of(2))
        // Per-game JSON names, old and current.
        assertEquals(FanMode.QUIET, FanMode.fromName("SILENT"))
        assertEquals(FanMode.AUTO, FanMode.fromName("SMART"))
        assertEquals(FanMode.PERFORMANCE, FanMode.fromName("SPORT"))
        assertEquals(FanMode.BALANCED, FanMode.fromName("LONGEVITY"))
        FanMode.entries.forEach { assertEquals(it, FanMode.fromName(it.name)) }
        assertEquals(null, FanMode.fromName("TURBO"))
        assertTrue((FanMode.PROFILES + FanMode.OFF).all { it.voimaDriven })
        assertFalse(FanMode.STOCK.voimaDriven)
    }
}

class FrameCapTest {
    @Test fun setUsesTheGameModeInterventionCommands() {
        assertEquals(
            listOf(
                "device_config put game_overlay com.example.game 'mode=2,fps=60'",
                "cmd game mode performance com.example.game",
                "cmd game set --mode 2 --fps 60 com.example.game",
            ),
            FrameCap.set("com.example.game", 60).statements(),
        )
    }

    @Test fun clearResetsAndDeletesTheOverlayConfig() {
        assertEquals(
            listOf(
                "cmd game reset com.example.game",
                "cmd game mode standard com.example.game",
                "device_config delete game_overlay com.example.game",
            ),
            FrameCap.clear("com.example.game").statements(),
        )
    }

    @Test fun refusesAnythingThatIsNotAPackageName() {
        assertThrows(IllegalArgumentException::class.java) { FrameCap.set("com.x; reboot", 60) }
        assertThrows(IllegalArgumentException::class.java) { FrameCap.clear("nodots") }
        assertThrows(IllegalArgumentException::class.java) { FrameCap.set("com.example.game", 0) }
    }
}
