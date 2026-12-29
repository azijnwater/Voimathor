package fi.voima.thor.dual

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import fi.voima.thor.panel.service.PanelRuntime
import java.util.concurrent.TimeoutException

/**
 * A press of Home that the app kept from the system. It opens the Home app picked for the screen in use. In every other case,
 * and whenever something fails, it goes to the Thor's own home, so no press is lost.
 */
internal class HomeButton(
    private val app: Context,
    /** The screen a press of Home is for. Fails with a [TimeoutException] when the root helper hangs. */
    private val focusedDisplay: () -> Result<Int>,
    /** Presses Home through the root helper, so the system does what it always does with it. */
    private val pressHome: () -> Result<Unit>,
) {
    fun press() {
        val panel = PanelRuntime.get(app)
        panel.recentApps.dismiss()
        if (panel.homeAppPicked && inUse()) {
            val display = focusedDisplay().onFailure { Log.w(TAG, "screen in use", it) }
            // A helper that hangs can't press Home either.
            if (display.exceptionOrNull() is TimeoutException) return startHome()
            if (display.getOrNull()?.let { ShortcutActions.openHomeApp(app, panel, it) } == true) return
        }
        pressHome().onFailure {
            Log.w(TAG, "home", it)
            // The helper just stopped, and the player still wants to go home.
            startHome()
        }
    }

    /** On the lock screen and with the screens asleep, Home is the system's. */
    private fun inUse(): Boolean =
        app.getSystemService(PowerManager::class.java).isInteractive && !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun startHome() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { app.startActivity(home) }.onFailure { Log.w(TAG, "home", it) }
    }

    private companion object {
        const val TAG = "VoimaHome"
    }
}
