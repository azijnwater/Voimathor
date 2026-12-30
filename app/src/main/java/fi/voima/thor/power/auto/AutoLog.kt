package fi.voima.thor.power.auto

import kotlin.math.roundToInt

/**
 * How Auto's last game went, for the bug report: kept in memory only, also after the game closed. A player reports a slow
 * game from the app, when the game is no longer in front.
 */
class AutoLog(private val now: () -> Long) {
    private class Level {
        var seconds = 0
        var fps = 0.0
        var busy = 0L
    }

    private var key: String? = null
    private var pkg = ""
    private var target = 0
    private var lastAt = 0L
    private var last = ""
    private var missed = 0
    private var tries = 0
    private var levels = sortedMapOf<Int, Level>()

    @Synchronized fun add(pkg: String, key: String, target: Int, level: Int, s: AutoSample, tried: Boolean, short: Boolean = s.fps < target - AutoController.MISS_FPS) {
        if (key != this.key || target != this.target) {
            this.key = key
            this.pkg = pkg
            this.target = target
            missed = 0
            tries = 0
            levels = sortedMapOf()
        }
        lastAt = now()
        if (tried) tries++
        if (!s.rendering) return
        if (short) missed++
        levels.getOrPut(level) { Level() }.apply {
            seconds++
            fps += s.fps
            busy += s.gpuBusy
        }
        val own = s.realFps?.takeIf { it.isFinite() }?.let { ", ${it.roundToInt()} rendered with ${s.frameGen}x" }.orEmpty()
        last = "${s.fps.roundToInt()} fps$own, GPU ${s.gpuBusy} % busy at level $level"
    }

    /** One line each; empty when no game ran with Auto since Voimathor started. [name] makes a game's name from its package and key. */
    @Synchronized fun lines(name: (String, String) -> String): List<Pair<String, String>> {
        val k = key ?: return emptyList()
        return listOf(
            "Last game" to "${name(pkg, k)}, target $target fps, ${(now() - lastAt) / 60_000} min ago",
            "Last reading" to last.ifEmpty { "no frames" },
            "Under target" to "$missed s of ${levels.values.sumOf { it.seconds }} s, $tries tries at a faster level",
        ) + levels.map { (l, v) ->
            "GPU level $l" to "${v.seconds} s, ${(v.fps / v.seconds).roundToInt()} fps, ${v.busy / v.seconds} % busy"
        }
    }
}
