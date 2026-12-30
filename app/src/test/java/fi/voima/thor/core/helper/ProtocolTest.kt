package fi.voima.thor.core.helper

import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.power.helper.NoopGpuProbe
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.BufferFates
import fi.voima.thor.power.device.Bursts
import fi.voima.thor.power.device.FrameProbe
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.GpuPeriodicity
import fi.voima.thor.power.device.OverlayLayer
import fi.voima.thor.power.device.Periodicity
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.TimeStats
import fi.voima.thor.power.helper.DumpsysProcess
import fi.voima.thor.power.helper.FirstOf
import fi.voima.thor.power.helper.FrameReader
import fi.voima.thor.waitUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class WireTest {
    @Test fun everyRequestRoundTrips() {
        val requests = listOf(
            Request.Ping,
            Request.Read(listOf("/proc/stat", "/sys/a b\tc")),
            Request.Apply(
                listOf(
                    Step.Write("/sys/x", "1", "666", "444"),
                    Step.Write("/sys/y", "walt"),
                    Step.Shell("device_config put game_overlay com.a.b 'mode=2,fps=60'"),
                    Step.ExpectFile("/sys/x", "1"),
                    Step.ExpectOutput("settings get system fan_mode", "4"),
                ),
            ),
            Request.Shell("echo 'a\\b'\nls"),
            Request.Fan(12_500),
            Request.Fan(null),
            Request.Ledger(HandBackState()),
            Request.Ledger(
                HandBackState(
                    governors = mapOf(0 to "walt", 7 to "schedutil"),
                    framePackages = setOf("com.a.game", "org.b.emu"),
                    fanDriven = true,
                ),
            ),
            Request.Heard(setOf(102, 314)),
            Request.Heard(emptySet()),
            Request.Heard(setOf(304), swapped = true),
            Request.Holds(listOf(HoldCombo(1, setOf(314, 315), 600), HoldCombo(7, setOf(318), 2_000))),
            Request.Holds(listOf(HoldCombo(2, setOf(102), 300, ButtonPress.TWICE), HoldCombo(3, setOf(317), 0, ButtonPress.CLICK))),
            Request.Holds(emptyList()),
            Request.Key(3),
            Request.FocusedDisplay,
            Request.Press(102, true),
            Request.Press(102, false),
            Request.Live(true),
            Request.Live(false),
            Request.HomeLock(true),
            Request.HomeLock(false),
            Request.HomeLock(null),
            Request.Pass(314, true),
            Request.Pass(314, false),
            Request.CanPass(158),
            Request.Frames("com.example.game", 60, 120),
            Request.ReleaseScreenHz,
            Request.FramesStop,
            Request.Gyro(true, 312),
            Request.Gyro(false, null),
            Request.GyroTurn(-1000, 250),
            Request.GameIdentity,
        )
        for (r in requests) {
            val line = r.encode()
            assertTrue("one line: $line", '\n' !in line)
            assertEquals(r, Request.decode(line))
        }
    }

    @Test fun commandLinesReadAsPsPrintsThem() {
        val proc = kotlin.io.path.createTempDirectory("proc").toFile()
        try {
            fun process(pid: String, cmdline: String?) {
                val dir = java.io.File(proc, pid).apply { mkdirs() }
                if (cmdline != null) java.io.File(dir, "cmdline").writeText(cmdline)
            }
            process("100", "wine64\u0000C:\\Games\\My Game\\My Game.exe\u0000-windowed\u0000")
            process("9", "/system/bin/init\u0000second_stage\u0000")
            process("2", "")
            process("300", null)
            process("self", "not a pid")
            assertEquals(listOf("/system/bin/init second_stage", "wine64 C:\\Games\\My Game\\My Game.exe -windowed"), readCommandLines(proc))
        } finally {
            proc.deleteRecursively()
        }
        assertEquals(emptyList<String>(), readCommandLines(proc))
    }

    @Test fun nullsAndEscapesSurvive() {
        val fields = listOf("a\\b", null, "", "\\N", "t\tn\nr\r")
        assertEquals(fields, Wire.fields(Wire.line(fields)))
    }

    @Test fun pushesAreNotReplies() {
        assertEquals(HelperPush.Held(3), HelperPush.decode(HelperPush.Held(3).encode()))
        assertEquals(HelperPush.Began(3), HelperPush.decode(HelperPush.Began(3).encode()))
        assertEquals(HelperPush.Pressed(listOf(314, 315)), HelperPush.decode(HelperPush.Pressed(listOf(314, 315)).encode()))
        assertEquals(HelperPush.Pressed(emptyList()), HelperPush.decode(HelperPush.Pressed(emptyList()).encode()))
        assertNull(HelperPush.decode(Wire.ok("pong")))
        assertNull(HelperPush.decode(Wire.err("bad")))
    }

    @Test fun frameCodecRejectsNonFiniteDoubles() {
        for (bad in listOf("NaN", "Infinity", "-Infinity")) {
            try {
                FrameCodec.parse(listOf("60", bad, "0"))
                throw AssertionError("expected ProtocolException for $bad")
            } catch (_: ProtocolException) {
                // expected
            }
        }
        val parsed = FrameCodec.parse(
            listOf(
                "60", "60.0", "0", "0",
                "1", "60", "0", "60", "60", "ov", "NaN",
                "60", "Infinity",
                "2", "NaN", "5.0",
                "2", "0.8", "Infinity",
            ),
        )!!
        assertNull(parsed.probe?.overlay)
        assertNull(parsed.probe?.periodicity)
        assertNull(parsed.probe?.gpuPeriodicity)
        assertNull(parsed.overlay)
    }
}

class DispatchTest {
    private val device = FakeDevice()
    private val helper = Helper(device, { null }, FakeClock().now, quietLights(), noInput)

    private fun fields(reply: String) = Wire.fields(reply)

    @Test fun readsFilesFromTheTreeWithEmptyForMissing() {
        device.fs.files["/proc/stat"] = "cpu0 1 2 3 4\ncpu1 5 6 7 8\n"
        val reply = fields(helper.handle(Request.Read(listOf("/sys/devices/system/cpu/online", "/nope", "/proc/stat")).encode()))
        assertEquals(listOf("ok", "0-7", "", "cpu0 1 2 3 4\ncpu1 5 6 7 8"), reply)
        assertTrue(device.log.isEmpty())
    }

    @Test fun appliesStepsWithModesAndReportsReadBack() {
        val max = "${FakeThor.CPUFREQ}/policy0/scaling_max_freq"
        device.outputs = { if (it == "settings get system fan_mode") ShellResult(0, "6") else ShellResult(1, null) }
        val steps = listOf(
            Step.Write(max, "1612800", "666", "444"),
            Step.Shell("cmd game mode performance com.a.b"),
            Step.ExpectFile(max, "1612800"),
            Step.ExpectFile(max, "2016000"),
            Step.ExpectOutput("settings get system fan_mode", "4"),
        )
        val outcomes = fields(helper.handle(Request.Apply(steps).encode())).drop(1).map(StepOutcome::parse)
        assertEquals(
            listOf(
                StepOutcome(true),
                StepOutcome(false),
                StepOutcome(true, "1612800"),
                StepOutcome(false, "1612800"),
                StepOutcome(false, "6"),
            ),
            outcomes,
        )
        assertEquals(
            listOf("chmod 666 $max", "write $max 1612800", "chmod 444 $max", "sh cmd game mode performance com.a.b", "sh settings get system fan_mode"),
            device.log,
        )
        assertEquals("444", device.modes[max])
    }

    @Test fun failedWriteStillRestoresTheMode() {
        device.readOnly += "/sys/x"
        val reply = helper.handle(Request.Apply(listOf(Step.Write("/sys/x", "1", "666", "444"))).encode())
        assertEquals(listOf(StepOutcome(false)), fields(reply).drop(1).map(StepOutcome::parse))
        assertEquals("444", device.modes["/sys/x"])
    }

    @Test fun shellRepliesWithTheFirstLine() {
        device.outputs = { ShellResult(0, "QCS8550") }
        assertEquals(listOf("ok", "QCS8550"), fields(helper.handle(Request.Shell("getprop ro.soc.model").encode())))
        device.outputs = { ShellResult(0, null) }
        assertEquals(listOf("ok", null), fields(helper.handle(Request.Shell("true").encode())))
    }

    @Test fun badRequestsGetAnError() {
        assertEquals("err", fields(helper.handle("nonsense")).first())
        assertEquals("err", fields(helper.handle("fan\tlots")).first())
        assertEquals("err", fields(helper.handle("apply\tW\t/x")).first())
        assertEquals(listOf("ok", "pong"), fields(helper.handle("ping")))
    }
}

class FrameReaderTest {
    private val dump = """
        displayRefreshRate = 120 fps
        presentToPresent histogram is as below:
        8ms=120 16ms=60
        layerName = SurfaceView[com.example.game/com.example.game.MainActivity](BLAST)#812
        packageName = com.example.game
        totalFrames = 60
        present2present histogram is as below:
        16ms=50 17ms=6 25ms=4
    """.trimIndent()

    @Test fun enablesOnceClearsEachReadAndStops() {
        val calls = mutableListOf<List<String>>()
        val reader = FrameReader { args -> calls += args; if (args == TimeStats.DUMP_AND_CLEAR_ARGS) dump else "" }
        val w = reader.read("com.example.game", 60, 120)!!.window
        assertEquals(60L, w.frames)
        assertEquals(4L, w.late)
        assertEquals(4L, w.repeats)
        assertEquals(60_000.0 / (16 * 50 + 17 * 6 + 25 * 4), w.fps, 1e-9)
        reader.read("com.example.game", 60, 120)
        assertNull(reader.read("com.other.game", 60, 120))
        reader.stop()
        reader.stop()
        val enable = listOf("--timestats", "-enable")
        assertEquals(
            listOf(
                enable, TimeStats.DUMP_AND_CLEAR_ARGS, TimeStats.DUMP_AND_CLEAR_ARGS, TimeStats.DUMP_AND_CLEAR_ARGS, listOf("--list"),
                listOf("--timestats", "-disable", "-clear"),
            ),
            calls,
        )
    }

    @Test fun fallsBackWhenTheBinderCallFails() {
        val process = mutableListOf<String>()
        val surface = FirstOf({ null }, DumpsysProcess { cmd -> process += cmd; dump })
        assertEquals(60L, FrameReader(surface).read("com.example.game", 60, 120)!!.window.frames)
        assertEquals(TimeStats.DUMP_AND_CLEAR, process[1])
    }

    @Test fun retriesEnableAfterTransientNullDump() {
        var available = false
        val calls = mutableListOf<List<String>>()
        val reader = FrameReader { args ->
            calls += args
            if (!available) null else if (args == TimeStats.DUMP_AND_CLEAR_ARGS) dump else ""
        }
        assertNull(reader.read("com.example.game", 60, 120))
        available = true
        val w = reader.read("com.example.game", 60, 120)!!.window
        assertEquals(60L, w.frames)
        val enable = listOf("--timestats", "-enable")
        assertEquals(listOf(enable, enable, TimeStats.DUMP_AND_CLEAR_ARGS), calls)
    }

    @Test fun framesReplyRoundTrips() {
        fun trip(r: FrameRead?) = FrameCodec.parse(Wire.fields(Wire.ok(FrameCodec.fields(r))).drop(1))
        val w = FrameWindow(60, 59.5, 2, 1)
        assertEquals(FrameRead(w), trip(FrameRead(w)))
        assertNull(trip(null))
        val probed = FrameRead(
            w,
            FrameProbe(
                BufferFates(64, 60),
                Bursts(120, 62),
                OverlayLayer("com.fg.app/Overlay#9", 60.0),
                Periodicity(2, 0.85, 9.5),
                GpuPeriodicity(2, 0.80, 2.1),
            ),
            FrameWindow(61, 60.5, 0),
        )
        assertEquals(probed, trip(probed))
        val empty = FrameRead(w, FrameProbe(null, null, null))
        assertEquals(empty, trip(empty))
        val shown = FrameRead(FrameWindow(60, 62.5, 0, 0, 60.0), null, FrameWindow(120, 125.0, 0, shownFps = 120.0))
        assertEquals(shown, trip(shown))
    }

    @Test fun readsTheWindowOfAnOlderHelper() {
        assertEquals(FrameRead(FrameWindow(60, 59.5, 2)), FrameCodec.parse(listOf("60", "59.5", "2")))
        // 13-field legacy reply (before periodicity/gpuPeriodicity fields).
        val legacy = listOf("60", "59.5", "2", "1", "1", "64", "0", "120", "62", null, null, null, null)
        assertEquals(FrameRead(FrameWindow(60, 59.5, 2, 1), FrameProbe(BufferFates(64, 0), Bursts(120, 62), null)), FrameCodec.parse(legacy))
    }

    /** 19 fields, before the rates to show. */
    @Test fun aHelperWithoutTheRatesToShowGivesTheOnesItHas() {
        val read = FrameRead(
            FrameWindow(60, 62.5, 2, 1), FrameProbe(null, null, null, Periodicity(2, 0.85, 9.5)), FrameWindow(61, 60.5, 0),
        )
        assertEquals(read, FrameCodec.parse(FrameCodec.fields(read).dropLast(2)))
    }

    @Test fun framesRequestRoundTripsAndOlderRequestsStillDecode() {
        val r = Request.Frames("com.example.game", 60, 120, probe = true, overlay = "Overlay#9", gpuSweep = true)
        assertEquals(r, Request.decode(r.encode()))
        assertEquals(Request.Frames("com.example.game", 60, 120), Request.decode("frames\tcom.example.game\t60\t120"))
        assertEquals(Request.Frames("com.example.game", 60, 120, probe = true, overlay = "Overlay#9"), Request.decode("frames\tcom.example.game\t60\t120\t1\tOverlay#9"))
    }

    @Test fun staleLatencyLayerIsClearedSoNewSurfaceViewIsFoundWithoutDoubleDump() {
        val pkg = "com.example.emu"
        val menuLayer = "$pkg/$pkg.MainActivity#10"
        val gameLayer = "SurfaceView[$pkg/$pkg.GameActivity](BLAST)#20"
        val menuTimeStats = """
            displayRefreshRate = 60 fps
            layerName = $menuLayer
            packageName = $pkg
            totalFrames = 30
            present2present histogram is as below:
            33ms=30
        """.trimIndent()
        val oldLatency = "16666666\n" + (1..30).joinToString("\n") { i ->
            val t = 1_000_000_000L + i * 33_333_333L
            "$t\t$t\t$t"
        }
        val activeLatency = "16666666\n" + (1..40).joinToString("\n") { i ->
            val t = 5_000_000_000L + i * 16_666_666L
            "$t\t$t\t$t"
        }
        var inMenu = true
        val calls = mutableListOf<List<String>>()
        val reader = FrameReader { args ->
            calls += args
            when {
                args == TimeStats.DUMP_AND_CLEAR_ARGS -> if (inMenu) menuTimeStats else ""
                args == fi.voima.thor.power.device.LayerList.ARGS -> "$menuLayer\n$gameLayer\n"
                args == fi.voima.thor.power.device.Latency.args(menuLayer) -> oldLatency
                args == fi.voima.thor.power.device.Latency.args(gameLayer) -> activeLatency
                else -> ""
            }
        }
        // First read locks onto menuLayer from TimeStats.
        assertEquals(30L, reader.read(pkg, 60, 60)!!.window.frames)
        inMenu = false
        // Menu stops presenting; first fallback read consumes oldLatency, then 2 zero-frame reads clear the stale layer.
        reader.read(pkg, 60, 60)
        assertEquals(0L, reader.read(pkg, 60, 60)!!.window.frames)
        assertEquals(0L, reader.read(pkg, 60, 60)!!.window.frames)
        calls.clear()
        // Next read discovers gameLayer via --list and reuses its --latency dump without dumping it twice.
        val recovered = reader.read(pkg, 60, 60)!!
        assertTrue(recovered.window.frames > 0)
        assertEquals(1, calls.count { it == fi.voima.thor.power.device.Latency.args(gameLayer) })
    }

    @Test fun aStillGamesOldFramesAreNotCountedAgain() {
        val pkg = "com.example.game"
        val layer = "SurfaceView[$pkg/$pkg.MainActivity](BLAST)#20"
        fun rows(from: Int, to: Int) = (from..to).joinToString("") { i ->
            val t = 1_000_000_000L + i * 16_666_666L
            "\n$t\t$t\t$t"
        }
        var latency = "16666666" + rows(1, 60)
        val reader = FrameReader { args ->
            when (args) {
                fi.voima.thor.power.device.LayerList.ARGS -> "$layer\n"
                fi.voima.thor.power.device.Latency.args(layer) -> latency
                else -> ""
            }
        }
        assertTrue(reader.read(pkg, 60, 60)!!.window.frames > 0)
        // It stands still: SurfaceFlinger goes on listing the last frames it drew.
        repeat(12) { i -> assertEquals("read $i", 0L, reader.read(pkg, 60, 60)?.window?.frames ?: 0L) }
        latency += rows(700, 730)
        assertEquals(31L, (1..3).sumOf { reader.read(pkg, 60, 60)?.window?.frames ?: 0L })
    }

    @Test fun probeSkipsFrameTimelineAtFullRefreshWithoutBursts() {
        val pkg = "com.example.game"
        val gameLayer = "SurfaceView[$pkg/$pkg.MainActivity](BLAST)#812"
        val steady60 = "16666666\n" + (1..40).joinToString("\n") { i ->
            val t = 1_000_000_000L + i * 16_666_666L
            "$t\t$t\t$t"
        }
        val calls = mutableListOf<List<String>>()
        val reader = FrameReader { args ->
            calls += args
            when (args) {
                TimeStats.DUMP_AND_CLEAR_ARGS -> dump
                fi.voima.thor.power.device.Latency.args(gameLayer) -> steady60
                else -> ""
            }
        }
        // Target = 60 at 60 Hz, ~60 fps shown, no bursts -> --frametimeline -all is skipped.
        reader.read(pkg, 60, 60, probe = true)
        assertTrue(fi.voima.thor.power.device.Timeline.ARGS !in calls)
        // Target = 60 at 120 Hz (sub-refresh cap) -> --frametimeline -all IS read.
        calls.clear()
        reader.read(pkg, 60, 120, probe = true)
        assertTrue(fi.voima.thor.power.device.Timeline.ARGS in calls)
    }
}

/** A paired controller next to the Thor's own gamepad, whose buttons AYN's service tells the app about. */
class PairedControllerTest {
    private val device = FakeDevice().apply {
        fs.files[InputDeviceList.PATH] = """
            I: Bus=0003 Vendor=2020 Product=0112 Version=0001
            N: Name="Xbox Wireless Controller"
            H: Handlers=event5 js0
            B: KEY=7fff000000000000 0 0 0 0

            I: Bus=0005 Vendor=045e Product=0b13 Version=0001
            N: Name="Xbox Wireless Controller"
            H: Handlers=event9 js1
            B: KEY=7fff000000000000 0 0 0 0
        """.trimIndent()
    }
    private val nodes = mapOf("/dev/input/event5" to PipedOutputStream(), "/dev/input/event9" to PipedOutputStream())
    private val streams = nodes.mapValues { PipedInputStream(it.value, 4096) }
    private val own = nodes.getValue("/dev/input/event5")
    private val paired = nodes.getValue("/dev/input/event9")
    private val clock = FakeClock()
    private val helper = Helper(device, { null }, clock.now, quietLights(), openInput = { streams.getValue(it) }, gpuProbe = NoopGpuProbe)
    private val toHelper = PipedOutputStream()
    private val fromHelper = PipedInputStream(65536)
    private val replies = fromHelper.bufferedReader()

    private fun ask(r: Request) {
        toHelper.write((r.encode() + "\n").toByteArray())
        toHelper.flush()
        assertEquals(Wire.ok(), replies.readLine())
    }

    private fun serve(test: () -> Unit) {
        val input = PipedInputStream(toHelper, 65536)
        val output = PipedOutputStream(fromHelper)
        val serving = java.util.concurrent.Executors.newSingleThreadExecutor().submit { helper.serve(input, output) }
        test()
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        nodes.values.forEach { it.close() }
    }

    private fun PipedOutputStream.press(vararg codes: Int) {
        write(records(*codes.map { key(it, 1) }.toTypedArray(), *codes.map { key(it, 0) }.toTypedArray(), syn()))
        flush()
    }

    @Test fun itsButtonsRunShortcutsAlthoughTheAppHearsOfTheThorsOwn() = serve {
        ask(Request.Heard(setOf(314, 315)))
        ask(Request.Holds(listOf(HoldCombo(4, setOf(314, 315), 0, ButtonPress.CLICK), HoldCombo(5, setOf(312), 0, ButtonPress.CLICK))))
        paired.press(314, 315)
        assertEquals(HelperPush.Held(4).encode(), replies.readLine())
        // The Thor's own is still counted once, through the app.
        own.press(314, 315)
        own.press(312)
        assertEquals(HelperPush.Held(5).encode(), replies.readLine())
    }

    @Test fun aPressTheServiceAlsoTellsOfCountsOnce() = serve {
        ask(Request.Heard(setOf(314)))
        ask(Request.Holds(listOf(HoldCombo(4, setOf(314), 300, ButtonPress.TWICE), HoldCombo(5, setOf(312), 0, ButtonPress.CLICK))))
        ask(Request.Press(314, true))
        ask(Request.Press(314, false))
        paired.press(314)
        paired.press(312)
        assertEquals("one press, not two", HelperPush.Held(5).encode(), replies.readLine())
    }

    /** The app sends the combinations in the swapped codes, which only the Thor's own gamepad has then. */
    @Test fun itKeepsItsButtonsInAnAppWithTheOtherLayout() = serve {
        ask(Request.Heard(setOf(305), swapped = true))
        ask(Request.Holds(listOf(HoldCombo(4, setOf(305), 0, ButtonPress.CLICK), HoldCombo(5, setOf(304), 0, ButtonPress.CLICK))))
        paired.press(304)
        assertEquals(HelperPush.Held(4).encode(), replies.readLine())
    }
}

/** The helper on piped streams: replies in order, a push in between, and hand-back when the app goes away. */
class ConnectionTest {
    private val device = FakeDevice().apply {
        fs.files[InputDeviceList.PATH] = """
            I: Bus=0003 Vendor=0000 Product=0000 Version=0000
            N: Name="Thor Gamepad"
            H: Handlers=event5 js0
            B: KEY=7fff000000000000 0 0 0 0
        """.trimIndent()
    }
    private val pad = PipedOutputStream()
    private val padIn = PipedInputStream(pad, 4096)
    private val clock = FakeClock()
    private val homeLock = mutableListOf<Boolean>()
    private var focused: Int? = 4
    private val helper = Helper(
        device, { null }, clock.now, quietLights(),
        openInput = { node ->
            assertEquals("/dev/input/event5", node)
            padIn
        },
        gpuProbe = NoopGpuProbe,
        writeHomeLock = { homeLock += it; true },
        focusedDisplay = { focused },
    )

    private val toHelper = PipedOutputStream()
    private val helperIn = PipedInputStream(toHelper, 65536)
    private val fromHelper = PipedInputStream(65536)
    private val helperOut = PipedOutputStream(fromHelper)
    private val replies = fromHelper.bufferedReader()

    private fun send(r: Request) {
        toHelper.write((r.encode() + "\n").toByteArray())
        toHelper.flush()
    }

    private fun startServing(): java.util.concurrent.Future<List<StepOutcome>> =
        java.util.concurrent.Executors.newSingleThreadExecutor().submit<List<StepOutcome>> { helper.serve(helperIn, helperOut) }

    @Test fun repliesInOrderWithAPushBetween() {
        val serving = startServing()
        send(Request.Ping)
        assertEquals(Wire.ok("pong"), replies.readLine())
        send(Request.Holds(listOf(HoldCombo(9, setOf(314, 315), 0, ButtonPress.CLICK))))
        assertEquals(Wire.ok(), replies.readLine())

        pad.write(records(key(314, 1), syn(), key(315, 1), syn()))
        pad.flush()
        assertEquals(HelperPush.Held(9).encode(), replies.readLine())
        send(Request.Read(listOf("/sys/devices/system/cpu/possible")))
        assertEquals(Wire.ok("0-7"), replies.readLine())

        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        pad.close()
    }

    @Test fun aComboHeldForItsTimeFiresWhileStillHeld() {
        val ticking = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        helper.onTickNeeded = { ticking += it }
        val serving = startServing()
        send(Request.Holds(listOf(HoldCombo(4, setOf(314, 315), 600))))
        assertEquals(Wire.ok(), replies.readLine())
        // Nothing held: no ticker.
        assertEquals(emptyList<Boolean>(), ticking)

        pad.write(records(key(314, 1), syn(), key(315, 1), syn()))
        pad.flush()
        waitUntil("the ticker") { ticking.isNotEmpty() }
        assertEquals(listOf(true), ticking)
        // The ticker is due when the combo is, not every 100 ms.
        assertEquals(600L, helper.tickIntervalMs)
        clock.ms += 600
        helper.tick()
        assertEquals(HelperPush.Held(4).encode(), replies.readLine())
        assertEquals(listOf(true, false), ticking)

        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        pad.close()
    }

    /** What the game gets of these buttons is on the gamepad too, but the app has already told. */
    @Test fun aButtonTheAppHearsOfIsNotCountedAgainFromTheGamepad() {
        val serving = startServing()
        send(Request.Holds(listOf(HoldCombo(4, setOf(314), 300, ButtonPress.TWICE), HoldCombo(5, setOf(312), 0, ButtonPress.CLICK))))
        assertEquals(Wire.ok(), replies.readLine())
        send(Request.Heard(setOf(314)))
        assertEquals(Wire.ok(), replies.readLine())
        pad.write(records(key(314, 1), key(314, 0), key(314, 1), key(314, 0), key(312, 1), syn()))
        pad.flush()
        assertEquals(HelperPush.Held(5).encode(), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        pad.close()
    }

    /** Let through or given back, Back is on the gamepad after the app told of it. A service that never asks leaves the gamepad's. */
    @Test fun aPressOfBackCountsOnceByWhicheverWayItComes() {
        val serving = startServing()
        send(Request.Holds(listOf(HoldCombo(4, setOf(158), 300, ButtonPress.TWICE), HoldCombo(5, setOf(312), 0, ButtonPress.CLICK))))
        assertEquals(Wire.ok(), replies.readLine())
        send(Request.Heard(setOf(158)))
        assertEquals(Wire.ok(), replies.readLine())
        send(Request.CanPass(158))
        assertEquals("this gamepad has no Back", Wire.ok("0"), replies.readLine())
        for (down in listOf(true, false)) {
            send(Request.Press(158, down))
            assertEquals(Wire.ok(), replies.readLine())
        }
        pad.write(records(key(158, 1), key(158, 0), key(312, 1), key(312, 0), syn()))
        pad.flush()
        assertEquals("one press, not two", HelperPush.Held(5).encode(), replies.readLine())

        pad.write(records(key(158, 1), key(158, 0), key(158, 1), key(158, 0), syn()))
        pad.flush()
        assertEquals("only the gamepad", HelperPush.Held(4).encode(), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        pad.close()
    }

    /** Home reaches the helper only this way: the app keeps it from everything that reads the gamepad. */
    @Test fun aPressTheAppPassedOnCountsWithTheButtonsRead() {
        val serving = startServing()
        send(Request.Holds(listOf(HoldCombo(4, setOf(102, 310), 600), HoldCombo(5, setOf(102), 300, ButtonPress.TWICE))))
        assertEquals(Wire.ok(), replies.readLine())
        fun press(down: Boolean): List<String> {
            send(Request.Press(102, down))
            return generateSequence { replies.readLine() }.takeWhile { it != Wire.ok() }.toList()
        }
        val both = listOf(true, false, true, false).flatMap(::press)
        assertEquals(listOf(HelperPush.Held(5).encode()), both)

        pad.write(records(key(310, 1), syn()))
        pad.flush()
        // The combo runs once the helper has read the pad's button: until then the press counts alone, and is let go again.
        waitUntil("both buttons down") {
            press(true)
            helper.needsTick.also { if (!it) press(false) }
        }
        clock.ms += 600
        helper.tick()
        assertEquals(HelperPush.Held(4).encode(), replies.readLine())

        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        pad.close()
    }

    @Test fun steadyFanReschedulesTickerForShorterComboHold() {
        val ticking = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        helper.onTickNeeded = { ticking += it }
        val serving = startServing()
        val period = fi.voima.thor.power.device.FanNodes.period(device)
        device.fs.files[fi.voima.thor.power.device.FanNodes.DUTY] = "0"
        send(Request.Fan(period))
        assertEquals(Wire.ok(), replies.readLine())
        assertEquals(listOf(true), ticking)
        assertEquals(Helper.FAST_TICK_MS, helper.tickIntervalMs)

        // Advance ticks until the fan ramp settles at the steady 500 ms interval.
        repeat(100) {
            clock.ms += Helper.FAST_TICK_MS
            helper.tick()
            if (helper.tickIntervalMs == Helper.STEADY_TICK_MS) return@repeat
        }
        assertEquals(Helper.STEADY_TICK_MS, helper.tickIntervalMs)

        // Pressing a 200 ms hold while the fan is steady must ask the ticker to reschedule earlier.
        send(Request.Holds(listOf(HoldCombo(4, setOf(314, 315), 200))))
        assertEquals(Wire.ok(), replies.readLine())
        pad.write(records(key(314, 1), syn(), key(315, 1), syn()))
        pad.flush()
        waitUntil("the ticker again") { ticking.size >= 2 }
        assertEquals(listOf(true, true), ticking)
        assertEquals(200L, helper.tickIntervalMs)

        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        pad.close()
    }

    @Test fun inputHoldsTheButtonReaderWithoutPowerAndReportsLive() {
        var powerHeld = false
        helper.onPowerHeld = { powerHeld = it }
        val serving = startServing()
        send(Request.Live(true))
        assertEquals(Wire.ok(), replies.readLine())
        assertEquals(false, powerHeld)
        pad.write(records(key(315, 1), syn()))
        pad.flush()
        assertEquals(HelperPush.Pressed(listOf(315)).encode(), replies.readLine())
        pad.write(records(key(315, 0), syn()))
        pad.flush()
        assertEquals(HelperPush.Pressed(emptyList()).encode(), replies.readLine())

        send(Request.Release(HelperOwner.INPUT))
        assertEquals(Wire.ok(), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        pad.close()
    }

    @Test fun saysWhichScreenIsInUse() {
        val serving = startServing()
        send(Request.FocusedDisplay)
        assertEquals(Wire.ok("4"), replies.readLine())
        focused = null
        send(Request.FocusedDisplay)
        assertEquals(Wire.err("no display in use"), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        pad.close()
    }

    @Test fun theHomeLockGoesBackOnWithTheShortcutsUnlessThePlayerSwitchedItOff() {
        val serving = startServing()
        fun ask(r: Request) {
            send(r)
            assertEquals(Wire.ok(), replies.readLine())
        }
        ask(Request.HomeLock(false))
        ask(Request.Release(HelperOwner.INPUT))
        assertEquals(listOf(false, true), homeLock)
        ask(Request.HomeLock(false))
        ask(Request.HomeLock(null))
        ask(Request.Release(HelperOwner.INPUT))
        assertEquals("left off", listOf(false, true, false), homeLock)
        ask(Request.HomeLock(false))
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        assertEquals("the app went away", listOf(false, true, false, false, true), homeLock)
        pad.close()
    }

    @Test fun handsBackWithTheLastLedgerWhenTheAppGoesAway() {
        device.fs.files["/sys/devices/system/cpu/online"] = "0-6"
        val serving = startServing()
        send(Request.Ledger(HandBackState(framePackages = setOf("com.old.game"))))
        assertEquals(Wire.ok(), replies.readLine())
        send(Request.Ledger(HandBackState(framePackages = setOf("com.a.game", "org.b.emu"), governors = mapOf(0 to "schedutil"))))
        assertEquals(Wire.ok(), replies.readLine())
        toHelper.close()
        val outcomes = serving.get(5, TimeUnit.SECONDS)

        val writes = device.writes()
        assertEquals("write /sys/devices/system/cpu/cpu7/online 1", writes.first())
        val policy0 = "${FakeThor.CPUFREQ}/policy0"
        assertTrue("write $policy0/scaling_max_freq 2016000" in writes)
        assertTrue("write $policy0/scaling_governor schedutil" in writes)
        assertTrue("write ${FakeThor.CPUFREQ}/policy7/scaling_max_freq ${FakeThor.BIG.last()}" in writes)
        assertTrue("write /sys/class/kgsl/kgsl-3d0/max_pwrlevel 0" in writes)
        assertEquals("644", device.modes["$policy0/scaling_max_freq"])
        val cmds = device.commands()
        for (pkg in listOf("com.a.game", "org.b.emu")) {
            assertTrue("cmd game reset $pkg" in cmds)
            assertTrue("device_config delete game_overlay $pkg" in cmds)
        }
        assertTrue(cmds.none { "com.old.game" in it })
        assertTrue("fan untouched", cmds.none { "fan_mode" in it })
        assertTrue(outcomes.isNotEmpty())
    }

    @Test fun releaseHandsPowerBackOnceAndRepliesWithWhatItPutBack() {
        device.outputs = { c -> ShellResult(if (c == "cmd game reset com.a.game") 1 else 0, null) }
        val serving = startServing()
        send(Request.Ledger(HandBackState(governors = mapOf(0 to "performance"), framePackages = setOf("com.a.game", "org.b.emu"))))
        assertEquals(Wire.ok(), replies.readLine())
        send(Request.Release(HelperOwner.POWER))
        val restored = HandBackState(governors = mapOf(0 to "performance"), framePackages = setOf("org.b.emu"))
        assertEquals(Wire.ok(LedgerCodec.fields(restored)), replies.readLine())
        assertEquals("performance", device.fs.read("${FakeThor.CPUFREQ}/policy0/scaling_governor"))

        val before = device.log.size
        toHelper.close()
        assertEquals(emptyList<StepOutcome>(), serving.get(5, TimeUnit.SECONDS))
        assertEquals("closing doesn't hand back again", before, device.log.size)
    }

    /** Asked every 30 s while such a game runs, so it must not start a shell and `ps`. */
    @Test fun theGameIdentityStartsNoProcess() {
        val serving = startServing()
        device.commandLines = listOf("/system/bin/init", "wine64 C:\\Games\\Hades.exe", "steam.exe SteamLaunch AppId=1145360 -- Hades.exe")
        send(Request.GameIdentity)
        assertEquals(Wire.ok("steam:1145360"), replies.readLine())
        device.commandLines = emptyList()
        send(Request.GameIdentity)
        assertEquals(Wire.ok(null), replies.readLine())
        assertEquals(emptyList<String>(), device.commands())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
    }

    @Test fun handBackSetsSmartWhenTheFanWasDriven() {
        val serving = startServing()
        send(Request.Ledger(HandBackState(fanDriven = true)))
        assertEquals(Wire.ok(), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        val cmds = device.commands()
        assertEquals(
            listOf("settings put system fan_mode 1", "settings put system fan_mode 4", "settings put system is_quick_set_performance_and_fan_enable 1", "settings get system fan_mode"),
            cmds.filter { "fan" in it },
        )
    }

    @Test fun handBackPutsTheAynFanModeFromBeforeBack() {
        val serving = startServing()
        send(Request.Ledger(HandBackState(fanDriven = true, fanBefore = 5)))
        assertEquals(Wire.ok(), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        assertEquals("settings put system fan_mode 5", device.commands().last { "put system fan_mode" in it })
    }

    @Test fun handBackPutsTheAynPerformanceModeBack() {
        val serving = startServing()
        send(Request.Ledger(HandBackState(perfModeBefore = 2)))
        assertEquals(Wire.ok(), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        assertTrue(device.commands().contains("settings put system performance_mode 2"))
    }

    @Test fun handBackPutsThePlayersControllerLayoutBack() {
        val serving = startServing()
        send(Request.Ledger(HandBackState(layoutBefore = ControllerStyle.ODIN)))
        assertEquals(Wire.ok(), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        assertEquals(
            listOf("temp_abxy_layout_mode 1", "flip_button_layout 0", "no_create_gamepad_button_layout 0"),
            device.commands().filter { "layout" in it }.map { it.removePrefix("settings put system ") },
        )
    }

    @Test fun ledgerFieldsRoundTripThePerformanceMode() {
        val state = HandBackState(governors = mapOf(0 to "walt"), fanDriven = true, fanBefore = 5, perfModeBefore = 2, layoutBefore = ControllerStyle.XBOX)
        assertEquals(state, LedgerCodec.parse(LedgerCodec.fields(state)))
    }

    @Test fun keeperDrivingCountsAsDriven() {
        val serving = startServing()
        send(Request.Fan(25_000))
        assertEquals(Wire.ok(), replies.readLine())
        toHelper.close()
        serving.get(5, TimeUnit.SECONDS)
        assertTrue(device.commands().contains("settings put system fan_mode 4"))
    }

    @Test(expected = TimeoutException::class) fun servesUntilTheConnectionCloses() {
        val serving = startServing()
        try {
            serving.get(50, TimeUnit.MILLISECONDS)
        } finally {
            toHelper.close()
            serving.get(5, TimeUnit.SECONDS)
        }
    }
}
