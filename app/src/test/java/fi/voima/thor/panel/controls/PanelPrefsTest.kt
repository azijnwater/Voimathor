package fi.voima.thor.panel.controls

import android.content.SharedPreferences
import fi.voima.thor.panel.theme.PanelStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PanelPrefsTest {

    /** Minimal in-memory SharedPreferences for pure JVM testing of CE/DE mirroring. */
    private class InMemorySharedPreferences : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()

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

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                pending.forEach { (k, v) ->
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun `unlocked writes mirror to both CE and DE storage`() {
        val ce = InMemorySharedPreferences()
        val de = InMemorySharedPreferences()
        val prefs = PanelPrefs(
            ceProvider = { ce },
            deProvider = { de },
            isUserUnlocked = { true },
        )

        prefs.putInt("overlay_blur_percent", 45)
        prefs.putBoolean("temp_fahrenheit", true)

        assertEquals(45, ce.getInt("overlay_blur_percent", -1))
        assertEquals(45, de.getInt("overlay_blur_percent", -1))
        assertTrue(ce.getBoolean("temp_fahrenheit", false))
        assertTrue(de.getBoolean("temp_fahrenheit", false))
    }

    @Test
    fun `locked writes go to DE and merge into CE on unlock`() {
        val ce = InMemorySharedPreferences()
        val de = InMemorySharedPreferences()
        var unlocked = true

        val prefs = PanelPrefs(
            ceProvider = {
                if (!unlocked) throw IllegalStateException("CE unavailable before unlock")
                ce
            },
            deProvider = { de },
            isUserUnlocked = { unlocked },
        )

        // Seed an unlocked value first.
        prefs.putInt("saved_dual_screen_focus_lock", 1)
        prefs.putString("temp_key", "remove_me")

        // Lock device (Direct Boot).
        unlocked = false
        prefs.putInt("saved_dual_screen_focus_lock", 2)
        prefs.putBoolean("accurate_game_fps", false)
        prefs.remove("temp_key")

        // CE must still hold the pre-lock values while locked.
        assertEquals(1, ce.getInt("saved_dual_screen_focus_lock", -1))
        assertTrue(ce.contains("temp_key"))

        // Reading while locked sees DE values.
        assertEquals(2, prefs.getInt("saved_dual_screen_focus_lock", -1))
        assertFalse(prefs.getBoolean("accurate_game_fps", true))
        assertFalse(prefs.contains("temp_key"))

        // Unlock -> dirty DE keys merge into CE and dirty flag clears.
        unlocked = true
        prefs.onUserUnlocked()

        assertEquals(2, ce.getInt("saved_dual_screen_focus_lock", -1))
        assertFalse(ce.getBoolean("accurate_game_fps", true))
        assertFalse(ce.contains("temp_key"))
        assertEquals(2, de.getInt("saved_dual_screen_focus_lock", -1))
    }

    @Test
    fun `writeAsync executes mutations in strict FIFO order`() {
        val ce = InMemorySharedPreferences()
        val de = InMemorySharedPreferences()
        val prefs = PanelPrefs(ceProvider = { ce }, deProvider = { de }, isUserUnlocked = { true })

        val order = mutableListOf<Int>()
        val latch = CountDownLatch(1)
        for (i in 1..10) {
            prefs.writeAsync { order.add(i) }
        }
        prefs.writeAsync { latch.countDown() }

        assertTrue(latch.await(3, TimeUnit.SECONDS))
        assertEquals((1..10).toList(), order)
    }

    @Test
    fun `oled protection prefs have safe defaults and mirror across CE and DE`() {
        val ce = InMemorySharedPreferences()
        val de = InMemorySharedPreferences()
        var unlocked = true
        val prefs = PanelPrefs(
            ceProvider = {
                if (!unlocked) throw IllegalStateException("CE unavailable before unlock")
                ce
            },
            deProvider = { de },
            isUserUnlocked = { unlocked },
        )

        // Safe defaults: subtle pixel shift ON, idle auto-dim OFF.
        assertTrue(prefs.oledPixelShift)
        assertFalse(prefs.oledIdleAutoDim)

        // Unlocked writes mirror to both CE and DE.
        prefs.oledPixelShift = false
        prefs.oledIdleAutoDim = true
        assertFalse(ce.getBoolean(PanelPrefs.KEY_OLED_PIXEL_SHIFT, true))
        assertFalse(de.getBoolean(PanelPrefs.KEY_OLED_PIXEL_SHIFT, true))
        assertTrue(ce.getBoolean(PanelPrefs.KEY_OLED_IDLE_AUTO_DIM, false))
        assertTrue(de.getBoolean(PanelPrefs.KEY_OLED_IDLE_AUTO_DIM, false))

        // Locked (Direct Boot) mutation merges into CE on unlock.
        unlocked = false
        prefs.oledPixelShift = true
        prefs.oledIdleAutoDim = false
        assertFalse(ce.getBoolean(PanelPrefs.KEY_OLED_PIXEL_SHIFT, true))
        assertTrue(ce.getBoolean(PanelPrefs.KEY_OLED_IDLE_AUTO_DIM, false))

        unlocked = true
        prefs.onUserUnlocked()
        assertTrue(prefs.oledPixelShift)
        assertFalse(prefs.oledIdleAutoDim)
        assertTrue(ce.getBoolean(PanelPrefs.KEY_OLED_PIXEL_SHIFT, false))
        assertFalse(ce.getBoolean(PanelPrefs.KEY_OLED_IDLE_AUTO_DIM, true))
    }

    @Test
    fun `clearAll keeps only what the Thor is still owed, in both stores`() {
        val ce = InMemorySharedPreferences()
        val de = InMemorySharedPreferences()
        val prefs = PanelPrefs(ceProvider = { ce }, deProvider = { de }, isUserUnlocked = { true })
        prefs.tempFahrenheit = true
        prefs.dualVolumePercent = 70
        prefs.lastUnlockedImePinMode = 1
        prefs.lastImePinBootCount = 5
        prefs.savedChargingPowerLimit = 18
        prefs.chargingSeparation9vOverrideActive = true
        prefs.chargingSeparationInterrupted = true
        prefs.savedDualScreenFocusLock = 1
        prefs.savedEnableSystemKeyFocusLock = 1
        prefs.singleScreenFocusOverrideActive = true
        prefs.savedDualScreenImePinMode = 2
        prefs.keyguardSavedImePinMode = 1
        prefs.savedUnusedTouchLock = 0

        prefs.clearAll()

        val owed = mapOf<String, Any?>(
            PanelPrefs.KEY_SAVED_CHARGING_POWER_LIMIT to 18,
            PanelPrefs.KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE to true,
            PanelPrefs.KEY_CHARGING_SEPARATION_INTERRUPTED to true,
            PanelPrefs.KEY_SAVED_DUAL_SCREEN_FOCUS_LOCK to 1,
            PanelPrefs.KEY_SAVED_ENABLE_SYSTEM_KEY_FOCUS_LOCK to 1,
            PanelPrefs.KEY_SINGLE_SCREEN_FOCUS_OVERRIDE_ACTIVE to true,
            PanelPrefs.KEY_SAVED_DUAL_SCREEN_IME_PIN_MODE to 2,
            PanelPrefs.KEY_KEYGUARD_SAVED_IME_PIN_MODE to 1,
            PanelPrefs.KEY_SAVED_UNUSED_TOUCH_LOCK to 0,
        )
        assertEquals(owed, ce.all.toMap())
        assertEquals(owed, de.all.toMap())
    }

    @Test
    fun `clearAll leaves nothing once everything was given back`() {
        val ce = InMemorySharedPreferences()
        val de = InMemorySharedPreferences()
        val prefs = PanelPrefs(ceProvider = { ce }, deProvider = { de }, isUserUnlocked = { true })
        prefs.savedChargingPowerLimit = 18
        prefs.chargingSeparation9vOverrideActive = false
        prefs.chargingSeparationInterrupted = false
        prefs.savedDualScreenFocusLock = 1
        prefs.savedEnableSystemKeyFocusLock = 1
        prefs.singleScreenFocusOverrideActive = false
        prefs.savedDualScreenImePinMode = -1
        prefs.keyguardSavedImePinMode = -1
        prefs.savedUnusedTouchLock = -1

        prefs.clearAll()

        assertTrue(ce.all.isEmpty())
        assertTrue(de.all.isEmpty())
    }

    @Test
    fun `a new panel is in AYN Style, and a chosen style stays`() {
        val ce = InMemorySharedPreferences()
        fun prefs() = PanelPrefs(ceProvider = { ce }, deProvider = { InMemorySharedPreferences() }, isUserUnlocked = { true })
        assertEquals(PanelStyle.AYN, prefs().panelStyle)
        prefs().panelStyle = PanelStyle.VOIMA
        assertEquals(PanelStyle.VOIMA, prefs().panelStyle)
    }

    @Test
    fun `an unknown stored style id reads as AYN Style`() {
        val ce = InMemorySharedPreferences()
        val prefs = PanelPrefs(ceProvider = { ce }, deProvider = { InMemorySharedPreferences() }, isUserUnlocked = { true })
        prefs.putInt(PanelPrefs.KEY_PANEL_STYLE, 42)
        assertEquals(PanelStyle.AYN, prefs.panelStyle)
        prefs.panelStyle = PanelStyle.VOIMA
        assertEquals(PanelStyle.VOIMA.id, ce.getInt(PanelPrefs.KEY_PANEL_STYLE, -1))
    }
}
