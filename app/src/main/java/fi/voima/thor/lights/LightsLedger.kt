package fi.voima.thor.lights

/**
 * What lights changed and what hand-back puts back. Record before making the change; the first record wins, so a later
 * write never overwrites the original "before".
 */
data class LightsLedger(
    /** True once lights wrote a colour this managed period; [colourBefore] is the colour key read then (null: absent). */
    val colourRecorded: Boolean = false,
    val colourBefore: String? = null,
    /** Original brightness key value saved before in-game Dim lowered it; null when not dimmed. */
    val brightnessBeforeDim: String? = null,
    /** True while in-game Off turned the sticks off and owes turning them back on. */
    val sticksOffInGame: Boolean = false,
) {
    val isEmpty: Boolean get() = this == LightsLedger()

    fun colour(before: String?) = if (colourRecorded) this else copy(colourRecorded = true, colourBefore = before)
    fun clearColour() = if (!colourRecorded && colourBefore == null) this else copy(colourRecorded = false, colourBefore = null)
    fun dim(before: String) = if (brightnessBeforeDim != null) this else copy(brightnessBeforeDim = before)
    fun clearDim() = if (brightnessBeforeDim == null) this else copy(brightnessBeforeDim = null)
    fun offInGame() = if (sticksOffInGame) this else copy(sticksOffInGame = true)
    fun clearOffInGame() = if (!sticksOffInGame) this else copy(sticksOffInGame = false)

    /** After a full hand-back: everything is put back. */
    fun handedBack() = LightsLedger()
}
