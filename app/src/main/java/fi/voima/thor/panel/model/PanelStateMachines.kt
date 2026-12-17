package fi.voima.thor.panel.model

/** Constants for `Settings.System["dual_screen_display_mode"]` and related Thor settings. */
object DisplayMode {
    const val DUAL: Int = 0
    const val TOP_ONLY: Int = 1
    const val BOTTOM_ONLY: Int = 2

    const val FOCUS_AUTO: Int = 0
    const val FOCUS_TOP: Int = 1
    const val FOCUS_BOTTOM: Int = 2

    const val TOUCH_BOTH_ENABLED: String = "0,0"
    const val TOUCH_BOTTOM_DISABLED: String = "0,1"
    const val TOUCH_TOP_DISABLED: String = "1,0"

    fun isSingleScreen(mode: Int): Boolean = mode == TOP_ONLY || mode == BOTTOM_ONLY
}
