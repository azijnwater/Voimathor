package fi.voima.thor.panel.model

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelLayoutTest {
    @Test
    fun defaultsMatchSpec() {
        val layout = PanelLayout()
        assertEquals(4, layout.columns)
        assertEquals(2, layout.rows)
        assertTrue(layout.toggleNames)
        assertTrue(layout.fpsCard)
        assertEquals(Readouts.FULL, layout.readouts)
        assertTrue(layout.displayModes)
        assertTrue(layout.brightness)
        assertTrue(layout.volume)
        assertEquals(StartPage.SETTINGS, layout.startPage)
        assertEquals(4, layout.shownColumns)
        assertEquals(2, layout.shownRows)
        assertEquals(8, layout.perPage)
        assertTrue(layout.modePageShown)
    }

    @Test
    fun maxColumnsRespectsFpsCardAndToggleNames() {
        assertEquals(4, PanelLayout(fpsCard = true, toggleNames = true).maxColumns)
        assertEquals(5, PanelLayout(fpsCard = true, toggleNames = false).maxColumns)
        assertEquals(6, PanelLayout(fpsCard = false, toggleNames = true).maxColumns)
        assertEquals(7, PanelLayout(fpsCard = false, toggleNames = false).maxColumns)
    }

    @Test
    fun maxRowsRespectsReadoutsAndToggleNames() {
        assertEquals(2, PanelLayout(readouts = Readouts.FULL, toggleNames = true).maxRows)
        assertEquals(3, PanelLayout(columns = 5, readouts = Readouts.FULL, toggleNames = false).maxRows)
        assertEquals(3, PanelLayout(readouts = Readouts.LINE, toggleNames = true).maxRows)
        assertEquals(3, PanelLayout(readouts = Readouts.LINE, toggleNames = false).maxRows)
        assertEquals(3, PanelLayout(readouts = Readouts.OFF, toggleNames = true).maxRows)
        assertEquals(4, PanelLayout(columns = 5, readouts = Readouts.OFF, toggleNames = false).maxRows)
    }

    @Test
    fun clampingPreservesRawValuesAndUpdatesPerPage() {
        val tooSmall = PanelLayout(columns = 1, rows = 0)
        assertEquals(3, tooSmall.shownColumns)
        assertEquals(1, tooSmall.shownRows)
        assertEquals(3, tooSmall.perPage)

        val tooLarge = PanelLayout(columns = 10, rows = 9, fpsCard = true, toggleNames = true, readouts = Readouts.FULL)
        assertEquals(4, tooLarge.shownColumns)
        assertEquals(2, tooLarge.shownRows)
        assertEquals(8, tooLarge.perPage)

        val expanded = tooLarge.copy(fpsCard = false, toggleNames = false, readouts = Readouts.OFF)
        assertEquals(7, expanded.shownColumns)
        assertEquals(4, expanded.shownRows)
        assertEquals(28, expanded.perPage)
    }

    @Test
    fun modePageShownIsFalseOnlyWhenAllThreeSectionsOff() {
        assertFalse(PanelLayout(displayModes = false, brightness = false, volume = false).modePageShown)
        assertTrue(PanelLayout(displayModes = true, brightness = false, volume = false).modePageShown)
        assertTrue(PanelLayout(displayModes = false, brightness = true, volume = false).modePageShown)
        assertTrue(PanelLayout(displayModes = false, brightness = false, volume = true).modePageShown)
    }

    @Test
    fun wizardPresetsMatchExactDimensions() {
        assertEquals(4, PanelLayout.STANDARD.shownColumns)
        assertEquals(2, PanelLayout.STANDARD.shownRows)
        assertEquals(8, PanelLayout.STANDARD.perPage)

        assertEquals(6, PanelLayout.MORE.shownColumns)
        assertEquals(3, PanelLayout.MORE.shownRows)
        assertEquals(18, PanelLayout.MORE.perPage)

        assertEquals(7, PanelLayout.MOST.shownColumns)
        assertEquals(4, PanelLayout.MOST.shownRows)
        assertEquals(28, PanelLayout.MOST.perPage)
    }

    @Test
    fun tileScaleAndTextScaleFollowFormulaAndBounds() {
        // Height-limited: cellH * 0.92 / tileH = 100 * 0.92 / 100 = 0.92
        // Width-limited: cellW * 0.80 / tileW = 200 * 0.80 / 100 = 1.60 -> min = 0.92
        val scale = PanelLayout.tileScale(cellW = 200f, cellH = 100f, tileW = 100f, tileH = 100f)
        assertEquals(0.92f, scale, 1e-5f)
        assertEquals(0.92f, PanelLayout.textScale(scale), 1e-5f)
        // Width-limited: narrow cell shrinks by width
        assertEquals(0.80f * 70f / 78f, PanelLayout.tileScale(cellW = 70f, cellH = 300f, tileW = 78f, tileH = 140f), 1e-5f)

        // Upper clamp at 1.25 for tileScale, 1.10 for textScale
        val huge = PanelLayout.tileScale(cellW = 500f, cellH = 500f, tileW = 50f, tileH = 50f)
        assertEquals(1.25f, huge, 1e-5f)
        assertEquals(1.10f, PanelLayout.textScale(huge), 1e-5f)

        // Lower clamp at 0.60
        val tiny = PanelLayout.tileScale(cellW = 20f, cellH = 20f, tileW = 100f, tileH = 100f)
        assertEquals(0.60f, tiny, 1e-5f)
        assertEquals(0.60f, PanelLayout.textScale(tiny), 1e-5f)

        // Non-positive dimensions guard
        assertEquals(0.60f, PanelLayout.tileScale(0f, 100f, 50f, 50f), 1e-5f)
        assertEquals(0.60f, PanelLayout.tileScale(100f, 100f, 0f, 50f), 1e-5f)
    }

    @Test
    fun iconsOnlyTilesNeedFiveColumns() {
        // Names off at 4 columns: names still show, and the rows stay those of named tiles.
        val four = PanelLayout(columns = 4, toggleNames = false, readouts = Readouts.FULL)
        assertTrue(four.namesShown)
        assertEquals(2, four.maxRows)
        // Names off still frees the column budget, so 5 columns beside the FPS card go icons-only.
        val five = PanelLayout(columns = 5, toggleNames = false, fpsCard = true, readouts = Readouts.FULL)
        assertEquals(5, five.shownColumns)
        assertFalse(five.namesShown)
        assertEquals(3, five.maxRows)
        // Names on always show.
        assertTrue(PanelLayout(columns = 7, toggleNames = true, fpsCard = false).namesShown)
    }

    @Test
    fun baseTileHeightIncludesLabelOnlyWhenShown() {
        assertEquals(
            8f + 50.5f + 29f,
            PanelLayout.baseTileHeight(topGap = 8f, qsTileSize = 50.5f, showLabels = true, qsLabelTopGap = 0f, qsTitleHeight = 29f),
            1e-5f,
        )
        assertEquals(
            8f + 50.5f,
            PanelLayout.baseTileHeight(topGap = 8f, qsTileSize = 50.5f, showLabels = false, qsLabelTopGap = 0f, qsTitleHeight = 29f),
            1e-5f,
        )
    }

    @Test
    fun enumParsingFallsBackSafely() {
        assertEquals(Readouts.FULL, Readouts.fromName(null))
        assertEquals(Readouts.FULL, Readouts.fromName("UNKNOWN"))
        assertEquals(Readouts.LINE, Readouts.fromName("LINE"))
        assertEquals(Readouts.OFF, Readouts.fromName("OFF"))

        assertEquals(StartPage.SETTINGS, StartPage.fromName(null))
        assertEquals(StartPage.SETTINGS, StartPage.fromName("BOGUS"))
        assertEquals(StartPage.MODE, StartPage.fromName("MODE"))
        assertEquals(StartPage.SETTINGS, StartPage.fromName("SETTINGS"))
    }

    @Test
    fun layoutStorePersistsUpdatesAndReactsToExternalWrites() {
        val prefs = InMemorySharedPreferences()
        val store = PanelLayoutStore(prefs)

        assertEquals(PanelLayout(), store.layout.value)

        val updated = store.update {
            it.copy(
                columns = 6,
                rows = 3,
                fpsCard = false,
                readouts = Readouts.LINE,
                displayModes = false,
                startPage = StartPage.SETTINGS,
            )
        }
        assertEquals(updated, store.layout.value)
        assertEquals(updated, PanelLayoutStore.readFrom(prefs))

        // External write to SharedPreferences updates StateFlow via listener
        prefs.edit().putString(PanelLayoutStore.KEY_READOUTS, "OFF").apply()
        assertEquals(Readouts.OFF, store.layout.value.readouts)

        store.set(PanelLayout())
        assertEquals(PanelLayout(), store.layout.value)

        store.close()
        prefs.edit().putInt(PanelLayoutStore.KEY_COLUMNS, 7).apply()
        // Closed store no longer auto-updates until reload()
        assertEquals(4, store.layout.value.columns)
        assertEquals(7, store.reload().columns)
    }
}

/** Minimal JVM-safe SharedPreferences fake for unit-testing stores without Robolectric. */
internal class InMemorySharedPreferences : SharedPreferences {
    private val map = LinkedHashMap<String, Any?>()
    private val listeners = LinkedHashSet<SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
    override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (map[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) listeners.remove(listener)
    }

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private val removals = LinkedHashSet<String>()
        private var clearAll = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = values?.toSet()
        }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }
        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) removals.add(key)
        }
        override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            val changed = LinkedHashSet<String>()
            if (clearAll) {
                changed.addAll(map.keys)
                map.clear()
            }
            for (key in removals) {
                if (map.remove(key) != null) changed.add(key)
            }
            for ((k, v) in pending) {
                map[k] = v
                changed.add(k)
            }
            for (listener in listeners.toList()) {
                for (key in changed) {
                    listener.onSharedPreferenceChanged(this@InMemorySharedPreferences, key)
                }
            }
        }
    }
}
