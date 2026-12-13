package fi.voima.thor.power.auto

import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.store.FrameShare
import kotlin.math.abs
import kotlin.math.roundToInt

/** A share offered at a screen rate and the fps it runs at. */
data class FrameOffer(val share: FrameShare, val fps: Int) {
    val label: String get() = "${FrameTarget.name(share)} ($fps)"
}

/** What a saved share runs as: the [running] share (may differ from the saved one) and its [fps] at [screenHz]. */
data class ResolvedTarget(val running: FrameShare, val fps: Int, val screenHz: Int) {
    val label: String get() = "${FrameTarget.name(running)} ($fps)"
}

/** Section 7 and power-target-fps.md: shares of the main panel's refresh rate. */
object FrameTarget {
    /** Frame caps this firmware accepts. */
    val ACCEPTED_CAPS = setOf(30, 40, 45, 60, 90, 120)
    const val MIN_FPS = 30
    const val FALLBACK_FPS = 60

    fun name(share: FrameShare): String = when (share) {
        FrameShare.MATCH -> "Match screen"
        FrameShare.HALF -> "Half"
        FrameShare.THIRD -> "Third"
        FrameShare.QUARTER -> "Quarter"
    }

    /**
     * The main panel's rate now: the larger of `peak_refresh_rate` and `min_refresh_rate` when both are set and
     * display 0 has a mode at that rate, else display 0's current mode rate. Null when neither gives one.
     */
    fun screenHz(rates: RefreshRates?, modesHz: List<Float>, currentHz: Float?): Int? {
        val peak = rates?.peak?.trim()?.toFloatOrNull()
        val min = rates?.min?.trim()?.toFloatOrNull()
        if (peak != null && min != null) {
            val set = maxOf(peak, min)
            modesHz.firstOrNull { abs(it - set) < 1f }?.let { return it.roundToInt() }
        }
        return currentHz?.takeIf { it > 0f }?.roundToInt()
    }

    /** Shares that divide [screenHz] evenly, give at least 30 fps and land on an accepted cap, fastest first. */
    fun offered(screenHz: Int): List<FrameOffer> = FrameShare.entries
        .filter { screenHz % it.divisor == 0 }
        .map { FrameOffer(it, screenHz / it.divisor) }
        .filter { it.fps >= MIN_FPS && it.fps in ACCEPTED_CAPS }

    /**
     * [saved] at [screenHz]: itself when offered, else the nearest faster offered share. With no rate, or nothing
     * offered, it holds 60 as Match.
     */
    fun resolve(saved: FrameShare, screenHz: Int?): ResolvedTarget {
        val offers = screenHz?.let { offered(it) }.orEmpty()
        if (screenHz == null || offers.isEmpty()) return ResolvedTarget(FrameShare.MATCH, FALLBACK_FPS, screenHz ?: FALLBACK_FPS)
        val pick = offers.lastOrNull { it.share.divisor <= saved.divisor } ?: offers.first()
        return ResolvedTarget(pick.share, pick.fps, screenHz)
    }
}
