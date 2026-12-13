package fi.voima.thor.sleep

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val MIN = 60_000L

private class MemoryLogStore : LogStore {
    var groups: List<LogGroup> = emptyList()
    override fun load() = groups
    override fun save(groups: List<LogGroup>) { this.groups = groups }
}

class ActivityLogTest {
    private var time = 1_000_000_000L
    private val store = MemoryLogStore()
    private val log = ActivityLog(store) { time }

    @Test fun sameKindWithinFiveMinutesJoinsTheGroup() {
        log.write(LogKind.LID, listOf("Lid closed, put to sleep"))
        time += 5 * MIN
        log.write(LogKind.LID, listOf("Woke with the lid closed, sent back to sleep"))
        val g = log.groups().single()
        assertEquals(listOf("Lid closed, put to sleep", "Woke with the lid closed, sent back to sleep"), g.steps)
        assertEquals(time - 5 * MIN, g.startedAt)
        assertEquals(time, g.lastAt)
    }

    @Test fun joiningCountsFromTheLatestStepNotTheGroupStart() {
        repeat(4) {
            log.write(LogKind.LID, listOf("step $it"))
            time += 4 * MIN
        }
        assertEquals(1, log.groups().size)
    }

    @Test fun anotherKindOrMoreThanFiveMinutesStartsANewGroup() {
        log.write(LogKind.SLEEP, listOf("Wi-Fi turned off"))
        time += MIN
        log.write(LogKind.WAKE, listOf("Wi-Fi back on"))
        time += 5 * MIN + 1
        log.write(LogKind.WAKE, listOf("Nothing to give back"))
        assertEquals(listOf(LogKind.WAKE, LogKind.WAKE, LogKind.SLEEP), log.groups().map { it.kind })
    }

    @Test fun aGroupHoldsAtMostTwelveSteps() {
        log.write(LogKind.SLEEP, (1..15).map { "s$it" })
        assertEquals((1..12).map { "s$it" }, log.groups().single().steps)
        log.write(LogKind.LID, (1..10).map { "a$it" })
        log.write(LogKind.LID, (1..3).map { "b$it" })
        val (newest, full) = log.groups()
        assertEquals((1..3).map { "b$it" }, newest.steps)
        assertEquals(10, full.steps.size)
    }

    @Test fun keepsTheLastThirtyGroupsOfTheLastSevenDays() {
        repeat(40) {
            log.write(if (it % 2 == 0) LogKind.SLEEP else LogKind.WAKE, listOf("n$it"))
            time += MIN
        }
        assertEquals(30, store.groups.size)
        assertEquals("n39", log.groups().first().steps.single())
        time += 7 * 24 * 60 * MIN - 5 * MIN
        // Only the newest few are still inside 7 days.
        assertEquals(listOf("n39", "n38", "n37", "n36", "n35"), log.groups().map { it.steps.single() })
        assertEquals(time - 7 * 24 * 60 * MIN + 4 * MIN, log.lastAt())
    }

    @Test fun emptyLogHasNoLastTime() {
        assertNull(log.lastAt())
        log.write(LogKind.SYSTEM, emptyList())
        assertTrue(log.groups().isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
class PrefsLogStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun groupsSurviveANewProcess() {
        val groups = listOf(
            LogGroup(LogKind.WAKE, 5, 6, listOf("Wi-Fi back on", "quotes \" and\nnewlines")),
            LogGroup(LogKind.RECOVERY, 1, 2, listOf("Restored after a restart")),
        )
        PrefsLogStore.open(context).save(groups)
        assertEquals(groups, PrefsLogStore.open(context).load())
        assertEquals(groups, ActivityLog(PrefsLogStore.open(context)) { 10 }.groups())
    }
}
