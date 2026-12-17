package fi.voima.thor.panel.controls

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TilePrefsTest {
    @Test fun oneRevisionPerEditAcrossUnlock() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ce = ctx.getSharedPreferences("tiles-ce", 0)
        val de = ctx.getSharedPreferences("tiles-de", 0)
        var unlocked = false
        val prefs = PanelPrefs({ ce }, { de }, { unlocked })
        val supported = PanelTile.allKeys
        val key = PanelTile.REFRESH_RATE.key
        val before = prefs.tileOrder(supported)
        val added = prefs.updateTiles(supported) { TileOrder.place(it, key, 3, supported) }
        assertEquals(1L, prefs.revision.value)
        assertEquals(key, added.enabledKeys()[3])
        unlocked = true
        assertEquals(added, prefs.tileOrder(supported))
        prefs.updateTiles(supported) { TileOrder.place(it, key, 9, supported) }
        prefs.updateTiles(supported) { TileOrder.toggleEnabled(it, key, false) }
        prefs.updateTiles(supported) { before }
        assertEquals(4L, prefs.revision.value)
        unlocked = false
        assertEquals(before, prefs.tileOrder(supported))
    }
}
