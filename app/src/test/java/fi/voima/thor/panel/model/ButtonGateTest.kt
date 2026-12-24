package fi.voima.thor.panel.model

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ButtonPress.CLICK
import fi.voima.thor.core.ButtonPress.HOLD
import fi.voima.thor.core.ButtonPress.TWICE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonGateTest {
    private var ms = 10_000L
    private val log = mutableListOf<String>()
    private var due = mutableListOf<Pair<Long, Runnable>>()
    private val gate = ButtonGate(now = { ms }, later = { after, r -> due += ms + after to r }, cancel = { r -> due.removeAll { it.second === r } }).apply {
        report = { code, down -> log += "heard $code ${if (down) "down" else "up"}" }
        pass = { code, down, _ -> log += "game $code ${if (down) "down" else "up"}" }
        goHome = { log += "home" }
    }
    private val game get() = log.filter { it.startsWith("game") }
    private val homes get() = log.count { it == "home" }

    private fun rules(vararg shortcuts: Pair<Set<Int>, ButtonPress>, guard: Boolean = false) {
        gate.rules = GateRules(shortcuts.map { (codes, press) -> GateShortcut(codes, press, if (press == HOLD) 600 else 300) }, guard)
    }

    private fun pass(by: Long) {
        ms += by
        val ready = due.filter { it.first <= ms }
        due.removeAll(ready)
        ready.forEach { it.second.run() }
    }

    /** What the system was kept from: the press and the release. */
    private fun press(code: Int, length: Long = 80, closesPanel: Boolean = false): Pair<Boolean, Boolean> {
        val down = gate.down(code, closesPanel)
        pass(length)
        return down to gate.up(code)
    }

    private val home = ButtonGate.HOME
    private val kept = true to true
    private val let = false to false

    @Test fun withoutAShortcutEverythingGoesThrough() {
        assertEquals(let, press(home))
        assertEquals(let, press(home, 2_000))
        assertEquals(let, press(304))
        assertEquals(emptyList<String>(), log)
        assertEquals("only Home is asked for", setOf(home), gate.rules.heard)
    }

    @Test fun aPressThatClosesThePanelDoesNothingElse() {
        assertEquals(kept, press(home, closesPanel = true))
        assertEquals(0, homes)
        assertEquals(let, press(home))
    }

    @Test fun aClickTakesTheButtonOver() {
        rules(setOf(317) to CLICK, setOf(home) to CLICK)
        assertEquals(kept, press(317))
        assertEquals(kept, press(home))
        pass(5_000)
        assertEquals(listOf("heard 317 down", "heard 317 up", "heard 102 down", "heard 102 up"), log)
    }

    @Test fun aShortPressOfAButtonToHoldReachesTheGameAndAHoldDoesNot() {
        rules(setOf(314) to HOLD)
        assertEquals(kept, press(314))
        assertEquals(listOf("game 314 down"), game)
        pass(ButtonGate.PASSED_TAP_MS)
        assertEquals(listOf("game 314 down", "game 314 up"), game)
        log.clear()
        assertEquals(kept, press(314, 700))
        pass(5_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aButtonToHoldStillWorksWithOthersInTheGame() {
        rules(setOf(314) to HOLD)
        assertTrue(gate.down(314))
        assertFalse(gate.down(304))
        assertEquals("the game has Select before A", listOf("game 314 down"), game)
        assertFalse(gate.up(304))
        assertTrue(gate.up(314))
        assertEquals(listOf("game 314 down", "game 314 up"), game)
    }

    @Test fun twoPressesReachTheGameOnce() {
        rules(setOf(317) to TWICE)
        assertEquals(let, press(317))
        pass(100)
        assertEquals(kept, press(317))
        pass(100)
        assertEquals("a third one starts over", let, press(317))
        pass(400)
        assertEquals("too late", let, press(317))
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aCombinationThatStartsWithSelectOrStartStaysOutOfTheGame() {
        rules(setOf(314, 315) to HOLD)
        assertTrue(gate.down(314))
        pass(100)
        assertTrue(gate.down(315))
        pass(900)
        assertTrue(gate.up(315))
        assertTrue(gate.up(314))
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun selectAloneStillWorksWhenItCanBeginACombination() {
        rules(setOf(314, 315) to HOLD)
        press(314)
        pass(100)
        assertEquals(listOf("game 314 down", "game 314 up"), game)
        log.clear()
        gate.down(314)
        pass(ButtonGate.GIVE_BACK_MS)
        assertEquals("held on", listOf("game 314 down"), game)
        gate.up(314)
        assertEquals(listOf("game 314 down", "game 314 up"), game)
    }

    @Test fun theButtonsOfAGameNeverWait() {
        rules(setOf(310, 311) to HOLD)
        assertFalse(gate.down(310))
        assertFalse(gate.down(311))
        assertFalse(gate.up(310))
        assertFalse(gate.up(311))
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aHomePressNoShortcutUsedGoesHomeOnTheRelease() {
        rules(setOf(home) to HOLD)
        assertEquals(kept, press(home))
        assertEquals(1, homes)
        press(home, 700)
        assertEquals("the hold was the shortcut's", 1, homes)
    }

    @Test fun homeInACombinationWithTheAynButtonDoesNotGoHome() {
        rules(setOf(home, 194) to HOLD)
        gate.down(home)
        gate.claim(setOf(home, 194))
        gate.up(home)
        pass(5_000)
        assertEquals(0, homes)
    }

    @Test fun withHomeTwiceASinglePressGoesHomeALittleLater() {
        rules(setOf(home) to TWICE)
        press(home)
        assertEquals(0, homes)
        pass(300)
        assertEquals(1, homes)
    }

    @Test fun homeTwiceNeverGoesHome() {
        for (guard in listOf(false, true)) {
            rules(setOf(home) to TWICE, guard = guard)
            press(home)
            pass(100)
            assertEquals(kept, press(home))
            pass(5_000)
            assertEquals(0, homes)
        }
    }

    /** The Thor goes home on two presses a second apart. A shortcut on two presses replaces that, also when they are slow. */
    @Test fun whereTheThorWantsTwoPressesSlowOnesDoNotGoHomeEither() {
        rules(setOf(home) to TWICE, guard = true)
        press(home)
        pass(800)
        assertEquals(kept, press(home))
        pass(5_000)
        assertEquals(0, homes)
    }

    @Test fun theReleaseGetsTheAnswerOfItsPress() {
        rules(setOf(home) to CLICK)
        assertTrue(gate.down(home))
        rules()
        assertTrue(gate.up(home))
        assertFalse(gate.down(home))
        rules(setOf(home) to CLICK)
        assertFalse(gate.up(home))
    }

    @Test fun whileRecordingNothingElseHappens() {
        gate.rules = GateRules(recording = true)
        assertEquals(ButtonGate.NAMES.values.toSet(), gate.rules.heard)
        assertEquals(kept, press(305))
        assertEquals(kept, press(home))
        pass(5_000)
        assertEquals(listOf("heard 305 down", "heard 305 up", "heard 102 down", "heard 102 up"), log)
    }

    @Test fun nothingStaysDownWhenTheServiceGoesAway() {
        rules(setOf(314) to HOLD)
        gate.down(314)
        gate.down(304)
        gate.reset()
        assertEquals(listOf("game 314 down", "game 314 up"), game)
        assertFalse(gate.up(314))
    }
}
