package fi.voima.thor.panel.model

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.str

/** Which app the Minimize tile puts away, with the shortcut that does the same. Stored by name. */
enum class MinimizeTarget(val action: ShortcutAction, @StringRes private val tileRes: Int, @StringRes private val screenRes: Int) {
    TOP(ShortcutAction.HOME_TOP, R.string.minimize_top, R.string.top_screen),
    BOTTOM(ShortcutAction.HOME_BOTTOM, R.string.minimize_bottom, R.string.bottom_screen),
    BOTH(ShortcutAction.HOME_BOTH, R.string.minimize_both, R.string.both_screens);

    val tileLabel: String get() = str(tileRes)
    val screenLabel: String get() = str(screenRes)

    companion object {
        fun of(name: String?): MinimizeTarget = entries.firstOrNull { it.name == name } ?: TOP
    }
}
