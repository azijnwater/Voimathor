package fi.voima.thor

import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings

/**
 * The language the screenshot tests render besides English, as Android names its text folder: change it here to look at
 * another one. For a script it reads `b+zh+Hant`.
 */
const val SHOT_LANGUAGE = "zh-rCN"

/** `VOIMA_THEME=dark` renders the screenshot tests in the app's dark theme; `scripts/build.sh` passes it on. */
object ShotTheme {
    fun apply() {
        if (System.getenv("VOIMA_THEME") != "dark") return
        VoimaSettings.get(ApplicationProvider.getApplicationContext()).update { it.copy(appTheme = AppTheme.DARK) }
    }
}
