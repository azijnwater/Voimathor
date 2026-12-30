package fi.voima.thor.power.helper

import fi.voima.thor.core.helper.FakeClock
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.core.helper.key
import fi.voima.thor.core.helper.records
import fi.voima.thor.core.helper.syn
import fi.voima.thor.power.device.InputRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

private const val TICK_MS = 100L

class FanKeeperTest {
    private class Node(var duty: Int?, var state: String? = "1") : DutyNode {
        val writes = mutableListOf<Int>()
        val log = mutableListOf<String>()
        override fun read() = duty
        override fun write(duty: Int): Boolean {
            writes += duty
            log += "duty=$duty"
            this.duty = duty
            return true
        }
        override fun readState(): String? = state
        override fun writeState(state: String): Boolean {
            log += "state=$state"
            this.state = state
            return true
        }
    }

    private val clock = FakeClock()
    private val node = Node(10_000)
    private val keeper = FanKeeper(node, 50_000, clock.now)

    private fun runFor(ms: Long) {
        repeat((ms / TICK_MS).toInt()) {
            clock.ms += TICK_MS
            keeper.tick()
        }
    }

    @Test fun rampsUpFasterThanItRampsDown() {
        keeper.target(25_000)
        // 15 %/s of 50000 = 7500/s -> 2250 per 300 ms step
        assertEquals(listOf(12_250), node.writes)
        runFor(1_200)
        assertTrue("about 7500/s ramp up: ${node.duty}", node.duty!! in 18_500..22_000)
        assertTrue(node.writes.zipWithNext().all { (a, b) -> b - a in 1..2_500 })
        runFor(2_000)
        assertEquals(25_000, node.duty)
        val settled = node.writes.size
        runFor(1_200)
        assertEquals(settled, node.writes.size)
    }

    @Test fun aNewTargetAfterALongHoldStillRamps() {
        keeper.target(25_000)
        runFor(10_000)
        assertEquals(25_000, node.duty)
        node.writes.clear()
        keeper.target(45_000)
        assertTrue("first step is at most 300 ms of ramp-up: ${node.writes}", node.writes.single() <= 27_250)
    }

    @Test fun rampsDownGentlyAtFivePercentPerSecond() {
        node.duty = 40_000
        keeper.target(30_000)
        // 5 %/s of 50000 = 2500/s -> 750 per 300 ms step (3x gentler than ramp-up)
        assertEquals(listOf(39_250), node.writes)
        runFor(1_200)
        assertTrue("about 2500/s ramp down: ${node.duty}", node.duty!! in 35_500..37_500)
        runFor(4_000)
        assertEquals(30_000, node.duty)
        assertTrue(node.writes.zipWithNext().all { (a, b) -> b < a })
    }

    @Test fun writesBackWhatTheVendorOverwrites() {
        node.duty = 25_000
        keeper.target(25_000)
        assertTrue(node.writes.isEmpty())
        node.duty = 24_999
        clock.ms += TICK_MS
        keeper.tick()
        assertEquals(25_000, node.duty)
        assertEquals(1, keeper.rewrites)
        clock.ms += TICK_MS
        keeper.tick()
        assertEquals(1, keeper.rewrites)
    }

    @Test fun keepsRampingFromItsOwnValueWhenTheVendorJumps() {
        keeper.target(30_000)
        runFor(600)
        val mine = node.writes.last()
        node.duty = 25_000
        clock.ms += TICK_MS
        keeper.tick()
        assertTrue(node.writes.last() <= mine + 2_500)
        assertTrue(node.writes.last() >= mine)
    }

    @Test fun vendorStopsAllWrites() {
        keeper.target(30_000)
        runFor(600)
        keeper.target(null)
        assertFalse(keeper.driving)
        val count = node.writes.size
        node.duty = 25_000
        runFor(2_000)
        assertEquals(count, node.writes.size)
        assertEquals(25_000, node.duty)
    }

    @Test fun drivingAgainStartsFromTheNode() {
        keeper.target(30_000)
        runFor(5_000)
        keeper.target(null)
        node.duty = 25_000
        keeper.target(30_000)
        assertEquals(27_250, node.writes.last())
        keeper.target(null)
        // From a stopped fan the first step is the 20 % stall floor, not a duty too small to turn it.
        node.duty = 0
        keeper.target(30_000)
        assertEquals(10_000, node.writes.last())
    }

    @Test fun recoversStateAndDutyWithinOneTickWhenVendorCutsPower() {
        node.duty = 50_000
        node.state = "1"
        keeper.target(50_000)
        node.log.clear()

        // Vendor fan service cuts state=0, duty=0 ~625ms after Power before ACTION_SCREEN_OFF arrives.
        node.state = "0"
        node.duty = 0
        clock.ms += TICK_MS
        keeper.tick()

        assertEquals("1", node.state)
        assertEquals(50_000, node.duty)
        // state=1 must be restored BEFORE duty so the PWM driver latches the duty cleanly.
        assertEquals(listOf("state=1", "duty=50000"), node.log)
        assertEquals(1, keeper.rewrites)

        // Next tick sees state=1 and duty=50000 intact -> no redundant writes.
        node.log.clear()
        clock.ms += TICK_MS
        keeper.tick()
        assertTrue(node.log.isEmpty())
        assertEquals(1, keeper.rewrites)
    }

    @Test fun recoversStateDuringActiveRampStep() {
        node.duty = 20_000
        node.state = "1"
        keeper.target(40_000)
        node.log.clear()

        // Advance to next ramp step while vendor drops state=0.
        clock.ms += FanKeeper.STEP_MS
        node.state = "0"
        keeper.tick()

        assertEquals("1", node.state)
        assertEquals(24_500, node.duty)
        assertEquals(listOf("state=1", "duty=24500"), node.log)
        assertEquals(1, keeper.rewrites)
    }

    @Test fun zeroTargetRampsToTheStallFloorThenWritesDutyZeroThenStateZero() {
        node.duty = 12_000
        keeper.target(0)
        runFor(3_000)
        assertEquals(0, node.duty)
        assertEquals("0", node.state)
        // Duty steps down gently, then under the 20 % floor it drops straight to off: duty 0 before state 0.
        assertEquals(listOf("duty=11250", "duty=10500", "duty=0", "state=0"), node.log)
        assertTrue(node.log.none { it == "state=1" })
    }

    @Test fun zeroRpmHoldsStateOffInsteadOfForcingItOn() {
        node.duty = 0
        node.state = "0"
        keeper.target(0)
        runFor(400)
        assertTrue("no writes while already off: ${node.log}", node.log.isEmpty())
        // Something switches the fan on: the guard switches it back off rather than holding state 1.
        node.state = "1"
        node.duty = 15_000
        runFor(TICK_MS)
        assertEquals(0, node.duty)
        assertEquals("0", node.state)
        assertEquals(listOf("duty=0", "state=0"), node.log)
    }

    @Test fun spinUpFromZeroWritesStateOneThenStartsAtTheStallFloor() {
        node.duty = 0
        node.state = "0"
        keeper.target(25_000)
        assertEquals(listOf("state=1", "duty=10000"), node.log)
        runFor(3_000)
        assertEquals(25_000, node.duty)
        assertEquals("1", node.state)
        // Once spinning, the 40 ms guard holds state 1 again.
        node.state = "0"
        runFor(TICK_MS)
        assertEquals("1", node.state)
    }

    @Test fun aSmallTargetFromZeroIsNotRaisedPastIt() {
        node.duty = 0
        node.state = "0"
        keeper.target(5_000)
        assertEquals(5_000, node.duty)
    }
}

class ComboHoldsTest {
    private val clock = FakeClock()
    private val holds = ComboHolds(clock.now)

    private fun feed(vararg parts: ByteArray): List<HelperPush> {
        val out = mutableListOf<HelperPush>()
        InputRecord.readAll(ByteArrayInputStream(records(*parts))) { r -> out += holds.onRecord(r) }
        return out
    }

    @Test fun firesOnceAfterTheHoldTimeWhileStillHeld() {
        holds.watch(listOf(HoldCombo(1, setOf(314), 800)))
        assertTrue(holds.active)
        feed(key(314, 1), syn())
        assertTrue(holds.pending)
        assertEquals(800L, holds.dueInMs())
        clock.ms += 700
        assertNull(holds.tick())
        clock.ms += 100
        assertEquals(HelperPush.Held(1), holds.tick())
        assertFalse(holds.pending)
        clock.ms += 5_000
        assertNull(holds.tick())
        feed(key(314, 0), key(314, 1))
        clock.ms += 800
        assertEquals(HelperPush.Held(1), holds.tick())
    }

    @Test fun eagerClickFiresImmediatelyOnUpWithoutWaitingForTwiceWhileTwiceStillFires() {
        holds.watch(
            listOf(
                HoldCombo(5, setOf(158), 0, ButtonPress.CLICK, eager = true),
                HoldCombo(6, setOf(158), 600, ButtonPress.HOLD),
                HoldCombo(7, setOf(158), 300, ButtonPress.TWICE),
            ),
        )
        // First press down + release after 120 ms: eager click fires immediately on release (0 ms wait).
        assertEquals(emptyList<HelperPush>(), feed(key(158, 1), syn()))
        clock.ms += 120
        assertEquals(listOf(HelperPush.Held(5)), feed(key(158, 0), syn()))
        assertFalse("no pending 300 ms wait for eager click", holds.pending)

        // Second press within 300 ms: TWICE fires on down, and its release does not fire click again.
        clock.ms += 100
        assertEquals(listOf(HelperPush.Held(7)), feed(key(158, 1), syn()))
        clock.ms += 100
        assertEquals(emptyList<HelperPush>(), feed(key(158, 0), syn()))

        // Hold for 600 ms: only HOLD fires, never eager click.
        clock.ms += 500
        assertEquals(emptyList<HelperPush>(), feed(key(158, 1), syn()))
        clock.ms += 600
        assertEquals(HelperPush.Held(6), holds.tick())
        clock.ms += 50
        assertEquals(emptyList<HelperPush>(), feed(key(158, 0), syn()))
    }

    @Test fun aShortPressNeverFiresAndReleaseNeverFires() {
        holds.watch(listOf(HoldCombo(1, setOf(314), 800)))
        feed(key(314, 1))
        clock.ms += 500
        feed(key(314, 0))
        assertFalse(holds.pending)
        clock.ms += 1_000
        assertNull(holds.tick())
    }

    @Test fun aChordMatchesInEitherPressOrder() {
        holds.watch(listOf(HoldCombo(2, setOf(314, 315), 600)))
        feed(key(315, 1), key(314, 1))
        clock.ms += 600
        assertEquals(HelperPush.Held(2), holds.tick())
    }

    @Test fun aSingleButtonComboWaitsOutTheChordThatStartsWithIt() {
        holds.watch(listOf(HoldCombo(1, setOf(314), 600), HoldCombo(2, setOf(314, 315), 600)))
        feed(key(314, 1))
        clock.ms += 300
        feed(key(315, 1))
        clock.ms += 300
        // Select alone stopped timing when Start went down; the chord times from there.
        assertNull(holds.tick())
        clock.ms += 300
        assertEquals(HelperPush.Held(2), holds.tick())
    }

    @Test fun anExtraKeyStopsTheComboAndLettingGoOfItDoesNotRestart() {
        holds.watch(listOf(HoldCombo(1, setOf(314), 600)))
        feed(key(314, 1), key(304, 1))
        assertFalse(holds.pending)
        feed(key(304, 0))
        assertFalse(holds.pending)
        clock.ms += 2_000
        assertNull(holds.tick())
    }

    @Test fun nothingWatchedNeverFires() {
        assertFalse(holds.active)
        feed(key(314, 1))
        clock.ms += 2_000
        assertNull(holds.tick())
    }

    @Test fun repeatsDoNotRestartTheTimer() {
        holds.watch(listOf(HoldCombo(1, setOf(314), 800)))
        feed(key(314, 1))
        clock.ms += 500
        feed(key(314, 2))
        clock.ms += 300
        assertEquals(HelperPush.Held(1), holds.tick())
    }

    private fun tap(code: Int, ms: Long = 80): List<HelperPush> {
        val down = feed(key(code, 1))
        clock.ms += ms
        return down + feed(key(code, 0))
    }

    @Test fun twoQuickPressesFireAsTheSecondGoesDown() {
        holds.watch(listOf(HoldCombo(5, setOf(158), 300, ButtonPress.TWICE)))
        assertEquals(emptyList<HelperPush>(), tap(158))
        clock.ms += 200
        assertEquals(listOf(HelperPush.Held(5)), feed(key(158, 1)))
        assertFalse("nothing to time", holds.pending)
        feed(key(158, 0))
        clock.ms += 100
        assertEquals("a third press starts over", emptyList<HelperPush>(), tap(158))
        clock.ms += 100
        assertEquals(listOf(HelperPush.Held(5)), tap(158))
    }

    @Test fun slowLongOrMixedPressesAreNotTwoPresses() {
        holds.watch(listOf(HoldCombo(5, setOf(158), 300, ButtonPress.TWICE)))
        tap(158)
        clock.ms += 301
        assertEquals("too late", emptyList<HelperPush>(), tap(158, ms = 400))
        clock.ms += 100
        assertEquals("the first one was a hold", emptyList<HelperPush>(), tap(158))
        clock.ms += 50
        tap(304)
        clock.ms += 50
        assertEquals("another button came between", emptyList<HelperPush>(), tap(158))
    }

    @Test fun oneButtonCanHaveBothAHoldAndTwoPresses() {
        holds.watch(listOf(HoldCombo(1, setOf(102), 600), HoldCombo(2, setOf(102), 300, ButtonPress.TWICE)))
        feed(key(102, 1))
        clock.ms += 600
        assertEquals(HelperPush.Held(1), holds.tick())
        feed(key(102, 0))
        clock.ms += 100
        assertEquals("the hold was not the first of two", emptyList<HelperPush>(), tap(102))
        clock.ms += 100
        assertEquals(listOf(HelperPush.Held(2)), tap(102))
    }

    @Test fun aCombinationWithTheAynButtonSaysThatItBegan() {
        holds.watch(listOf(HoldCombo(1, setOf(194, 310), 600), HoldCombo(2, setOf(102), 600), HoldCombo(3, setOf(314, 315), 600)))
        assertEquals("the app needs to know nothing yet", emptyList<HelperPush>(), feed(key(314, 1), key(315, 1)))
        feed(key(314, 0), key(315, 0))
        assertEquals(listOf(HelperPush.Began(1)), feed(key(310, 1), key(194, 1)))
        feed(key(310, 0), key(194, 0))
        assertEquals("one button can still be an ordinary press", emptyList<HelperPush>(), feed(key(102, 1)))
    }

    @Test fun aClickFiresAsTheButtonGoesDown() {
        holds.watch(listOf(HoldCombo(1, setOf(317), 0, ButtonPress.CLICK), HoldCombo(2, setOf(314, 315), 0, ButtonPress.CLICK)))
        assertEquals(listOf(HelperPush.Held(1)), feed(key(317, 1)))
        assertEquals(emptyList<HelperPush>(), feed(key(317, 0)))
        assertEquals(listOf(HelperPush.Held(2)), feed(key(314, 1), key(315, 1)))
        assertFalse(holds.pending)
    }

    @Test fun aClickWaitsUntilItIsNoHoldAndNotTheFirstOfTwo() {
        holds.watch(listOf(HoldCombo(1, setOf(102), 0, ButtonPress.CLICK), HoldCombo(2, setOf(102), 600), HoldCombo(3, setOf(102), 300, ButtonPress.TWICE)))
        assertEquals(emptyList<HelperPush>(), tap(102))
        clock.ms += 299
        assertNull(holds.tick())
        clock.ms += 1
        assertEquals("no second press came", HelperPush.Held(1), holds.tick())

        tap(102)
        clock.ms += 100
        assertEquals(listOf(HelperPush.Held(3)), tap(102))
        clock.ms += 1_000
        assertNull(holds.tick())

        feed(key(102, 1))
        clock.ms += 600
        assertEquals(HelperPush.Held(2), holds.tick())
        assertEquals(emptyList<HelperPush>(), feed(key(102, 0)))
    }

    @Test fun volumeIsNoPartOfACombination() {
        holds.watch(listOf(HoldCombo(1, setOf(314), 600)))
        feed(key(115, 1), key(314, 1), key(114, 1))
        clock.ms += 600
        assertEquals(HelperPush.Held(1), holds.tick())
    }

    @Test fun liveReportsOnlyKeysPressedAfterItStarts() {
        feed(key(304, 1))
        holds.live(true)
        assertTrue(holds.active)
        // A's release was pressed before: ignored.
        assertEquals(emptyList<HelperPush>(), feed(key(304, 0)))
        assertEquals(
            listOf(HelperPush.Pressed(listOf(314)), HelperPush.Pressed(listOf(314, 315)), HelperPush.Pressed(listOf(315)), HelperPush.Pressed(emptyList())),
            feed(key(314, 1), key(315, 1), key(314, 0), key(315, 0)),
        )
        holds.live(false)
        assertFalse(holds.active)
    }

    @Test fun nextToBackAButtonNoShortcutUsesDoesNotCount() {
        holds.watch(listOf(HoldCombo(1, setOf(158, 544), 600), HoldCombo(2, setOf(310, 158), 0, ButtonPress.CLICK)))
        feed(key(312, 1), key(158, 1), key(544, 1))
        clock.ms += 300
        feed(key(313, 1), key(312, 0))
        clock.ms += 300
        assertEquals(HelperPush.Held(1), holds.tick())
        feed(key(544, 0), key(158, 0), key(313, 0))
        assertEquals(listOf(HelperPush.Held(2)), feed(key(310, 1), key(158, 1)))
    }

    @Test fun aThumbThatRollsToASecondDirectionKeepsTheHoldWithBack() {
        holds.watch(listOf(HoldCombo(1, setOf(158, 544), 600), HoldCombo(2, setOf(158, 547), 0, ButtonPress.CLICK)))
        feed(key(158, 1), key(544, 1))
        clock.ms += 300
        assertEquals(emptyList<HelperPush>(), feed(key(547, 1), key(547, 0)))
        clock.ms += 300
        assertEquals(HelperPush.Held(1), holds.tick())
        feed(key(544, 0))
        assertEquals("on its own it counts", listOf(HelperPush.Held(2)), feed(key(547, 1)))
        feed(key(547, 0), key(158, 0))

        holds.watch(listOf(HoldCombo(1, setOf(158, 544), 0, ButtonPress.CLICK), HoldCombo(3, setOf(158, 544, 547), 0, ButtonPress.CLICK)))
        assertEquals("both together are a shortcut too", listOf(HelperPush.Held(3)), feed(key(158, 1), key(544, 1), key(547, 1)))
    }

    @Test fun backWithATriggerSaysThatItBegan() {
        holds.watch(listOf(HoldCombo(1, setOf(312, 158), 600), HoldCombo(2, setOf(310, 158), 600)))
        assertEquals(listOf(HelperPush.Began(1)), feed(key(312, 1), key(158, 1)))
        feed(key(158, 0), key(312, 0))
        assertEquals("the app sees both buttons itself", emptyList<HelperPush>(), feed(key(310, 1), key(158, 1)))
    }
}

class TwoWayPressesTest {
    private val clock = FakeClock()
    private val back = TwoWayPresses(clock.now)

    /** Which of the reports count, in order. */
    private fun counts(vararg steps: () -> Boolean) = steps.map { it().also { clock.ms += 5 } }

    @Test fun aServiceThatDoesNotAskAboutBackLeavesTheGamepad() {
        repeat(3) { assertEquals(listOf(true, true), counts({ back.fromPad(true) }, { back.fromPad(false) })) }
    }

    @Test fun aKeptPressCountsFromTheApp() {
        repeat(3) { assertEquals(listOf(true, true), counts({ back.fromApp(true) }, { back.fromApp(false) })) }
    }

    @Test fun aPressThatWasLetThroughCountsOnceInAnyOrder() {
        repeat(2) {
            assertEquals(listOf(true, false, true, false), counts({ back.fromApp(true) }, { back.fromPad(true) }, { back.fromApp(false) }, { back.fromPad(false) }))
            assertEquals(listOf(true, false, true, false), counts({ back.fromPad(true) }, { back.fromApp(true) }, { back.fromPad(false) }, { back.fromApp(false) }))
            assertEquals("the app comes late", listOf(true, true, false, false), counts({ back.fromPad(true) }, { back.fromPad(false) }, { back.fromApp(true) }, { back.fromApp(false) }))
        }
    }

    @Test fun whatTheHelperWritesIsNoPress() {
        counts({ back.fromApp(true) }, { back.fromApp(false) })
        clock.ms += 5_000
        back.written()
        assertEquals(listOf(false, false), counts({ back.fromPad(true) }, { back.fromPad(false) }))
    }

    @Test fun whenTheServiceStopsAskingTheGamepadCountsAgain() {
        counts({ back.fromApp(true) }, { back.fromApp(false) })
        clock.ms += 1_001
        assertEquals(listOf(true, true), counts({ back.fromPad(true) }, { back.fromPad(false) }))
    }
}
