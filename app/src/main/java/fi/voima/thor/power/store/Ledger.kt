package fi.voima.thor.power.store

import fi.voima.thor.power.device.HandBackState

/**
 * What power changed and what it was before (section 5). Record before making a change; the first record of a kind
 * wins, so a later record never overwrites the original "before".
 */
data class Ledger(
    /** Governor per policy id before power first changed it. */
    val governors: Map<Int, String> = emptyMap(),
    val framePackages: Set<String> = emptySet(),
    /** True once power drives the fan; [fanBefore] is the raw `fan_mode` read then (null when unreadable). */
    val fanDriven: Boolean = false,
    val fanBefore: Int? = null,
    val offlineCores: Set<Int> = emptySet(),
    /** AYN's `performance_mode` when power first tuned (Standard included); null when power hasn't tuned yet. */
    val perfModeBefore: Int? = null,
) {
    val isEmpty: Boolean get() = this == Ledger()

    fun governor(policy: Int, before: String) = if (policy in governors) this else copy(governors = governors + (policy to before))
    fun frameCap(pkg: String) = copy(framePackages = framePackages + pkg)
    fun fan(before: Int?) = if (fanDriven) this else copy(fanDriven = true, fanBefore = before)
    fun offline(cpu: Int) = copy(offlineCores = offlineCores + cpu)
    fun perfMode(before: Int) = if (perfModeBefore != null) this else copy(perfModeBefore = before)

    fun frameCapCleared(pkg: String) = copy(framePackages = framePackages - pkg)
    fun fanRestored() = copy(fanDriven = false, fanBefore = null)
    fun online(cpu: Int) = copy(offlineCores = offlineCores - cpu)

    /**
     * After a hand-back of [restored]: drops every entry it put back. A full hand-back brings every core online, so
     * the offline cores go too.
     */
    fun handedBack(restored: HandBackState) = Ledger(
        governors = governors - restored.governors.keys,
        framePackages = framePackages - restored.framePackages,
        fanDriven = fanDriven && !restored.fanDriven,
        fanBefore = fanBefore.takeUnless { restored.fanDriven },
        perfModeBefore = perfModeBefore.takeUnless { restored.perfModeBefore != null },
    )

    /** What the hand-back plan and the helper's own hand-back need. */
    fun handBackState() = HandBackState(governors, framePackages, fanDriven, perfModeBefore)
}
