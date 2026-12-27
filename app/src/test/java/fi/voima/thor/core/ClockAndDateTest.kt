package fi.voima.thor.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.service.clockText
import fi.voima.thor.ui.sleep.dateTime
import java.util.Calendar
import java.util.Date
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** With Voimathor's keyboard picked, Android leaves the whole process in the Thor's language: times follow the app's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ClockAndDateTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val late: Date = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 25, 23, 33, 0) }.time

    @After fun reset() = AppLanguage.pick(app, AppLanguage.SYSTEM)

    @Test fun datesFollowThePickedLanguage() {
        assertTrue(dateTime(late.time), dateTime(late.time).startsWith("12/25/26"))
        AppLanguage.pick(app, AppLanguage.CHINESE)
        assertTrue(dateTime(late.time), dateTime(late.time).startsWith("2026"))
    }

    @Test fun thePanelsClockFollowsThePickedLanguage() {
        AppLanguage.pick(app, AppLanguage.CHINESE)
        assertTrue(clockText(late, hours24 = false), "下午" in clockText(late, hours24 = false))
    }

    @Test fun englishClocks() {
        assertEquals("11:33 PM", clockText(late, hours24 = false))
        assertEquals("23:33", clockText(late, hours24 = true))
    }

    @Test @Config(qualifiers = "zh-rCN") fun chineseSaysThePartOfTheDayFirst() {
        assertEquals("下午11:33", clockText(late, hours24 = false))
        assertEquals("23:33", clockText(late, hours24 = true))
    }
}
