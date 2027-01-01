package fi.voima.thor.power.auto

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AutoMemoryTest {
    @Test fun startsAtTheTopWhenUnknownElseOneLevelAboveTheRememberedOne() {
        val m = AutoMemory(InMemoryStorage())
        assertEquals(0, m.startLevel("a", 60))
        m.remember("a", 60, 4)
        assertEquals(3, m.startLevel("a", 60))
        assertEquals("per target fps", 0, m.startLevel("a", 30))
        m.remember("b", 60, 0)
        assertEquals(0, m.startLevel("b", 60))
    }

    @Test fun forgets() {
        val m = AutoMemory(InMemoryStorage())
        m.remember("a", 60, 4)
        m.remember("a", 30, 6)
        m.forget("a", 60)
        assertNull(m.level("a", 60))
        assertEquals(6, m.level("a", 30))
        m.forget("a", 30)
        assertEquals(emptyList<String>(), m.keys())
    }

    @Test fun keepsTheHundredMostRecentKeys() {
        val m = AutoMemory(InMemoryStorage())
        for (i in 0 until 100) m.remember("g$i", 60, 2)
        m.remember("g0", 60, 3)
        m.remember("new", 60, 1)
        assertEquals(100, m.keys().size)
        assertNull("the oldest key went", m.level("g1", 60))
        assertEquals("a key used again is recent", 3, m.level("g0", 60))
        assertEquals(1, m.level("new", 60))
    }

    @Test fun persistsAcrossInstances() {
        val storage = InMemoryStorage()
        AutoMemory(storage).apply {
            remember("com.a#steam:42", 60, 5)
            remember("com.b", 120, 2)
        }
        val back = AutoMemory(storage)
        assertEquals(5, back.level("com.a#steam:42", 60))
        assertEquals(2, back.level("com.b", 120))
        assertEquals(listOf("com.a#steam:42", "com.b"), back.keys())
    }

    @Test fun persistsInItsOwnPreferencesFile() {
        val context: Context = ApplicationProvider.getApplicationContext()
        AutoMemory(PrefsMemoryStorage(context)).remember("com.a", 60, 4)
        assertEquals(4, AutoMemory(PrefsMemoryStorage(context)).level("com.a", 60))
        val raw = context.getSharedPreferences("voima_power_auto", Context.MODE_PRIVATE).getString(PrefsMemoryStorage.KEY, null)
        assertEquals(true, raw?.startsWith("{"))
    }

    @Test fun unreadableTextStartsEmpty() {
        assertEquals(emptyList<String>(), AutoMemory(InMemoryStorage("not json")).keys())
    }

    @Test fun rememberSkipsRedundantSaveWhenMostRecentUnchanged() {
        var saves = 0
        val storage = object : MemoryStorage {
            private var value: String? = null
            override fun load(): String? = value
            override fun save(json: String) {
                saves++
                value = json
            }
        }
        val m = AutoMemory(storage)
        m.remember("com.a", 60, 4)
        assertEquals(1, saves)
        m.remember("com.a", 60, 4)
        assertEquals("unchanged most-recent entry must not trigger another save", 1, saves)
        m.remember("com.a", 60, 3)
        assertEquals("changed level must save", 2, saves)
        m.remember("com.b", 60, 2)
        assertEquals(3, saves)
        m.remember("com.a", 60, 3)
        assertEquals("bumping non-most-recent key to most recent must save", 4, saves)
    }

    @Test fun gamesWhoseLoadJumpsAreKeptUntilTheyStopOrAreCleared() {
        val storage = InMemoryStorage()
        AutoMemory(storage).apply { setLoadJumps("game", true); setLoadJumps("other", true); setLoadJumps("other", false) }
        val next = AutoMemory(storage)
        assertEquals(listOf(true, false), listOf(next.loadJumps("game"), next.loadJumps("other")))
        next.clear()
        assertEquals(false, AutoMemory(storage).loadJumps("game"))
    }

    @Test fun gamesTheCapHalvesAreKeptPerTargetUntilCleared() {
        val storage = InMemoryStorage()
        AutoMemory(storage).apply { setCapHalves("game", 60, true); setCapHalves("other", 60, true); setCapHalves("other", 60, false) }
        val next = AutoMemory(storage)
        assertEquals(listOf(true, false, false), listOf(next.capHalves("game", 60), next.capHalves("game", 30), next.capHalves("other", 60)))
        next.clear()
        assertEquals(false, AutoMemory(storage).capHalves("game", 60))
    }
}
