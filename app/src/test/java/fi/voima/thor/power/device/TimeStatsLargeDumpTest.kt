package fi.voima.thor.power.device

import org.junit.Assert.assertEquals
import org.junit.Test

/** A dump the size of a busy Thor's: a long global section, then 40 layers with several histograms each. */
class TimeStatsLargeDumpTest {
    private val game = "com.example.game"

    private fun histogram(name: String, bins: Int, scale: Long) = buildString {
        append("$name histogram is as below:\n")
        append((0 until bins).joinToString(" ") { i -> "${i * 2}ms=${(i + 1) * scale}" }).append('\n')
    }

    private val dump = buildString {
        append("SurfaceFlinger TimeStats:\n")
        append("statsStart = 1733900000\nstatsEnd = 1733900001\ntotalFrames = 6000\nmissedFrames = 3\n")
        append("clientCompositionFrames = 12\nclientCompositionReusedFrames = 0\nrefreshRateSwitches = 0\n")
        append("compositionStrategyChanges = 0\ndisplayOnTime = 1000 ms\ndisplayRefreshRate = 120 fps\n")
        append("displayConfigStats is as below:\n120fps = 1000ms\n")
        append(histogram("presentToPresent", 40, 3))
        append(histogram("frameDuration", 30, 5))
        append(histogram("renderEngineTiming", 30, 2))
        for (i in 0 until 40) {
            val name = when (i) {
                17 -> "SurfaceView[$game/$game.MainActivity](BLAST)#812"
                18 -> "$game/$game.MainActivity#811"
                else -> listOf("StatusBar", "NavigationBar0", "ScreenDecorOverlay", "Wallpaper BBQ wrapper", "com.android.launcher3/.Launcher", "Voimathor panel")[i % 6] + "#$i"
            }
            val pkg = if (i == 17 || i == 18) game else listOf("com.android.systemui", "com.android.launcher3", "fi.voima.thor")[i % 3]
            append("layerName = $name\npackageName = $pkg\n")
            append("totalFrames = ${if (i == 17) 3600 else 100 + i}\ndroppedFrames = 0\nlateAcquireFrames = 0\n")
            append("badDesiredPresentFrames = 0\naverageFPS = ${if (i == 17) "59.9" else "1.5"}\n")
            append(histogram("present2present", 30, if (i == 17) 10 else 1))
            append(histogram("post2present", 20, 1))
            append(histogram("acquire2present", 20, 1))
            append(histogram("latch2present", 20, 1))
            append(histogram("desired2present", 20, 1))
            append(histogram("post2acquire", 20, 1))
        }
    }

    private fun gameOf(text: String) = TimeStats.gameLayer(TimeStats.parse(text), game)

    @Test fun findsTheGameAmongFortyLayers() {
        val all = TimeStats.parse(dump)
        assertEquals(120.0, all.refreshHz!!, 0.0)
        assertEquals(40, all.layers.size)
        assertEquals((0 until 40).associate { it * 2 to (it + 1) * 3L }, all.globalPresents)
        val layer = gameOf(dump)!!
        assertEquals(3600L, layer.totalFrames)
        assertEquals(59.9, layer.averageFps!!, 0.0)
        assertEquals((0 until 30).associate { it * 2 to (it + 1) * 10L }, layer.presents)
    }

    @Test fun theGameParseKeepsOnlyTheGamesLayers() {
        val only = TimeStats.parse(dump, game)
        assertEquals(listOf(3600L, 118L), only.layers.map { it.totalFrames })
        assertEquals(gameOf(dump), TimeStats.gameLayer(only, game))
    }

    /** A JVM proxy for the helper's cost, not the device number. Prints the time; asserts only the result. */
    @Test fun parsingTheLargeDumpAThousandTimes() {
        fun time(label: String, parse: () -> LayerStats?) {
            repeat(200) { parse() }
            val start = System.nanoTime()
            repeat(1000) { parse() }
            val ms = (System.nanoTime() - start) / 1e6
            println("TimeStats JVM proxy, $label: ${dump.length} chars, 1000 parses in ${"%.1f".format(ms)} ms")
            assertEquals(3600L, parse()!!.totalFrames)
        }
        time("all layers") { gameOf(dump) }
        time("game only") { TimeStats.gameLayer(TimeStats.parse(dump, game), game) }
    }
}
