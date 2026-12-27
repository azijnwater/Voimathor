package fi.voima.thor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The white mark behind the selected section, in a menu of eight rows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "mdpi")
class GlidingPillTest {
    @get:Rule val rule = createComposeRule()
    private var time = 10_000L
    private var selected by mutableIntStateOf(0)
    private val pill = GlidingPill { time }

    /** Where the mark is, in rows. */
    private val at get() = pill.top.value / ROW

    @Before fun show() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Column(Modifier.glidingPill(pill, Color.White)) {
                repeat(8) { Box(Modifier.size(100.dp, ROW.dp).then(if (it == selected) Modifier.pillStop(pill) else Modifier)) }
            }
        }
        pass(1_000)
    }

    private fun pass(ms: Long) { rule.mainClock.advanceTimeBy(ms); rule.waitForIdle(); time += ms }

    private fun choose(row: Int) { selected = row; Snapshot.sendApplyNotifications(); pass(48) }

    @Test fun oneStepSlidesAndIsThereSoon() {
        choose(1)
        assertTrue("at $at", at > 0f && at < 1f)
        pass(200)
        assertEquals(1f, at, 0.05f)
    }

    @Test fun aHeldButtonKeepsTheMarkOnTheSelectedRow() {
        choose(1)
        repeat(20) {
            choose((selected + 1) % 8)
            assertEquals("round $it", selected.toFloat(), at, 0.01f)
        }
    }

    @Test fun fromTheLastRowToTheFirstItJumps() {
        choose(7)
        pass(1_000)
        choose(0)
        assertEquals(0f, at, 0.01f)
        pass(1_000)
        choose(7)
        assertEquals(7f, at, 0.01f)
    }

    private companion object { const val ROW = 44 }
}
