package fi.voima.thor.power.auto

import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.store.FrameShare
import kotlin.math.abs
import kotlin.math.roundToInt

/** A target offered at a screen rate and the fps it runs at. */
data class FrameOffer(val share: FrameShare, val fps: Int) {
    val label: String get() = FrameTarget.name(share)
}

/** What a saved target runs as: the [running] target (may differ from the saved one) and its [fps] at [screenHz]. */
data class ResolvedTarget(val running: FrameShare, val fps: Int, val screenHz: Int) {
    val label: String get() = "$fps fps"
}

/**
 * The frame target. A saved [FrameShare] is a fixed rate, [REFERENCE_HZ] / divisor (120, 60, 40,
 * 30), not a share of the screen's rate now: switching the refresh rate leaves the target alone, and a target the
 * screen can't hold runs as the nearest faster one it can (120 on a 60 Hz screen runs at 60).
 */
object FrameTarget {
    /** Frame caps this firmware accepts. */
    val ACCEPTED_CAPS = setOf(30, 40, 45, 60, 90, 120)
    const val MIN_FPS = 30
    const val FALLBACK_FPS = 60

    /** The Thor's fastest panel mode; the targets are fractions of it. */
    const val REFERENCE_HZ = 120

    /** The fps [share] stands for, whatever the screen's rate. */
    fun fps(share: FrameShare): Int = REFERENCE_HZ / share.divisor

    fun name(share: FrameShare): String = "${fps(share)} fps"

    /**
     * The main panel's rate now: the larger of `peak_refresh_rate` and `min_refresh_rate` when both are set and
     * display 0 has a mode at that rate, else display 0's current mode rate. Null when neither gives one.
     */
    fun screenHz(rates: RefreshRates?, modesHz: List<Float>, currentHz: Float?): Int? {
        val peak = rates?.peak?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }
        val min = rates?.min?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }
        if (peak != null && min != null) {
            val set = maxOf(peak, min)
            modesHz.firstOrNull { it.isFinite() && abs(it - set) < 1f }?.let { return it.roundToInt() }
        }
        return currentHz?.takeIf { it.isFinite() && it > 0f }?.roundToInt()
    }

    /** Targets that [screenHz] can hold (the cap divides the rate evenly), at least 30 fps on an accepted cap, fastest first. */
    fun offered(screenHz: Int): List<FrameOffer> = FrameShare.entries
        .map { FrameOffer(it, fps(it)) }
        .filter { it.fps <= screenHz && screenHz % it.fps == 0 && it.fps >= MIN_FPS && it.fps in ACCEPTED_CAPS }

    /**
     * [saved] at [screenHz]: itself when offered, else the nearest faster offered target, else the fastest offered.
     * With no rate, or nothing offered, it holds 60.
     */
    fun resolve(saved: FrameShare, screenHz: Int?): ResolvedTarget {
        val offers = screenHz?.let { offered(it) }.orEmpty()
        if (screenHz == null || offers.isEmpty()) return ResolvedTarget(FrameShare.MATCH, FALLBACK_FPS, screenHz ?: FALLBACK_FPS)
        val pick = offers.lastOrNull { it.share.divisor <= saved.divisor } ?: offers.first()
        return ResolvedTarget(pick.share, pick.fps, screenHz)
    }

    /**
     * Older builds saved the target as a share of the screen's rate now. The target that keeps the fps such a
     * [share] ran at on a [screenHz] screen, so the upgrade changes nothing until the rate does, and then nothing.
     */
    fun fromScreenShare(share: FrameShare, screenHz: Int): FrameShare {
        val offers = FrameShare.entries
            .filter { screenHz % it.divisor == 0 }
            .map { it to screenHz / it.divisor }
            .filter { it.second >= MIN_FPS && it.second in ACCEPTED_CAPS }
        val ran = offers.lastOrNull { it.first.divisor <= share.divisor }?.second ?: offers.firstOrNull()?.second ?: FALLBACK_FPS
        return FrameShare.entries.minBy { abs(fps(it) - ran) }
    }

    /**
     * The reverse of [fromScreenShare], for a build that reads the target as a share of the screen's rate (settings
     * format 1, Stable 1.0.1): the share that runs at the fps [target] runs at on a [screenHz] screen.
     */
    fun toScreenShare(target: FrameShare, screenHz: Int): FrameShare {
        val fps = resolve(target, screenHz).fps
        return FrameShare.entries.firstOrNull { screenHz % it.divisor == 0 && screenHz / it.divisor == fps } ?: FrameShare.MATCH
    }
}
