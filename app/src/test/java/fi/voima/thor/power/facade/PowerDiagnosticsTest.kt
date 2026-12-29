package fi.voima.thor.power.facade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.About
import fi.voima.thor.core.Problem
import fi.voima.thor.core.ProblemLog
import fi.voima.thor.panel.root.WatchdogPolicy
import fi.voima.thor.power.auto.AutoLog
import fi.voima.thor.power.auto.AutoSample
import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.auto.FrameGen
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.auto.ResolvedTarget
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.engine.Desired
import fi.voima.thor.power.engine.FanWant
import fi.voima.thor.power.engine.Source
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.engine.Tuning
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PowerDiagnosticsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val engine = FakeEngine()
    private val fs = FakeThor.fs().apply {
        files["${FakeThor.CPUFREQ}/policy7/scaling_max_freq"] = "2419200\n"
        files["${FakeThor.CPUFREQ}/policy7/scaling_governor"] = "walt\n"
        files["/sys/class/kgsl/kgsl-3d0/max_pwrlevel"] = "4\n"
        files["/sys/class/gpio5_pwm2/duty"] = "20000\n"
    }
    private val tables = Tables.read(fs)
    private var clock = 0L
    private val reads = object : DiagnosticsReads {
        override fun about() = About("1.2.3 (45)", "Android 13 (API 33)", "AYN AYN Thor", "QCS8550, kalama")
        override fun rootUp() = true
        override fun now(tables: Tables?) = DeviceNow.read(fs, tables!!, "6")
    }
    private val auto = MutableStateFlow<AutoStatus?>(
        AutoStatus("com.game", "com.game", ResolvedTarget(FrameShare.HALF, 60, 120), 4, 492, parked = true, cooling = false, notRendering = false),
    )
    private val autoLog = AutoLog { clock }
    private val core = PowerCore(
        store, engine, FakeEnv(), MutableStateFlow(HelperStatus.Up(2)), auto, MutableStateFlow("com.game"),
        MutableStateFlow(tables), MutableStateFlow(PowerSample()), CoroutineScope(Dispatchers.Unconfined),
        reads = reads, autoLog = autoLog, clock = { clock },
    )

    @Test fun theLastGameUnderAutoStaysInTheReportAfterItClosed() {
        assertTrue("None since Voimathor started" in core.diagnosticsText())
        repeat(9) { autoLog.add("com.game", "com.game#steam:42", 60, 7, AutoSample(30.0, 30, true, 55, 50), tried = it == 3) }
        autoLog.add("com.game", "com.game#steam:42", 60, 5, AutoSample(60.0, 0, true, 70, 50), tried = false)
        auto.value = null
        clock = 5 * 60_000

        val text = core.diagnosticsText()
        for (line in listOf(
            "Last game: com.game#steam:42, target 60 fps, 5 min ago", "Last reading: 60 fps, GPU 70 % busy at level 5",
            "Under target: 9 s of 10 s, 1 tries at a faster level", "GPU level 7: 9 s, 30 fps, 55 % busy",
        )) assertTrue("$line in $text", line in text)

        val shared = core.diagnosticsText(nameOnlySavedGames = true)
        assertTrue("Last game: a game, target 60 fps" in shared)
        assertFalse("a game without its own settings isn't named", "steam:42" in shared)
    }

    @Test fun textHasEverySection() {
        core.createSetup("Quiet", Limits(mapOf(7 to 2_419_200), 492_000))
        core.saveGame(GameSettings("com.game", share = FrameShare.HALF))
        store.editLedger { it.governor(7, "walt").fan(4).offline(7) }
        engine.problem.value = "Root helper is not running"

        val text = core.diagnosticsText()
        for (expected in listOf(
            "App version: 1.2.3 (45)", "Android: Android 13 (API 33)", "Model: AYN AYN Thor", "SoC: QCS8550, kalama",
            "== Status ==", "Helper: up (connection 2)", "PServer: up",
            "== Settings ==", "Manage power: on", "Mode: AUTO", "Fan curve: 52°C 20%",
            "== Saved setups ==", "Quiet: policy7 2419200 kHz, GPU 492000 kHz",
            "== Tables ==", "policy0: cpus 0,1,2; 307200", "GPU: /sys/class/kgsl/kgsl-3d0; 0 719 MHz",
            "== Read now ==", "policy7: max 2419200 kHz, governor walt", "policy0: max unreadable kHz",
            "GPU max_pwrlevel: 4", "Online cores: 0-7", "fan_mode: 6", "Fan duty: 20000", "Fan state: unknown",
            "== Ledger ==", "Governors before: policy7 walt", "Fan driven: yes, fan_mode before 4", "Cores offline: 7",
            "== Game and Auto ==", "Game in front: com.game", "GPU level: 4, 492 MHz", "Big core parked: yes",
            "== Frame target ==", "Running: 60 fps at 120 Hz", "Screen rate: 120 Hz",
            "== Per-game settings ==", "com.game: target HALF",
            "== Last 20 problems ==", " Root helper is not running",
        )) {
            assertTrue("missing \"$expected\" in:\n$text", expected in text)
        }
    }

    @Test fun theBugReportHidesTheGameInWhatPowerHoldsAndWroteDown() {
        engine.desired.value = Desired(Tuning.Stock, mapOf("com.game" to 60), FanWant.Unmanaged, Source.GLOBAL)
        store.editLedger { it.frameCap("com.game") }

        assertFalse("com.game" in core.diagnosticsText(nameOnlySavedGames = true))
        assertTrue("Frame caps on: com.game\n" in core.diagnosticsText())

        core.saveGame(GameSettings("com.game", share = FrameShare.HALF))
        assertTrue("Frame caps on: com.game\n" in core.diagnosticsText(nameOnlySavedGames = true))
    }

    @Test fun theBugReportNamesOnlyGamesWithTheirOwnSettings() {
        val unnamed = core.diagnosticsText(nameOnlySavedGames = true)
        assertTrue("Game in front: a game\n" in unnamed)
        assertTrue("Auto session: a game\n" in unnamed)
        assertFalse("com.game" in unnamed)

        core.saveGame(GameSettings("com.game", share = FrameShare.HALF))
        val named = core.diagnosticsText(nameOnlySavedGames = true)
        assertTrue("Game in front: com.game\n" in named)
        assertTrue("Auto session: com.game\n" in named)
        assertTrue("Auto session: com.game (com.game)\n" in core.diagnosticsText())
    }

    @Test fun theBugReportLeavesOutTheNamesThePlayerGaveToSetups() {
        val setup = core.createSetup("Anna's Thor", Limits(mapOf(7 to 2_419_200), 492_000))
        core.selectSetup(setup.id)

        val report = core.diagnosticsText(nameOnlySavedGames = true)
        assertFalse(report, "Anna" in report)
        assertTrue(report, "Selected setup: ${setup.id}\n" in report)
        assertTrue(report, "policy7 2419200 kHz, GPU 492000 kHz (${setup.id})\n" in report)

        val own = core.diagnosticsText()
        assertTrue(own, "Selected setup: Anna's Thor\n" in own && "Anna's Thor: policy7 2419200 kHz" in own)
    }

        @Test fun aProblemsDetailShowsWhatWasAskedAndReadBack() {
        val detail = "policy3 max: asked 2803200, read 2016000, min 2803200\npolicy7 max: asked 3187200, read 2419200"
        engine.problemDetail.value = detail
        engine.problem.value = "Could not set the limits: middle cores, big cores"
        val text = core.diagnosticsText()
        val expected = "Problem now: Could not set the limits: middle cores, big cores\n" +
            "  policy3 max: asked 2803200, read 2016000, min 2803200\n  policy7 max: asked 3187200, read 2419200\n"
        assertTrue("missing status detail in:\n$text", expected in text)
        val log = text.substringAfter("== Last 20 problems ==\n")
        assertTrue(log, " Could not set the limits: middle cores, big cores\n  policy3 max: asked 2803200" in log)
    }

    @Test fun keepsTheLast20Problems() {
        for (i in 1..25) {
            clock = i * 1_000L
            engine.problem.value = "problem $i"
            engine.problem.value = null
        }
        val lines = core.diagnosticsText().substringAfter("== Last 20 problems ==\n").lines().filter { it.isNotBlank() }
        assertEquals(20, lines.size)
        assertTrue(lines.first().endsWith(" problem 6"))
        assertTrue(lines.last().endsWith(" problem 25"))
        assertFalse(lines.any { it.endsWith(" problem 5") })
    }

    @Test fun withoutReadsOrProblemsTheTextStillHasItsSections() {
        val bare = PowerCore(
            store, FakeEngine(), FakeEnv(), MutableStateFlow(HelperStatus.Stopped), MutableStateFlow<AutoStatus?>(null),
            MutableStateFlow(null), MutableStateFlow(null), MutableStateFlow(PowerSample()), CoroutineScope(Dispatchers.Unconfined),
        )
        val text = bare.diagnosticsText()
        assertTrue("App version: unknown" in text)
        assertTrue("Helper: stopped" in text)
        assertTrue("== Tables ==\nNot read" in text)
        assertTrue("== Read now ==\nNot read" in text)
        assertTrue("== Ledger ==\nEmpty" in text)
        assertTrue("Auto: no session" in text)
        assertTrue("== Last 20 problems ==\nNone" in text)
    }

    @Test fun problemLogDropsTheOldest() {
        val log = ProblemLog(limit = 3)
        (1..5).forEach { log.add(Problem(it.toLong(), "p$it")) }
        assertEquals(listOf("p3", "p4", "p5"), log.all().map { it.text })
    }

    @Test fun frameGenerationInPlainWords() {
        val a = AutoStatus("com.game", "com.game", ResolvedTarget(FrameShare.QUARTER, 30, 60), 4, 492, parked = false, cooling = false, notRendering = false)
        assertEquals("not seen", PowerDiagnostics.frameGen(a))
        assertEquals("checking without the cap", PowerDiagnostics.frameGen(a.copy(capLifted = true)))
        val inGame = a.copy(frameGen = FrameGen(2, 29.4, 58.8, FrameGenSource.GAME_LAYER), capLifted = true)
        assertEquals("2x, 29 rendered, 59 handed over, in the game's layer", PowerDiagnostics.frameGen(inGame))
        val dropping = a.copy(frameGen = FrameGen(3, 40.0, 120.0, FrameGenSource.GAME_LAYER, shownFps = 80.0), capLifted = true)
        assertEquals("3x, 40 rendered, 120 handed over (33% dropped), in the game's layer", PowerDiagnostics.frameGen(dropping))
        val overlay = a.copy(frameGen = FrameGen(2, 30.0, 60.0, FrameGenSource.OVERLAY, "com.fg.overlay/Overlay#9"))
        assertEquals("2x, 30 rendered, 60 handed over, from overlay com.fg.overlay/Overlay#9", PowerDiagnostics.frameGen(overlay))
        assertEquals("2x, 30 rendered, 60 handed over, from another app's overlay", PowerDiagnostics.frameGen(overlay, hideOverlay = true))
    }

    @Test fun deviceNowReadUsesSingleBatchedReadAll() {
        val singleReads = mutableListOf<String>()
        val batchReads = mutableListOf<List<String>>()
        val counting = object : SysFs {
            override fun read(path: String): String? {
                singleReads += path
                return fs.read(path)
            }
            override fun readAll(paths: List<String>): Map<String, String> {
                batchReads += paths
                return fs.readAll(paths)
            }
            override fun list(dir: String): List<String> = fs.list(dir)
        }

        val now = DeviceNow.read(counting, tables, " 6 ")
        assertEquals(0, singleReads.size)
        assertEquals(1, batchReads.size)
        assertEquals(11, batchReads.single().size)
        assertTrue(batchReads.single().all(WatchdogPolicy::isAllowedReadPath))
        assertEquals("2419200", now.capsKhz[7])
        assertEquals("walt", now.governors[7])
        assertEquals("4", now.gpuMaxLevel)
        assertEquals("0-7", now.online)
        assertEquals("6", now.fanMode)
        assertEquals("20000", now.duty)
        assertEquals(null, now.fanState)
    }
}
