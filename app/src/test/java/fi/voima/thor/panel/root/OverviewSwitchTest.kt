package fi.voima.thor.panel.root

import org.junit.Assert.assertEquals
import org.junit.Test

class OverviewSwitchTest {
    private val set = mutableListOf<Boolean>()
    private var goesOn = false
    private var now = 0L
    private val waiting = mutableListOf<Pair<Long, () -> Unit>>()
    private val switch = OverviewSwitch({ set += it }, { goesOn }, { ms, act -> waiting += now + ms to act })

    private fun passes(ms: Long) {
        val until = now + ms
        while (true) {
            val next = waiting.filter { it.first <= until }.minByOrNull { it.first } ?: break
            waiting -= next
            now = next.first
            next.second()
        }
        now = until
    }

    @Test fun itIsHeldFromTheAnswerUntilAndroidIsDone() {
        switch.taken()
        assertEquals("before a busy app can ask", listOf(true), set)
        switch.hold()
        passes(8_000)
        assertEquals("the finger rests", listOf(true), set)
        goesOn = true
        switch.left()
        passes(2_000)
        assertEquals("a busy launcher still decides", listOf(true), set)
        goesOn = false
        passes(100)
        assertEquals(listOf(true, false), set)
    }

    @Test fun whileTheAppHangsAndroidsOwnOpens() {
        switch.taken(); switch.left(); passes(5_000)
        assertEquals(listOf(true, false), set)
        switch.taken(); switch.left(); passes(5_000)
        assertEquals("the swipe before got no answer", listOf(true, false), set)
        switch.hold(); passes(5_000)
        set.clear()
        switch.taken()
        assertEquals("it answers again", listOf(true), set)
    }

    @Test fun itNeverStaysHeld() {
        goesOn = true
        switch.taken()
        switch.hold()
        switch.left()
        passes(5_000)
        assertEquals(listOf(true, false), set)
        // An app that answers after the finger left.
        switch.taken()
        switch.left()
        switch.hold()
        passes(5_000)
        assertEquals(listOf(true, false, true, false), set)
    }

    @Test fun theEndOfOneSwipeDoesNotLetGoOfTheNext() {
        switch.taken(); switch.hold(); switch.left()
        passes(300)
        switch.taken(); switch.hold()
        passes(3_000)
        assertEquals(listOf(true), set)
        switch.release()
        assertEquals(listOf(true, false), set)
    }

    @Test fun oneThatCantBeSetSaysSo() {
        assertEquals(false, OverviewSwitch({ error("no") }, { false }, { _, _ -> }).hold())
    }
}
