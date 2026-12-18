package fi.voima.thor.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

class PanelEventsTest {
    private var now = 1_000L
    private val ring = EventRing(limit = 3) { now }

    @Test fun keepsTheNewestEventsOldestFirst() {
        listOf("a", "b", "c", "d").forEach { ring.record("Kind", it); now += 10 }
        assertEquals(listOf("b", "c", "d"), ring.all().map { it.detail })
        assertEquals(listOf(1_010L, 1_020L, 1_030L), ring.all().map { it.atMs })
    }

    @Test fun aSliderDragIsOneEventWithItsFinalValue() {
        listOf(10, 20, 30).forEach { ring.slider("Top brightness", it, temporary = true) }
        ring.slider("Top brightness", 35, temporary = false)
        ring.slider("Top brightness", 45, temporary = false) // a tap or a D-pad step right after is its own gesture
        assertEquals(listOf("35 % from the panel", "45 % from the panel"), ring.all().map { it.detail })
    }

    @Test fun mergingEventsOfOneKindCloseTogetherKeepOnlyTheLast() {
        ring.record("Top volume", "40 %, changed outside the panel", merge = true)
        now += 300
        ring.record("Top volume", "47 %, changed outside the panel", merge = true)
        now += 300
        ring.record("Top volume", "53 %, changed outside the panel", merge = true)
        assertEquals(listOf("53 %, changed outside the panel"), ring.all().map { it.detail })
        assertEquals(1_600L, ring.all().single().atMs)
    }

    @Test fun mergingStopsAtAnotherKindAnUnmergedEventOrAPause() {
        val ring = EventRing(limit = 10) { now }
        ring.record("Top volume", "40 %", merge = true)
        ring.record("Bottom volume", "40 %", merge = true)
        ring.record("Bottom volume", "50 %")
        ring.record("Bottom volume", "60 %", merge = true)
        now += EventRing.MERGE_MS
        ring.record("Bottom volume", "70 %", merge = true)
        assertEquals(listOf("40 %", "50 %", "60 %", "70 %"), ring.all().map { it.detail }.drop(1))
        assertEquals(listOf("Top volume", "Bottom volume", "Bottom volume"), ring.all().map { it.kind }.take(3))
    }

    @Test fun textIsOneLinePerEventWithTheClockTime() {
        val utc = TimeZone.getTimeZone("UTC")
        val events = listOf(PanelEvent(3_723_045L, "AYN button", "press: open the panel"), PanelEvent(3_724_000L, "Displays", "off"))
        assertEquals("01:02:03.045  AYN button: press: open the panel\n01:02:04.000  Displays: off\n", PanelEvents.text(events, utc))
        assertEquals("None since Voimathor started\n", PanelEvents.text(emptyList(), utc))
    }
}
