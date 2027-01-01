package fi.voima.thor.lights

/**
 * What lights changed and what hand-back puts back. Record before making the change; the first record wins, so a later
 * write never overwrites the original "before".
 */
data class LightsLedger(
    /** True once lights wrote a colour this managed period; [colourBefore] is the colour key read then (null: absent). */
    val colourRecorded: Boolean = false,
    val colourBefore: String? = null,
    /** Original brightness key value saved before in-game Dim or the player changed it for a game; null when neither did. */
    val brightnessBeforeDim: String? = null,
    /** The player picked the brightness in the game, so what the key reads now is theirs for that game only. */
    val brightnessPickedInGame: Boolean = false,
    /** True while the sticks are off for a game and turning them back on is owed. */
    val sticksOffInGame: Boolean = false,
    /** The other way round: on for a game only, and off otherwise. */
    val sticksOnInGame: Boolean = false,
    /** The sticks [sticksOffInGame] turns back on. An older version doesn't read this and turns both on. */
    val sticksBefore: Sticks = Sticks.BOTH,
    /** The look's colour the key showed when putting [colourBefore] back failed; null when it showed a picked one. */
    val colourLeft: String? = null,
) {
    val isEmpty: Boolean get() = this == LightsLedger()

    fun colour(before: String?) = if (colourRecorded) this else copy(colourRecorded = true, colourBefore = before)
    fun clearColour() = if (!colourRecorded && colourBefore == null) this else copy(colourRecorded = false, colourBefore = null, colourLeft = null)
    /** The first value of a game stands: it is the player's normal one. */
    fun dim(before: String, picked: Boolean = false) = copy(brightnessBeforeDim = brightnessBeforeDim ?: before, brightnessPickedInGame = picked)
    fun clearDim() = copy(brightnessBeforeDim = null, brightnessPickedInGame = false)

    /** What the switch goes back to after the game; null when it already stands there. */
    val sticksOwed: Sticks? get() = if (sticksOffInGame) sticksBefore else if (sticksOnInGame) Sticks.OFF else null
    fun oweSticks(sticks: Sticks?) = copy(
        sticksOffInGame = sticks != null && sticks != Sticks.OFF,
        sticksOnInGame = sticks == Sticks.OFF,
        sticksBefore = sticks?.takeIf { it != Sticks.OFF } ?: Sticks.BOTH,
    )

    /** After a full hand-back: everything is put back. */
    fun handedBack() = LightsLedger()
}
