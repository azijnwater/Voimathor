package fi.voima.thor.power.device

import fi.voima.thor.power.device.FakeThor.policy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThorLayoutTest {
    @Test fun readsEveryPolicyWithItsCpusTableAndGovernors() {
        val policies = ThorLayout.policies(FakeThor.fs())
        assertEquals(listOf(0, 3, 7), policies.map { it.id })
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5, 6), listOf(7)), policies.map { it.cpus })
        assertEquals(2016000, policies[0].top)
        assertEquals(307200, policies[0].bottom)
        assertEquals(3187200, policies[2].top)
        assertEquals(listOf("walt", "schedutil", "performance", "powersave"), policies[0].governors)
        assertEquals("/sys/devices/system/cpu/cpufreq/policy7", policies[2].dir)
    }

    @Test fun unsortedTablesAreSortedAndAMissingTableFallsBackToCpuinfo() {
        val fs = FakeFs()
        fs.policy(0, "0-2", listOf(300000, 2016000))
        fs.files["${FakeThor.CPUFREQ}/policy0/scaling_available_frequencies"] = "2016000 300000 1000000"
        fs.policy(3, "3-6", listOf(500000, 2800000))
        fs.files.remove("${FakeThor.CPUFREQ}/policy3/scaling_available_frequencies")
        val policies = ThorLayout.policies(fs)
        assertEquals(listOf(300000, 1000000, 2016000), policies[0].freqsKhz)
        assertEquals(listOf(500000, 2800000), policies[1].freqsKhz)
        assertEquals(listOf(0, 1, 2), policies[0].cpus)
    }

    @Test fun boostStepsJoinTheTableSortedAndDeduped() {
        val fs = FakeFs()
        fs.policy(7, "7", listOf(595200, 2956800, 3187200))
        val d = "${FakeThor.CPUFREQ}/policy7"
        fs.files["$d/scaling_available_frequencies"] = "2956800 595200 2956800 \n"
        fs.files["$d/scaling_boost_frequencies"] = "3187200 \n"
        val p = ThorLayout.policies(fs).single()
        assertEquals(listOf(595200, 2956800, 3187200), p.freqsKhz)
        assertEquals(3187200, p.top)
        assertEquals(2956800, p.nominalTop)
        assertEquals(3187200, p.nearest(3_500_000))
    }

    @Test fun noBoostFileLeavesTheTableAsListed() {
        val p = ThorLayout.policies(FakeThor.fs())[2]
        assertEquals(FakeThor.BIG, p.freqsKhz)
        assertEquals(p.top, p.nominalTop)
    }

    @Test fun cpuinfoMaxIsTheCeilingOfTheTable() {
        val fs = FakeFs()
        val d = "${FakeThor.CPUFREQ}/policy3"
        fs.policy(3, "3-6", listOf(499200, 2707200, 2803200))
        fs.files["$d/scaling_available_frequencies"] = "499200 2707200"
        assertEquals("cpuinfo_max_freq is added when no file lists it", listOf(499200, 2707200, 2803200), ThorLayout.policies(fs).single().freqsKhz)
        fs.files["$d/scaling_boost_frequencies"] = "2803200"
        fs.files["$d/cpuinfo_max_freq"] = "2707200"
        val boostOff = ThorLayout.policies(fs).single()
        assertEquals("boost steps above the ceiling (boost off) are left out", listOf(499200, 2707200), boostOff.freqsKhz)
        assertEquals(2707200, boostOff.nominalTop)
    }

    @Test fun aPolicyThatCantBeReadIsLeftOutAndTheBigCoreIsReportedOffline() {
        val fs = FakeThor.fs()
        fs.files.keys.removeAll { it.startsWith("${FakeThor.CPUFREQ}/policy7/") }
        fs.files["${FakeThor.CPUFREQ}/policy7"] = ""
        fs.files["/sys/devices/system/cpu/online"] = "0-6"
        assertEquals(listOf(0, 3), ThorLayout.policies(fs).map { it.id })
        assertTrue(ThorLayout.bigCoreOffline(fs))
        assertFalse(ThorLayout.bigCoreOffline(FakeThor.fs()))
    }

    @Test fun nearestTableEntryPrefersTheLowerOnATie() {
        val p = CpuPolicy(0, listOf(0), listOf(100, 200, 300), emptyList())
        assertEquals(200, p.nearest(240))
        assertEquals(200, p.nearest(250))
        assertEquals(300, p.nearest(9999))
        assertEquals(100, p.nearest(0))
    }

    @Test fun gpuLevelsAreFastestFirstAndMapToKhzBothWays() {
        val gpu = ThorLayout.gpu(FakeThor.fs())!!
        assertEquals("/sys/class/kgsl/kgsl-3d0", gpu.dir)
        assertEquals(8, gpu.slowest)
        assertEquals(719000, gpu.khz(0))
        assertEquals(295000, gpu.khz(7))
        assertEquals(7, gpu.level(295000))
        assertEquals(4, gpu.level(500000))
        assertEquals(0, gpu.level(2_000_000))
    }

    @Test fun gpuFallsBackToDevfreqAndToTheSecondPathAndSortsFastestFirst() {
        val devfreq = FakeFs(mutableMapOf("/sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies" to "220000000 719000000 492000000"))
        assertEquals(listOf(719000000L, 492000000, 220000000), ThorLayout.gpu(devfreq)!!.freqsHz)

        val other = FakeFs(mutableMapOf("${ThorLayout.GPU_FALLBACK}/gpu_available_frequencies" to "719000000 220000000"))
        assertEquals(ThorLayout.GPU_FALLBACK, ThorLayout.gpu(other)!!.dir)
        assertNull(ThorLayout.gpu(FakeFs()))
    }

    @Test fun thermalZonesPickCpuAndGpuTypesAndReportTheHottestInDegrees() {
        val fs = FakeFs()
        fun zone(n: Int, type: String, milli: String) {
            fs.files["/sys/class/thermal/thermal_zone$n/type"] = type
            fs.files["/sys/class/thermal/thermal_zone$n/temp"] = milli
        }
        zone(0, "aoss-0", "99000")
        zone(1, "cpu-0-0", "41000")
        zone(2, "cpuss-1", "47500")
        zone(3, "gpuss-0", "52000")
        zone(4, "gpuss-1", "garbage")
        zone(10, "cpu-1-1", "45000")
        zone(11, "battery", "30000")
        zone(12, "xo-therm", "42500")
        zone(13, "wls-therm", "-40960")
        val zones = ThorLayout.zones(fs)
        assertEquals(
            listOf("/sys/class/thermal/thermal_zone1/temp", "/sys/class/thermal/thermal_zone2/temp", "/sys/class/thermal/thermal_zone10/temp"),
            zones.cpu,
        )
        assertEquals(47, zones.cpuC(fs))
        assertEquals(52, zones.gpuC(fs))
        assertEquals(30.0, zones.batteryC(fs)!!, 1e-6)
        assertEquals(42.5, zones.skinC(fs)!!, 1e-6)
        assertNull(ThermalZones(emptyList(), emptyList()).cpuC(fs))
        assertNull(ThermalZones(emptyList(), emptyList()).batteryC(fs))
        assertNull(ThermalZones(emptyList(), emptyList()).skinC(fs))
    }

    @Test fun thermalZonesRejectSentinelsAndCompareConvertedUnits() {
        val fs = FakeFs()
        fs.files["/z/cpu0"] = "9999999"
        fs.files["/z/cpu1"] = "-273000"
        fs.files["/z/cpu2"] = "55000"
        fs.files["/z/cpu3"] = "72"
        val zones = ThermalZones(
            cpu = listOf("/z/cpu0", "/z/cpu1", "/z/cpu2", "/z/cpu3"),
            gpu = listOf("/z/cpu0", "/z/cpu1"),
        )
        assertEquals(72, zones.cpuC(fs))
        assertNull(zones.gpuC(fs))
    }

    @Test fun cpuListsInKernelAndSpaceSeparatedForms() {
        assertEquals((0..7).toList(), CpuList.parse("0-7\n"))
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 7), CpuList.parse("0-5,7"))
        assertEquals(listOf(0, 2, 4), CpuList.parse("0,2,4"))
        assertEquals(listOf(3, 4, 5, 6), CpuList.parse("3 4 5 6"))
        assertEquals(emptyList<Int>(), CpuList.parse(""))
        assertEquals(emptyList<Int>(), CpuList.parse(null))
        assertEquals(listOf(0, 7), CpuList.parse("0,-1,1-2-3,5-2,0-999999999,7"))
        val fs = FakeThor.fs().apply { files["/sys/devices/system/cpu/online"] = "0-6" }
        assertEquals((0..7).toList(), ThorLayout.possible(fs))
        assertEquals((0..6).toList(), ThorLayout.onlineCpus(fs))
    }

    @Test fun fanPeriodAndDutyPercent() {
        assertEquals(50000, FanNodes.period(FakeThor.fs()))
        assertEquals(50000, FanNodes.period(FakeFs()))
        assertEquals(40000, FanNodes.period(FakeFs(mutableMapOf(FanNodes.PERIOD to "40000"))))
        assertEquals(10000, FanNodes.duty(20, 50000))
        assertEquals(50000, FanNodes.duty(150, 50000))
        assertEquals(0, FanNodes.duty(50, 0))
        assertEquals(0, FanNodes.duty(50, -10))
        assertEquals(50, FanNodes.percent(25000, 50000))
        assertEquals(0, FanNodes.percent(25000, 0))
        assertEquals(0, FanNodes.percent(25000, -10))
        assertEquals(50, FanNodes.percent(50_000_000, 100_000_000))
    }
}
