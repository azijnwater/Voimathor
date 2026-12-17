package fi.voima.thor.panel.root

import fi.voima.thor.power.device.InputRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DisplayWakeInputWatcherTest {

    private fun frame(type: Int, code: Int, value: Int): ByteArray = ByteArray(InputRecord.SIZE).also { buf ->
        ByteBuffer.wrap(buf, 16, 8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(type.toShort())
            .putShort(code.toShort())
            .putInt(value)
    }

    @Test
    fun findKeyInputNodesIncludesGamepadVolumeAndKeyboardAndExcludesTouchscreenPowerAndLid() {
        // Realistic /proc/bus/input/devices excerpt:
        // - event0: pmic_pwrkey (KEY_POWER = bit 116 -> word 1 bit 52 -> 0x0010000000000000) -> EXCLUDE
        // - event1: gpio-keys (KEY_VOLUMEDOWN=114, KEY_VOLUMEUP=115 -> word 1 bits 50,51 -> 0x000c000000000000) -> INCLUDE
        // - event2: hall_switch (only EV_SW) -> EXCLUDE
        // - event3: goodix_ts (ABS_MT_POSITION_X=53 -> bit 53 in ABS, BTN_TOUCH=330 in KEY) -> EXCLUDE
        // - event4: AYN Thor Gamepad (BTN_SOUTH=304 -> word 4 bit 48 -> 0x0001000000000000) -> INCLUDE
        // - event5: USB Keyboard (KEY_ENTER=28 -> word 0 bit 28 -> 0x10000000) -> INCLUDE
        val procDevices = """
            I: Bus=0019 Vendor=0001 Product=0001 Version=0100
            N: Name="pmic_pwrkey"
            H: Handlers=event0
            B: EV=3
            B: KEY=100000 0 0

            I: Bus=0019 Vendor=0001 Product=0001 Version=0100
            N: Name="gpio-keys"
            H: Handlers=kbd event1
            B: EV=3
            B: KEY=c0000 0 0

            I: Bus=0019 Vendor=0001 Product=0001 Version=0100
            N: Name="hall_switch"
            H: Handlers=event2
            B: EV=21
            B: SW=1

            I: Bus=0018 Vendor=0000 Product=0000 Version=0000
            N: Name="goodix_ts"
            H: Handlers=event3
            B: EV=b
            B: KEY=400 0 0 0 0 0
            B: ABS=2608000 0

            I: Bus=0003 Vendor=045e Product=028e Version=0114
            N: Name="AYN Thor Gamepad"
            H: Handlers=event4 js0
            B: EV=1b
            B: KEY=7fdb000000000000 0 0 0 0
            B: ABS=3003f

            I: Bus=0003 Vendor=0001 Product=0002 Version=0111
            N: Name="External Keyboard"
            H: Handlers=sysrq kbd event5
            B: EV=120013
            B: KEY=10000000
        """.trimIndent()

        // Verify bit positions used in fixture:
        // KEY_POWER (116): word 1, bit 52 -> 1L << 52 = 0x10000000000000 (not 0x100000; test exact 64-bit layout too!)
        val exactPowerOnly = """
            N: Name="pmic_pwrkey"
            H: Handlers=event0
            B: KEY=10000000000000 0

            N: Name="gpio-keys"
            H: Handlers=event1
            B: KEY=c000000000000 0

            N: Name="goodix_ts"
            H: Handlers=event3
            B: KEY=400 0 0 0 0 0
            B: ABS=20000000000000

            N: Name="AYN Thor Gamepad"
            H: Handlers=event4
            B: KEY=7fdb000000000000 0 0 0 0
            B: ABS=3003f

            N: Name="External Keyboard"
            H: Handlers=event5
            B: KEY=10000000
        """.trimIndent()

        assertEquals(
            listOf("/dev/input/event1", "/dev/input/event4", "/dev/input/event5"),
            DisplayWakeInputWatcher.findKeyInputNodes(exactPowerOnly),
        )
        // Confirm hall_switch (no B: KEY=) is excluded in procDevices too.
        assertFalse("/dev/input/event2" in DisplayWakeInputWatcher.findKeyInputNodes(procDevices))
    }

    @Test
    fun shouldWakeOnRecordMatchesHardwareAndGamepadButtonsAndIgnoresReleasesRepeatsPowerTouchAndSticks() {
        // Face buttons A/B/X/Y, shoulders L1/R1/L2/R2, Start/Select, L3/R3
        for (code in listOf(304, 305, 307, 308, 310, 311, 312, 313, 314, 315, 316, 317, 318)) {
            assertTrue("code $code press should wake", DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(1, code, 1)))
            assertFalse("code $code release must not wake", DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(1, code, 0)))
            assertFalse("code $code repeat must not wake", DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(1, code, 2)))
        }
        // D-pad EV_KEY and Volume keys and Back
        for (code in listOf(103, 105, 106, 108, 114, 115, 158, 544, 545, 546, 547)) {
            assertTrue("code $code press should wake", DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(1, code, 1)))
        }
        // D-pad EV_ABS hat axes
        assertTrue(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(3, DisplayWakeInputWatcher.ABS_HAT0X, -1)))
        assertTrue(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(3, DisplayWakeInputWatcher.ABS_HAT0X, 1)))
        assertTrue(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(3, DisplayWakeInputWatcher.ABS_HAT0Y, -1)))
        assertTrue(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(3, DisplayWakeInputWatcher.ABS_HAT0Y, 1)))
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(3, DisplayWakeInputWatcher.ABS_HAT0X, 0)))
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(3, DisplayWakeInputWatcher.ABS_HAT0Y, 0)))

        // Ignored: Power, Sleep, Suspend, BTN_TOUCH, analog sticks, SYN
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(1, DisplayWakeInputWatcher.KEY_POWER, 1)))
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(1, DisplayWakeInputWatcher.KEY_SLEEP, 1)))
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(1, DisplayWakeInputWatcher.KEY_SUSPEND, 1)))
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(1, 330, 1))) // BTN_TOUCH
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(3, 0, 128))) // ABS_X stick drift
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(3, 1, -42))) // ABS_Y stick drift
        assertFalse(DisplayWakeInputWatcher.shouldWakeOnRecord(InputRecord(0, 0, 0))) // EV_SYN
    }

    @Test
    fun watcherFiresOnButtonPressAndClosesStreamsImmediatelyOnStop() {
        val devicesText = """
            N: Name="AYN Thor Gamepad"
            H: Handlers=event4
            B: KEY=7fdb000000000000 0 0 0 0
        """.trimIndent()

        val pipeOut = PipedOutputStream()
        val closed = AtomicBoolean(false)
        val pipeIn = object : PipedInputStream(pipeOut) {
            override fun close() {
                closed.set(true)
                super.close()
            }
        }

        val wakeCount = AtomicInteger(0)
        val woke = CountDownLatch(1)
        val opened = mutableListOf<String>()

        val watcher = DisplayWakeInputWatcher(
            readDevices = { devicesText },
            openInput = { path ->
                opened += path
                pipeIn
            },
            onWake = {
                wakeCount.incrementAndGet()
                woke.countDown()
            },
        )

        watcher.start()
        assertTrue(watcher.isActive)
        assertEquals(listOf("/dev/input/event4"), opened)

        // Ignored events (power key, button release) must not wake.
        pipeOut.write(frame(1, DisplayWakeInputWatcher.KEY_POWER, 1))
        pipeOut.write(frame(1, 304, 0))
        pipeOut.flush()
        assertFalse(woke.await(60, TimeUnit.MILLISECONDS))
        assertEquals(0, wakeCount.get())

        // Gamepad A button press wakes immediately.
        pipeOut.write(frame(1, 304, 1))
        pipeOut.flush()
        assertTrue(woke.await(2, TimeUnit.SECONDS))
        assertEquals(1, wakeCount.get())

        // Stop closes the underlying fd immediately.
        watcher.stop()
        assertFalse(watcher.isActive)
        assertTrue(closed.get())
        runCatching { pipeOut.close() }
    }

    @Test
    fun watcherHandlesImmediateEofCleanly() {
        val devicesText = """
            N: Name="AYN Thor Gamepad"
            H: Handlers=event4
            B: KEY=7fdb000000000000 0 0 0 0
        """.trimIndent()
        val woke = CountDownLatch(1)
        val watcher = DisplayWakeInputWatcher(
            readDevices = { devicesText },
            openInput = { ByteArrayInputStream(frame(3, DisplayWakeInputWatcher.ABS_HAT0Y, 1)) },
            onWake = { woke.countDown() },
        )
        watcher.start()
        assertTrue(woke.await(2, TimeUnit.SECONDS))
        watcher.stop()
        assertFalse(watcher.isActive)
    }
}
