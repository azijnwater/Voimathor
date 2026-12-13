package fi.voima.thor.power.helper

import fi.voima.thor.core.helper.FakeClock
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

class FanKeeperTest {
    private class Node(var duty: Int?) : DutyNode {
        val writes = mutableListOf<Int>()
        override fun read() = duty
        override fun write(duty: Int): Boolean {
            writes += duty
            this.duty = duty
            return true
        }
    }

    private val clock = FakeClock()
    private val node = Node(10_000)
    private val keeper = FanKeeper(node, 50_000, clock.now)

    private fun runFor(ms: Long) {
        repeat((ms / FanKeeper.TICK_MS).toInt()) {
            clock.ms += FanKeeper.TICK_MS
            keeper.tick()
        }
    }

    @Test fun rampsAtTenPercentOfPeriodPerSecond() {
        keeper.target(25_000)
        assertEquals(listOf(11_500), node.writes)
        runFor(1_200)
        // 10 % of 50000 is 5000 a second; steps come at most every 300 ms.
        assertTrue("about 5000 a second: ${node.duty}", node.duty!! in 16_000..17_500)
        assertTrue(node.writes.zipWithNext().all { (a, b) -> b - a in 1..2_000 })
        runFor(3_000)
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
        assertTrue("first step is at most 300 ms of ramp: ${node.writes}", node.writes.single() <= 26_500)
    }

    @Test fun rampsDownToo() {
        node.duty = 40_000
        keeper.target(30_000)
        runFor(3_000)
        assertEquals(30_000, node.duty)
        assertTrue(node.writes.zipWithNext().all { (a, b) -> b < a })
    }

    @Test fun writesBackWhatTheVendorOverwrites() {
        node.duty = 25_000
        keeper.target(25_000)
        assertTrue(node.writes.isEmpty())
        node.duty = 24_999
        clock.ms += FanKeeper.TICK_MS
        keeper.tick()
        assertEquals(25_000, node.duty)
        assertEquals(1, keeper.rewrites)
        clock.ms += FanKeeper.TICK_MS
        keeper.tick()
        assertEquals(1, keeper.rewrites)
    }

    @Test fun keepsRampingFromItsOwnValueWhenTheVendorJumps() {
        keeper.target(30_000)
        runFor(600)
        val mine = node.writes.last()
        node.duty = 25_000
        clock.ms += FanKeeper.TICK_MS
        keeper.tick()
        assertTrue(node.writes.last() <= mine + 2_000)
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
        node.duty = 0
        keeper.target(30_000)
        assertEquals(1_500, node.writes.last())
    }
}

class ChordTrackerTest {
    private val clock = FakeClock()
    private val tracker = ChordTracker(clock.now)

    private fun feed(vararg parts: ByteArray): List<HelperPush> {
        val out = mutableListOf<HelperPush>()
        InputRecord.readAll(ByteArrayInputStream(records(*parts))) { r -> tracker.onRecord(r)?.let { out += it } }
        return out
    }

    @Test fun firesOnceWhenAllAreHeldAndAgainOnlyAfterARelease() {
        tracker.shortcut(setOf(314, 315))
        assertTrue(tracker.active)
        assertEquals(emptyList<HelperPush>(), feed(key(314, 1), syn()))
        assertEquals(listOf(HelperPush.Combo), feed(key(315, 1), syn()))
        assertEquals(emptyList<HelperPush>(), feed(key(314, 2), key(315, 2), syn(), key(304, 1)))
        assertEquals(emptyList<HelperPush>(), feed(key(315, 0)))
        assertEquals(listOf(HelperPush.Combo), feed(key(315, 1)))
    }

    @Test fun repeatCountsAsHeld() {
        tracker.shortcut(setOf(314, 315))
        assertEquals(listOf(HelperPush.Combo), feed(key(314, 2), key(315, 1)))
    }

    @Test fun otherKeysAndNoShortcutNeverFire() {
        assertFalse(tracker.active)
        assertEquals(emptyList<HelperPush>(), feed(key(314, 1), key(315, 1)))
        tracker.shortcut(setOf(310))
        assertEquals(emptyList<HelperPush>(), feed(key(30, 1), key(311, 1)))
        tracker.shortcut(emptySet())
        assertFalse(tracker.active)
    }

    @Test fun capturesTheChordWhenAllAreReleased() {
        tracker.capture(true)
        assertTrue(tracker.active)
        assertEquals(emptyList<HelperPush>(), feed(key(314, 1), key(30, 1), key(315, 1), key(314, 0)))
        assertEquals(listOf(HelperPush.Chord(listOf(314, 315))), feed(key(315, 0)))
        assertFalse(tracker.active)
    }

    @Test fun captureTakesAtMostThreeAndNothingAfterThreeSeconds() {
        tracker.capture(true)
        feed(key(310, 1), key(311, 1), key(314, 1), key(315, 1))
        clock.ms += 3_500
        feed(key(316, 1))
        assertEquals(
            listOf(HelperPush.Chord(listOf(310, 311, 314))),
            feed(key(310, 0), key(311, 0), key(314, 0), key(315, 0), key(316, 0)),
        )
    }

    @Test fun captureWithNothingPressedEndsEmpty() {
        tracker.capture(true)
        clock.ms += 2_000
        assertNull(tracker.tick())
        clock.ms += 1_500
        assertEquals(HelperPush.Chord(emptyList()), tracker.tick())
        assertFalse(tracker.active)
    }

    @Test fun shortcutDoesNotFireWhileCapturing() {
        tracker.shortcut(setOf(314, 315))
        tracker.capture(true)
        assertEquals(listOf(HelperPush.Chord(listOf(314, 315))), feed(key(314, 1), key(315, 1), key(314, 0), key(315, 0)))
        assertEquals(listOf(HelperPush.Combo), feed(key(314, 1), key(315, 1)))
    }
}
