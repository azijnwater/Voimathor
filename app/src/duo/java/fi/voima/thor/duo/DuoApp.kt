package fi.voima.thor.duo

import android.app.Application
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.Words

/** The test build's process. Holds the app's texts, installs crash capture, and starts no services. */
class DuoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ErrorLog.install(this)
        RootProbe.cleanupCache(this)
        Words.install(this)
        Timeline.add("app", "started v${BuildConfig.VERSION_NAME}")
    }
}
