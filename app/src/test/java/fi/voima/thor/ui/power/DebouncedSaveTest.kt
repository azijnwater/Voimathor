package fi.voima.thor.ui.power

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DebouncedSaveTest {
    @get:Rule val rule = createComposeRule()

    @Test fun externalSourceChangeCancelsPendingDeferredSaveAndDisposeCommit() {
        rule.mainClock.autoAdvance = false
        var source by mutableIntStateOf(100)
        var shown by mutableStateOf(true)
        val committed = mutableListOf<Int>()
        lateinit var local: MutableState<Int>

        rule.setContent {
            if (shown) {
                local = rememberDebounced(source, delayMs = 600) { committed += it }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()

        // User edits locally from 100 -> 110; deferred commit is armed for 600 ms.
        rule.runOnUiThread { local.value = 110 }
        rule.mainClock.advanceTimeBy(200)
        rule.waitForIdle()
        assertEquals(emptyList<Int>(), committed)

        // External change (e.g. Reset or Load config) updates source to 120.
        rule.runOnUiThread { source = 120 }
        rule.mainClock.advanceTimeBy(1_000)
        rule.runOnUiThread { shown = false }
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
        assertEquals("stale local edit must not overwrite external source change", emptyList<Int>(), committed)
    }

    @Test fun pendingLocalEditStillCommitsOnDisposeWhenSourceUnchanged() {
        rule.mainClock.autoAdvance = false
        var shown by mutableStateOf(true)
        val committed = mutableListOf<Int>()
        lateinit var local: MutableState<Int>

        rule.setContent {
            if (shown) {
                local = rememberDebounced(100, delayMs = 600) { committed += it }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()

        rule.runOnUiThread { local.value = 115 }
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
        rule.runOnUiThread { shown = false }
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
        assertEquals(listOf(115), committed)
    }

    @Test fun pendingLocalEditCommitsAfterDelayWhenSourceUnchanged() {
        rule.mainClock.autoAdvance = false
        val committed = mutableListOf<Int>()
        lateinit var local: MutableState<Int>

        rule.setContent {
            local = rememberDebounced(100, delayMs = 600) { committed += it }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()

        rule.runOnUiThread { local.value = 125 }
        rule.mainClock.advanceTimeBy(200)
        rule.waitForIdle()
        assertEquals(emptyList<Int>(), committed)
        rule.mainClock.advanceTimeBy(700)
        rule.waitForIdle()
        assertEquals(listOf(125), committed)
    }

    @Test fun anEditMadeBeforeTheSaveComesBackStaysAndIsSaved() {
        rule.mainClock.autoAdvance = false
        var source by mutableIntStateOf(100)
        val committed = mutableListOf<Int>()
        lateinit var local: MutableState<Int>
        rule.setContent { local = rememberDebounced(source, delayMs = 600) { committed += it } }
        // A change reaches the effects in one round, and the clock runs in the next.
        fun pass(ms: Long) = repeat(2) {
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(ms / 2)
            rule.waitForIdle()
        }
        pass(100)

        rule.runOnUiThread { local.value = 101 }
        pass(100)
        pass(700)
        assertEquals(listOf(101), committed)

        // The next tap lands before the store's answer to the first save.
        rule.runOnUiThread { local.value = 102 }
        pass(100)
        rule.runOnUiThread { source = 101 }
        pass(100)
        assertEquals(102, local.value)
        pass(700)
        assertEquals(listOf(101, 102), committed)

        // A change from elsewhere still wins.
        rule.runOnUiThread { source = 102 }
        pass(100)
        rule.runOnUiThread { source = 50 }
        pass(100)
        assertEquals(50, local.value)
    }
}
