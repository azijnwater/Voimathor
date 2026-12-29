package fi.voima.thor.power.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TimeStatsTest {
    /**
     * Written from the spec's description: a global section, then one block per layer. Both panels present, so the
     * global histogram holds the game's 60 fps plus the bottom screen's 120 fps; the game layer holds only its own.
     */
    private val twoPanels = """
        SurfaceFlinger TimeStats:
        statsStart = 1733900000
        statsEnd = 1733900001
        totalFrames = 180
        missedFrames = 0
        clientCompositionFrames = 0
        displayOnTime = 1000 ms
        displayRefreshRate = 120 fps
        presentToPresent histogram is as below:
        8ms=120 16ms=50 17ms=6 33ms=4
        frameDuration histogram is as below:
        2ms=100 3ms=80
        layerName = SurfaceView[com.example.game/com.example.game.MainActivity](BLAST)#812
        packageName = com.example.game
        totalFrames = 60
        droppedFrames = 0
        averageFPS = 59.2
        present2present histogram is as below:
        16ms=50 17ms=6 33ms=4
        post2present histogram is as below:
        1ms=60
        layerName = com.example.game/com.example.game.MainActivity#811
        packageName = com.example.game
        totalFrames = 2
        averageFPS = 1.0
        present2present histogram is as below:
        500ms=2
        layerName = StatusBar#77
        packageName = com.example.game
        totalFrames = 400
        present2present histogram is as below:
        8ms=400
        layerName = Voimathor panel#901
        packageName = fi.voima.thor
        totalFrames = 120
        averageFPS = 120.0
        present2present histogram is as below:
        8ms=120
    """.trimIndent()

    @Test fun readsTheGlobalSectionAndEveryLayer() {
        val dump = TimeStats.parse(twoPanels)
        assertEquals(120.0, dump.refreshHz!!, 0.0)
        assertEquals(mapOf(8 to 120L, 16 to 50L, 17 to 6L, 33 to 4L), dump.globalPresents)
        assertEquals(4, dump.layers.size)
        val game = dump.layers[0]
        assertEquals("com.example.game", game.packageName)
        assertEquals(60L, game.totalFrames)
        assertEquals(59.2, game.averageFps!!, 0.0)
        assertEquals("only present2present counts", mapOf(16 to 50L, 17 to 6L, 33 to 4L), game.presents)
    }

    @Test fun picksTheGamesBusiestLayerSkippingSystemBars() {
        val dump = TimeStats.parse(twoPanels)
        val game = TimeStats.gameLayer(dump, "com.example.game")!!
        assertTrue(game.layerName.startsWith("SurfaceView[com.example.game"))
        assertNull(TimeStats.gameLayer(dump, "com.other.game"))
    }

    @Test fun matchesByLayerNameWhenThePackageLineIsMissing() {
        val dump = TimeStats.parse(
            """
            displayRefreshRate = 60 fps
            layerName = SurfaceView[org.ppsspp.ppsspp/org.ppsspp.ppsspp.PpssppActivity]#4
            totalFrames = 30
            present2present histogram is as below:
            33ms=30
            """.trimIndent(),
        )
        assertEquals(30L, TimeStats.gameLayer(dump, "org.ppsspp.ppsspp")!!.totalFrames)
    }

    @Test fun theGameLayersRateDiffersFromTheGlobalOne() {
        val dump = TimeStats.parse(twoPanels)
        val limit = TimeStats.lateLimitMs(60, 120)
        val game = TimeStats.window(TimeStats.gameLayer(dump, "com.example.game")!!.presents, limit)
        val global = TimeStats.window(dump.globalPresents, limit)
        assertEquals(60L, game.frames)
        assertEquals(60 * 1000.0 / (16 * 50 + 17 * 6 + 33 * 4), game.fps, 1e-9)
        assertEquals(4L, game.late)
        assertEquals("both panels' presents", 180L, global.frames)
        assertEquals(180 * 1000.0 / (8 * 120 + 16 * 50 + 17 * 6 + 33 * 4), global.fps, 1e-9)
    }

    @Test fun theRateShownCountsWholeRefreshes() {
        fun shown(hz: Int?, vararg bins: Pair<Int, Long>) = TimeStats.window(mapOf(*bins), Double.MAX_VALUE, hz).shownFps
        assertEquals(40.0, shown(120, 25 to 40L), 0.01)
        assertEquals("some counted as 17", 60.0, shown(60, 16 to 40L, 17 to 20L), 0.01)
        assertEquals("one second with ten frames missed", 50.0, shown(60, 16 to 40L, 33 to 10L), 0.01)
        assertEquals("no rate, nothing to go by", 62.5, shown(null, 16 to 60L), 0.0)
        assertEquals("never more than 1 ms a frame, whatever rate it is told", 1000.0 / 9, shown(60, 8 to 120L), 0.01)
        assertEquals(0.0, shown(60), 0.0)
    }

    @Test fun lateMeansHalfARefreshIntervalOrMoreOverTheTargetPeriod() {
        assertEquals(1000.0 / 60 + 500.0 / 120, TimeStats.lateLimitMs(60, 120), 1e-9)
        val w = TimeStats.window(mapOf(16 to 10L, 20 to 1L, 24 to 1L, 25 to 2L, 40 to 3L), TimeStats.lateLimitMs(60, 120))
        assertEquals(6L, w.late)
        assertEquals(1000.0 / 30 + 500.0 / 120, TimeStats.lateLimitMs(30, 120), 1e-9)
        assertTrue(TimeStats.lateLimitMs(0, 0).isFinite())
        assertEquals(FrameWindow(0, 0.0, 0), TimeStats.window(emptyMap(), 25.0))
        val nonFinite = TimeStats.parse(
            """
            displayRefreshRate = NaN fps
            layerName = SurfaceView[com.example.game]#0
            packageName = com.example.game
            totalFrames = 10
            averageFPS = Infinity
            """.trimIndent(),
        )
        assertNull(nonFinite.refreshHz)
        assertNull(nonFinite.layers.single().averageFps)
    }

    @Test fun oddSpacingReadsTheSameAsTheCleanDump() {
        val odd = twoPanels.lines().joinToString("\r\n") { line ->
            when {
                line.startsWith("layerName") -> "\t" + line.replace(" = ", "=") + "   "
                line.startsWith("packageName") -> "  " + line.replace(" = ", " \t=  ")
                line.first().isDigit() -> line.replace(" ", "   \t ") + " "
                line.contains("histogram") -> "\n  $line\t"
                else -> line
            }
        }
        assertEquals(TimeStats.parse(twoPanels), TimeStats.parse(odd))
        assertEquals(TimeStats.parse(twoPanels, "com.example.game"), TimeStats.parse(odd, "com.example.game"))
    }

    @Test fun aGameParseBuildsOnlyThatGamesLayers() {
        val many = buildString {
            append("displayRefreshRate = 120 fps\npresentToPresent histogram is as below:\n8ms=10\n")
            for (i in 0 until 30) {
                append("layerName = com.android.systemui/Overlay$i#$i\npackageName = com.android.systemui\ntotalFrames = 999\n")
                append("present2present histogram is as below:\n8ms=999\n")
            }
            append(twoPanels.substringAfter("8ms=120 16ms=50 17ms=6 33ms=4\n"))
        }
        val game = TimeStats.parse(many, "com.example.game")
        assertEquals(120.0, game.refreshHz!!, 0.0)
        assertEquals("the system bar is the game's package but skipped", 2, game.layers.size)
        assertTrue(game.layers.all { it.packageName == "com.example.game" })
        assertEquals(TimeStats.gameLayer(TimeStats.parse(many), "com.example.game"), TimeStats.gameLayer(game, "com.example.game"))
        assertEquals(60L, TimeStats.gameLayer(game, "com.example.game")!!.totalFrames)
        assertEquals(emptyList<LayerStats>(), TimeStats.parse(many, "com.other.game").layers)
    }

    @Test fun aGameParseMatchesByLayerNameWithoutAPackageLine() {
        val dump = TimeStats.parse(
            """
            layerName = SurfaceView[org.ppsspp.ppsspp/org.ppsspp.ppsspp.PpssppActivity]#4
            totalFrames = 30
            present2present histogram is as below:
            33ms=30
            """.trimIndent(),
            "org.ppsspp.ppsspp",
        )
        assertEquals(mapOf(33 to 30L), dump.layers.single().presents)
    }

    @Test fun aLineWithABadTokenEndsTheHistogramUnmerged() {
        val dump = TimeStats.parse("presentToPresent histogram is as below:\n4ms=3\n8ms=1 9ms=x\n16ms=2\n")
        assertEquals(mapOf(4 to 3L), dump.globalPresents)
    }

    @Test fun emptyOrForeignTextGivesAnEmptyDump() {
        assertEquals(TimeStatsDump(null, emptyMap(), emptyList()), TimeStats.parse("TimeStats is disabled\n"))
    }
}

class ProcFilesTest {
    private val before = """
        cpu  1000 0 500 8000 100 0 0 0 0 0
        cpu0 100 0 50 800 50 0 0 0 0 0
        cpu1 100 0 50 800 0 0 0 0 0 0
        cpu7 10 0 10 1000 0 0 0 0 0 0
        intr 12345
    """.trimIndent()
    private val after = """
        cpu  2000 0 900 9000 100 0 0 0 0 0
        cpu0 160 0 80 850 60 5 5 0 0 0
        cpu1 100 0 50 900 0 0 0 0 0 0
        cpu3 500 0 0 500 0 0 0 0 0 0
    """.trimIndent()

    @Test fun perCoreBusyPercentBetweenTwoReads() {
        val busy = ProcStat.busyPercent(ProcStat.parse(before), ProcStat.parse(after))
        assertEquals("cpu0: 100 busy of 160", 62, busy[0])
        assertEquals(0, busy[1])
        assertFalse("not in the first read", 3 in busy)
        assertFalse("offline in the second read", 7 in busy)
        assertFalse("the aggregate line is not a core", -1 in busy)
    }

    @Test fun parsesBusyAndTotal() {
        assertEquals(CoreTimes(busy = 150, total = 1000), ProcStat.parse(before)[0])
        assertEquals(setOf(0, 1, 7), ProcStat.parse(before).keys)
    }

    @Test fun meminfoTotalAndAvailable() {
        val m = ProcMeminfo.parse("MemTotal:       15728640 kB\nMemFree:          200000 kB\nMemAvailable:    5242880 kB\n")!!
        assertEquals(15728640L, m.totalKb)
        assertEquals(5242880L, m.availableKb)
        assertEquals(10485760L, m.usedKb)
        assertNull(ProcMeminfo.parse("MemTotal: 1 kB\n"))
        assertNull(ProcMeminfo.parse("MemTotal: 1000 kB\nMemAvailable: 18446744073709551617 kB\n"))
        assertNull("zero total must be rejected", ProcMeminfo.parse("MemTotal: 0 kB\nMemAvailable: 0 kB\n"))
        assertNull("available > total must be rejected", ProcMeminfo.parse("MemTotal: 1000 kB\nMemAvailable: 2000 kB\n"))
        assertNull("garbage must be rejected", ProcMeminfo.parse("MemTotal: abc kB\nMemAvailable: 100 kB\n"))
    }
}

class GamepadTest {
    private val devices = """
        I: Bus=0019 Vendor=0000 Product=0000 Version=0000
        N: Name="pmic_pwrkey"
        P: Phys=
        H: Handlers=event0
        B: PROP=0
        B: EV=3
        B: KEY=10000000000000 0

        I: Bus=0003 Vendor=2f24 Product=0135 Version=0110
        N: Name="Thor Gamepad"
        H: Handlers=kbd event5
        B: PROP=0
        B: EV=1b
        B: KEY=7fff000000000000 0 0 0 0
        B: ABS=3003f

        I: Bus=0005 Vendor=046d Product=b342 Version=0001
        N: Name="Keyboard"
        H: Handlers=sysrq kbd leds event7
        B: KEY=ffffffffffffffff ffffffffffffffff fffffffffffffffe

        I: Bus=0005 Vendor=045e Product=0b13 Version=0509
        N: Name="Xbox Wireless Controller"
        H: Handlers=event12 js0
        B: KEY=7fff000000000000 0 100040000000 0 0
    """.trimIndent()

    @Test fun picksDevicesWithBtnSouthAndReturnsTheirEventNodes() {
        assertEquals(listOf("/dev/input/event5", "/dev/input/event12"), InputDeviceList.gamepads(devices))
        assertEquals(emptyList<String>(), InputDeviceList.gamepads(""))
    }

    /** The Thor's own list: the AYN button is F24 on gpio-keys. The keyboard above has an F24 as well. */
    @Test fun theAynButtonIsReadToo() {
        val gpio = "\n\nI: Bus=0019 Vendor=0001 Product=0001 Version=0100\nN: Name=\"gpio-keys\"\nH: Handlers=event0\nB: EV=3\nB: KEY=4 0 8000000000000 0"
        assertEquals(listOf("/dev/input/event5", "/dev/input/event12", "/dev/input/event0"), InputDeviceList.shortcutNodes(devices + gpio))
        assertEquals(listOf("/dev/input/event5", "/dev/input/event12"), InputDeviceList.gamepads(devices + gpio))
        val withF24 = devices.replace("B: KEY=ffffffffffffffff ffffffffffffffff", "B: KEY=ffffffffffffffff ffffffffffffffff ffffffffffffffff")
        assertEquals(listOf("/dev/input/event5", "/dev/input/event12"), InputDeviceList.shortcutNodes(withF24))
    }

    /** Another controller with Back, or a gamepad of the Thor's without it, gives nothing back. */
    @Test fun onlyTheThorsOwnGamepadWithTheKeyCanBeWritten() {
        val own = devices.replace("Vendor=2f24 Product=0135", "Vendor=2020 Product=0112")
        assertFalse(InputDeviceList.ownPadHas(devices, 158))
        assertFalse("no Back on it", InputDeviceList.ownPadHas(own, 158))
        val withBack = own.replaceFirst("7fff000000000000 0 0 0 0", "7fff000000000000 0 40000000 0 0")
        assertTrue(InputDeviceList.ownPadHas(withBack, 158))
        assertEquals("/dev/input/event5", InputDeviceList.ownPad(withBack))

        // Odin/Nintendo layout uses Product=0111 ("Odin Controller"); the virtual mouse shares 0111 but lacks BTN_SOUTH.
        val odin = """
            I: Bus=0003 Vendor=2020 Product=0111 Version=00c8
            N: Name="ODIN Station Virtual Mouse"
            H: Handlers=event10
            B: EV=7
            B: KEY=670000 0 0 0 0

            I: Bus=0003 Vendor=2020 Product=0111 Version=0000
            N: Name="Odin Controller"
            H: Handlers=event9
            B: EV=b
            B: KEY=7fff000000000000 0 40000000 0 0
        """.trimIndent()
        assertEquals("/dev/input/event9", InputDeviceList.ownPad(odin))
        assertTrue(InputDeviceList.ownPadHas(odin, 315))
        assertTrue(InputDeviceList.ownPadHas(odin, 158))
    }

    @Test fun whatWasPressedForTheGameIsLetGoWhenTheAppGoes() {
        val own = devices.replace("Vendor=2f24 Product=0135", "Vendor=2020 Product=0112")
        val written = mutableListOf<InputRecord>()
        val pad = PadWriter({ own }) { _, bytes -> written += InputRecord.parse(bytes); true }
        pad.pass(158, true)
        pad.pass(314, true)
        pad.pass(314, false)
        written.clear()
        pad.releaseAll()
        pad.releaseAll()
        assertEquals(listOf(InputRecord.key(158, false)), written)
    }

    @Test fun bitmapWordsAreMostSignificantFirst() {
        assertTrue(InputDeviceList.hasBit("1 0", 64))
        assertFalse(InputDeviceList.hasBit("1 0", 0))
        assertTrue(InputDeviceList.hasBit("1", 0))
        assertTrue(InputDeviceList.hasBit("8000000000000000", 63))
        assertTrue(InputDeviceList.hasBit("1000000000000 0 0 0 0", 304))
        assertFalse(InputDeviceList.hasBit("1000000000000 0 0 0", 304))
    }

    private fun record(type: Int, code: Int, value: Int): ByteArray = ByteBuffer.allocate(InputRecord.SIZE)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putLong(1_733_900_000L).putLong(250_000L)
        .putShort(type.toShort()).putShort(code.toShort()).putInt(value)
        .array()

    @Test fun readsLittleEndian24ByteRecordsAndDropsAPartialTail() {
        val bytes = record(1, 314, 1) + record(1, 315, 2) + record(0, 0, 0) + record(1, 314, 0) + ByteArray(7)
        val out = mutableListOf<InputRecord>()
        InputRecord.readAll(ByteArrayInputStream(bytes)) { out += it }
        assertEquals(
            listOf(InputRecord(1, 314, 1), InputRecord(1, 315, 2), InputRecord(0, 0, 0), InputRecord(1, 314, 0)),
            out,
        )
        assertEquals(listOf(true, true, false, false), out.map { it.held })
        assertEquals(InputRecord(1, 304, 1), InputRecord.parse(record(0, 0, 0) + record(1, 304, 1), InputRecord.SIZE))
        assertEquals(InputRecord(0xffff, 0x8000, -1), InputRecord.parse(record(0xffff, 0x8000, -1)))

        val mixed = record(3, 0, 128) + record(0, 0, 0) + record(1, 304, 1) + record(3, 1, -128) + record(1, 304, 0)
        val keys = mutableListOf<InputRecord>()
        InputRecord.readAll(ByteArrayInputStream(mixed), keysOnly = true) { keys += it }
        assertEquals(listOf(InputRecord(1, 304, 1), InputRecord(1, 304, 0)), keys)
    }
}

class GameIdentityTest {
    @Test fun steamAppIdWins() {
        val ps = """
            ARGS
            /system/bin/init
            /data/data/com.example.deck/files/wine/bin/wine64 C:\windows\system32\explorer.exe /desktop
            /data/data/com.example.deck/files/wine/bin/wine64 C:\Games\Hades\Hades.exe
            steam.exe -silent SteamLaunch AppId=1145360 -- C:\Games\Hades\Hades.exe
        """.trimIndent()
        assertEquals("steam:1145360", GameIdentity.parse(ps.lines()))
    }

    @Test fun firstExeThatIsNotPlumbing() {
        val ps = """
            ARGS
            wine64 C:\windows\system32\wineboot.exe --init
            C:\windows\system32\services.exe
            Z:\home\games\steam\steamwebhelper.exe --type=renderer
            C:\Games\UnityCrashHandler64.exe --attach 1234
            /usr/bin/wine64 C:\Program Files\My Game\My Game.exe -windowed
            C:\Other\Second.exe
        """.trimIndent()
        assertEquals("My Game.exe", GameIdentity.parse(ps.lines()))
    }

    @Test fun exeWithoutAWindowsPath() {
        assertEquals("Celeste.exe", GameIdentity.parse("/usr/bin/wine64 Celeste.exe\n".lines()))
        assertEquals("Game.EXE", GameIdentity.parse("box64 /mnt/games/Game.EXE --fullscreen\n".lines()))
        assertEquals("game.exe", GameIdentity.parse("wine \"Z:/games/game.exe\"\n".lines()))
    }

    @Test fun nothingWhenOnlyPlumbingRuns() {
        assertNull(GameIdentity.parse("C:\\windows\\explorer.exe\nsvchost.exe -k\nsteam.exe\n/system/bin/surfaceflinger\n".lines()))
        assertNull(GameIdentity.parse("".lines()))
        assertNull(GameIdentity.parse("cat notes.exes\n".lines()))
    }
}
