package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WokenByTest {
    private fun parse(uid: Int, reason: String, details: String = "x") = WakeReader.parse(
        "12-23 13:05:16.507   561   745 I PowerManagerService: Waking up from Asleep (uid=$uid, reason=$reason, details=$details)...",
    ) { "app.of.$it" }

    @Test fun whatAndroidLogsBecomesACause() {
        assertEquals(WokenBy(WakeCause.POWER_BUTTON), parse(1000, "WAKE_REASON_POWER_BUTTON", "android.policy:POWER"))
        assertEquals(WokenBy(WakeCause.LID), parse(1000, "WAKE_REASON_LID"))
        assertEquals(WokenBy(WakeCause.CHARGER), parse(1000, "WAKE_REASON_PLUGGED_IN"))
        assertEquals(WokenBy(WakeCause.APP, "app.of.10123"), parse(10123, "WAKE_REASON_APPLICATION"))
        assertNull("Android itself", parse(1000, "WAKE_REASON_APPLICATION"))
        assertEquals(
            "an alarm clock's window",
            WokenBy(WakeCause.APP, "app.of.1000"), parse(1000, "WAKE_REASON_APPLICATION", "android.server.am:TURN_ON:handleTurnScreenOn"),
        )
        assertNull(parse(1000, "WAKE_REASON_UNKNOWN"))
        assertNull(WakeReader.parse("") { "x" })
        assertEquals(
            WokenBy(WakeCause.POWER_BUTTON),
            WakeReader.parse("I PowerGroup: Waking up power group from Asleep (groupId=0, uid=1000, reason=WAKE_REASON_POWER_BUTTON, details=android.policy:POWER)...") { null },
        )
        assertTrue(WakeReader.COMMAND.length < 256)
    }

    /** The lines of a night on the Thor: the lid bounced as it opened, and a button woke it again before they were read. */
    @Test fun theLidIsNamedWhenAButtonFollows() {
        fun line(at: String, from: String, reason: String) =
            "        $at  2141  2443 I PowerManagerService: Waking up from $from (uid=1000, reason=$reason, details=android.policy)..."
        val log = listOf(
            line("1798073594.300", "Asleep", "WAKE_REASON_WAKE_KEY"),
            line("1798102845.339", "Asleep", "WAKE_REASON_LID"),
            line("1798102846.417", "Asleep", "WAKE_REASON_LID"),
            line("1798102849.047", "Dozing", "WAKE_REASON_WAKE_KEY"),
        ).joinToString("\n")
        fun at(time: Long) = WakeReader.parse(WakeReader.lineAt(log, time)) { null }?.cause
        assertEquals(WakeCause.LID, at(1798102845458))
        assertEquals("a button first, on its own", WakeCause.BUTTON, at(1798073594441))
        assertEquals("the clock went back: the newest", WakeCause.BUTTON, at(5))
        assertNull(WakeReader.parse(WakeReader.lineAt("", 5)) { null })
    }

    @Test fun theCauseIsKeptWithTheSleepItEnded() {
        val store = MemorySessionStore()
        val source = object : BatterySource {
            var time = 1_000_000_000L
            override fun read() = BatteryNow(80, false)
            override fun wall() = time
            override fun elapsed() = time
            override fun uptime() = time
        }
        val s = BatterySessions(store, source)
        assertNull("no sleep to end", s.realWake())
        s.screenOff()
        source.time += 8 * SleepSession.HOUR_MS
        s.wokenBy(s.realWake()!!, WokenBy(WakeCause.APP, "a.b"))
        val kept = SessionJson.session(SessionJson.session(store.history.single()))
        assertEquals(WokenBy(WakeCause.APP, "a.b"), kept.wokenBy)

        // The charger ends the measured part, and wakes the Thor a second later.
        source.time += 60_000
        s.screenOff()
        source.time += 8 * SleepSession.HOUR_MS
        s.powerConnected()
        source.time += 1_000
        s.wokenBy(s.realWake()!!, WokenBy(WakeCause.CHARGER))
        val last = BatteryMath.view(store.history, source.read()).last!!
        assertEquals(8 * SleepSession.HOUR_MS to WokenBy(WakeCause.CHARGER), last.durationMs to last.wokenBy)
        assertEquals(2, store.history.size)
    }

    @Test fun aSleepFromBeforeThisHasNoCause() {
        assertNull(WokenBy.of(""))
        assertNull(WokenBy.of("SOMETHING_NEW"))
        assertNull(WokenBy.of("APP"))
    }
}
