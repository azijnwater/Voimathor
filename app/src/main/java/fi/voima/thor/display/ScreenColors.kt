package fi.voima.thor.display

import android.content.Context
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.settings.VoimaSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * How strong the colors of both screens are, via SurfaceFlinger's saturation matrix (transaction 1022). Applied
 * immediately in hardware without ColorDisplayService's 3-second fade, composes with Night Light, and is re-applied
 * after a restart. It can only go down from the Thor's own colors, and applies to both screens together.
 */
object ScreenColors {
    const val FULL = 100
    /** Lower is nearly grey, and nobody would find the way back in the picture. */
    const val LEAST = 50

    /** Root can come later than the app after a restart. */
    private val TRY_AGAIN_MS = longArrayOf(2_000, 5_000, 15_000, 60_000)

    private val scope = CoroutineScope(Dispatchers.IO)
    private var following: Job? = null
    private var followingApp: Context? = null

    /** Follows the setting from now on, so a restored backup and a reset count too. Safe to call repeatedly. */
    @Synchronized fun start(context: Context) {
        val app = context.applicationContext
        if (followingApp === app) return
        followingApp = app
        following?.cancel()
        following = scope.launch {
            follow(VoimaSettings.get(app).state.map { if (it.onboardingDone) it.saturation else FULL }) {
                succeeded(RootClient.shared.exec(command(it)))
            }
        }
    }

    fun command(percent: Int): String {
        val clamped = percent.coerceIn(LEAST, FULL)
        return "service call SurfaceFlinger 1022 f ${clamped / 100}.${(clamped % 100).toString().padStart(2, '0')}"
    }

    internal fun succeeded(result: Result<String?>): Boolean =
        result.isSuccess && result.getOrNull()?.contains("Error:") != true

    /** Nothing is sent as long as the player never changed it. While one is being set only the newest of the next ones counts. */
    internal suspend fun follow(wanted: Flow<Int>, set: (Int) -> Boolean) {
        var touched = false
        wanted.distinctUntilChanged().conflate().collect { percent ->
            if (percent == FULL && !touched) return@collect
            touched = true
            if (set(percent)) return@collect
            for (wait in TRY_AGAIN_MS) {
                delay(wait)
                if (set(percent)) break
            }
        }
    }
}
