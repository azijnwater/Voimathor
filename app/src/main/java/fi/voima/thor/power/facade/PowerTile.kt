package fi.voima.thor.power.facade

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.games.Banner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Section 12's Quick Settings tile, as values. */
object PowerTile {
    const val LABEL = "Power"
    private val CYCLE = listOf(PowerMode.AUTO, PowerMode.MAX, PowerMode.BALANCED, PowerMode.BATTERY_SAVER, PowerMode.CUSTOM)

    fun next(mode: PowerMode): PowerMode = CYCLE[(CYCLE.indexOf(mode) + 1) % CYCLE.size]

    fun subtitle(st: PowerState): String {
        val s = st.settings
        if (!st.managing) return "Off"
        return if (s.mode == PowerMode.AUTO) "Auto " + Banner.shareName(s.frameShare) else Banner.modeName(s.mode)
    }

    /** `Tile.STATE_*`: unavailable when power can't run here, active while it manages. */
    fun tileState(st: PowerState): Int = when {
        st.blocked == Blocked.NOT_THOR || st.blocked == Blocked.STANDALONE -> Tile.STATE_UNAVAILABLE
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
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        job = s.launch { VoimaPower.of(this@PowerTileService).state.collect { show(it) } }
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
        core.setMode(PowerTile.next(core.state.value.settings.mode))
    }

    private fun show(st: PowerState) {
        val tile = qsTile ?: return
        tile.label = PowerTile.LABEL
        tile.subtitle = PowerTile.subtitle(st)
        tile.state = PowerTile.tileState(st)
        tile.updateTile()
    }
}
