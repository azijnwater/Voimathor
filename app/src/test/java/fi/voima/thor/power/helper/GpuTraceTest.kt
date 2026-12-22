package fi.voima.thor.power.helper

import fi.voima.thor.power.device.GpuPeriodicity
import fi.voima.thor.power.device.TimeStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GpuTraceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun parsesRealThorKgslCtxLines() {
        val vk = GpuTraceMath.parseCtxLine("id: 26 type: ANY priority: 4 process: id.peanuts:game (522) tid: 594")
        assertEquals(KgslCtx(26, "ANY", 522), vk)

        val gl = GpuTraceMath.parseCtxLine("id: 31 type: GL priority: 8 process: ang.minecraftpe (15020) tid: 15124")
        assertEquals(KgslCtx(31, "GL", 15020), gl)

        assertNull(GpuTraceMath.parseCtxLine("flags: NO_GMEM_ALLOC"))
        assertNull(GpuTraceMath.parseCtxLine(""))
    }

    @Test fun prefersVulkanContextsOverGl() {
        val mixed = listOf(
            KgslCtx(10, "GL", 522),
            KgslCtx(26, "ANY", 522),
            KgslCtx(28, "VK", 522),
        )
        assertEquals(listOf(26, 28), GpuTraceMath.selectContexts(mixed))
        assertEquals(listOf(29, 31), GpuTraceMath.selectContexts(listOf(KgslCtx(31, "GL", 15020), KgslCtx(29, "GL", 15020))))
    }

    @Test fun parsesRealThorAdrenoTraceLines() {
        val trace = """
            # tracer: nop
            #
            # entries-in-buffer/entries-written: 2/2   #P:8
                     gmu_f2h-1444    [004] .....  5220.533511: adreno_cmdbatch_retired: ctx=31 ctx_prio=8 ts=2733120 inflight=0 recovery=none flags=none start=135657705 retire=135905007 rb_id=2, r/w=0/0, q_inflight=0, dq_id=4294967295, submitted_to_rb=135657630 retired_on_gmu=135905472 active=247301
                     gmu_f2h-1444    [003] .....  5220.549299: adreno_cmdbatch_retired: ctx=31 ctx_prio=8 ts=2739360 inflight=0 recovery=none flags=none start=135961057 retire=136208310 rb_id=2, r/w=0/0, q_inflight=0, dq_id=4294967295, submitted_to_rb=135960983 retired_on_gmu=136208782 active=247251
        """.trimIndent()
        val events = GpuTraceMath.parseTrace(trace)
        assertEquals(2, events.size)
        assertEquals(5220_533_511_000L, events[0].tsNs)
        assertEquals(247301L, events[0].activeTicks)
        assertEquals(5220_549_299_000L, events[1].tsNs)
        assertEquals(247251L, events[1].activeTicks)
    }

    /** Builds synthetic events and `frameReady` timestamps (at 60 Hz) from per-frame `(activeMs, submits)` specs. */
    private fun synth(frames: List<Pair<Double, Int>>): Triple<List<CmdBatchEvent>, LongArray, Pair<Long, Long>> {
        val baseNs = 5_000_000_000_000L
        val stepNs = 16_666_667L
        val ready = LongArray(frames.size + 1) { i -> baseNs + i * stepNs }
        val events = ArrayList<CmdBatchEvent>()
        frames.forEachIndexed { idx, (ms, submits) ->
            if (submits <= 0) return@forEachIndexed
            val ticksEach = ((ms * GpuTraceMath.TICKS_PER_MS) / submits).toLong()
            val frameEnd = ready[idx + 1]
            for (s in 0 until submits) {
                // Place events 0.1..5 ms before frameReady, matching Thor's hardware timing.
                val ts = frameEnd - 100_000L - (submits - 1 - s) * 800_000L
                events.add(CmdBatchEvent(ts, ticksEach))
            }
        }
        return Triple(events, ready, (baseNs - 1_000_000L) to (ready.last() + 1_000_000L))
    }

    @Test fun analyzes2x3x4xAndZeroFgGpuPeriodicity() {
        // 2x LSFG (BotW-like: 12.3 ms / 7 submits vs 6.1 ms / 3 submits).
        val (e2, r2, w2) = synth(List(24) { if (it % 2 == 0) 12.3 to 7 else 6.1 to 3 })
        val g2 = GpuTraceMath.analyze(e2, r2, w2.first, w2.second)!!
        assertEquals(2, g2.multiplier)
        assertTrue(g2.lagCorr > 0.80)
        assertTrue(g2.ratio >= 2.0)

        // 3x FG (15 ms / 6 submits vs 5 ms / 2 submits x2).
        val (e3, r3, w3) = synth(List(24) { if (it % 3 == 0) 15.0 to 6 else 5.0 to 2 })
        val g3 = GpuTraceMath.analyze(e3, r3, w3.first, w3.second)!!
        assertEquals(3, g3.multiplier)

        // 4x FG (18 ms / 6 submits vs 4 ms / 2 submits x3).
        val (e4, r4, w4) = synth(List(24) { if (it % 4 == 0) 18.0 to 6 else 4.0 to 2 })
        val g4 = GpuTraceMath.analyze(e4, r4, w4.first, w4.second)!!
        assertEquals(4, g4.multiplier)

        // ZeroFG / Hexagon NPU FG (real frame renders on GPU, generated frame has 0 GPU work).
        val (ez, rz, wz) = synth(List(24) { if (it % 2 == 0) 11.5 to 5 else 0.0 to 0 })
        val gz = GpuTraceMath.analyze(ez, rz, wz.first, wz.second)!!
        assertEquals(2, gz.multiplier)
        assertTrue(gz.ratio >= 50.0)
    }

    @Test fun refutesNativeSteadyAndMildlyAlternatingNativeGames() {
        // Native 60 fps (Minecraft-like: 12.9 ms / 1 submit every frame).
        val (en, rn, wn) = synth(List(30) { (12.85 + (it % 3) * 0.05) to 1 })
        val gn = GpuTraceMath.analyze(en, rn, wn.first, wn.second)!!
        assertTrue(gn.multiplier <= 0)

        // Native 60 fps game with mild alternating GPU load (e.g. shadow map every 2nd frame: 10 ms vs 8 ms -> 1.25x < 1.5x).
        val (ea, ra, wa) = synth(List(24) { if (it % 2 == 0) 10.0 to 4 else 8.0 to 4 })
        val ga = GpuTraceMath.analyze(ea, ra, wa.first, wa.second)!!
        assertTrue(ga.multiplier <= 0)
    }

    @Test fun aSteadyGpuBehindPairedFramesRefutesThem() {
        // 40 fps on a 60 Hz screen: frames wait for a refresh and come 16.7 and 33.3 ms apart, each as heavy as the last.
        val ready = LongArray(20).also { r -> for (i in 1 until r.size) r[i] = r[i - 1] + if (i % 2 == 0) 16_700_000L else 33_300_000L }
        val events = ready.drop(1).map { CmdBatchEvent(it - 100_000, 9 * 19_200) }
        assertEquals(0, GpuTraceMath.analyze(events, ready, 0, ready.last())!!.multiplier)
    }

    @Test fun recordedTracesOfFrameGenerationAreNeverTakenForAGameWithoutIt() {
        // Six of the helper's own traces of Elden Native with LSFG 2x. In 1 and 3 it stopped generating for a moment.
        val found = (1..6).map { i ->
            val lines = javaClass.getResourceAsStream("/framegen/elden-gpu-$i.txt")!!.bufferedReader().readLines()
            val ready = lines.first().split(' ').map { it.toLong() }.toLongArray()
            val events = GpuTraceMath.parseTrace(lines.drop(1).joinToString("\n"))
            GpuTraceMath.analyze(events, ready, events.first().tsNs, events.last().tsNs)!!.multiplier
        }
        assertEquals(listOf(GpuPeriodicity.UNSURE, 2, GpuPeriodicity.UNSURE, 2, 2, 2), found)
    }

    @Test fun returnsNullWhenTooFewFramesOverlap() {
        val (e, r, w) = synth(List(4) { if (it % 2 == 0) 12.0 to 6 else 6.0 to 2 })
        assertNull(GpuTraceMath.analyze(e, r, w.first, w.second))
    }

    @Test fun tracefsProbeCleansUpStaleInstanceAndOnClose() {
        val traceRoot = tmp.newFolder("tracing")
        val instances = File(traceRoot, "instances").apply { mkdirs() }
        val stale = File(instances, "voima_fg").apply { mkdirs() }
        val ctxDir = tmp.newFolder("ctx")
        val procDir = tmp.newFolder("proc")

        assertTrue(stale.exists())
        val probe = TracefsGpuProbe(traceRoot, ctxDir, procDir, sleep = {})
        assertFalse("stale instance from prior crash must be removed on init", stale.exists())

        // With a matching ctx + cmdline but no tracefs event files, probe fails and still cleans up the instance dir.
        File(ctxDir, "26").writeText("id: 26 type: ANY priority: 4 process: com.example.game (999) tid: 1000\n")
        File(procDir, "999").apply { mkdirs() }
        File(procDir, "999/cmdline").writeBytes("com.example.game\u0000".toByteArray())
        assertNull(probe.probe("com.example.game", 60) { null })
        assertFalse("instance dir must be removed on error", stale.exists())
        probe.close()
        assertFalse(stale.exists())
    }

    @Test fun frameReaderCallsGpuProbeOnlyForTier1OrSweep() {
        val pkg = "com.example.game"
        val layer = "SurfaceView[$pkg/$pkg.GameActivity](BLAST)#1"
        val stats = """
            displayRefreshRate = 60 fps
            layerName = $layer
            packageName = $pkg
            totalFrames = 60
            present2present histogram is as below:
            16ms=60
        """.trimIndent()
        val flatLatency = buildString {
            append("16666666\n")
            var t = 40_000_000_000_000L
            repeat(50) {
                t += 16_666_667L
                append("$t\t$t\t$t\n")
            }
        }
        val pacedLatency = buildString {
            append("16666666\n")
            var p = 40_000_000_000_000L
            var r = 40_000_000_000_000L
            repeat(50) { i ->
                p += 16_666_667L
                r += if (i % 2 == 0) 22_000_000L else 11_333_333L
                append("$p\t$p\t$r\n")
            }
        }
        var currentLatency = flatLatency
        val surface = SurfaceDump { args ->
            when {
                args == TimeStats.DUMP_AND_CLEAR_ARGS -> stats
                args.firstOrNull() == "--latency" -> currentLatency
                else -> ""
            }
        }
        var gpuCalls = 0
        val gpuProbe = object : GpuPeriodicityProbe {
            override fun probe(pkg: String, refreshHz: Int, latencyFetch: () -> String?): GpuPeriodicity {
                gpuCalls++
                return GpuPeriodicity(2, 0.80, 2.0)
            }
        }
        val reader = FrameReader(surface, gpuProbe)

        // Plain native game without sweep: Tier 2 must NOT run.
        val r1 = reader.read(pkg, 60, 60, probe = true, gpuSweep = false)!!
        assertEquals(0, gpuCalls)
        assertNull(r1.probe!!.periodicity)
        assertNull(r1.probe!!.gpuPeriodicity)

        // Plain native game WITH gpuSweep (e.g. uncapped cap-test): Tier 2 runs.
        val r2 = reader.read(pkg, 60, 60, probe = true, gpuSweep = true)!!
        assertEquals(1, gpuCalls)
        assertNotNull(r2.probe!!.gpuPeriodicity)

        // Tier 1 periodicity detected without sweep: Tier 2 runs to confirm.
        currentLatency = pacedLatency
        val r3 = reader.read(pkg, 60, 60, probe = true, gpuSweep = false)!!
        assertEquals(2, gpuCalls)
        assertEquals(2, r3.probe!!.periodicity?.multiplier)
        assertEquals(2, r3.probe!!.gpuPeriodicity?.multiplier)
    }
}
