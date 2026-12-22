package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class InputEventTest {
    private fun frame(type: Int, code: Int, value: Int): ByteArray = ByteBuffer.allocate(InputEvent.SIZE)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putLong(1_700_000_000L).putLong(123_456L) // time: seconds, microseconds
        .putShort(type.toShort()).putShort(code.toShort()).putInt(value)
        .array()

    private fun read(vararg frames: ByteArray, tail: ByteArray = ByteArray(0)): List<InputEvent> {
        val events = mutableListOf<InputEvent>()
        InputEvent.readAll(ByteArrayInputStream(frames.reduce { a, b -> a + b } + tail)) { events += it }
        return events
    }

    @Test fun readsLidAndPowerEventsAndIgnoresTheRest() {
        val events = read(
            frame(5, 0, 1), frame(0, 0, 0), // lid closed, then SYN_REPORT
            frame(5, 0, 0), // lid open
            frame(1, 116, 1), frame(1, 116, 0), // power down, up
            frame(1, 115, 1), // volume up
            frame(5, 1, 1), // another switch
            tail = ByteArray(10), // a partial event at the end
        )
        assertEquals(7, events.size)
        assertEquals(listOf(true, null, false, null, null, null, null), events.map { it.lidClosed })
        assertEquals(listOf(false, false, false, true, false, false, false), events.map { it.powerPressed })
    }

    @Test fun fieldsAreUnsignedTypeAndCodeAndSignedValue() {
        assertEquals(InputEvent(0xffff, 0x8000, -1), read(frame(0xffff, 0x8000, -1)).single())
    }

    @Test fun onlyValuesZeroAndOneAreLidStates() {
        assertNull(InputEvent(5, 0, 2).lidClosed)
        assertFalse(InputEvent(1, 116, 2).powerPressed) // key repeat
    }
}

class LidStartTest {
    @Test fun firstHexWordOfFourOrMoreDigitsIsTheSwitchMask() {
        val closed = "add device 1: /dev/input/event3\n  name:     \"hall_switch\"\n  0001\n"
        val open = "add device 1: /dev/input/event3\n  name:     \"hall_switch\"\n  0000\n"
        assertEquals(true, LidStart.parseGetevent(closed))
        assertEquals(false, LidStart.parseGetevent(open))
        assertEquals("root output joined into one line", true, LidStart.parseGetevent(closed.replace('\n', ' ')))
        assertEquals("bit 0 only", false, LidStart.parseGetevent("SW 00000002 0001"))
        assertEquals(true, LidStart.parseGetevent("mask 0000000b"))
        assertNull(LidStart.parseGetevent("add device 1: /dev/input/event3 1 22 333"))
        assertNull(LidStart.parseGetevent(""))
        assertNull(LidStart.parseGetevent(null))
    }

    @Test fun appFirstThenRootThenScreenThenLastKnown() {
        var rootCalls = 0
        val root = { rootCalls++; "0001" }
        assertTrue(LidStart.closed("0001", root, screenOn = true, lastKnown = false))
        assertEquals("root not asked when the app could read it", 0, rootCalls)
        assertTrue(LidStart.closed(null, root, screenOn = true, lastKnown = false))
        assertTrue(LidStart.closed("permission denied", root, screenOn = true, lastKnown = false))
        assertEquals(2, rootCalls)

        val none = { null }
        assertFalse("screen on: open", LidStart.closed(null, none, screenOn = true, lastKnown = true))
        assertTrue("screen off: last known", LidStart.closed(null, none, screenOn = false, lastKnown = true))
        assertFalse(LidStart.closed(null, none, screenOn = false, lastKnown = false))
        assertFalse("nothing known: open", LidStart.closed(null, none, screenOn = false, lastKnown = null))
    }
}

class InputDevicesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun device(event: String, name: String, sw: String? = null) {
        val dir = File(tmp.root, "$event/device").apply { mkdirs() }
        File(dir, "name").writeText("$name\n")
        if (sw != null) File(dir, "capabilities").apply { mkdirs() }.resolve("sw").writeText("$sw\n")
    }

    private fun devices() = InputDevices(tmp.root, "/dev/input")

    @Test fun findsTheLidAndThePowerButtonByName() {
        device("event0", "gpio-keys", sw = "0")
        device("event1", "pmic_pwrkey")
        device("event2", "hall_switch", sw = "0") // the name wins over the capability bits
        device("event4", "other-lid", sw = "1")
        File(tmp.root, "mouse0").mkdirs()
        assertEquals(InputNode("/dev/input/event2", FoundBy.NAME), devices().lid())
        assertEquals(InputNode("/dev/input/event1", FoundBy.NAME), devices().powerButton())
    }

    /** As the public 4.19 kernel source for the Thor Lite names them; no Lite has confirmed it. */
    @Test fun findsBothOnAThorLitesKernel() {
        device("event0", "qpnp_pon")
        device("event3", "gpio_keys", sw = "1")
        assertEquals(InputNode("/dev/input/event3", FoundBy.SW_LID_BIT), devices().lid())
        assertEquals(InputNode("/dev/input/event0", FoundBy.NAME), devices().powerButton())
    }

    @Test fun fallsBackToTheSwLidBitInTheLastHexWord() {
        device("event10", "lid-b", sw = "1")
        device("event3", "not-a-lid", sw = "1 0")
        device("event5", "lid-a", sw = "0 1")
        device("event7", "other-switch", sw = "2")
        assertEquals("lowest numbered match", InputNode("/dev/input/event5", FoundBy.SW_LID_BIT), devices().lid())
    }

    @Test fun findsNothingWhenNothingMatches() {
        device("event0", "gpio-keys", sw = "2")
        device("event1", "touchscreen")
        assertNull(devices().lid())
        assertNull(devices().powerButton())
        assertNull(InputDevices(File(tmp.root, "missing")).lid())
    }

    @Test fun lidBitParsing() {
        assertTrue(InputDevices.hasLidBit("1"))
        assertTrue(InputDevices.hasLidBit("10000 0 3"))
        assertFalse(InputDevices.hasLidBit("1 0"))
        assertFalse(InputDevices.hasLidBit("zz"))
        assertFalse(InputDevices.hasLidBit(""))
        assertFalse(InputDevices.hasLidBit(null))
    }
}

class DisplayInfoTest {
    @Test fun onlyAnActiveExternalDisplayDocks() {
        assertTrue(DisplayInfo.docked(listOf(DisplayInfo(0, "Built-in Screen", true), DisplayInfo(2, "DP Screen", true))))
        assertTrue(DisplayInfo.docked(listOf(DisplayInfo(3, "HDMI Screen", true))))
        assertTrue(DisplayInfo.docked(listOf(DisplayInfo(4, "External Display", true))))
        assertFalse("off", DisplayInfo.docked(listOf(DisplayInfo(2, "DP Screen", false))))
        assertFalse("the built-in display never counts", DisplayInfo.docked(listOf(DisplayInfo(0, "HDMI", true))))
        assertFalse("the bottom screen", DisplayInfo.docked(listOf(DisplayInfo(1, "Secondary Screen", true))))
        assertFalse(DisplayInfo.docked(emptyList()))
    }
}
