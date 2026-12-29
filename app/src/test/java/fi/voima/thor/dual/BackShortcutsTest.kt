package fi.voima.thor.dual

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ButtonPress.CLICK
import fi.voima.thor.core.ButtonPress.HOLD
import fi.voima.thor.core.ButtonPress.TWICE
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.panel.model.ButtonGate
import fi.voima.thor.panel.model.GateRules
import fi.voima.thor.panel.model.GateShortcut
import fi.voima.thor.power.device.InputRecord
import fi.voima.thor.power.helper.ComboHolds
import fi.voima.thor.power.helper.HoldCombo
import org.junit.Assert.assertEquals
import org.junit.Test

/** Shortcuts with Back from the press to the action: the gate and the timing together, in steps of 10 ms. */
class BackShortcutsTest {
    private var ms = 0L
    private val due = mutableListOf<Pair<Long, Runnable>>()
    private val app = mutableListOf<String>()
    private var fired = 0
    private val ids = mutableListOf<Int>()
    private val holds = ComboHolds { ms }
    private val gate = ButtonGate({ ms }, { after, r -> due += ms + after to r }, { r -> due.removeAll { it.second === r } }).apply {
        canReturnBack = true
        report = { code, down -> holds.onRecord(InputRecord.key(code, down)).forEach(::take) }
        pass = { code, down, _ -> app += "$code ${if (down) "down" else "up"}" }
    }

    private fun take(push: HelperPush) {
        if (push !is HelperPush.Held) return
        fired++
        ids += push.id
    }

    private fun elapse(by: Long) = repeat((by / 10).toInt()) {
        ms += 10
        due.filter { it.first <= ms }.also { due.removeAll(it) }.forEach { it.second.run() }
        holds.tick()?.let(::take)
    }

    private fun shortcut(buttons: Set<Int>, press: ButtonPress, length: Long) {
        holds.watch(listOf(HoldCombo(1, buttons, length, press)))
        gate.rules = GateRules(listOf(GateShortcut(buttons, press, length)))
    }

    private fun press(first: Int, second: Int, between: Long, held: Long) {
        gate.down(first)
        elapse(between)
        gate.down(second)
        elapse(held)
        gate.up(second)
        elapse(20)
        gate.up(first)
        elapse(1_000)
    }

    @Test fun pressAndEveryLengthOfHoldFireOnceAndTheAppGetsNothing() {
        val pairs = DPAD.map { BACK to it } + (L1 to BACK) + (BACK to L1)
        for ((first, second) in pairs) for (between in listOf(0L, 30L, 200L, 450L)) {
            for (length in listOf(0L, 300L, 600L, 2_000L)) {
                fired = 0
                shortcut(setOf(first, second), if (length == 0L) CLICK else HOLD, length)
                press(first, second, between, held = length + 100)
                val what = "$first + $second, $between ms apart, held $length"
                assertEquals(what, 1, fired)
                assertEquals(what, emptyList<String>(), app)
            }
        }
    }

    @Test fun aHoldThatIsTooShortFiresNothing() {
        for ((first, second) in listOf(BACK to DPAD.first(), L1 to BACK)) {
            shortcut(setOf(first, second), HOLD, 600)
            press(first, second, between = 50, held = 300)
        }
        assertEquals(0, fired)
        assertEquals("L1 + Back only: the player pressed Back", listOf("158 down", "158 up"), app)
    }

    @Test fun twoPressesOfBackFireWithoutSendingBackToTheApp() {
        shortcut(setOf(BACK), TWICE, 300)
        val kept = List(2) {
            val down = gate.down(BACK)
            elapse(80)
            assertEquals("the release goes with its press", down, gate.up(BACK))
            elapse(120)
            down
        }
        elapse(500)
        assertEquals(1, fired)
        assertEquals("both presses are kept from the app", listOf(true, true), kept)
        assertEquals(emptyList<String>(), app)

        // A single press reaches the app once the double-press window passes.
        assertEquals(true, gate.down(BACK))
        elapse(80)
        assertEquals(true, gate.up(BACK))
        elapse(299)
        assertEquals(emptyList<String>(), app)
        elapse(60)
        assertEquals(listOf("158 down", "158 up"), app)
    }

    /** The app tells the helper the shortcuts again whenever an input device comes, such as a keyboard or a controller. */
    @Test fun theSameShortcutsToldAgainDoNotForgetAHeldBack() {
        val same = listOf(HoldCombo(1, setOf(BACK, 544), 300))
        shortcut(setOf(BACK, 544), HOLD, 300)
        gate.down(BACK)
        elapse(100)
        holds.watch(same)
        gate.down(544)
        elapse(100)
        holds.watch(same.toList())
        elapse(300)
        assertEquals(1, fired)
    }

    /** A thumb that lands on the edge between two directions, and rolls to the one it wants. */
    @Test fun aThumbThatRollsToItsDirectionHoldsThatOne() {
        val up = HoldCombo(1, setOf(BACK, 544), 300)
        val right = HoldCombo(2, setOf(BACK, 547), 300)
        holds.watch(listOf(up, right))
        gate.rules = GateRules(listOf(GateShortcut(up.codes, HOLD, 300), GateShortcut(right.codes, HOLD, 300)))
        gate.down(BACK)
        elapse(50)
        gate.down(547)
        elapse(20)
        gate.down(544)
        elapse(30)
        gate.up(547)
        elapse(400)
        assertEquals(listOf(1), ids)
        gate.up(544)
        gate.up(BACK)
        elapse(1_000)
        assertEquals("nothing more, and nothing for the app", listOf(1), ids)
        assertEquals(emptyList<String>(), app)
    }

    /** The other way around: a hold that ran, and a thumb that leaves over the next direction. */
    @Test fun aThumbThatLeavesOverAnotherDirectionStartsNothing() {
        val up = HoldCombo(1, setOf(BACK, 544), 300)
        val right = HoldCombo(2, setOf(BACK, 547), 300)
        holds.watch(listOf(up, right))
        gate.rules = GateRules(listOf(GateShortcut(up.codes, HOLD, 300), GateShortcut(right.codes, HOLD, 300)))
        gate.down(BACK)
        gate.down(544)
        elapse(400)
        gate.down(547)
        gate.up(544)
        elapse(400)
        assertEquals(listOf(1), ids)
    }

    /** AYN's service went away in the middle of a press, so its release never comes. */
    @Test fun aReleaseThatNeverCameDoesNotSpoilTheNextShortcut() {
        val up = HoldCombo(1, setOf(BACK, 544), 0, CLICK)
        val down = HoldCombo(2, setOf(BACK, 545), 0, CLICK)
        holds.watch(listOf(up, down))
        gate.rules = GateRules(listOf(GateShortcut(up.codes, CLICK, 0), GateShortcut(down.codes, CLICK, 0)))
        gate.down(544)
        gate.listening(emptySet())
        gate.listening(DPAD.toSet() + BACK)
        gate.down(BACK)
        gate.down(545)
        assertEquals(listOf(2), ids)
    }

    private companion object {
        const val BACK = ButtonGate.BACK
        const val L1 = 310
        val DPAD = 544..547
    }
}
