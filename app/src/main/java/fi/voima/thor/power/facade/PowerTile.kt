package fi.voima.thor.power.facade

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What the Power tile in Quick Settings shows. */
object PowerTile {
    val LABEL: String get() = str(R.string.power_2)

    /** The next of the modes the player shows, and Custom. */
    fun next(s: PowerSettings): PowerMode = s.offeredModes(s.mode, custom = true).let { it[(it.indexOf(s.mode) + 1) % it.size] }

    fun subtitle(st: PowerState): String {
        val s = st.settings
        if (!st.managing) return str(R.string.off)
        return Banner.modeText(GameMode.Of(s.mode), s.frameShare, s, st.screenHz)
    }

    /** `Tile.STATE_*`: unavailable when power can't run here, active while it manages. */
    fun tileState(st: PowerState): Int = when {
        st.blocked != null && st.blocked != Blocked.SETUP -> Tile.STATE_UNAVAILABLE
        st.managing -> Tile.STATE_ACTIVE
        else -> Tile.STATE_INACTIVE
    }
}

/**
 * Label Power, subtitle the mode; a tap cycles the mode. Long press opens Voimathor on the Power page through
 * MainActivity's `QS_TILE_PREFERENCES` filter.
 */
class PowerTileService : TileService() {
    private var scope: CoroutineScope? = null
    private var job: Job? = null

    override fun onStartListening() {
        scope?.cancel()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        job = s.launch {
            VoimaPower.of(this@PowerTileService).state
                .map { PowerTile.subtitle(it) to PowerTile.tileState(it) }
                .distinctUntilChanged()
                .collect { (subtitle, state) -> show(subtitle, state) }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        job = null
    }

    override fun onTileAdded() {
        VoimaPower.of(this).store.tileAdded = true
    }

    override fun onTileRemoved() {
        VoimaPower.of(this).store.tileAdded = false
    }

    override fun onClick() {
        val core = VoimaPower.of(this)
        core.setMode(PowerTile.next(core.state.value.settings))
    }

    private fun show(subtitle: String, state: Int) {
        val tile = qsTile ?: return
        tile.label = PowerTile.LABEL
        tile.subtitle = subtitle
        tile.state = state
        tile.updateTile()
    }
}
