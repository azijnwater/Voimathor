package fi.voima.thor.panel.model

/**
 * Remembers whether the player's bottom panel was open when the bottom screen went off (hold AYN button,
 * panel tile, shortcut, both screens off, or system sleep) so it can come back when the bottom screen turns on
 * again. A panel the player closed on purpose stays closed.
 */
internal class PanelWakeRestore {
    var pending: Boolean = false
        private set

    /** Called right before hiding the panel because the bottom screen or whole device is going off. */
    fun onScreenGoingOff(panelOpen: Boolean) {
        if (panelOpen) pending = true
    }

    /** Called when the player manually opens or closes the panel (or Home dismisses it). */
    fun onManualChange() {
        pending = false
    }

    /**
     * Called when the bottom screen or device wakes. Returns true once when the panel should be reopened;
     * keeps [pending] intact if the bottom screen is still off or the lock screen is still up.
     */
    fun consumeOnWake(
        bottomScreenOn: Boolean,
        displaysOff: Boolean,
        lockScreenOn: Boolean,
        panelOpen: Boolean,
    ): Boolean {
        if (!pending || !bottomScreenOn || displaysOff || lockScreenOn) return false
        pending = false
        return !panelOpen
    }
}
