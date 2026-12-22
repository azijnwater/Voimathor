package fi.voima.thor.ui.assistant

/**
 * Quick-toggle bookkeeping for the Thor panel toggle editor (plain functions, no UI).
 */
internal class QuickToggleModel(s: PanelSettingsSnapshot) {
    /** Keys of the tiles the panel shows, in panel order. */
    val activeKeys: List<String> = s.tileOrder.enabledKeys(s.availableTileKeys)

    companion object {
        fun activeKeys(order: List<String>, disabled: Set<String>, supported: Set<String>): List<String> =
            order.filter { key -> key in supported && key !in disabled }
    }
}
