package fi.voima.thor.power.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The frame generation detector on dumps shaped like the Thor's (SurfaceFlinger of 2026-12-20, Elden Native with its
 * built-in 2x frame generation). Timings are synthetic where a capture couldn't show the case.
 */
class FrameGenTest {
    private val game = "SurfaceView[dev.eldennative.android/dev.nxnative.android.GameActivity](BLAST)#8049"
    private val pkg = "dev.eldennative.android"
    private val ms = 1_000_000L

    /** `--latency` text: rows of (actualPresent, frameReady) in ms, desiredPresent equal to the present. */
    private fun latency(rows: List<Pair<Double, Double>>): String = buildString {
        append("16666666\n")
        rows.forEach { (present, ready) ->
            val p = (present * ms).toLong() + 40_000_000_000_000L
            val r = (ready * ms).toLong() + 40_000_000_000_000L
            append("$p\t$p\t$r\n")
        }
    }

    /** [n] real frames [periodMs] apart, each finishing with [perBurst] - 1 generated ones ~1 ms later, all shown. */
    private fun bursts(n: Int, perBurst: Int, periodMs: Double): String = latency(
        (0 until n).flatMap { i ->
            (0 until perBurst).map { k -> (i * periodMs + k * periodMs / perBurst + 10) to (i * periodMs + k * 1.0) }
        },
    )

    /** Frames [periodMs] apart with a little jitter in when they finish; every [repeatEvery]th comes a refresh late. */
    private fun steady(n: Int, periodMs: Double, repeatEvery: Int = 0): String {
        var t = 0.0
        return latency(
            (0 until n).map { i ->
                t += if (repeatEvery > 0 && i % repeatEvery == 0 && i > 0) 2 * periodMs else periodMs
                (t + 10) to (t + listOf(0.0, 1.5, -1.2, 0.7)[i % 4])
            },
        )
    }

    /** Display frames in `--frametimeline -all` form: per frame, the game's buffers with these states. */
    private fun timeline(frames: List<List<String>>): String = buildString {
        append("Number of display frames : ${frames.size}\n")
        frames.forEachIndexed { i, states ->
            append("Display Frame $i\nPrediction State : Valid\nJank Type : None\nVsync Period:  16.666666\n")
            append("----------------------------------------------------------------------------------------\n\n")
            states.forEach { state ->
                append("    Layer - TX - $game\n    Token: -1\n    Is Buffer?: 1\n    Owner Pid : 8381\n")
                append("    Scheduled rendering rate: 30 fps\n    Layer ID : 8049\n    Present State : $state\n")
                if (state == "Dropped") append("    Drop time :   1.264114\n")
                append("    Prediction State : None\n    Jank Type : None\n")
                append("    ----------------------------------------------------------------------------------------\n")
            }
            append("    Layer - TX - VoimathorPanelOverlay#8057 [*]\n    Token: -1\n    Is Buffer?: 1\n    Present State : Dropped\n")
        }
    }

    private fun judge(
        shown: Double,
        fates: BufferFates?,
        bursts: Bursts?,
        cap: Int? = null,
        overlay: OverlayLayer? = null,
        hz: Int = 60,
        periodicity: Periodicity? = null,
        gpuPeriodicity: GpuPeriodicity? = null,
    ) = FrameGenMath.judge(shown, FrameProbe(fates, bursts, overlay, periodicity, gpuPeriodicity), hz, cap)

    @Test fun pairsShownAsTheyCome() {
        val b = Latency.bursts(bursts(64, 2, 33.33))!!
        assertEquals(128, b.frames)
        assertEquals(64, b.bursts)
        val e = judge(60.0, BufferFates(64, 0), b) as FrameGenEvidence.Seen
        assertEquals(2, e.multiplier)
        assertEquals(30.0, e.realFps, 0.01)
        assertEquals(60.0, e.outputFps, 0.01)
        assertEquals(FrameGenSource.GAME_LAYER, e.source)
    }

    @Test fun triplesAreThreeX() {
        val b = Latency.bursts(bursts(42, 3, 50.0))!!
        val e = judge(60.0, BufferFates(63, 0), b) as FrameGenEvidence.Seen
        assertEquals(3, e.multiplier)
        assertEquals(20.0, e.realFps, 0.01)
    }

    @Test fun steadySixtyIsNoFrameGeneration() {
        val b = Latency.bursts(steady(128, 16.67))!!
        assertEquals(1.0, b.average, 0.01)
        assertEquals(FrameGenEvidence.None, judge(60.0, BufferFates(64, 0), b))
    }

    @Test fun occasionalRepeatsAreNoFrameGeneration() {
        val b = Latency.bursts(steady(128, 16.67, repeatEvery = 20))!!
        assertEquals(FrameGenEvidence.None, judge(57.0, BufferFates(62, 1), b))
    }

    @Test fun pairsCollapsingIntoOneRefreshShowAsDrops() {
        // Cap at the screen's rate (60 at 60 Hz): every pair lands in one refresh, the older buffer is dropped.
        val fates = Timeline.fates(timeline(List(64) { if (it % 2 == 0) listOf("Dropped", "Presented") else emptyList() } + List(6) { listOf("Presented") }), game)!!
        assertEquals(BufferFates(38, 32), fates)
        val e = judge(30.0, BufferFates(70, 62), Latency.bursts(steady(128, 33.3)), cap = 60) as FrameGenEvidence.Seen
        assertEquals(2, e.multiplier)
        assertEquals(28.3, e.realFps, 0.1)
    }

    @Test fun dropsUnderOwnCapNeedAReadWithoutIt() {
        // The 2026-12-20 capture: cap 30 on a 60 Hz screen, 64 shown and 60 dropped, 28.4 fps shown.
        assertEquals(FrameGenEvidence.CapCouldExplain, judge(28.4, BufferFates(64, 60), Latency.bursts(steady(128, 35.2)), cap = 30))
        // The same drops with the cap at the screen's rate: the cap can't be why.
        assertTrue(judge(28.4, BufferFates(64, 60), null, cap = 60) is FrameGenEvidence.Seen)
    }

    @Test fun aGameRenderingPastTheScreenIsNotFrameGeneration() {
        assertEquals(FrameGenEvidence.None, judge(60.0, BufferFates(64, 64), Latency.bursts(steady(128, 16.67))))
    }

    @Test fun mixedPairsAndDrops() {
        // Moving the camera: some pairs shown, some collapsed. 4 buffers per 2 real frames either way.
        val e = judge(45.0, BufferFates(48, 16), Bursts(96, 64)) as FrameGenEvidence.Seen
        assertEquals(2, e.multiplier)
        assertEquals(30.0, e.realFps, 0.01)
    }

    @Test fun unclearDropsAtOwnCapNeedAReadWithoutIt() {
        // The 2026-12-20 capture: LSFG 2x under Voimathor's 30 cap, 30.2 shown, 52 shown and 21 dropped, few bursts.
        assertEquals(FrameGenEvidence.CapCouldExplain, judge(30.2, BufferFates(52, 21), Bursts(126, 117), cap = 30))
        // The same reading without a cap is only unclear.
        assertEquals(FrameGenEvidence.Unclear, judge(30.2, BufferFates(52, 21), Bursts(126, 117)))
    }

    @Test fun dropsThatAddUpToNoMultiplierAreUnclear() {
        // LSFG 4x at 15 real fps while moving: 49 shown, 23 dropped, frames rarely finish together.
        assertEquals(FrameGenEvidence.Unclear, judge(20.6, BufferFates(49, 23), Bursts(110, 100)))
        // Barely any drops and no bursts stay a plain no.
        assertEquals(FrameGenEvidence.None, judge(57.0, BufferFates(62, 3), Bursts(128, 125)))
    }

    @Test fun tooFewBuffersSayNothing() {
        assertEquals(FrameGenEvidence.None, judge(10.0, BufferFates(5, 5), null))
        assertEquals(FrameGenEvidence.None, judge(0.0, BufferFates(64, 60), Bursts(128, 64)))
        assertNull(Latency.bursts(steady(10, 16.67)))
    }

    @Test fun overlayFromAnotherAppCountsAsShown() {
        val e = judge(30.0, BufferFates(30, 0), Bursts(64, 64), overlay = OverlayLayer("com.fg.overlay/Overlay#9", 60.2)) as FrameGenEvidence.Seen
        assertEquals(2, e.multiplier)
        assertEquals(FrameGenSource.OVERLAY, e.source)
        assertEquals(30.0, e.realFps, 0.01)
        assertEquals("com.fg.overlay/Overlay#9", e.overlay)
    }

    @Test fun timelineCountsOnlyTheGameLayersBuffers() {
        val text = timeline(List(64) { listOf("Dropped", "Presented") })
        assertEquals(BufferFates(64, 64), Timeline.fates(text, game))
        assertNull(Timeline.fates(text, "Other#1"))
        assertEquals(BufferFates(0, 64), Timeline.fates(text, "VoimathorPanelOverlay#8057"))
    }

    @Test fun latencyWindowFollowsPresents() {
        val text = steady(128, 16.67, repeatEvery = 10)
        val (first, newest) = Latency.window(text, 0, TimeStats.lateLimitMs(60, 60), 60)!!
        // A tenth of the frames come a refresh late: 10 frames per 183 ms.
        assertEquals(54.5, first.frames.toDouble(), 2.0)
        assertTrue(first.repeats in 4..7)
        assertEquals(first.late, first.repeats)
        val (again, same) = Latency.window(text, newest, TimeStats.lateLimitMs(60, 60), 60)!!
        assertEquals(0L, again.frames)
        assertEquals(newest, same)
    }

    @Test fun latencySkipsPendingRows() {
        val text = steady(30, 16.67) + "41198061274177\t9223372036854775807\t41198055351105\n"
        assertEquals(30, Latency.bursts(text)!!.frames)
    }

    private val mini = """
        Display 4630946441858561667 HWC layers:
        ---------------------------------------------------------------------------------------------------------------------------------------------------------------
         Layer name
                   Z |  Window Type |  Layer Class |  Comp Type |  Transform |   Disp Frame (LTRB) |          Source Crop (LTRB) |     Frame Rate (Explicit) (Seamlessness) [Focused]
        ---------------------------------------------------------------------------------------------------------------------------------------------------------------
         SurfaceView[dev.eldennative.android/[...]ve.android.GameActivity](BLAST)#8049
          rel      0 |            0 |            0 |     DEVICE |          0 |    0    0 1080 1920 |    0.0    0.0 1080.0 1920.0 | 60.00 Hz ExactOrMultiple      OnlySeamless    [*]
        ---------------------------------------------------------------------------------------------------------------------------------------------------------------
         com.fg.overlay/com.fg.overlay.Overlay#9001
          rel      0 |         2038 |            0 |     DEVICE |          0 |    0    0 1080 1920 |    0.0    0.0 1080.0 1920.0 |                                              [ ]
        ---------------------------------------------------------------------------------------------------------------------------------------------------------------
         com.chat.bubble/Bubble#9100
          rel      0 |         2038 |            0 |     DEVICE |          0 |  900  100 1080  280 |    0.0    0.0  180.0  180.0 |                                              [ ]
        ---------------------------------------------------------------------------------------------------------------------------------------------------------------

        Display 4630946482288158084 HWC layers:
        ---------------------------------------------------------------------------------------------------------------------------------------------------------------
         Layer name
                   Z |  Window Type |  Layer Class |  Comp Type |  Transform |   Disp Frame (LTRB) |          Source Crop (LTRB) |     Frame Rate (Explicit) (Seamlessness) [Focused]
        ---------------------------------------------------------------------------------------------------------------------------------------------------------------
         com.google.android.youtube/com.google.android.youtube.app.WatchWhileActivity#7990
          rel      0 |            1 |            0 |     DEVICE |          0 |    0    0 1080 1240 |    0.0    0.0 1080.0 1240.0 |                                              [*]
        ---------------------------------------------------------------------------------------------------------------------------------------------------------------

        h/w composer state:
    """.trimIndent()

    private fun stats(vararg layers: Triple<String, String, Map<Int, Long>>) = TimeStatsDump(
        60.0, emptyMap(),
        layers.map { (name, p, presents) -> LayerStats(name, p, presents.values.sum(), null, presents) },
    )

    @Test fun hwcTablesParseOnThisFirmware() {
        val displays = HwcLayers.parse(mini)
        assertEquals(2, displays.size)
        val top = HwcLayers.gameDisplay(displays, pkg)
        assertEquals(3, top.size)
        assertTrue(top[0].names(game))
        assertEquals(listOf("com.fg.overlay/com.fg.overlay.Overlay#9001"), HwcLayers.fullScreen(top).drop(1).map { it.name })
    }

    @Test fun overlayMustBeFullScreenOnTheGamesDisplay() {
        val gameWindow = FrameWindow(30, 30.0, 0)
        val dump = stats(
            Triple(game, pkg, mapOf(33 to 30L)),
            Triple("com.fg.overlay/com.fg.overlay.Overlay#9001", "com.fg.overlay", mapOf(16 to 60L)),
            Triple("com.chat.bubble/Bubble#9100", "com.chat.bubble", mapOf(16 to 60L)),
            // Video on the bottom screen: fast and full-screen there, but not over the game.
            Triple("com.google.android.youtube/com.google.android.youtube.app.WatchWhileActivity#7990", "com.google.android.youtube", mapOf(16 to 60L)),
            Triple("VoimathorPanelOverlay#8057", "fi.voima.thor", mapOf(16 to 60L)),
            Triple("com.ayn.floatingpanel/Overlay#8058", "com.ayn.floatingpanel", mapOf(16 to 60L)),
        )
        val candidates = Overlays.candidates(dump, pkg, gameWindow)
        assertEquals(3, candidates.size)
        assertEquals(OverlayLayer("com.fg.overlay/com.fg.overlay.Overlay#9001", 62.5), Overlays.pick(candidates, mini, pkg))
        assertNull(Overlays.pick(candidates.filterNot { it.first.startsWith("com.fg") }, mini, pkg))
        assertTrue(Overlays.candidates(dump, pkg, FrameWindow(60, 60.0, 0)).isEmpty())
    }

    @Test fun gameDisplayMatchesTruncatedPackageNameViaFullLayer() {
        val longPkg = "com.example.very.long.emulator.package.name"
        val fullLayer = "SurfaceView[$longPkg/com.example.GameActivity](BLAST)#42"
        val truncatedMini = mini.replace(
            "SurfaceView[dev.eldennative.android/[...]ve.android.GameActivity](BLAST)#8049",
            "SurfaceView[com.example.very[...]m.example.GameActivity](BLAST)#42",
        )
        val displays = HwcLayers.parse(truncatedMini)
        assertTrue(HwcLayers.gameDisplay(displays, longPkg).isEmpty())
        assertEquals(3, HwcLayers.gameDisplay(displays, longPkg, fullLayer).size)
    }

    @Test fun layerListPutsTheBlastSurfaceFirst() {
        val list = """
            61c844 ActivityRecordInputSink dev.eldennative.android/dev.nxnative.android.MainActivity#8015
            ActivityRecord{7f683b1 u0 dev.eldennative.android/dev.nxnative.android.GameActivity}#8035
            fb5ced0 dev.eldennative.android/dev.nxnative.android.GameActivity#8043
            Background for SurfaceView[dev.eldennative.android/dev.nxnative.android.GameActivity]#8050
            SurfaceView[dev.eldennative.android/dev.nxnative.android.GameActivity]#8048
            SurfaceView[dev.eldennative.android/dev.nxnative.android.GameActivity](BLAST)#8049
            VoimathorPanelOverlay#8057
        """.trimIndent()
        assertEquals(
            listOf(game, "SurfaceView[dev.eldennative.android/dev.nxnative.android.GameActivity]#8048", "fb5ced0 dev.eldennative.android/dev.nxnative.android.GameActivity#8043"),
            LayerList.gameLayers(list, pkg),
        )
    }

    @Test fun wholeMultipliersOnly() {
        assertEquals(2, FrameGenMath.whole(1.94))
        assertNull(FrameGenMath.whole(1.5))
        assertNull(FrameGenMath.whole(1.05))
        assertNull(FrameGenMath.whole(5.0))
        assertEquals(3, FrameGenMath.whole(3.2))
    }

    /** Synthesizes `--latency` text with flat 16.67 ms presents and repeating `deltasMs` for `ΔframeReady`. */
    private fun pacedLatency(deltasMs: List<Double>, count: Int): String {
        var r = 100.0
        val rows = ArrayList<Pair<Double, Double>>(count + 1)
        rows.add(116.67 to r)
        for (i in 0 until count) {
            r += deltasMs[i % deltasMs.size]
            rows.add((116.67 + (i + 1) * 16.67) to r)
        }
        return latency(rows)
    }

    @Test fun periodicityDetectsWellPaced2x3x4x() {
        // BotW 2x heavy (22.7 / 10.7 ms) and lighter (19.4 / 14.0 ms) scenes: 0 bursts (< 4 ms), 0 drops.
        val p2Heavy = Latency.periodicity(pacedLatency(listOf(22.7, 10.7), 60))!!
        assertEquals(2, p2Heavy.multiplier)
        assertTrue(p2Heavy.lagCorr > 0.85)
        assertEquals(12.0, p2Heavy.splitMs, 0.2)

        val p2Light = Latency.periodicity(pacedLatency(listOf(19.4, 14.0), 60))!!
        assertEquals(2, p2Light.multiplier)
        assertTrue(p2Light.lagCorr > 0.85)
        assertEquals(5.4, p2Light.splitMs, 0.2)

        // Well-paced 3x (34 / 8 / 8 ms) and 4x (44 / 7.5 / 7.5 / 7.5 ms).
        val p3 = Latency.periodicity(pacedLatency(listOf(34.0, 8.0, 8.0), 60))!!
        assertEquals(3, p3.multiplier)
        assertTrue(p3.lagCorr > 0.80)

        val p4 = Latency.periodicity(pacedLatency(listOf(44.0, 7.5, 7.5, 7.5), 60))!!
        assertEquals(4, p4.multiplier)
        assertTrue(p4.lagCorr > 0.80)
    }

    @Test fun periodicityRejectsNativeJitterAndSmallAlternatingWobble() {
        // Native 60 fps with realistic non-periodic jitter (like Thor Minecraft baseline: ~0.9 ms std, no periodicity).
        val jitter = listOf(0.2, -0.4, 0.7, 0.1, -0.8, 0.3, 0.5, -0.2, -0.6, 0.9, -0.1, 0.4, -0.5, 0.0, 0.6, -0.7, 0.2)
        var t = 100.0
        val nativeRows = (0 until 80).map { i ->
            t += 16.67
            (t + 10) to (t + jitter[i % jitter.size])
        }
        assertNull(Latency.periodicity(latency(nativeRows)))
        // Native 60 fps with a 30 Hz physics tick causing 1.7 ms CPU wobble (< 3.0 ms split threshold).
        assertNull(Latency.periodicity(pacedLatency(listOf(17.5, 15.8), 60)))
    }

    @Test fun periodicitySurvivesEarlierPause() {
        val rows = ArrayList<Pair<Double, Double>>()
        var r = 100.0
        // 10 frames, then a 300 ms stall, then 40 frames of 2x paced FG.
        for (i in 0 until 10) {
            r += 16.67
            rows.add((r + 10) to r)
        }
        r += 300.0
        rows.add((r + 10) to r)
        for (i in 0 until 40) {
            r += if (i % 2 == 0) 22.0 else 11.3
            rows.add((r + 10) to r)
        }
        val p = Latency.periodicity(latency(rows))!!
        assertEquals(2, p.multiplier)
    }

    private fun recorded(name: String): List<LongArray> = javaClass.getResourceAsStream("/framegen/$name.txt")!!
        .bufferedReader().readLines().map { l -> l.split(' ').map { it.toLong() }.toLongArray() }

    /** Frame intervals of [fps] on a [hz] Hz screen whose frames wait for a refresh, finishing within [jitterMs]. */
    private fun onRefreshes(fps: Double, hz: Double, jitterMs: Double, seed: Int): LongArray {
        val random = Random(seed)
        return LongArray(127) { i ->
            val due = Math.ceil((i + 1) * hz / fps - 1e-6) * 1000 / hz
            ((1_000 + due + (random.nextDouble() - 0.5) * jitterMs) * ms).toLong()
        }
    }

    @Test fun recordedFrameGenerationIsSeenAlsoWhenItsPairsDrift() {
        // Ten looks at Elden Native with LSFG 2x, 2 s apart. The last one starts right after a hitch.
        val seen = recorded("elden-2x").map { Latency.periodicity(it)?.multiplier }
        assertTrue("$seen", seen.count { it == 2 } >= 9)
        assertTrue("$seen", seen.all { it == null || it == 2 })
    }

    @Test fun recordedGamesWithoutFrameGenerationNeverLookLikeIt() {
        // The 12 looks at each game, out of 156 and 446, that come closest to it.
        for (game in listOf("botw-native-60", "silksong-native-60")) for (ready in recorded(game)) {
            // Every stretch the detection could have caught, not only the last.
            for (end in 30..ready.size step 6) assertNull(game, Latency.periodicity(ready.copyOf(end)))
        }
    }

    @Test fun unevenGamesWithoutFrameGenerationStayNone() {
        for (seed in 1..40) for ((fps, hz) in listOf(30 to 60, 40 to 60, 45 to 60, 50 to 60, 60 to 60, 40 to 120, 60 to 120)) {
            val p = Latency.periodicity(onRefreshes(fps.toDouble(), hz.toDouble(), 3.0, seed))
            // Without a GPU answer: frames that can't stay up equally long alternate by themselves.
            assertEquals(
                "$fps fps at $hz Hz", FrameGenEvidence.None,
                judge(fps.toDouble(), null, Bursts(127, 127), hz = hz, periodicity = p, gpuPeriodicity = null),
            )
            // With one: every frame costs the GPU the same.
            assertEquals(
                "$fps fps at $hz Hz", FrameGenEvidence.None,
                judge(fps.toDouble(), null, Bursts(127, 127), hz = hz, periodicity = p, gpuPeriodicity = GpuPeriodicity(0, 0.1, 1.1)),
            )
        }
    }

    @Test fun aGpuTraceWithoutPairsDecidesNothing() {
        val unsure = GpuPeriodicity(GpuPeriodicity.UNSURE, 0.1, 1.1)
        assertEquals(FrameGenEvidence.Unclear, judge(60.0, null, Bursts(127, 127), periodicity = Periodicity(2, 0.8, 9.0), gpuPeriodicity = unsure))
        assertEquals(FrameGenEvidence.None, judge(60.0, null, Bursts(127, 127), gpuPeriodicity = unsure))
    }

    @Test fun judgeCombinesTier1AndTier2WithFalsePositiveProtection() {
        val noDrops = BufferFates(64, 0)
        val noBursts = Bursts(128, 128)
        // Tier 2 confirms well-paced 2x FG (0 bursts, 0 drops).
        val confirmed = judge(
            60.0, noDrops, noBursts,
            periodicity = Periodicity(2, 0.72, 6.0),
            gpuPeriodicity = GpuPeriodicity(2, 0.80, 2.0),
        ) as FrameGenEvidence.Seen
        assertEquals(2, confirmed.multiplier)
        assertEquals(30.0, confirmed.realFps, 0.01)

        // Tier 2 explicitly refutes Tier 1 (e.g. native 60 fps game with 30 Hz CPU physics tick wobbling frameReady).
        assertEquals(
            FrameGenEvidence.None,
            judge(
                60.0, noDrops, noBursts,
                periodicity = Periodicity(2, 0.82, 5.5),
                gpuPeriodicity = GpuPeriodicity(0, 0.05, 1.12),
            ),
        )

        // Tier 2 alone (e.g. uncapped cap-test sweep when FG delays frameReady so Tier 1 is flat).
        val gpuOnly = judge(
            60.0, noDrops, noBursts,
            periodicity = null,
            gpuPeriodicity = GpuPeriodicity(2, 0.78, 2.1),
        ) as FrameGenEvidence.Seen
        assertEquals(2, gpuOnly.multiplier)

        // Tier 1 standalone fallback (when Tier 2 was unavailable) requires stricter margins.
        assertEquals(
            FrameGenEvidence.None,
            judge(60.0, noDrops, noBursts, periodicity = Periodicity(2, 0.48, 3.2), gpuPeriodicity = null),
        )
        val tier1Strong = judge(
            60.0, noDrops, noBursts,
            periodicity = Periodicity(2, 0.70, 5.0),
            gpuPeriodicity = null,
        ) as FrameGenEvidence.Seen
        assertEquals(2, tier1Strong.multiplier)

        // Real Thor 3x FG capture at 120 Hz: 60 fps shown with 33% drops (P=43, D=21, perShown=1.49) and period-2 shown alternation -> 3x!
        val threeXWithDrops = judge(
            59.7, BufferFates(43, 21), noBursts, hz = 120, cap = 120,
            periodicity = Periodicity(2, 0.93, 21.2),
            gpuPeriodicity = GpuPeriodicity(2, 0.85, 2.5),
        ) as FrameGenEvidence.Seen
        assertEquals(3, threeXWithDrops.multiplier)
        assertEquals(29.6, threeXWithDrops.realFps, 0.2)
        assertEquals(88.9, threeXWithDrops.outputFps, 0.3)
    }

    @Test fun wholeAndJudgeIgnoreNonFiniteInputs() {
        assertNull(FrameGenMath.whole(Double.NaN))
        assertNull(FrameGenMath.whole(Double.POSITIVE_INFINITY))
        assertNull(FrameGenMath.whole(Double.NEGATIVE_INFINITY))
        assertEquals(
            FrameGenEvidence.None,
            FrameGenMath.judge(Double.NaN, FrameProbe(null, null, OverlayLayer("ov", Double.NaN)), 120, null),
        )
        assertEquals(
            FrameGenEvidence.None,
            FrameGenMath.judge(60.0, FrameProbe(null, null, OverlayLayer("ov", Double.NaN)), 120, null),
        )
    }
}
