package fi.voima.thor.panel.controls

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The panel reads dozens of settings for every change it shows, so a read must not ask Android for its store again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelPrefsLookupTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    private inner class CountingContext : ContextWrapper(app) {
        var lookups = 0

        override fun getApplicationContext(): Context = this

        override fun createDeviceProtectedStorageContext(): Context {
            lookups++
            return super.createDeviceProtectedStorageContext()
        }

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            lookups++
            return super.getSharedPreferences(name, mode)
        }

        override fun getSystemService(name: String): Any? {
            if (name == Context.USER_SERVICE) lookups++
            return super.getSystemService(name)
        }
    }

    @Test fun readsAfterTheFirstReuseTheStore() {
        val context = CountingContext()
        val prefs = PanelPrefs(context)
        prefs.putInt("a", 1)
        context.lookups = 0

        repeat(100) { assertEquals(1, prefs.getInt("a", 0)) }

        assertEquals("store lookups for 100 reads", 0, context.lookups)
    }

    @Test fun whatWasWrittenBeforeTheFirstUnlockIsMergedAtUnlock() {
        val users = shadowOf(app.getSystemService(UserManager::class.java))
        users.setUserUnlocked(false)
        val prefs = PanelPrefs(app)
        prefs.putBoolean("b", true)
        val unlockedStore = app.getSharedPreferences(PanelPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        assertFalse(unlockedStore.contains("b"))

        users.setUserUnlocked(true)

        assertTrue(prefs.getBoolean("b", false))
        assertTrue(unlockedStore.getBoolean("b", false))
    }
}
