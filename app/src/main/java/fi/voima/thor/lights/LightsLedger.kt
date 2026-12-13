package fi.voima.thor.lights

/**
 * Section 7: what hand-back puts back. Record before making the change; the first record wins, so a later write never
 * overwrites the original "before".
 */
data class LightsLedger(
    /** True once lights wrote a colour this managed period; [colourBefore] is the colour key read then (null: absent). */
    val colourRecorded: Boolean = false,
    val colourBefore: String? = null,
) {
    val isEmpty: Boolean get() = this == LightsLedger()

    fun colour(before: String?) = if (colourRecorded) this else copy(colourRecorded = true, colourBefore = before)

    /** After a hand-back: everything is put back. */
    fun handedBack() = LightsLedger()
}
