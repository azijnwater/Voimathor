package fi.voima.thor.sleep

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val HOUR = 3_600_000L

@RunWith(RobolectricTestRunner::class)
class SessionJsonTest {
    private val now = 1_700_000_000_000L

    private fun entry(endedAt: Long, extra: String = "") = """
        {"startedAt":${endedAt - 5 * HOUR},"endedAt":$endedAt,"startPercent":90,"endPercent":80,
         "durationMs":${5 * HOUR},"chargedDuringSleep":false,"falseWakeCount":2$extra}
    """.trimIndent()

    @Test fun readsSessionsWithOptionalFields() {
        val json = "[" + listOf(
            entry(now - HOUR, ""","drainMah":123.5,"deepSleepMs":${4 * HOUR},"preciseDrainPercent":9.5,"startChargeUah":4500000,"endChargeUah":4376500"""),
            entry(now - 2 * 24 * HOUR),
        ).joinToString(",") + "]"
        val (full, bare) = SessionJson.history(json)
        assertEquals(123.5, full.drainMah!!, 1e-9)
        assertEquals(4 * HOUR, full.deepSleepMs)
        assertEquals(9.5, full.preciseDrainPercent!!, 1e-9)
        assertEquals(4_500_000L to 4_376_500L, full.startChargeUah to full.endChargeUah)
        assertEquals(2, full.falseWakes)
        assertNull(bare.drainMah)
        assertNull(bare.deepSleepMs)
        assertNull(bare.preciseDrainPercent)
        assertEquals(90 to 80, bare.startPercent to bare.endPercent)
    }

    @Test fun nullOptionalFieldsReadAsMissing() {
        assertNull(SessionJson.history("[" + entry(now - HOUR, ""","drainMah":null""") + "]").single().drainMah)
    }

    @Test fun nonFiniteDrainReadingsLeaveTheRestOfTheSessionIntact() {
        val json = entry(now - HOUR, ""","drainMah":"NaN","preciseDrainPercent":"Infinity"""")
        val parsed = SessionJson.history("[$json]").single()
        assertNull(parsed.drainMah)
        assertNull(parsed.preciseDrainPercent)
        assertEquals(80, parsed.endPercent)
    }

    @Test fun invalidJsonReadsAsNothing() {
        for (bad in listOf(null, "", "not json", "{\"history\":[]}", "[{\"startedAt\":1}]", "[1, \"x\"]")) {
            assertTrue(bad, SessionJson.history(bad).isEmpty())
        }
    }

    @Test fun anInvalidEntryDoesNotStopTheRest() {
        assertEquals(1, SessionJson.history("[{\"startedAt\":\"x\"}," + entry(now - HOUR) + "]").size)
    }
}

@RunWith(RobolectricTestRunner::class)
class PrefsSessionStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun openSessionAndHistorySurviveANewProcess() {
        val open = OpenSession(1, 80, 4_000_000, null, 2, 3, charged = false, falseWakes = 1)
        val done = SleepSession(1, 2, 80, 70, 1, false, 0, deepSleepMs = 1, drainMah = null, preciseDrainPercent = 2.5)
        PrefsSessionStore.open(context).apply {
            saveOpen(open)
            saveHistory(listOf(done))
        }
        val reopened = PrefsSessionStore.open(context)
        assertEquals(open, reopened.loadOpen())
        assertEquals(listOf(done), reopened.loadHistory())
        reopened.saveOpen(null)
        assertNull(PrefsSessionStore.open(context).loadOpen())
    }
}
