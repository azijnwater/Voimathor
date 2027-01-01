package fi.voima.thor.power.facade

import fi.voima.thor.core.Feature
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.provider.Settings
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.core.Thor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the app calls. The Power pages, Home, the wizard, the Sleep row, the panel, the tile,
 * `VoimaService`, `VoimaApp`, the sleep hooks and the debug receiver use this object; setters are on [of].
 */
object VoimaPower {
    @Volatile private var instance: PowerHost? = null
    @Volatile private var instanceApp: Context? = null

    /** Optional hook notified when foreground game presence changes (e.g. for smart stick lights). */
    @Volatile var onForegroundGameChanged: ((Context, String?) -> Unit)? = null

    /** Optional hook notified with the foreground top-screen package (or null when neutral/off). */
    @Volatile var onForegroundAppChanged: ((Context, String?) -> Unit)? = null

    private fun host(context: Context): PowerHost {
        val app = context.applicationContext
        instance?.takeIf { instanceApp === app }?.let { return it }
        return synchronized(this) {
            instance?.takeIf { instanceApp === app } ?: PowerHost(app).also {
                instance = it
                instanceApp = app
            }
        }
    }

    /** The state, setters, setups and hooks. */
    fun of(context: Context): PowerCore = host(context).core

    /**
     * Safe to call repeatedly. Does nothing before setup is finished, while another power app is installed, or off a Thor.
     * While power may run it also installs the bottom-screen panel's delegate and starts the overlay windows.
     */
    fun start(context: Context): Boolean = Thor.has(Feature.POWER) && host(context).start()

    /** Runs power before setup is finished, for the wizard's Power and fan step. */
    fun startForSetup(context: Context): Boolean = Thor.has(Feature.POWER) && host(context).startForSetup()

    fun standaloneInstalled(context: Context): Boolean = PowerHost.standaloneInstalled(context)

    /** Whether power can ever run here: setup and the Sleep page offer its choices only then. */
    fun offered(context: Context): Boolean = Thor.has(Feature.POWER) && !standaloneInstalled(context)

    /** MainActivity's onResume: finishes a switch that waited for a grant; returns the next system page to open, if any. */
    fun onResume(context: Context): Intent? = of(context).onResume()?.let { grantIntent(context, it) }

    fun grantIntent(context: Context, grant: Grant): Intent = when (grant) {
        Grant.USAGE_ACCESS -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        Grant.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun state(context: Context): StateFlow<PowerState> = of(context).state

    /** Whether a game is open on the top screen, as power saw it within the last second. Null when it doesn't know. Starts nothing. */
    fun gameOpen(context: Context): Boolean? = instance?.takeIf { instanceApp === context.applicationContext }?.gameOpen

    /** Ticks once a second while collected or while an Auto session runs (without tachometer RPM reads). */
    fun sample(context: Context): StateFlow<PowerSample> = host(context).sample

    /** Like [sample], and also demands fan tachometer RPM reads while collected (for FanPage only). */
    fun sampleWithRpm(context: Context): StateFlow<PowerSample> = host(context).sampleWithRpm

    fun banners(context: Context): SharedFlow<String> = host(context).banners

    /** The in-game overlay, banner and quick-menu windows: [PowerOverlays.start] on the main thread once power starts. */
    fun overlays(context: Context): fi.voima.thor.power.overlay.PowerOverlays = host(context).overlays

    /** Opens or closes the in-game quick menu, for a shortcut. [onRefused] gets what to tell the player when it can't open. */
    fun toggleQuickMenu(context: Context, onRefused: (String) -> Unit) {
        val host = host(context)
        host.onMain {
            if (host.overlays.toggleMenu()) return@onMain
            val st = host.core.state.value
            onRefused(
                when {
                    !st.settings.quickMenu -> str(R.string.turn_on_the_quick_menu_in_power_overlay)
                    !st.grants.overlay -> str(R.string.turn_the_overlay_on_once_in_voimathor_power)
                    else -> str(R.string.the_quick_menu_opens_in_a_game)
                },
            )
        }
    }

    /** Whether the Quick Settings tile is in the owner's tile set. */
    fun tileAdded(context: Context): Boolean = of(context).store.tileAdded

    /**
     * Asks System UI to add the Power tile (`StatusBarManager.requestAddTileService`). [done] gets true once the tile
     * is added or already was, false when it wasn't, on the main thread.
     */
    fun requestTile(context: Context, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        val bar = app.getSystemService(StatusBarManager::class.java) ?: return done(false)
        val icon = Icon.createWithResource(app, fi.voima.thor.R.drawable.panel_ic_qs_performance)
        runCatching {
            bar.requestAddTileService(ComponentName(app, PowerTileService::class.java), PowerTile.LABEL, icon, app.mainExecutor) { result ->
                val added = result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                    result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                if (added) of(app).store.tileAdded = true
                done(added)
            }
        }.onFailure { done(false) }
    }

    fun onSleepStarted(context: Context) = of(context).onSleepStarted()
    fun onRealWake(context: Context) = of(context).onRealWake()

    /** A new panel delegate; [PanelDelegate.install] makes the bottom-screen panel use it. */
    fun panelDelegate(context: Context): PanelDelegate = host(context).panelDelegate()

    /** Setup shows the bottom panel with Voimathor's modes while [on] (PowerHost.setupPreview). */
    fun setupPreview(context: Context, on: Boolean) = host(context).setupPreview(on)

    fun debug(context: Context, op: String, arg: String?): String? = when (op) {
        "profile" -> PowerDebug.profile(of(context), arg)
        "power" -> PowerDebug.power(of(context), arg)
        "fan" -> PowerDebug.fan(of(context), arg)
        else -> null
    }

    /** The power diagnostics text. Reads the device; call it off the main thread. */
    fun diagnosticsText(context: Context, nameOnlySavedGames: Boolean = false): String = of(context).diagnosticsText(nameOnlySavedGames)

    /** The Device page's readings: read once per collection, live rows every 2 s. Collect it while the page shows. */
    fun device(context: Context): Flow<DeviceReport> = host(context).device()

    /** Resets live power state if initialized, or clears `voima_power` and `voima_power_auto` directly. */
    fun reset(context: Context) {
        val app = context.applicationContext
        val live = instance?.takeIf { instanceApp === app }
        if (live != null) {
            live.reset()
            return
        }
        fi.voima.thor.power.store.PowerStore.open(app).reset()
        app.getSharedPreferences(fi.voima.thor.power.auto.PrefsMemoryStorage.FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
